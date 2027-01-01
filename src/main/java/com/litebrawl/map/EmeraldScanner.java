package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Location;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.List;

/**
 * 在世界的指定范围内扫描出生方块（默认绿宝石块）。
 *
 * <p>按 chunk 分批在主线程处理，避免一次性卡死服务器；
 * 每 tick 处理 1 个 chunk，160 半径（约 441 个 chunk）约 22 秒扫完。</p>
 */
public final class EmeraldScanner {

    public interface Callback {
        void done(List<int[]> points);

        void failed(String reason);
    }

    private final LiteBrawlPlugin plugin;
    private volatile boolean running;

    public EmeraldScanner(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isRunning() {
        return running;
    }

    public void reset() {
        running = false;
    }

    public void scan(LiteMap map, Callback callback) {
        scan(map, 0, callback);
    }

    /**
     * @param radiusOverride 大于 0 时临时覆盖配置里的扫描半径（单位：方块）
     */
    public void scan(LiteMap map, int radiusOverride, Callback callback) {
        if (running) {
            callback.failed("已有一个扫描任务正在进行");
            return;
        }

        World world = map.world();
        if (world == null) {
            callback.failed("地图世界未加载: " + map.worldName());
            return;
        }

        var center = map.spawn();
        if (center == null) {
            center = world.getSpawnLocation();
        }

        final int radius = radiusOverride > 0
                ? Math.max(16, Math.min(1024, radiusOverride))
                : plugin.settings().scanRadius();
        final int yMin = Math.max(world.getMinHeight(), plugin.settings().scanYMin());
        final int clearance = Math.min(plugin.settings().spawnYOffset(), world.getMaxHeight() - world.getMinHeight()) + 1;
        final int yMax = Math.min(world.getMaxHeight() - 1 - clearance, plugin.settings().scanYMax());
        if (yMax < yMin) {
            callback.failed("扫描高度范围无效：y-min=" + yMin + " y-max=" + yMax);
            return;
        }

        final Material target = plugin.settings().spawnBlock();
        final int chunkX0 = (center.getBlockX() - radius) >> 4;
        final int chunkX1 = (center.getBlockX() + radius) >> 4;
        final int chunkZ0 = (center.getBlockZ() - radius) >> 4;
        final int chunkZ1 = (center.getBlockZ() + radius) >> 4;

        final List<int[]> chunks = new ArrayList<>();
        for (int cx = chunkX0; cx <= chunkX1; cx++) {
            for (int cz = chunkZ0; cz <= chunkZ1; cz++) {
                chunks.add(new int[]{cx, cz});
            }
        }

        running = true;
        final List<int[]> found = new ArrayList<>();
        final int total = chunks.size();

        plugin.getLogger().info("开始扫描地图 " + map.id() + "：" + total + " 个 chunk，半径 " + radius);
        new ScanJob(map, callback, world, chunks, found, total, yMin, yMax, clearance, target).next();
    }

    private final class ScanJob {
        private final LiteMap map;
        private final Callback callback;
        private final World world;
        private final List<int[]> chunks;
        private final List<int[]> found;
        private final int total;
        private final int yMin;
        private final int yMax;
        private final int clearance;
        private final Material target;
        private int index;
        private int done;

        private ScanJob(LiteMap map, Callback callback, World world, List<int[]> chunks,
                        List<int[]> found, int total, int yMin, int yMax, int clearance, Material target) {
            this.map = map;
            this.callback = callback;
            this.world = world;
            this.chunks = chunks;
            this.found = found;
            this.total = total;
            this.yMin = yMin;
            this.yMax = yMax;
            this.clearance = clearance;
            this.target = target;
        }

        private void next() {
            if (!running) {
                return;
            }
            if (index >= total) {
                finish();
                return;
            }
            int[] coord = chunks.get(index++);
            Location location = new Location(world, coord[0] << 4, yMin, coord[1] << 4);
            if (PlatformScheduler.isFolia()) {
                PlatformScheduler.runAtLocation(plugin, location, () -> scan(coord));
            } else {
                scan(coord);
            }
        }

        private void scan(int[] coord) {
            List<int[]> hits = new ArrayList<>();
            try {
                if (world.isChunkGenerated(coord[0], coord[1])) {
                    ChunkSnapshot snapshot = world.getChunkAt(coord[0], coord[1])
                            .getChunkSnapshot(false, false, false);
                    for (int x = 0; x < 16; x++) {
                        for (int z = 0; z < 16; z++) {
                            for (int y = yMin; y <= yMax; y++) {
                                if (snapshot.getBlockType(x, y, z) != target) {
                                    continue;
                                }
                                boolean clear = true;
                                for (int dy = 1; dy <= clearance; dy++) {
                                    if (!snapshot.getBlockType(x, y + dy, z).isAir()) {
                                        clear = false;
                                        break;
                                    }
                                }
                                if (!clear) {
                                    continue;
                                }
                                hits.add(new int[]{(coord[0] << 4) + x, y, (coord[1] << 4) + z});
                                break;
                            }
                        }
                    }
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("扫描 chunk " + coord[0] + "," + coord[1]
                        + " 失败: " + ex.getMessage());
            }
            int completed;
            int foundCount;
            synchronized (found) {
                found.addAll(hits);
                completed = ++done;
                foundCount = found.size();
            }
            if (completed % 150 == 0) {
                plugin.getLogger().info("扫描进度 " + completed + "/" + total
                        + "，已找到 " + foundCount + " 个出生点");
            }
            PlatformScheduler.runLater(plugin, 1L, this::next);
        }

        private void finish() {
            running = false;
            List<int[]> result;
            synchronized (found) {
                result = List.copyOf(found);
            }
            plugin.getLogger().info("扫描完成：" + result.size() + " 个 " + target.name() + " 出生点");
            PlatformScheduler.run(plugin, () -> callback.done(result));
        }
    }
}
