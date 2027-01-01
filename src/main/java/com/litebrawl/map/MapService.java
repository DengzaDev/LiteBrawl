package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/** 地图注册表 + maps.yml 持久化。 */
public final class MapService {

    private final LiteBrawlPlugin plugin;
    private final File file;
    private final Map<String, LiteMap> maps = new LinkedHashMap<>();
    private final Set<String> runtimeWorlds = ConcurrentHashMap.newKeySet();
    private final EmeraldScanner scanner;

    private String activeId;

    public MapService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "maps.yml");
        this.scanner = new EmeraldScanner(plugin);
    }

    /** 启动时只恢复已经存在的地图世界。缺失目录留给管理员修复，禁止自动生成替代地图。 */
    public void restoreWorlds() {
        if (com.litebrawl.compat.PlatformScheduler.isFolia()) {
            return;
        }
        Path container = Bukkit.getWorldContainer().toPath();
        for (LiteMap map : maps.values()) {
            if (map.world() != null) {
                continue;
            }
            if (!existingWorld(container, map.worldName())) {
                plugin.getLogger().warning("找不到有效的地图世界目录，跳过加载：" + map.worldName());
                continue;
            }
            try {
                if (Bukkit.createWorld(WorldCreator.name(map.worldName())) == null) {
                    plugin.getLogger().warning("无法恢复地图世界：" + map.worldName());
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("恢复地图世界 " + map.worldName() + " 失败：" + ex.getMessage());
            }
        }
    }

    static boolean existingWorld(Path container, String name) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,64}")) {
            return false;
        }
        try {
            Path root = container.toRealPath();
            Path folder = root.resolve(name);
            return Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)
                    && folder.toRealPath().equals(folder)
                    && Files.isRegularFile(folder.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)
                    && Files.size(folder.resolve("level.dat")) > 0L;
        } catch (IOException ex) {
            return false;
        }
    }

    public void load() {
        maps.clear();
        activeId = null;
        if (!file.exists()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        activeId = yml.getString("active", null);
        ConfigurationSection root = yml.getConfigurationSection("maps");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            ConfigurationSection section = root.getConfigurationSection(key);
            if (section == null) {
                continue;
            }
            String id = section.getString("id", key);
            LiteMap map = new LiteMap(id, section.getString("display-name", id),
                    section.getString("world", id));

            String spawn = section.getString("spawn");
            if (spawn != null && !spawn.isBlank()) {
                String[] parts = spawn.split(",");
                if (parts.length >= 5) {
                    try {
                        map.setSpawnRaw(Double.parseDouble(parts[0].trim()),
                                Double.parseDouble(parts[1].trim()),
                                Double.parseDouble(parts[2].trim()),
                                Float.parseFloat(parts[3].trim()),
                                Float.parseFloat(parts[4].trim()));
                    } catch (NumberFormatException ex) {
                        plugin.getLogger().warning("地图 " + id + " 的出生点格式错误: " + spawn);
                    }
                }
            }

            List<int[]> points = new ArrayList<>();
            for (String raw : section.getStringList("spawn-points")) {
                String[] parts = raw.split(",");
                if (parts.length != 3) {
                    continue;
                }
                try {
                    points.add(new int[]{Integer.parseInt(parts[0].trim()),
                            Integer.parseInt(parts[1].trim()),
                            Integer.parseInt(parts[2].trim())});
                } catch (NumberFormatException ignored) {
                    // 忽略损坏的坐标行
                }
            }
            map.setSpawnPoints(points);
            map.setRegionCornerA(parseCorner(section.getString("region-corner-a")));
            map.setRegionCornerB(parseCorner(section.getString("region-corner-b")));
            map.setRegionResetEnabled(section.getBoolean("region-reset", false));
            maps.put(id, map);
        }

        if (activeId != null && !maps.containsKey(activeId)) {
            activeId = maps.isEmpty() ? null : maps.keySet().iterator().next();
        }
        if (activeId == null && !maps.isEmpty()) {
            activeId = maps.keySet().iterator().next();
        }
        plugin.getLogger().info("已加载 " + maps.size() + " 张地图，当前地图: " + (activeId == null ? "无" : activeId));
    }

    public void save() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("active", activeId);
        for (LiteMap map : maps.values()) {
            String base = "maps." + map.id().replace('.', '_') + ".";
            yml.set(base + "id", map.id());
            yml.set(base + "display-name", map.displayName());
            yml.set(base + "world", map.worldName());
            if (map.hasSpawn()) {
                yml.set(base + "spawn", map.spawnX() + "," + map.spawnY() + "," + map.spawnZ()
                        + "," + map.spawnYaw() + "," + map.spawnPitch());
            }
            List<String> points = new ArrayList<>(map.spawnPoints().size());
            for (int[] p : map.spawnPoints()) {
                points.add(p[0] + "," + p[1] + "," + p[2]);
            }
            yml.set(base + "spawn-points", points);
            if (map.regionCornerA() != null) {
                yml.set(base + "region-corner-a", encodeCorner(map.regionCornerA()));
            }
            if (map.regionCornerB() != null) {
                yml.set(base + "region-corner-b", encodeCorner(map.regionCornerB()));
            }
            yml.set(base + "region-reset", map.regionResetEnabled());
        }
        try {
            if (!file.getParentFile().exists() && !file.getParentFile().mkdirs()) {
                plugin.getLogger().warning("无法创建插件数据目录");
                return;
            }
            yml.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("保存 maps.yml 失败: " + ex.getMessage());
        }
    }

    public Collection<LiteMap> all() {
        return maps.values();
    }

    /** 所有已注册地图对应的世界都归 LiteBrawl 管理；其他世界不应用战斗规则。 */
    public boolean isManagedWorld(World world) {
        if (world == null) {
            return false;
        }
        if (runtimeWorlds.contains(world.getName())) {
            return true;
        }
        for (LiteMap map : maps.values()) {
            if (map.worldName().equals(world.getName())) {
                return true;
            }
        }
        return false;
    }

    /** 注册插件运行时创建的世界（私人房间等），切换地图时不会被当成常规轮换地图。 */
    public void registerRuntimeWorld(World world) {
        if (world != null) {
            runtimeWorlds.add(world.getName());
        }
    }

    public void unregisterRuntimeWorld(String worldName) {
        if (worldName != null) {
            runtimeWorlds.remove(worldName);
        }
    }

    public boolean isRuntimeWorld(World world) {
        return world != null && runtimeWorlds.contains(world.getName());
    }

    public Map<String, LiteMap> byIdView() {
        return maps;
    }

    public Optional<LiteMap> byId(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return maps.values().stream()
                .filter(m -> m.id().equalsIgnoreCase(id))
                .findFirst();
    }

    public Optional<LiteMap> active() {
        if (activeId == null) {
            return Optional.empty();
        }
        return byId(activeId);
    }

    public String activeId() {
        return activeId;
    }

    public boolean setActive(String id) {
        if (byId(id).isEmpty()) {
            return false;
        }
        this.activeId = byId(id).get().id();
        save();
        return true;
    }

    /**
     * 创建地图。
     *
     * @return null 表示成功，否则为给管理员的错误说明
     */
    public String create(String dir, String displayName) {
        if (dir == null || dir.isBlank()) {
            return "目录名不能为空";
        }
        // 目录名只允许字母数字和 _-，挡掉 ../ 之类跑出服务器目录的写法
        if (!dir.matches("[A-Za-z0-9_\\-]{1,64}")) {
            return "目录名只能用字母、数字、下划线和连字符: " + dir;
        }
        File container = Bukkit.getWorldContainer();
        File folder = new File(container, dir);
        try {
            if (!folder.getCanonicalFile().getParentFile().equals(container.getCanonicalFile())) {
                return "目录名不合法（不能指向服务器目录之外）: " + dir;
            }
        } catch (java.io.IOException ex) {
            return "无法解析目录路径: " + ex.getMessage();
        }
        if (!folder.isDirectory()) {
            return "服务器目录下没有这个世界文件夹: " + dir;
        }
        if (byId(dir).isPresent()) {
            return "该世界已经创建过地图了: " + dir;
        }

        World world = Bukkit.getWorld(dir);
        if (world == null) {
            try {
                world = Bukkit.createWorld(WorldCreator.name(dir));
            } catch (RuntimeException ex) {
                return "加载世界失败: " + ex.getMessage();
            }
        }
        if (world == null) {
            return "加载世界失败，可能不是有效的 Bukkit 世界: " + dir;
        }

        LiteMap map = new LiteMap(dir, displayName == null || displayName.isBlank() ? dir : displayName,
                world.getName());
        maps.put(map.id(), map);
        if (activeId == null) {
            activeId = map.id();
        }
        save();
        return null;
    }

    public String delete(String id) {
        LiteMap map = byId(id).orElse(null);
        if (map == null) {
            return "找不到地图: " + id;
        }
        maps.remove(map.id());
        if (map.id().equals(activeId)) {
            activeId = maps.isEmpty() ? null : maps.keySet().iterator().next();
        }
        save();
        return null;
    }

    public String setActiveChecked(String id) {
        LiteMap map = byId(id).orElse(null);
        if (map == null) {
            return "找不到地图: " + id;
        }
        World world = map.world();
        if (world == null) {
            return "地图世界未加载：" + map.worldName();
        }
        if (plugin.regions().isBusy(map, world)) {
            return "地图区域正在保存或重置，请稍后再试";
        }
        setActive(id);
        return null;
    }

    public String setRegionCorner(int corner, Location location) {
        LiteMap map = active().orElse(null);
        if (map == null || location == null) {
            return "没有激活的地图或位置无效";
        }
        int[] value = {location.getBlockX(), location.getBlockY(), location.getBlockZ()};
        if (corner == 1) {
            map.setRegionCornerA(value);
        } else if (corner == 2) {
            map.setRegionCornerB(value);
        } else {
            return "角点只能是 1 或 2";
        }
        save();
        return null;
    }

    public String setRegionResetEnabled(boolean enabled) {
        LiteMap map = active().orElse(null);
        if (map == null) {
            return "没有激活的地图";
        }
        map.setRegionResetEnabled(enabled);
        save();
        return null;
    }

    public void setSpawn(Location location) {
        LiteMap map = active().orElse(null);
        if (map == null || location == null) {
            return;
        }
        map.setSpawn(location);
        save();
    }

    public Location activeSpawn() {
        return active().map(LiteMap::spawn).orElse(null);
    }

    /** 随机出生点：优先绿宝石块，未扫描时退回地图出生点。 */
    public Location randomSpawn() {
        LiteMap map = active().orElse(null);
        if (map == null) {
            return null;
        }
        return randomSpawn(map, map.world());
    }

    /** 在不切换激活地图的情况下，为指定世界计算与普通开局一致的随机出生点。 */
    public Location randomSpawn(LiteMap map, World world) {
        if (map == null || world == null) {
            return null;
        }
        Location fallback = map.spawn();
        List<int[]> points = map.spawnPoints();
        if (points.isEmpty()) {
            if (fallback == null) {
                return world.getSpawnLocation();
            }
            return new Location(world, fallback.getX(), fallback.getY(), fallback.getZ(),
                    fallback.getYaw(), fallback.getPitch());
        }
        int[] point = points.get(ThreadLocalRandom.current().nextInt(points.size()));
        float yaw = fallback == null ? 0.0F : fallback.getYaw();
        return new Location(world, point[0] + 0.5D,
                point[1] + plugin.settings().spawnYOffset(), point[2] + 0.5D, yaw, 0.0F);
    }

    /** 顺序轮换、投票、向导和管理员检查共用。无区域重置的普通地图无需设置角点。 */
    public List<String> issues(LiteMap map) {
        World world = map.world();
        if (world == null) {
            return List.of("世界未加载：" + map.worldName());
        }
        var errors = checkMap(map, world.getMinHeight(), world.getMaxHeight(),
                plugin.settings().spawnYOffset(), plugin.settings().mapRegionMaxBlocks(),
                map.regionResetEnabled() && plugin.regions().hasSnapshot(map.id()));
        if (plugin.regions().isBusy(map, world)) {
            errors.add("区域正在保存或重置");
        }
        if (errors.isEmpty() && !world.getWorldBorder().isInside(map.spawn())) {
            errors.add("大厅出生点超出世界边界");
        }
        return errors;
    }

    static List<String> checkMap(LiteMap map, int minY, int maxY, int offset,
                                 long maxBlocks, boolean hasSnapshot) {
        List<String> errors = new ArrayList<>();
        if (!map.hasSpawn()) {
            errors.add("未设置大厅出生点");
        } else if (!Double.isFinite(map.spawnX()) || !Double.isFinite(map.spawnY())
                || !Double.isFinite(map.spawnZ()) || !Float.isFinite(map.spawnYaw())
                || !Float.isFinite(map.spawnPitch()) || map.spawnY() < minY || map.spawnY() >= maxY) {
            errors.add("大厅出生点坐标无效");
        }
        if (map.spawnPoints().isEmpty()) {
            errors.add("没有随机出生点，请执行 /map scan");
        } else if (map.spawnPoints().stream().noneMatch(point ->
                validHeight(point[1], offset, minY, maxY))) {
            errors.add("随机出生点高度无效，请检查 spawn.y-offset");
        }
        if (map.regionResetEnabled()) {
            MapRegion region = map.region();
            if (region == null) {
                errors.add("未设置完整的重置区域");
            } else if (region.minY() < minY || region.maxY() >= maxY) {
                errors.add("区域高度超出世界范围");
            } else if (region.volume() > maxBlocks) {
                errors.add("区域超过方块上限 " + maxBlocks);
            }
            if (!hasSnapshot) {
                errors.add("已开启区域重置但缺少快照");
            }
        }
        return errors;
    }

    static boolean validHeight(int y, int offset, int minY, int maxY) {
        return y >= minY && offset >= 1 && (long) y + offset + 1L < maxY;
    }

    public String selectedWorldHint() {
        return active().map(LiteMap::worldName).orElse("(无)");
    }

    public boolean isScanning() {
        return scanner.isRunning();
    }

    public void resetScanner() {
        scanner.reset();
    }

    public void scanActive(EmeraldScanner.Callback callback) {
        scanActive(0, callback);
    }

    public void scanActive(int radiusOverride, EmeraldScanner.Callback callback) {
        LiteMap map = active().orElse(null);
        if (map == null) {
            callback.failed("没有激活的地图");
            return;
        }
        // 扫描跨多个 tick，完成时可能已经切图。只把结果写回发起扫描的地图。
        scanner.scan(map, radiusOverride, new EmeraldScanner.Callback() {
            @Override
            public void done(List<int[]> points) {
                if (maps.get(map.id()) != map) {
                    callback.failed("扫描期间地图已删除或重载，已丢弃旧结果");
                    return;
                }
                map.setSpawnPoints(points);
                save();
                callback.done(points);
            }

            @Override
            public void failed(String reason) {
                callback.failed(reason);
            }
        });
    }

    public String describeActive() {
        LiteMap map = active().orElse(null);
        if (map == null) {
            return "<gray>当前没有激活地图</gray>";
        }
        return "<gray>地图: <white>" + map.displayName() + "</white> <dark_gray>(" + map.id() + ")</dark_gray>"
                + "<newline><gray>世界: <white>" + map.worldName() + "</white>"
                + "<newline><gray>出生点: <white>" + (map.hasSpawn() ? "已设置" : "未设置") + "</white>"
                + "<newline><gray>出生方块: <white>" + map.spawnPoints().size() + "</white> 个";
    }

    private static String encodeCorner(int[] corner) {
        return corner[0] + "," + corner[1] + "," + corner[2];
    }

    private static int[] parseCorner(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[]{
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim())
            };
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
