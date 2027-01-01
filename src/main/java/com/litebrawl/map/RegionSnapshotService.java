package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 地图区域的稀疏方块快照。
 *
 * <p>保存的非空气方块会打进插件数据目录；恢复时先分批清空区域，再分批放回快照方块。
 * 所有方块读取和写入都通过位置调度器执行，Paper 下在主线程分批跑，Folia 下交给区域线程。</p>
 */
public final class RegionSnapshotService {

    private static final int MAGIC = 0x4C425253;
    private static final int VERSION = 1;
    private static final int MAX_SNAPSHOT_BLOCKS = 2_000_000;

    public record Result(boolean success, String message) {
        public static Result ok(String message) {
            return new Result(true, message);
        }

        public static Result failed(String message) {
            return new Result(false, message);
        }
    }

    record BlockRecord(int x, int y, int z, String data) {
    }

    record SnapshotData(MapRegion region, List<BlockRecord> blocks) {
    }

    private final LiteBrawlPlugin plugin;
    private final File folder;
    private final Set<String> busy = ConcurrentHashMap.newKeySet();

    public RegionSnapshotService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "regions");
    }

    public boolean hasSnapshot(String mapId) {
        return snapshotFile(mapId).isFile();
    }

    public boolean isBusy(String mapId) {
        if (mapId == null || mapId.isBlank()) {
            return false;
        }
        String prefix = mapId.toLowerCase(Locale.ROOT) + ":";
        return busy.stream().anyMatch(key -> key.startsWith(prefix));
    }

    public void captureAsync(LiteMap map, Consumer<Result> callback) {
        if (map == null || map.world() == null) {
            deliver(callback, Result.failed("地图世界未加载"));
            return;
        }
        captureAsync(map, map.world(), callback);
    }

    public void captureAsync(LiteMap map, World world, Consumer<Result> callback) {
        if (map == null || world == null) {
            deliver(callback, Result.failed("地图世界未加载"));
            return;
        }
        MapRegion region = map.region();
        String error = validateRegion(region, world);
        if (error != null) {
            deliver(callback, Result.failed(error));
            return;
        }
        String key = busyKey(map, world);
        if (!busy.add(key)) {
            deliver(callback, Result.failed("该地图正在执行别的区域任务"));
            return;
        }
        CaptureState state = new CaptureState(map, world, region, key);
        state.runBatch();
    }

    public void restoreAsync(LiteMap map, Consumer<Result> callback) {
        restoreAsync(map, map == null ? null : map.world(), callback);
    }

    /** 恢复指定的克隆世界，避免误改公共地图。 */
    public void restoreAsync(LiteMap map, World world, Consumer<Result> callback) {
        if (map == null || world == null) {
            deliver(callback, Result.failed("地图世界未加载"));
            return;
        }
        String key = busyKey(map, world);
        Path file = snapshotFile(map.id()).toPath();
        if (!Files.isRegularFile(file)) {
            deliver(callback, Result.failed("还没有保存过区域快照"));
            return;
        }
        if (!busy.add(key)) {
            deliver(callback, Result.failed("该地图正在执行别的区域任务"));
            return;
        }
        PlatformScheduler.runAsync(plugin, () -> {
            try {
                SnapshotData data = decodePayload(readGzip(file));
                String error = validateRegion(data.region(), world);
                if (error != null) {
                    finish(map, key, callback, Result.failed(error));
                    return;
                }
                PlatformScheduler.run(plugin, () ->
                        new RestoreState(map, world, data, callback, key).start());
            } catch (IOException | RuntimeException ex) {
                finish(map, key, callback, Result.failed("读取快照失败: " + ex.getMessage()));
            }
        });
    }

    public void resetMapAsync(LiteMap map, Consumer<Result> callback) {
        if (map == null) {
            deliver(callback, Result.failed("地图不存在"));
            return;
        }
        if (!map.regionResetEnabled()) {
            deliver(callback, Result.failed("这张地图没有开启区域重置"));
            return;
        }
        restoreAsync(map, callback);
    }

    public void resetWorldAsync(LiteMap map, World world, Consumer<Result> callback) {
        if (map == null || world == null) {
            deliver(callback, Result.failed("地图世界未加载"));
            return;
        }
        if (!map.regionResetEnabled()) {
            deliver(callback, Result.failed("这张地图没有开启区域重置"));
            return;
        }
        restoreAsync(map, world, callback);
    }

    boolean isBusy(LiteMap map, World world) {
        return busy.contains(busyKey(map, world));
    }

    private String busyKey(LiteMap map, World world) {
        return (map.id() + ":" + world.getName()).toLowerCase(Locale.ROOT);
    }

    private String validateRegion(MapRegion region, World world) {
        if (region == null) {
            return "还没有设置区域角点";
        }
        long volume = region.volume();
        int limit = plugin.settings().mapRegionMaxBlocks();
        if (volume > limit) {
            return "区域包含 " + volume + " 个方块，超过上限 " + limit;
        }
        if (region.minY() < world.getMinHeight() || region.maxY() >= world.getMaxHeight()) {
            return "区域高度超出地图世界范围";
        }
        return null;
    }

    private final class CaptureState {
        private final LiteMap map;
        private final World world;
        private final MapRegion region;
        private final String key;
        private final int sizeX;
        private final int sizeY;
        private final int sizeZ;
        private final long total;
        private final ByteArrayOutputStream records = new ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(records);
        private long index;
        private int count;
        private int nextLog;
        private boolean finished;

        private CaptureState(LiteMap map, World world, MapRegion region, String key) {
            this.map = map;
            this.world = world;
            this.region = region;
            this.key = key;
            this.sizeX = region.maxX() - region.minX() + 1;
            this.sizeY = region.maxY() - region.minY() + 1;
            this.sizeZ = region.maxZ() - region.minZ() + 1;
            this.total = (long) sizeX * sizeY * sizeZ;
            this.nextLog = Math.max(1, plugin.settings().mapRegionMaxBlocks() / 4);
        }

        private void runBatch() {
            PlatformScheduler.runAtLocation(plugin, cornerLocation(), this::captureBatch);
        }

        private org.bukkit.Location cornerLocation() {
            return new org.bukkit.Location(world,
                    region.minX(), region.minY(), region.minZ());
        }

        private void captureBatch() {
            if (finished) {
                return;
            }
            int batch = plugin.settings().mapRegionBlocksPerTick();
            try {
                for (int processed = 0; processed < batch && index < total; processed++, index++) {
                    int localX = (int) (index % sizeX);
                    int remaining = (int) (index / sizeX);
                    int localZ = remaining % sizeZ;
                    int localY = remaining / sizeZ;
                    Block block = world.getBlockAt(region.minX() + localX,
                            region.minY() + localY, region.minZ() + localZ);
                    if (block.getType().isAir()) {
                        continue;
                    }
                    String data = block.getBlockData().getAsString();
                    if (data == null || data.isBlank()) {
                        continue;
                    }
                    out.writeInt(localX);
                    out.writeInt(localY);
                    out.writeInt(localZ);
                    out.writeUTF(data);
                    count++;
                }
                if (index < total) {
                    if (index >= nextLog) {
                        plugin.getLogger().info("区域快照 " + map.id() + ": "
                                + (index * 100 / total) + "%");
                        nextLog += Math.max(1, plugin.settings().mapRegionMaxBlocks() / 4);
                    }
                    PlatformScheduler.runAtLocationLater(plugin, cornerLocation(), 1L,
                            () -> PlatformScheduler.runAtLocation(plugin, cornerLocation(),
                                    this::captureBatch));
                    return;
                }
                finished = true;
                byte[] payload = encodePayload(region, records.toByteArray(), count);
                PlatformScheduler.runAsync(plugin, () -> writeSnapshot(map, payload, key));
            } catch (IOException | RuntimeException ex) {
                finished = true;
                finish(map, key, null,
                        Result.failed("保存区域快照失败: " + ex.getMessage()));
            }
        }
    }

    private void writeSnapshot(LiteMap map, byte[] payload, String key) {
        Path target = snapshotFile(map.id()).toPath();
        Path temp = null;
        try {
            Files.createDirectories(target.getParent());
            temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
            try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(temp))) {
                gzip.write(payload);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            finish(map, key, null, Result.ok("区域快照已保存"));
        } catch (IOException ex) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
            finish(map, key, null, Result.failed("写入区域快照失败: " + ex.getMessage()));
        }
    }

    private final class RestoreState {
        private final LiteMap map;
        private final World world;
        private final SnapshotData data;
        private final Consumer<Result> callback;
        private final String key;
        private final MapRegion region;
        private final int sizeX;
        private final int sizeY;
        private final int sizeZ;
        private final long total;
        private long index;
        private int recordIndex;
        private boolean finished;

        private RestoreState(LiteMap map, World world, SnapshotData data,
                             Consumer<Result> callback, String key) {
            this.map = map;
            this.world = world;
            this.data = data;
            this.callback = callback;
            this.key = key;
            this.region = data.region();
            this.sizeX = region.maxX() - region.minX() + 1;
            this.sizeY = region.maxY() - region.minY() + 1;
            this.sizeZ = region.maxZ() - region.minZ() + 1;
            this.total = (long) sizeX * sizeY * sizeZ;
        }

        private org.bukkit.Location cornerLocation() {
            return new org.bukkit.Location(world,
                    region.minX(), region.minY(), region.minZ());
        }

        private void start() {
            if (world == null) {
                finished = true;
                finish(map, key, callback, Result.failed("地图世界已卸载"));
                return;
            }
            org.bukkit.Location corner = cornerLocation();
            PlatformScheduler.runAtLocation(plugin, corner, this::clearBatch);
        }

        private void clearBatch() {
            if (finished) {
                return;
            }
            if (world == null) {
                finished = true;
                finish(map, key, callback, Result.failed("地图世界已卸载"));
                return;
            }
            int batch = plugin.settings().mapRegionBlocksPerTick();
            for (int processed = 0; processed < batch && index < total; processed++, index++) {
                int localX = (int) (index % sizeX);
                int remaining = (int) (index / sizeX);
                int localZ = remaining % sizeZ;
                int localY = remaining / sizeZ;
                Block block = world.getBlockAt(region.minX() + localX,
                        region.minY() + localY, region.minZ() + localZ);
                if (!block.getType().isAir()) {
                    block.setBlockData(Bukkit.createBlockData(Material.AIR), false);
                }
            }
            if (index < total) {
                PlatformScheduler.runAtLocationLater(plugin, cornerLocation(), 1L,
                        () -> PlatformScheduler.runAtLocation(plugin, cornerLocation(),
                                this::clearBatch));
            } else {
                applyBatch();
            }
        }

        private void applyBatch() {
            if (finished) {
                return;
            }
            if (world == null) {
                finished = true;
                finish(map, key, callback, Result.failed("地图世界已卸载"));
                return;
            }
            int batch = plugin.settings().mapRegionBlocksPerTick();
            try {
                for (int processed = 0; processed < batch
                        && recordIndex < data.blocks().size(); processed++, recordIndex++) {
                    BlockRecord record = data.blocks().get(recordIndex);
                    Block block = world.getBlockAt(record.x(), record.y(), record.z());
                    block.setBlockData(Bukkit.createBlockData(record.data()), false);
                }
                if (recordIndex < data.blocks().size()) {
                    PlatformScheduler.runAtLocationLater(plugin, cornerLocation(), 1L,
                            () -> PlatformScheduler.runAtLocation(plugin, cornerLocation(),
                                    this::applyBatch));
                    return;
                }
                finished = true;
                finish(map, key, callback,
                        Result.ok("区域已重置（" + data.blocks().size() + " 个方块）"));
            } catch (RuntimeException ex) {
                finished = true;
                finish(map, key, callback, Result.failed("恢复方块失败: " + ex.getMessage()));
            }
        }
    }

    private void finish(LiteMap map, String key, Consumer<Result> callback, Result result) {
        busy.remove(key);
        if (result.success()) {
            plugin.getLogger().info("地图 " + map.id() + ": " + result.message());
        } else {
            plugin.getLogger().warning("地图 " + map.id() + " 区域任务失败: " + result.message());
        }
        deliver(callback, result);
    }

    private void deliver(Consumer<Result> callback, Result result) {
        if (callback == null) {
            return;
        }
        PlatformScheduler.run(plugin, () -> callback.accept(result));
    }

    private File snapshotFile(String mapId) {
        String safe = mapId == null ? "unknown" : mapId.replaceAll("[^A-Za-z0-9_.-]", "_");
        return new File(folder, safe + ".lbr");
    }

    static byte[] encodePayload(MapRegion region, byte[] records, int count) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(records.length + 64);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(region.minX());
        out.writeInt(region.minY());
        out.writeInt(region.minZ());
        out.writeInt(region.maxX());
        out.writeInt(region.maxY());
        out.writeInt(region.maxZ());
        out.writeInt(count);
        out.write(records);
        return bytes.toByteArray();
    }

    static SnapshotData decodePayload(byte[] payload) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("不是 LiteBrawl 区域快照");
            }
            int version = in.readInt();
            if (version != VERSION) {
                throw new IOException("不支持的快照版本: " + version);
            }
            MapRegion region = MapRegion.between(
                    in.readInt(), in.readInt(), in.readInt(),
                    in.readInt(), in.readInt(), in.readInt());
            long sizeX = (long) region.maxX() - region.minX() + 1L;
            long sizeY = (long) region.maxY() - region.minY() + 1L;
            long sizeZ = (long) region.maxZ() - region.minZ() + 1L;
            long volume = region.volume();
            if (volume <= 0L || volume > MAX_SNAPSHOT_BLOCKS) {
                throw new IOException("快照区域体积非法: " + volume);
            }
            int count = in.readInt();
            if (count < 0 || count > volume) {
                throw new IOException("快照方块数量非法: " + count);
            }
            List<BlockRecord> blocks = new ArrayList<>(Math.min(count, 65_536));
            for (int i = 0; i < count; i++) {
                int dx = in.readInt();
                int dy = in.readInt();
                int dz = in.readInt();
                if (dx < 0L || dx >= sizeX || dy < 0L || dy >= sizeY
                        || dz < 0L || dz >= sizeZ) {
                    throw new IOException("快照方块坐标超出区域");
                }
                long x = (long) region.minX() + dx;
                long y = (long) region.minY() + dy;
                long z = (long) region.minZ() + dz;
                if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE
                        || y < Integer.MIN_VALUE || y > Integer.MAX_VALUE
                        || z < Integer.MIN_VALUE || z > Integer.MAX_VALUE) {
                    throw new IOException("快照方块坐标溢出");
                }
                String data = in.readUTF();
                if (data.isBlank() || data.length() > 4_096) {
                    throw new IOException("快照方块数据非法");
                }
                blocks.add(new BlockRecord(
                        (int) x, (int) y, (int) z, data));
            }
            if (in.read() != -1) {
                throw new IOException("快照尾部存在多余数据");
            }
            return new SnapshotData(region, blocks);
        }
    }

    private static byte[] readGzip(Path file) throws IOException {
        try (InputStream input = new GZIPInputStream(Files.newInputStream(file))) {
            return input.readAllBytes();
        }
    }
}
