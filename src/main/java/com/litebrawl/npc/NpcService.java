package com.litebrawl.npc;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 功能 NPC：站在地图里的盔甲架，头上顶着玩家皮肤，右键打开对应界面。
 *
 * <p>/lb npc set shop|cosmetic 在脚下创建，/lb npc skin <玩家> 换皮肤，
 * /lb npc remove 删掉最近的，全部持久化在 npcs.yml。</p>
 */
public final class NpcService implements Listener {

    private static final String TAG_PREFIX = "litebrawl:npc:";

    public enum NpcType {
        SHOP("shop", "物品商店"),
        COSMETIC("cosmetic", "外观商城"),
        BOARD("board", "排行榜");

        public String defaultName() {
            return label;
        }

        private final String id;
        private final String label;

        NpcType(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String id() {
            return id;
        }

        public String label() {
            return label;
        }

        public static NpcType byId(String raw) {
            if (raw == null) {
                return null;
            }
            for (NpcType type : values()) {
                if (type.id.equalsIgnoreCase(raw.trim())) {
                    return type;
                }
            }
            return null;
        }
    }

    private static final class Npc {
        private final String id;
        private NpcType type;
        private Location location;
        private String skin;
        private String name;
        /** 所属地图 id；空字符串表示「全局」，任何地图都显示。 */
        private String mapId;
        private Component displayComponent;
        private String displayPlain;

        private Npc(String id, NpcType type, Location location, String skin, String name, String mapId) {
            this.id = id;
            this.type = type;
            this.location = location;
            this.skin = skin;
            this.name = name;
            this.mapId = mapId == null ? "" : mapId;
        }
    }

    private final LiteBrawlPlugin plugin;
    private final File file;
    private final Map<String, Npc> npcs = new LinkedHashMap<>();
    private final Map<String, UUID> npcEntities = new LinkedHashMap<>();

    public NpcService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "npcs.yml");
    }

    // ---------------- 持久化 ----------------

    public void load() {
        despawnEverywhere();
        npcs.clear();
        if (!file.exists()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = yml.getConfigurationSection("npcs");
        if (root == null) {
            return;
        }
        for (String id : root.getKeys(false)) {
            ConfigurationSection section = root.getConfigurationSection(id);
            if (section == null) {
                continue;
            }
            NpcType type = NpcType.byId(section.getString("type"));
            World world = Bukkit.getWorld(section.getString("world", ""));
            if (type == null || world == null) {
                continue;
            }
            Location location = new Location(world,
                    section.getDouble("x"), section.getDouble("y"), section.getDouble("z"),
                    (float) section.getDouble("yaw"), 0.0F);
            // 老数据没有 map 字段：按世界名反查地图，查不到就当「全局」
            String mapId = section.getString("map");
            if (mapId == null) {
                mapId = mapIdOfWorld(world.getName());
            }
            npcs.put(id, new Npc(id, type, location,
                    section.getString("skin", ""), section.getString("name", ""), mapId));
        }
        spawnAll();
    }

    /** 世界名 -> 地图 id；没注册成地图的世界返回空串（当作全局 NPC）。 */
    private String mapIdOfWorld(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return "";
        }
        for (com.litebrawl.map.LiteMap map : plugin.maps().all()) {
            if (worldName.equals(map.worldName())) {
                return map.id();
            }
        }
        return "";
    }

    public void save() {
        YamlConfiguration yml = new YamlConfiguration();
        for (Npc npc : npcs.values()) {
            String base = "npcs." + npc.id + ".";
            yml.set(base + "type", npc.type.id());
            yml.set(base + "world", npc.location.getWorld() == null ? "" : npc.location.getWorld().getName());
            yml.set(base + "x", npc.location.getX());
            yml.set(base + "y", npc.location.getY());
            yml.set(base + "z", npc.location.getZ());
            yml.set(base + "yaw", npc.location.getYaw());
            yml.set(base + "skin", npc.skin);
            yml.set(base + "name", npc.name);
            yml.set(base + "map", npc.mapId);
        }
        try {
            if (!file.getParentFile().exists() && !file.getParentFile().mkdirs()) {
                return;
            }
            yml.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("保存 npcs.yml 失败: " + ex.getMessage());
        }
    }

    // ---------------- 创建 / 删除 ----------------

    public String create(NpcType type, Location location, Player creator) {
        String id = type.id() + "_" + (npcs.size() + 1);
        String skin = creator == null ? "" : creator.getName();
        // 归到「当前地图」名下：在 A 图放的 NPC 只在 A 图出现
        String mapId = plugin.maps().active().map(com.litebrawl.map.LiteMap::id).orElse("");
        Npc npc = new Npc(id, type, location.clone(), skin, type.label(), mapId);
        npcs.put(id, npc);
        save();
        runNpcTask(npc, () -> spawn(npc));
        return id;
    }

    public int removeNearest(Location location, double radius) {
        Npc best = null;
        double bestDistance = radius * radius;
        for (Npc npc : npcs.values()) {
            if (npc.location.getWorld() == null || location.getWorld() == null
                    || !npc.location.getWorld().equals(location.getWorld())) {
                continue;
            }
            double distance = npc.location.distanceSquared(location);
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = npc;
            }
        }
        if (best == null) {
            return 0;
        }
        Npc target = best;
        npcs.remove(target.id);
        save();
        UUID expected = npcEntities.get(target.id);
        runNpcTask(target, () -> despawnExpected(target.id, expected));
        return 1;
    }

    public boolean setSkinNearest(Location location, String skin, double radius) {
        Npc best = null;
        double bestDistance = radius * radius;
        for (Npc npc : npcs.values()) {
            if (npc.location.getWorld() == null || location.getWorld() == null
                    || !npc.location.getWorld().equals(location.getWorld())) {
                continue;
            }
            double distance = npc.location.distanceSquared(location);
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = npc;
            }
        }
        if (best == null) {
            return false;
        }
        Npc target = best;
        target.skin = skin;
        save();
        runNpcTask(target, () -> {
            despawn(target.id);
            spawn(target);
        });
        return true;
    }

    /** 把最近的 NPC 挪到当前位置。 */
    public boolean moveNearest(Location location, double radius) {
        Npc best = nearest(location, radius);
        if (best == null) {
            return false;
        }
        UUID expected = npcEntities.get(best.id);
        runNpcTask(best, () -> despawnExpected(best.id, expected));
        best.location = location.clone();
        save();
        runNpcTask(best, () -> spawn(best));
        return true;
    }

    /** 改最近 NPC 的显示名。 */
    public boolean renameNearest(Location location, String name, double radius) {
        Npc best = nearest(location, radius);
        if (best == null) {
            return false;
        }
        Npc target = best;
        target.name = name;
        target.displayComponent = null;
        target.displayPlain = null;
        save();
        runNpcTask(target, () -> {
            despawn(target.id);
            spawn(target);
        });
        return true;
    }

    /**
     * 跟随地图切换。
     *
     * <p>先清除所有已加载世界里的 LiteBrawl NPC 实体，再按新地图重建。目标地图
     * 没有 NPC 时，把源地图的布置按「相对出生点」迁移过去；目标地图已有布置时
     * 使用目标地图自己的配置，避免重复生成同类 NPC。</p>
     */
    public void onMapSwitch(String previousMapId, String currentMapId) {
        int removed = despawnEverywhere();
        LiteMap target = plugin.maps().byId(currentMapId)
                .orElseGet(() -> plugin.maps().active().orElse(null));
        LiteMap source = plugin.maps().byId(previousMapId).orElse(null);
        int moved = 0;
        if (target != null && source != null && !source.id().equalsIgnoreCase(target.id())) {
            Set<NpcType> occupiedTypes = java.util.EnumSet.noneOf(NpcType.class);
            for (Npc npc : npcs.values()) {
                if (belongsToMap(npc, target)) {
                    occupiedTypes.add(npc.type);
                }
            }
            List<Npc> followers = npcs.values().stream()
                    .filter(npc -> belongsToMap(npc, source))
                    .filter(npc -> !occupiedTypes.contains(npc.type))
                    .toList();
            double[] anchor = sourceAnchor(source, followers);
            for (Npc npc : followers) {
                Location next = relocated(npc, target, anchor);
                if (next == null) {
                    continue;
                }
                npc.location = next;
                if (npc.mapId != null && !npc.mapId.isBlank()) {
                    npc.mapId = target.id();
                }
                moved++;
            }
            if (moved > 0) {
                save();
            }
        }

        int shown = 0;
        int hidden = 0;
        for (Npc npc : npcs.values()) {
            if (visibleHere(npc)) {
                runNpcTask(npc, () -> spawn(npc));
                shown++;
            } else {
                runNpcTask(npc, () -> despawn(npc.id));
                hidden++;
            }
        }
        if (shown + hidden > 0) {
            plugin.getLogger().info("地图切换：清除 " + removed + " 个旧实体，迁移 " + moved + " 个 NPC，显示 "
                    + shown + " 个，隐藏 " + hidden + " 个");
        }
    }

    /** 地图切换时按标签清掉所有已加载世界中的 NPC，不依赖旧坐标是否仍然准确。 */
    private int despawnEverywhere() {
        if (PlatformScheduler.isFolia()) {
            int scheduled = 0;
            for (Npc npc : new ArrayList<>(npcs.values())) {
                UUID expected = npcEntities.get(npc.id);
                if (expected == null) {
                    continue;
                }
                scheduled++;
                runNpcTask(npc, () -> despawnExpected(npc.id, expected));
            }
            return scheduled;
        }
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (ArmorStand stand : world.getEntitiesByClass(ArmorStand.class)) {
                if (npcTag(stand) != null) {
                    stand.remove();
                    removed++;
                }
            }
        }
        npcEntities.clear();
        return removed;
    }

    private boolean belongsToMap(Npc npc, LiteMap map) {
        if (map == null) {
            return false;
        }
        if (npc.mapId != null && !npc.mapId.isBlank()) {
            if (map.id().equalsIgnoreCase(npc.mapId)) {
                return true;
            }
        }
        return npc.location.getWorld() != null
                && map.worldName().equals(npc.location.getWorld().getName());
    }

    private double[] sourceAnchor(LiteMap source, List<Npc> followers) {
        Location spawn = source.spawn();
        if (spawn != null) {
            return new double[]{spawn.getX(), spawn.getY(), spawn.getZ()};
        }
        if (followers.isEmpty()) {
            return null;
        }
        double x = 0;
        double y = 0;
        double z = 0;
        for (Npc npc : followers) {
            x += npc.location.getX();
            y += npc.location.getY();
            z += npc.location.getZ();
        }
        int size = followers.size();
        return new double[]{x / size, y / size, z / size};
    }

    private Location relocated(Npc npc, LiteMap target, double[] anchor) {
        Location spawn = target.spawn();
        World world = target.world();
        if (anchor == null || spawn == null || world == null) {
            return null;
        }
        double dx = clamp(npc.location.getX() - anchor[0], -64.0D, 64.0D);
        double dy = clamp(npc.location.getY() - anchor[1], -8.0D, 16.0D);
        double dz = clamp(npc.location.getZ() - anchor[2], -64.0D, 64.0D);
        return new Location(world,
                spawn.getX() + dx, spawn.getY() + dy, spawn.getZ() + dz,
                npc.location.getYaw(), npc.location.getPitch());
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 这个 NPC 在当前地图上是否应该出现。 */
    private boolean visibleHere(Npc npc) {
        if (npc.mapId == null || npc.mapId.isBlank()) {
            return true;   // 全局 NPC
        }
        return plugin.maps().active()
                .map(map -> map.id().equalsIgnoreCase(npc.mapId)
                        || (npc.location.getWorld() != null
                        && map.worldName().equals(npc.location.getWorld().getName())))
                .orElse(true);
    }

    private Npc nearest(Location location, double radius) {
        Npc best = null;
        double bestDistance = radius * radius;
        for (Npc npc : npcs.values()) {
            if (npc.location.getWorld() == null || location.getWorld() == null
                    || !npc.location.getWorld().equals(location.getWorld())) {
                continue;
            }
            double distance = npc.location.distanceSquared(location);
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = npc;
            }
        }
        return best;
    }

    public List<String> list() {
        List<String> result = new ArrayList<>();
        String activeId = plugin.maps().active().map(com.litebrawl.map.LiteMap::id).orElse("");
        for (Npc npc : npcs.values()) {
            boolean here = visibleHere(npc);
            String mapLabel = npc.mapId == null || npc.mapId.isBlank() ? "全局" : npc.mapId;
            result.add((here ? "" : "[仅 " + mapLabel + "] ") + npc.id + " " + npc.type.id() + " @ "
                    + (npc.location.getWorld() == null ? "?" : npc.location.getWorld().getName())
                    + " " + Math.round(npc.location.getX()) + "," + Math.round(npc.location.getY())
                    + "," + Math.round(npc.location.getZ())
                    + " map=" + mapLabel
                    + (npc.skin == null || npc.skin.isBlank() ? "" : " skin=" + npc.skin));
        }
        return result;
    }

    // ---------------- 实体 ----------------

    private PlatformScheduler.Handle guard;
    private PlatformScheduler.Handle nameGuard;

    /**
     * 定时检查 NPC 是否还在。
     *
     * <p>盔甲架是非持久实体，区块卸载时会被服务端直接抹掉（不会触发任何事件），
     * 所以每 10 秒核对一次，缺了就原地补回来。</p>
     */
    public void start() {
        guard = PlatformScheduler.runTimer(plugin, 200L, 200L, this::guardAll);
        // 每 2 秒把被改坏的名字恢复回来（命名牌等外部手段的兜底）
        nameGuard = PlatformScheduler.runTimer(plugin, 40L, 40L, this::enforceNames);
    }

    public void stop() {
        if (guard != null) {
            guard.cancel();
            guard = null;
        }
        if (nameGuard != null) {
            nameGuard.cancel();
            nameGuard = null;
        }
    }

    private boolean exists(Npc npc) {
        if (npc.location.getWorld() == null) {
            return true;
        }
        UUID entityId = npcEntities.get(npc.id);
        if (entityId != null) {
            Entity entity = Bukkit.getEntity(entityId);
            if (entity instanceof ArmorStand stand && stand.isValid()
                    && stand.getScoreboardTags().contains(TAG_PREFIX + npc.id)) {
                return true;
            }
            npcEntities.remove(npc.id, entityId);
        }
        return false;
    }

    public void spawnAll() {
        for (Npc npc : npcs.values()) {
            runNpcTask(npc, () -> spawn(npc));
        }
    }

    public void removeAll() {
        for (Npc npc : new ArrayList<>(npcs.values())) {
            UUID expected = npcEntities.get(npc.id);
            runNpcTask(npc, () -> despawnExpected(npc.id, expected));
        }
    }

    private void spawn(Npc npc) {
        // 不属于当前地图的 NPC 不生成，也不残留实体
        if (!visibleHere(npc)) {
            despawn(npc.id);
            return;
        }
        World world = npc.location.getWorld();
        if (world == null) {
            return;
        }
        despawn(npc.id);
        ArmorStand stand = world.spawn(npc.location, ArmorStand.class);
        stand.setArms(true);
        stand.setBasePlate(false);
        stand.setGravity(false);
        stand.setInvulnerable(true);
        stand.setSilent(true);
        stand.setPersistent(false);
        Component display = displayComponent(npc);
        stand.customName(display);
        stand.setCustomNameVisible(true);
        stand.addScoreboardTag(TAG_PREFIX + npc.id);
        npcEntities.put(npc.id, stand.getUniqueId());
        stand.getEquipment().setHelmet(head(npc.skin));
        stand.getEquipment().setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
        stand.getEquipment().setItemInMainHand(new ItemStack(Material.AIR));
    }

    private ItemStack head(String skin) {
        if (skin == null || skin.isBlank()) {
            return new ItemStack(Material.PLAYER_HEAD);
        }
        // 不联网拉皮肤：只用在线的、已有 profile 的玩家
        return com.litebrawl.util.Heads.ofName(skin);
    }

    private void despawn(String id) {
        UUID entityId = npcEntities.remove(id);
        if (entityId != null) {
            removeEntity(entityId);
            return;
        }
        Npc npc = npcs.get(id);
        if (npc == null || npc.location.getWorld() == null) {
            return;
        }
        String tag = TAG_PREFIX + id;
        for (Entity entity : npc.location.getWorld().getNearbyEntities(npc.location, 3, 3, 3)) {
            if (entity instanceof ArmorStand stand && stand.getScoreboardTags().contains(tag)) {
                stand.remove();
            }
        }
    }

    private void despawnExpected(String id, UUID expected) {
        if (expected == null || !npcEntities.remove(id, expected)) {
            return;
        }
        removeEntity(expected);
    }

    private void removeEntity(UUID entityId) {
        if (entityId == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(entityId);
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }

    // ---------------- 点击 ----------------

    @EventHandler
    public void onInteract(PlayerInteractAtEntityEvent event) {
        Entity entity = event.getRightClicked();
        String tag = npcTag(entity);
        if (tag == null) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        // 命名牌对盔甲架能用，玩家会拿它把 NPC 改成任意名字，这里直接挡掉
        if (holdingNameTag(player)) {
            tellNameTagRefused(player);
            return;
        }
        Npc npc = npcs.get(tag.substring(TAG_PREFIX.length()));
        if (npc == null) {
            return;
        }
        switch (npc.type) {
            case SHOP -> plugin.shop().open(player);
            case COSMETIC -> plugin.cosmeticShop().open(player);
            case BOARD -> plugin.boardPanel().open(player);
        }
    }

    /** 兜底：某些点击路径只触发父类事件，这里同样拦命名牌。 */
    @EventHandler
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        String tag = npcTag(event.getRightClicked());
        if (tag == null || !holdingNameTag(event.getPlayer())) {
            return;
        }
        event.setCancelled(true);
        tellNameTagRefused(event.getPlayer());
    }

    private static boolean holdingNameTag(Player player) {
        return player.getInventory().getItemInMainHand().getType() == Material.NAME_TAG
                || player.getInventory().getItemInOffHand().getType() == Material.NAME_TAG;
    }

    private void tellNameTagRefused(Player player) {
        Msg.info(player, plugin.settings().prefix(),
                "<red>NPC 的名字不能用命名牌改</red> <dark_gray>·</dark_gray> "
                        + "<gray>请用</gray> <white>/lb npc name <名字></white>");
    }

    /**
     * 定时校正：扫一遍已加载的 NPC，名字被外部改动就恢复。
     *
     * <p>事件拦截覆盖不到的路径（其他插件、客户端差异）用这里兜底，
     * 最坏情况只会短暂显示错误名字，不会被永久改掉。</p>
     */
    private void enforceNames() {
        for (Npc npc : npcs.values()) {
            runNpcTask(npc, () -> enforceName(npc));
        }
    }

    private void guardAll() {
        for (Npc npc : npcs.values()) {
            runNpcTask(npc, () -> {
                if (!visibleHere(npc)) {
                    despawn(npc.id);
                } else if (!exists(npc)) {
                    spawn(npc);
                }
            });
        }
    }

    private void enforceName(Npc npc) {
        UUID entityId = npcEntities.get(npc.id);
        if (entityId == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(entityId);
        if (!(entity instanceof ArmorStand stand) || !stand.isValid()
                || !stand.getScoreboardTags().contains(TAG_PREFIX + npc.id)) {
            npcEntities.remove(npc.id, entityId);
            return;
        }
        Component display = displayComponent(npc);
        String actual = stand.getCustomName() == null ? "" : stand.getCustomName();
        if (!npc.displayPlain.equals(actual)) {
            stand.customName(display);
            stand.setCustomNameVisible(true);
        }
    }

    private void runNpcTask(Npc npc, Runnable task) {
        if (PlatformScheduler.isFolia()) {
            PlatformScheduler.runAtLocation(plugin, npc.location, task);
        } else {
            task.run();
        }
    }

    private Component displayComponent(Npc npc) {
        if (npc.displayComponent == null) {
            npc.displayComponent = Msg.mini("<gold>" + npc.name + "</gold>");
            npc.displayPlain = Msg.plain(npc.displayComponent);
        }
        return npc.displayComponent;
    }

    private static String npcTag(Entity entity) {
        for (String tag : entity.getScoreboardTags()) {
            if (tag.startsWith(TAG_PREFIX)) {
                return tag;
            }
        }
        return null;
    }

    static Component empty() {
        return Component.empty();
    }

    static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
