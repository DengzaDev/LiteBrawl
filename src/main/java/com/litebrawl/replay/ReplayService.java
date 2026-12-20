package com.litebrawl.replay;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;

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
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 轻量位置回放：按固定 tick 采样玩家坐标、朝向和血量，GZIP 压缩保存，
 * 播放时用隐形盔甲架还原移动轨迹。录制缓冲区按采样分批写入，避免为每一帧创建对象。
 */
public final class ReplayService {

    private static final int MAGIC = 0x4C425250;
    private static final int VERSION = 1;
    private static final int MAX_REPLAY_FRAMES = 4_000_000;
    private static final DateTimeFormatter ID_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault());

    public record Result(boolean success, String message) {
        public static Result ok(String message) {
            return new Result(true, message);
        }

        public static Result failed(String message) {
            return new Result(false, message);
        }
    }

    public record Summary(String id, long size, long modifiedAt) {
    }

    record Track(int index, UUID uuid, String name) {
    }

    record Frame(int tick, int track, double x, double y, double z,
                 float yaw, float pitch, float health) {
    }

    record ReplayData(String worldName, String mapId, int sampleTicks,
                      List<Track> tracks, List<Frame> frames) {
    }

    private record PlayerSample(UUID uuid, String name, String worldName,
                                double x, double y, double z,
                                float yaw, float pitch, float health) {
    }

    private static final class Recording {
        private final String id;
        private final String worldName;
        private final String mapId;
        private final int sampleTicks;
        private final boolean manual;
        private final long startedAt = System.currentTimeMillis();
        private final Map<UUID, Track> tracks = new LinkedHashMap<>();
        private final ByteArrayOutputStream frameBytes = new ByteArrayOutputStream();
        private final DataOutputStream frames = new DataOutputStream(frameBytes);
        private int samples;
        private int frameCount;

        private Recording(String id, String worldName, String mapId,
                          int sampleTicks, boolean manual) {
            this.id = id;
            this.worldName = worldName;
            this.mapId = mapId == null ? "" : mapId;
            this.sampleTicks = sampleTicks;
            this.manual = manual;
        }
    }

    private static final class Playback {
        private final ReplayData data;
        private final Player viewer;
        private final Location returnLocation;
        private final Map<Integer, ArmorStand> markers = new ConcurrentHashMap<>();
        private PlatformScheduler.Handle task;
        private int frameIndex;
        private int elapsedTicks;

        private Playback(ReplayData data, Player viewer) {
            this.data = data;
            this.viewer = viewer;
            this.returnLocation = viewer == null ? null : viewer.getLocation().clone();
        }
    }

    private final LiteBrawlPlugin plugin;
    private final File folder;
    private final Object recordingLock = new Object();
    private volatile Recording recording;
    private volatile Playback playback;
    private volatile PlatformScheduler.Handle sampleTask;
    private int sequence;
    private final AtomicBoolean sampleInFlight = new AtomicBoolean();

    public ReplayService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "replays");
    }

    public void start() {
        if (!plugin.settings().replayEnabled() || !plugin.settings().replayAutoRecord()) {
            return;
        }
        sampleTask = PlatformScheduler.runTimer(plugin,
                plugin.settings().replaySampleTicks(),
                plugin.settings().replaySampleTicks(), this::sample);
    }

    public void stop() {
        if (sampleTask != null) {
            sampleTask.cancel();
            sampleTask = null;
        }
        Recording current;
        synchronized (recordingLock) {
            current = recording;
            recording = null;
        }
        if (current != null) {
            saveAsync(current, null);
        }
        stopPlayback();
    }

    public boolean isRecording() {
        return recording != null;
    }

    public boolean isPlaying() {
        return playback != null;
    }

    public Result startManual(String requestedId) {
        if (!plugin.settings().replayEnabled()) {
            return Result.failed("回放功能已关闭");
        }
        LiteMapView view = currentMapView();
        if (view == null) {
            return Result.failed("没有可录制的激活地图世界");
        }
        String base = sanitizeId(requestedId);
        if (base.isBlank()) {
            base = "manual";
        }
        String id;
        synchronized (recordingLock) {
            if (recording != null) {
                return Result.failed("已有回放正在录制");
            }
            id = uniqueId(base + "-" + ID_TIME.format(Instant.now()));
            recording = new Recording(id, view.world().getName(), view.mapId(),
                    plugin.settings().replaySampleTicks(), true);
            if (sampleTask == null) {
                sampleTask = PlatformScheduler.runTimer(plugin,
                        plugin.settings().replaySampleTicks(),
                        plugin.settings().replaySampleTicks(), this::sample);
            }
        }
        return Result.ok("开始录制回放：" + id);
    }

    public void stopManual(Consumer<Result> callback) {
        Recording current;
        synchronized (recordingLock) {
            current = recording;
            recording = null;
        }
        if (current == null) {
            deliver(callback, Result.failed("当前没有正在录制的回放"));
            return;
        }
        stopSamplingIfIdle();
        saveAsync(current, callback);
    }

    public List<Summary> list() {
        File[] files = folder.listFiles(file -> file.isFile()
                && file.getName().toLowerCase(Locale.ROOT).endsWith(".lbrp"));
        if (files == null) {
            return List.of();
        }
        List<Summary> result = new ArrayList<>(files.length);
        for (File file : files) {
            String name = file.getName();
            result.add(new Summary(name.substring(0, name.length() - 5),
                    file.length(), file.lastModified()));
        }
        result.sort(Comparator.comparingLong(Summary::modifiedAt).reversed());
        return result;
    }

    public Result delete(String id) {
        File file = resolveFile(id);
        if (file == null || !file.isFile()) {
            return Result.failed("找不到回放: " + id);
        }
        if (!file.delete()) {
            return Result.failed("删除回放失败");
        }
        return Result.ok("已删除回放: " + id);
    }

    public void play(Player viewer, String id, Consumer<Result> callback) {
        File file = resolveFile(id);
        if (file == null || !file.isFile()) {
            deliver(callback, Result.failed("找不到回放: " + id));
            return;
        }
        stopPlayback();
        PlatformScheduler.runAsync(plugin, () -> {
            try {
                ReplayData data = decodePayload(readGzip(file.toPath()));
                PlatformScheduler.run(plugin, () -> startPlayback(viewer, data, callback));
            } catch (IOException | RuntimeException ex) {
                deliver(callback, Result.failed("读取回放失败: " + ex.getMessage()));
            }
        });
    }

    public boolean stopPlayback() {
        Playback current = playback;
        if (current == null) {
            return false;
        }
        playback = null;
        if (current.task != null) {
            current.task.cancel();
        }
        for (ArmorStand marker : current.markers.values()) {
            PlatformScheduler.runEntity(plugin, marker, () -> {
                if (marker.isValid()) {
                    marker.remove();
                }
            });
        }
        current.markers.clear();
        if (current.viewer != null && current.viewer.isOnline()
                && current.returnLocation != null) {
            PlatformScheduler.runEntity(plugin, current.viewer,
                    () -> current.viewer.teleportAsync(current.returnLocation));
        }
        return true;
    }

    private void sample() {
        if (!plugin.settings().replayEnabled()) {
            Recording detached;
            synchronized (recordingLock) {
                detached = recording;
                recording = null;
            }
            if (detached != null) {
                saveAsync(detached, null);
            }
            stopSamplingIfIdle();
            return;
        }
        if (recording == null && !plugin.settings().replayAutoRecord()) {
            stopSamplingIfIdle();
            return;
        }
        if (PlatformScheduler.isFolia()) {
            if (!sampleInFlight.compareAndSet(false, true)) {
                return;
            }
            List<PlayerSample> samples = Collections.synchronizedList(new ArrayList<>());
            for (Player player : Bukkit.getOnlinePlayers()) {
                PlatformScheduler.runEntity(plugin, player, () -> {
                    PlayerSample sample = capture(player);
                    if (sample != null) {
                        samples.add(sample);
                    }
                });
            }
            PlatformScheduler.runLater(plugin, 1L, () -> {
                sampleInFlight.set(false);
                applySamples(new ArrayList<>(samples));
            });
            return;
        }
        List<PlayerSample> samples = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            PlayerSample sample = capture(player);
            if (sample != null) {
                samples.add(sample);
            }
        }
        applySamples(samples);
    }

    private void stopSamplingIfIdle() {
        if (plugin.settings().replayAutoRecord()) {
            return;
        }
        PlatformScheduler.Handle current = sampleTask;
        sampleTask = null;
        if (current != null) {
            current.cancel();
        }
    }

    private PlayerSample capture(Player player) {
        World world = player.getWorld();
        if (!plugin.game().isPlaying(player)
                || !plugin.maps().isManagedWorld(world)
                || plugin.maps().isRuntimeWorld(world)) {
            return null;
        }
        Location location = player.getLocation();
        return new PlayerSample(player.getUniqueId(), player.getName(), world.getName(),
                location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch(), (float) player.getHealth());
    }

    private void applySamples(List<PlayerSample> samples) {
        synchronized (recordingLock) {
            applySamplesLocked(samples);
        }
    }

    private void applySamplesLocked(List<PlayerSample> samples) {
        if (recording != null && !recording.manual
                && samples.isEmpty() && recording.frameCount > 0) {
            Recording finished = recording;
            recording = null;
            saveAsync(finished, null);
            return;
        }
        if (recording == null) {
            if (!plugin.settings().replayAutoRecord() || samples.isEmpty()) {
                return;
            }
            String id = uniqueId("auto-" + ID_TIME.format(Instant.now()));
            recording = new Recording(id, samples.get(0).worldName(),
                    plugin.maps().activeId(), plugin.settings().replaySampleTicks(), false);
        }
        Recording current = recording;
        if (current == null) {
            return;
        }
        try {
            int tick = current.samples * current.sampleTicks;
            for (PlayerSample sample : samples) {
                if (!sample.worldName().equals(current.worldName)) {
                    continue;
                }
                if (!current.tracks.containsKey(sample.uuid())
                        && current.tracks.size() >= 255) {
                    continue;
                }
                Track track = current.tracks.computeIfAbsent(sample.uuid(),
                        uuid -> new Track(current.tracks.size(), uuid, sample.name()));
                current.frames.writeInt(tick);
                current.frames.writeInt(track.index());
                current.frames.writeDouble(sample.x());
                current.frames.writeDouble(sample.y());
                current.frames.writeDouble(sample.z());
                current.frames.writeFloat(sample.yaw());
                current.frames.writeFloat(sample.pitch());
                current.frames.writeFloat(sample.health());
                current.frameCount++;
            }
            current.samples++;
            int maxSamples = Math.max(1,
                    plugin.settings().replayMaxSeconds() * 20 / current.sampleTicks);
            if (current.samples >= maxSamples) {
                recording = null;
                stopSamplingIfIdle();
                saveAsync(current, null);
            }
        } catch (IOException ex) {
            recording = null;
            stopSamplingIfIdle();
            plugin.getLogger().warning("回放采样失败: " + ex.getMessage());
        }
    }

    private void saveAsync(Recording current, Consumer<Result> callback) {
        Path target = new File(folder, current.id + ".lbrp").toPath();
        long limit = plugin.settings().replayMaxFileMegabytes() * 1024L * 1024L;
        PlatformScheduler.runAsync(plugin, () -> {
            try {
                byte[] payload = encodeRecording(current);
                if (payload.length > limit) {
                    deliver(callback, Result.failed("回放文件超过大小上限"));
                    return;
                }
                Files.createDirectories(target.getParent());
                Path temp = Files.createTempFile(target.getParent(),
                        target.getFileName().toString(), ".tmp");
                try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(temp))) {
                    gzip.write(payload);
                }
                try {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                prune();
                String message = "回放已保存：" + current.id + "（"
                        + current.tracks.size() + " 人，" + current.samples + " 帧）";
                plugin.getLogger().info(message);
                deliver(callback, Result.ok(message));
            } catch (IOException ex) {
                deliver(callback, Result.failed("保存回放失败: " + ex.getMessage()));
            }
        });
    }

    private void startPlayback(Player viewer, ReplayData data, Consumer<Result> callback) {
        World world = Bukkit.getWorld(data.worldName());
        if (world == null) {
            deliver(callback, Result.failed("回放所在世界当前未加载: " + data.worldName()));
            return;
        }
        Playback state = new Playback(data, viewer);
        playback = state;
        Location anchor = world.getSpawnLocation();
        PlatformScheduler.runAtLocation(plugin, anchor, () -> {
            if (playback != state) {
                return;
            }
            for (Track track : data.tracks()) {
                ArmorStand marker = world.spawn(anchor, ArmorStand.class);
                marker.setInvisible(true);
                marker.setMarker(true);
                marker.setGravity(false);
                marker.setInvulnerable(true);
                marker.setSilent(true);
                marker.setPersistent(false);
                marker.customName(Msg.mini("<aqua>[回放]</aqua> <white>"
                        + track.name() + "</white>"));
                marker.setCustomNameVisible(true);
                marker.addScoreboardTag("litebrawl:replay");
                state.markers.put(track.index(), marker);
            }
            if (viewer != null && viewer.isOnline() && !data.frames().isEmpty()) {
                Location observe = observationPoint(world, data);
                PlatformScheduler.runEntity(plugin, viewer,
                        () -> viewer.teleportAsync(observe));
            }
            state.task = PlatformScheduler.runTimer(plugin,
                    data.sampleTicks(), data.sampleTicks(), () -> advance(state));
            deliver(callback, Result.ok("开始播放回放（" + data.frames().size() + " 帧）"));
        });
    }

    private void advance(Playback state) {
        if (playback != state) {
            return;
        }
        state.elapsedTicks += state.data.sampleTicks();
        List<Frame> frames = state.data.frames();
        while (state.frameIndex < frames.size()
                && frames.get(state.frameIndex).tick() <= state.elapsedTicks) {
            Frame frame = frames.get(state.frameIndex++);
            ArmorStand marker = state.markers.get(frame.track());
            World world = Bukkit.getWorld(state.data.worldName());
            if (marker != null && world != null) {
                Location target = new Location(world,
                        frame.x(), frame.y(), frame.z(), frame.yaw(), frame.pitch());
                PlatformScheduler.runEntity(plugin, marker, () -> {
                    if (marker.isValid()) {
                        marker.teleportAsync(target);
                    }
                });
            }
        }
        if (state.frameIndex >= frames.size()) {
            stopPlayback();
        }
    }

    private Location observationPoint(World world, ReplayData data) {
        double x = 0.0D;
        double y = 0.0D;
        double z = 0.0D;
        int count = 0;
        Map<Integer, Boolean> seen = new LinkedHashMap<>();
        for (Frame frame : data.frames()) {
            if (seen.putIfAbsent(frame.track(), Boolean.TRUE) == null) {
                x += frame.x();
                y += frame.y();
                z += frame.z();
                count++;
            }
        }
        if (count == 0) {
            return world.getSpawnLocation();
        }
        return new Location(world, x / count, y / count + 6.0D, z / count + 8.0D);
    }

    private LiteMapView currentMapView() {
        var map = plugin.maps().active().orElse(null);
        return map == null || map.world() == null ? null : new LiteMapView(map.world(), map.id());
    }

    private record LiteMapView(World world, String mapId) {
    }

    private byte[] encodeRecording(Recording recording) throws IOException {
        List<Track> tracks = new ArrayList<>(recording.tracks.values());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(recording.frameBytes.size() + 256);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeUTF(recording.worldName);
        out.writeUTF(recording.mapId);
        out.writeInt(recording.sampleTicks);
        out.writeInt(tracks.size());
        for (Track track : tracks) {
            out.writeUTF(track.uuid().toString());
            out.writeUTF(track.name());
        }
        out.writeInt(recording.frameCount);
        out.write(recording.frameBytes.toByteArray());
        return bytes.toByteArray();
    }

    static ReplayData decodePayload(byte[] payload) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("不是 LiteBrawl 回放文件");
            }
            int version = in.readInt();
            if (version != VERSION) {
                throw new IOException("不支持的回放版本: " + version);
            }
            String world = in.readUTF();
            String map = in.readUTF();
            if (world.isBlank() || world.length() > 128 || map.length() > 128) {
                throw new IOException("回放世界信息非法");
            }
            int sampleTicks = Math.max(1, Math.min(10, in.readInt()));
            int trackCount = in.readInt();
            if (trackCount < 0 || trackCount > 255) {
                throw new IOException("回放玩家数量非法: " + trackCount);
            }
            List<Track> tracks = new ArrayList<>(trackCount);
            for (int i = 0; i < trackCount; i++) {
                UUID uuid;
                try {
                    uuid = UUID.fromString(in.readUTF());
                } catch (IllegalArgumentException ex) {
                    throw new IOException("回放玩家 UUID 非法");
                }
                String name = in.readUTF();
                if (name.isBlank() || name.length() > 64) {
                    throw new IOException("回放玩家名称非法");
                }
                tracks.add(new Track(i, uuid, name));
            }
            int frameCount = in.readInt();
            if (frameCount < 0 || frameCount > MAX_REPLAY_FRAMES
                    || (long) frameCount * 44L > payload.length) {
                throw new IOException("回放帧数非法: " + frameCount);
            }
            List<Frame> frames = new ArrayList<>(Math.min(frameCount, 65_536));
            for (int i = 0; i < frameCount; i++) {
                int tick = in.readInt();
                int track = in.readInt();
                double x = in.readDouble();
                double y = in.readDouble();
                double z = in.readDouble();
                float yaw = in.readFloat();
                float pitch = in.readFloat();
                float health = in.readFloat();
                if (tick < 0 || track < 0 || track >= trackCount
                        || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                        || !Float.isFinite(yaw) || !Float.isFinite(pitch)
                        || !Float.isFinite(health) || health < 0.0F) {
                    throw new IOException("回放帧数据非法");
                }
                frames.add(new Frame(tick, track, x, y, z, yaw, pitch, health));
            }
            if (in.read() != -1) {
                throw new IOException("回放文件尾部存在多余数据");
            }
            return new ReplayData(world, map, sampleTicks, tracks, frames);
        }
    }

    static byte[] encodeReplayData(ReplayData data) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeUTF(data.worldName());
        out.writeUTF(data.mapId());
        out.writeInt(data.sampleTicks());
        out.writeInt(data.tracks().size());
        for (Track track : data.tracks()) {
            out.writeUTF(track.uuid().toString());
            out.writeUTF(track.name());
        }
        out.writeInt(data.frames().size());
        for (Frame frame : data.frames()) {
            out.writeInt(frame.tick());
            out.writeInt(frame.track());
            out.writeDouble(frame.x());
            out.writeDouble(frame.y());
            out.writeDouble(frame.z());
            out.writeFloat(frame.yaw());
            out.writeFloat(frame.pitch());
            out.writeFloat(frame.health());
        }
        return bytes.toByteArray();
    }

    private void prune() {
        List<Summary> list = list();
        int keep = plugin.settings().replayKeep();
        for (int i = keep; i < list.size(); i++) {
            File file = new File(folder, list.get(i).id() + ".lbrp");
            if (file.isFile()) {
                file.delete();
            }
        }
    }

    private String uniqueId(String base) {
        String clean = sanitizeId(base);
        String id = clean.isBlank() ? "replay" : clean;
        while (resolveFile(id) != null || recording != null && id.equals(recording.id)) {
            id = (clean.isBlank() ? "replay" : clean) + "-" + (++sequence);
        }
        return id;
    }

    private File resolveFile(String rawId) {
        String clean = sanitizeId(rawId);
        if (clean.isBlank()) {
            return null;
        }
        return new File(folder, clean + ".lbrp");
    }

    static String sanitizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String clean = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (clean.length() > 64) {
            clean = clean.substring(0, 64);
        }
        return clean;
    }

    private static byte[] readGzip(Path file) throws IOException {
        try (InputStream input = new GZIPInputStream(Files.newInputStream(file))) {
            return input.readAllBytes();
        }
    }

    private void deliver(Consumer<Result> callback, Result result) {
        if (callback == null) {
            return;
        }
        PlatformScheduler.run(plugin, () -> callback.accept(result));
    }
}
