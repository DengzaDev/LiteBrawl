package com.litebrawl.bot;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.combat.LegacyAttackSoundService;
import com.litebrawl.data.Profile;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.AttributeCompat;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Zombie;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 假人（陪练）。
 *
 * <p>用僵尸与骷髅冒充玩家：装备与真人一致、会在地图里走动。
 * 「大师」会近战攻击玩家，「弓箭手」会用弓远程攻击。「新手」不加目标也打不出伤害。
 * 玩家少于 N 个时自动上假人，超过就撤掉。</p>
 */
public final class BotService implements Listener {

    public static final int MAX_BOTS = 32;

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, BotKind> bots = new ConcurrentHashMap<>();
    private final Map<UUID, BotHome> botHomes = new ConcurrentHashMap<>();
    /** 最近攻击过该假人的玩家，用于大师假人在多目标间优先反击。 */
    private final Map<UUID, AttackMemory> recentAttackers = new ConcurrentHashMap<>();
    private final Map<String, String> privateRoomSources = new ConcurrentHashMap<>();
    private volatile boolean spawning;
    /** 正在等待复活的假人数量（避免自动补员和复活重复生成） */
    private int pendingRespawns;
    private int respawnGeneration;
    private int publicRespawnGeneration;
    private int mapSwitchGeneration;
    private int botCounter;
    private PlatformScheduler.Handle task;
    private final Map<org.bukkit.World, List<TargetCandidate>> candidatesByWorld = new HashMap<>();
    private final Set<UUID> eligibleTargetIds = new HashSet<>();

    private record TargetCandidate(Player player, Location location) {
    }

    /** 私人房间假人的归属；公共地图假人不写入此表。 */
    private record BotHome(String roomWorld, String sourceMapId) {
    }

    private record AttackMemory(UUID attacker, long expiresAt) {
        private boolean active(long now) {
            return now < expiresAt;
        }
    }

    public BotService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 和平难度会把僵尸立刻清除，假人会「凭空消失」，这里提前提醒服主。 */
    private void warnIfPeaceful() {
        for (org.bukkit.World world : Bukkit.getWorlds()) {
            if (world.getDifficulty() == org.bukkit.Difficulty.PEACEFUL) {
                plugin.getLogger().warning("世界 " + world.getName()
                        + " 的难度是和平（peaceful），怪物假人会被立即清除；"
                        + "请把 difficulty 改成 easy 或更高，假人才会出现。");
                return;
            }
        }
    }

    public boolean isSpawning() {
        return spawning;
    }

    /** 实体是否为当前注册的陪练假人。 */
    public boolean isBot(Entity entity) {
        return entity != null && bots.containsKey(entity.getUniqueId());
    }

    /** 某次伤害是否直接来自假人或假人射出的弹射物。 */
    public boolean isBotDamage(EntityDamageEvent event) {
        if (!(event instanceof EntityDamageByEntityEvent byEntity)) {
            return false;
        }
        Entity damager = byEntity.getDamager();
        if (isBot(damager)) {
            return true;
        }
        return damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Entity shooter
                && isBot(shooter);
    }

    public int count() {
        return bots.size();
    }

    public int publicCount() {
        int total = 0;
        for (UUID id : bots.keySet()) {
            if (!botHomes.containsKey(id)) {
                total++;
            }
        }
        return total;
    }

    private int publicOnlineCount() {
        int count = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (plugin.privateRooms() == null || !plugin.privateRooms().isInRoom(player)) {
                count++;
            }
        }
        return count;
    }

    /** 当前存活的假人实体（给即死方块这类规则用）。 */
    public java.util.List<org.bukkit.entity.Entity> entities() {
        java.util.List<org.bukkit.entity.Entity> list = new ArrayList<>();
        for (UUID id : bots.keySet()) {
            org.bukkit.entity.Entity entity = Bukkit.getEntity(id);
            if (entity != null && entity.isValid()) {
                list.add(entity);
            }
        }
        return list;
    }

    public void start() {
        if (!plugin.settings().botsEnabled()) {
            return;
        }
        if (PlatformScheduler.isFolia()) {
            plugin.getLogger().warning("Folia 模式下暂不启用假人调度 AI，避免跨区域访问实体；"
                    + "可手动生成假人使用原版 AI。");
            return;
        }
        warnIfPeaceful();
        task = PlatformScheduler.runTimer(plugin, 40L, 20L, this::tick);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        removeAll();
    }

    public void restart() {
        stop();
        start();
    }

    /** 换图：清除旧地图全部假人，并在新激活地图按原来的数量重新生成。 */
    public void onMapSwitch() {
        int previous = publicCount();
        int publicOnline = publicOnlineCount();
        int wanted = wantedBotsAfterSwitch(previous, plugin.settings().botsAuto(),
                plugin.settings().botsCount(), plugin.settings().botsMinPlayers(),
                publicOnline);
        int generation = ++mapSwitchGeneration;
        removePublicBots();
        if (!plugin.settings().botsEnabled() || wanted <= 0) {
            return;
        }
        // 新地图区块/世界可能在同 tick 的切图收尾里才稳定，延后 2 tick 再创建，
        // 避免手动切图时恰好读到 0 个旧假人或未加载世界，导致新图一个假人都没有。
        PlatformScheduler.runLater(plugin, 2L, () -> {
            if (generation != mapSwitchGeneration || !plugin.settings().botsEnabled()) {
                return;
            }
            int missing = wanted - publicCount();
            if (missing <= 0) {
                return;
            }
            int created = spawnBots(missing);
            plugin.getLogger().info("地图切换：已在新地图生成 " + created + " 个假人");
        });
    }

    static int wantedBotsAfterSwitch(int previous, boolean auto,
                                     int configured, int minPlayers, int onlinePlayers) {
        if (previous > 0) {
            return Math.min(MAX_BOTS, previous);
        }
        if (auto && onlinePlayers > 0 && onlinePlayers < Math.max(1, minPlayers)) {
            return Math.max(0, Math.min(MAX_BOTS, configured));
        }
        return 0;
    }

    private void tick() {
        if (!plugin.settings().botsEnabled()) {
            return;
        }
        reconcile();
        Collection<? extends Player> onlinePlayers = Bukkit.getOnlinePlayers();
        if (plugin.settings().botsAuto()) {
            int online = publicOnlineCount();
            int threshold = plugin.settings().botsMinPlayers();
            int wanted = plugin.settings().botsCount();
            // 一个人都没有时不需要假人：非持久实体在区块卸载时会被抹掉
            if (online > 0 && online < threshold
                    && publicCount() + pendingRespawns < wanted) {
                // 有假人被杀了就补到配置数量，而不是只在 0 个时才补
                spawnBots(wanted - publicCount() - pendingRespawns);
            } else if (online >= threshold && publicCount() > 0) {
                removePublicBots();
            }
        }
        targetPlayers(onlinePlayers);
    }

    // ---------------- 生成 ----------------

    public int spawnBots(int amount) {
        return spawnBots(amount, null);
    }

    /** 手动生成指定数量的骷髅弓箭手。 */
    public int spawnArchers(int amount) {
        return spawnBots(amount, BotKind.ARCHER_SKELETON);
    }

    /** 在私人房间克隆世界生成专属假人。 */
    public int spawnRoomBots(String worldName, LiteMap sourceMap) {
        if (!plugin.settings().botsEnabled() || worldName == null || sourceMap == null
                || privateRoomSources.containsKey(worldName)) {
            return 0;
        }
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return 0;
        }
        privateRoomSources.put(worldName, sourceMap.id());
        int amount = roomBotCount(plugin.settings().botsCount());
        int created = 0;
        spawning = true;
        try {
            for (int i = 0; i < amount; i++) {
                Location location = plugin.maps().randomSpawn(sourceMap, world);
                if (location == null || location.getWorld() == null) {
                    location = world.getSpawnLocation();
                }
                Location spawn = location;
                BotKind kind = randomKind();
                int index = ++botCounter;
                BotHome home = new BotHome(worldName, sourceMap.id());
                if (PlatformScheduler.isFolia()) {
                    PlatformScheduler.runAtLocation(plugin, spawn,
                            () -> spawnOne(spawn, kind, index, home));
                    created++;
                } else if (spawnOne(spawn, kind, index, home)) {
                    created++;
                }
            }
        } finally {
            spawning = false;
        }
        if (created > 0) {
            plugin.getLogger().info("私人房间 " + worldName + " 已生成 " + created + " 个假人");
        }
        return created;
    }

    static int roomBotCount(int configured) {
        return Math.max(1, Math.min(16, configured));
    }

    private int spawnBots(int amount, BotKind forcedKind) {
        amount = Math.min(amount, MAX_BOTS);
        if (amount <= 0) {
            return 0;
        }
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null) {
            return 0;
        }
        World world = map.world();
        if (world == null) {
            try {
                world = Bukkit.createWorld(WorldCreator.name(map.worldName()));
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("切换地图时加载假人世界失败: " + ex.getMessage());
            }
        }
        if (world == null) {
            return 0;
        }
        int created = 0;
        spawning = true;
        try {
            for (int i = 0; i < amount; i++) {
                Location location = plugin.maps().randomSpawn(map, world);
                if (location == null || location.getWorld() == null) {
                    continue;
                }
                BotKind kind = forcedKind == null ? randomKind() : forcedKind;
                int index = ++botCounter;
                if (PlatformScheduler.isFolia()) {
                    PlatformScheduler.runAtLocation(plugin, location,
                            () -> spawnOne(location, kind, index));
                    created++;
                } else if (spawnOne(location, kind, index)) {
                    created++;
                }
            }
        } finally {
            spawning = false;
        }
        if (created > 0) {
            plugin.getLogger().info("已生成 " + created + " 个假人");
        }
        return created;
    }

    private BotKind randomKind() {
        return chooseKind(
                plugin.settings().botsArcherPercent(),
                plugin.settings().botsMasterPercent(),
                ThreadLocalRandom.current().nextInt(100));
    }

    static BotKind chooseKind(int archerPercent, int masterPercent, int roll) {
        int archer = Math.max(0, Math.min(100, archerPercent));
        if (roll < archer) {
            return BotKind.ARCHER_SKELETON;
        }
        int zombieRange = 100 - archer;
        int masterCutoff = (int) Math.round(
                zombieRange * Math.max(0, Math.min(100, masterPercent)) / 100.0D);
        return roll - archer < masterCutoff ? BotKind.MASTER_ZOMBIE : BotKind.NOVICE_ZOMBIE;
    }

    private boolean spawnOne(Location location, BotKind kind, int index) {
        return spawnOne(location, kind, index, null);
    }

    private boolean spawnOne(Location location, BotKind kind, int index, BotHome home) {
        Mob mob;
        try {
            mob = kind == BotKind.ARCHER_SKELETON
                    ? location.getWorld().spawn(location, Skeleton.class)
                    : location.getWorld().spawn(location, Zombie.class);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("生成假人失败: " + ex.getMessage());
            return false;
        }

        mob.setRemoveWhenFarAway(false);
        mob.setPersistent(false);
        mob.setCanPickupItems(false);
        // 怪物被屏蔽后仍会听到僵尸叫声，声源就是假人本体，直接静音
        mob.setSilent(plugin.settings().botsSilent());
        mob.customName(Msg.mini(kind.displayName()
                + " <dark_gray>#" + index + "</dark_gray>"));
        mob.setCustomNameVisible(true);
        mob.addScoreboardTag("litebrawl:bot");

        if (mob instanceof Zombie zombie) {
            zombie.setShouldBurnInDay(false);
            zombie.setBaby(false);
            zombie.getEquipment().setItemInMainHand(new ItemStack(Material.IRON_SWORD));
            zombie.getEquipment().setHelmet(playerHead());
            zombie.getEquipment().setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
            zombie.getEquipment().setLeggings(new ItemStack(Material.IRON_LEGGINGS));
            zombie.getEquipment().setBoots(new ItemStack(Material.IRON_BOOTS));
        } else if (mob instanceof Skeleton skeleton) {
            skeleton.setShouldBurnInDay(false);
            skeleton.getEquipment().setItemInMainHand(archerBow());
            skeleton.getEquipment().setChestplate(new ItemStack(Material.AIR));
            skeleton.getEquipment().setLeggings(new ItemStack(Material.AIR));
            skeleton.getEquipment().setBoots(new ItemStack(Material.AIR));
        }
        mob.getEquipment().setItemInMainHandDropChance(0.0F);
        mob.getEquipment().setHelmetDropChance(0.0F);
        mob.getEquipment().setChestplateDropChance(0.0F);
        mob.getEquipment().setLeggingsDropChance(0.0F);
        mob.getEquipment().setBootsDropChance(0.0F);

        var damage = mob.getAttribute(AttributeCompat.attackDamage());
        if (damage != null) {
            damage.setBaseValue(switch (kind) {
                case MASTER_ZOMBIE -> plugin.settings().botMasterDamage();
                case NOVICE_ZOMBIE -> 0.0D;
                case ARCHER_SKELETON -> plugin.settings().botArcherDamage();
            });
        }
        var speed = mob.getAttribute(AttributeCompat.movementSpeed());
        if (speed != null) {
            speed.setBaseValue(kind == BotKind.NOVICE_ZOMBIE ? 0.20D : 0.24D);
        }

        UUID botId = mob.getUniqueId();
        bots.put(botId, kind);
        if (home != null) {
            botHomes.put(botId, home);
        }
        hideFromOptOut(mob);
        return true;
    }

    private ItemStack archerBow() {
        ItemStack bow = new ItemStack(Material.BOW);
        int powerLevel = plugin.settings().botArcherBowPower();
        if (powerLevel <= 0) {
            return bow;
        }
        Enchantment power = Registry.ENCHANTMENT.get(NamespacedKey.minecraft("power"));
        if (power != null) {
            bow.addUnsafeEnchantment(power, powerLevel);
        }
        return bow;
    }

    private ItemStack playerHead() {
        // 只复用在线玩家已有 profile，避免离线模式下联网拉皮肤导致超时刷屏
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        if (online.isEmpty()) {
            return new ItemStack(Material.PLAYER_HEAD);
        }
        return com.litebrawl.util.Heads.of(online.get(ThreadLocalRandom.current().nextInt(online.size())));
    }

    /** 对「关掉假人」的玩家隐藏某个假人。 */
    private void hideFromOptOut(Entity bot) {
        List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
        PlatformScheduler.forEachPlayer(plugin, online, player -> {
            if (!plugin.playerSettings().bots(player)) {
                player.hideEntity(plugin, bot);
            }
        });
    }

    /** 玩家切换开关后刷新可见性。 */
    public void refreshVisibility(Player player) {
        boolean visible = plugin.playerSettings().bots(player);
        for (org.bukkit.entity.Entity entity : entities()) {
            if (visible) {
                player.showEntity(plugin, entity);
            } else {
                player.hideEntity(plugin, entity);
                Runnable clearTarget = () -> {
                    if (entity instanceof Mob mob && player.equals(mob.getTarget())) {
                        mob.setTarget(null);
                    }
                };
                if (PlatformScheduler.isFolia()) {
                    PlatformScheduler.runEntity(plugin, entity, clearTarget);
                } else if (entity instanceof Mob mob && player.equals(mob.getTarget())) {
                    mob.setTarget(null);
                }
            }
        }
    }

    public void removeAll() {
        respawnGeneration++;
        publicRespawnGeneration++;
        pendingRespawns = 0;
        removeBotEntities(new ArrayList<>(bots.keySet()));
        bots.clear();
        botHomes.clear();
        recentAttackers.clear();
        privateRoomSources.clear();
        clearTargets();
    }

    /** 只清除公共地图假人，私人房间假人保持不变。 */
    public void removePublicBots() {
        publicRespawnGeneration++;
        pendingRespawns = 0;
        List<UUID> ids = new ArrayList<>();
        for (UUID id : bots.keySet()) {
            if (!botHomes.containsKey(id)) {
                ids.add(id);
            }
        }
        removeBotEntities(ids);
        clearTargets();
    }

    /** 私人房间关闭/卸载时清除该房间的全部假人。 */
    public void removeRoomBots(String worldName) {
        if (worldName == null) {
            return;
        }
        privateRoomSources.remove(worldName);
        List<UUID> ids = new ArrayList<>();
        for (Map.Entry<UUID, BotHome> entry : botHomes.entrySet()) {
            if (worldName.equals(entry.getValue().roomWorld())) {
                ids.add(entry.getKey());
            }
        }
        removeBotEntities(ids);
    }

    private void removeBotEntities(Collection<UUID> ids) {
        List<Entity> entities = new ArrayList<>();
        for (UUID id : ids) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) {
                entities.add(entity);
            }
            bots.remove(id);
            botHomes.remove(id);
            recentAttackers.remove(id);
        }
        for (Entity entity : entities) {
            if (PlatformScheduler.isFolia()) {
                PlatformScheduler.runEntity(plugin, entity, () -> {
                    if (entity.isValid()) {
                        entity.remove();
                    }
                });
            } else if (entity.isValid()) {
                entity.remove();
            }
        }
    }

    private void clearTargets() {
        for (List<TargetCandidate> candidates : candidatesByWorld.values()) {
            candidates.clear();
        }
        eligibleTargetIds.clear();
    }

    // ---------------- 行为 ----------------

    /** 大师与弓箭手追击最近的玩家；新手不设目标。 */
    private void targetPlayers(Collection<? extends Player> onlinePlayers) {
        // 每轮只统计一次可被追击的玩家与位置，避免每只假人重复读取设置/坐标。
        for (List<TargetCandidate> candidates : candidatesByWorld.values()) {
            candidates.clear();
        }
        eligibleTargetIds.clear();
        if (bots.isEmpty()) {
            return;
        }
        for (Player player : onlinePlayers) {
            if (!plugin.game().isPlaying(player) || !plugin.playerSettings().bots(player)) {
                continue;
            }
            eligibleTargetIds.add(player.getUniqueId());
            candidatesByWorld.computeIfAbsent(player.getWorld(), ignored -> new ArrayList<>())
                    .add(new TargetCandidate(player, player.getLocation()));
        }
        for (Map.Entry<UUID, BotKind> entry : bots.entrySet()) {
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (!(entity instanceof Mob mob) || !mob.isValid()) {
                continue;
            }
            LivingEntity currentTarget = mob.getTarget();
            if (!entry.getValue().hostile()) {
                if (currentTarget != null) {
                    mob.setTarget(null);
                }
                continue;
            }
            if (currentTarget != null && currentTarget.isValid()
                    && currentTarget instanceof Player target
                    && eligibleTargetIds.contains(target.getUniqueId())
                    && currentTarget.getLocation().distanceSquared(mob.getLocation())
                    <= 32.0D * 32.0D) {
                continue;
            }
            List<TargetCandidate> candidates = candidatesByWorld.get(mob.getWorld());
            if (candidates == null || candidates.isEmpty()) {
                if (currentTarget != null) {
                    mob.setTarget(null);
                }
                continue;
            }
            Player nearest = null;
            double best = 32.0D * 32.0D;
            Location mobLocation = mob.getLocation();
            AttackMemory memory = recentAttackers.get(mob.getUniqueId());
            UUID retaliate = memory != null
                    && memory.active(System.currentTimeMillis())
                    ? memory.attacker() : null;
            for (TargetCandidate candidate : candidates) {
                double distance = candidate.location().distanceSquared(mobLocation);
                if (distance > best) {
                    continue;
                }
                double score = distance;
                if (retaliate != null
                        && retaliate.equals(candidate.player().getUniqueId())) {
                    score *= entry.getValue() == BotKind.MASTER_ZOMBIE ? 0.55D : 0.75D;
                }
                if (entry.getValue() == BotKind.MASTER_ZOMBIE
                        && candidate.player().getHealth() <= 8.0D) {
                    score *= 0.75D;
                }
                if (score < best) {
                    best = score;
                    nearest = candidate.player();
                }
            }
            if (!Objects.equals(currentTarget, nearest)) {
                mob.setTarget(nearest);
            }
            if (nearest != null) {
                smartPositioning(mob, entry.getValue(), nearest);
            }
        }
    }

    /** 低血或弓箭手被贴脸时后撤；保持轻量，每 tick 只做一次向量计算。 */
    private void smartPositioning(Mob mob, BotKind kind, Player target) {
        if (mob.getLocation().getWorld() != target.getLocation().getWorld()) {
            return;
        }
        double distance = mob.getLocation().distance(target.getLocation());
        boolean lowHealth = mob.getHealth() <= mob.getMaxHealth() * 0.35D;
        boolean archerTooClose = kind == BotKind.ARCHER_SKELETON && distance < 5.5D;
        if (!lowHealth && !archerTooClose) {
            return;
        }
        org.bukkit.util.Vector away = mob.getLocation().toVector()
                .subtract(target.getLocation().toVector());
        if (away.lengthSquared() < 0.01D) {
            away = target.getLocation().getDirection().setY(0).multiply(-1);
        }
        away.setY(0).normalize().multiply(kind == BotKind.ARCHER_SKELETON ? 0.34D : 0.27D);
        if (away.getY() == 0.0D) {
            away.setY(0.10D);
        }
        mob.setVelocity(mob.getVelocity().multiply(0.35D).add(away));
    }

    /**
     * 对齐内存表和实际实体。
     *
     * <p>假人是非持久实体：区块卸载时会被服务端直接抹掉，且不会触发死亡事件，
     * 所以必须定期核对，把「已经不存在的」清出表并按需复活。</p>
     */
    private void reconcile() {
        Iterator<Map.Entry<UUID, BotKind>> iterator = bots.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, BotKind> entry = iterator.next();
            UUID id = entry.getKey();
            org.bukkit.entity.Entity entity = Bukkit.getEntity(id);
            if (entity != null && entity.isValid()) {
                continue;
            }
            BotKind kind = entry.getValue();
            BotHome home = botHomes.remove(id);
            iterator.remove();
            if (kind != null) {
                scheduleRespawn(kind, home);
            }
        }
    }

    /** 假人死亡后延迟复活，并保留原类型。 */
    private void scheduleRespawn(BotKind kind) {
        scheduleRespawn(kind, null);
    }

    private void scheduleRespawn(BotKind kind, BotHome home) {
        if (!plugin.settings().botsRespawn()) {
            return;
        }
        int seconds = plugin.settings().botsRespawnSeconds();
        int generation = respawnGeneration;
        int publicGeneration = publicRespawnGeneration;
        boolean publicBot = home == null;
        if (publicBot) {
            pendingRespawns++;
        }
        PlatformScheduler.runLater(plugin, seconds * 20L, () -> {
            if (generation != respawnGeneration) {
                return;
            }
            if (publicBot && publicGeneration != publicRespawnGeneration) {
                return;
            }
            if (publicBot && !isActive()) {
                pendingRespawns = Math.max(0, pendingRespawns - 1);
                return;
            }
            org.bukkit.Location location;
            if (publicBot) {
                location = plugin.maps().randomSpawn();
            } else {
                String sourceId = privateRoomSources.get(home.roomWorld());
                World world = Bukkit.getWorld(home.roomWorld());
                LiteMap source = sourceId == null ? null
                        : plugin.maps().byId(home.sourceMapId()).orElse(null);
                location = world == null || source == null
                        ? null : plugin.maps().randomSpawn(source, world);
            }
            if (location == null || location.getWorld() == null) {
                if (publicBot) {
                    pendingRespawns = Math.max(0, pendingRespawns - 1);
                }
                return;
            }
            PlatformScheduler.runAtLocation(plugin, location, () -> {
                try {
                    if (generation != respawnGeneration
                            || (publicBot && !isActive())
                            || (!publicBot && !Objects.equals(
                            privateRoomSources.get(home.roomWorld()), home.sourceMapId()))) {
                        return;
                    }
                    spawning = true;
                    try {
                        spawnOne(location, kind, ++botCounter, home);
                    } finally {
                        spawning = false;
                    }
                } finally {
                    if (publicBot) {
                        pendingRespawns = Math.max(0, pendingRespawns - 1);
                    }
                }
            });
        });
    }

    /** 当前是否应该存在假人（手动模式下一直存在）。 */
    private boolean isActive() {
        if (!plugin.settings().botsEnabled()) {
            return false;
        }
        if (!plugin.settings().botsAuto()) {
            return true;
        }
        return Bukkit.getOnlinePlayers().size() < plugin.settings().botsMinPlayers();
    }

    // ---------------- 事件 ----------------

    /** 玩家关闭假人后，禁止原版 AI 重新把该玩家选为目标。 */
    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent event) {
        BotKind kind = bots.get(event.getEntity().getUniqueId());
        if (kind == null) {
            return;
        }
        if (!kind.hostile()) {
            event.setCancelled(true);
            return;
        }
        if (event.getTarget() instanceof Player player
                && (!plugin.game().isPlaying(player) || !plugin.playerSettings().bots(player))) {
            event.setCancelled(true);
        }
    }

    /** 骷髅弓箭手失去合法目标后不允许继续发射箭矢。 */
    @EventHandler(ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (!(event.getEntity().getShooter() instanceof LivingEntity shooter)
                || bots.get(shooter.getUniqueId()) != BotKind.ARCHER_SKELETON
                || !(shooter instanceof Mob mob)) {
            return;
        }
        if (!(mob.getTarget() instanceof Player target)
                || !plugin.game().isPlaying(target)
                || !plugin.playerSettings().bots(target)) {
            event.setCancelled(true);
        }
    }

    /** 新手假人打不出伤害；弓箭手按配置造成箭矢伤害。 */
    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (bots.containsKey(event.getEntity().getUniqueId())) {
            if (event.getDamager() instanceof Player attacker
                    && plugin.game().isPlaying(attacker)) {
                recentAttackers.put(event.getEntity().getUniqueId(),
                        new AttackMemory(attacker.getUniqueId(),
                                System.currentTimeMillis() + 8_000L));
                LegacyAttackSoundService.play(
                        plugin, attacker, event.getEntity().getLocation());
            }
            return;
        }
        LivingEntity bot = botDamager(event.getDamager());
        if (bot == null) {
            return;
        }
        BotKind kind = bots.get(bot.getUniqueId());
        if (kind == null) {
            return;
        }
        // 新手本来就不打人；被打的玩家如果关了假人，所有假人（含箭矢）一律免伤
        boolean victimDisabled = event.getEntity() instanceof Player player
                && (!plugin.game().isPlaying(player) || !plugin.playerSettings().bots(player));
        if (!kind.hostile() || victimDisabled) {
            event.setCancelled(true);
        } else if (kind == BotKind.ARCHER_SKELETON && event.getDamager() instanceof Projectile) {
            event.setDamage(plugin.settings().botArcherDamage());
        }
    }

    private LivingEntity botDamager(Entity damager) {
        if (damager instanceof LivingEntity living) {
            return living;
        }
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof LivingEntity shooter) {
            return shooter;
        }
        return null;
    }

    /** 假人被杀：给击杀者奖励，并从列表里移除（自动模式会再补）。 */
    @EventHandler
    public void onDeath(EntityDeathEvent event) {
        UUID botId = event.getEntity().getUniqueId();
        BotKind kind = bots.remove(botId);
        if (kind == null) {
            return;
        }
        BotHome home = botHomes.remove(botId);
        recentAttackers.remove(botId);
        event.getDrops().clear();
        event.setDroppedExp(0);

        Player killer = event.getEntity().getKiller();
        if (killer != null) {
            if (home == null) {
                rewardKiller(killer, kind);
            } else {
                Msg.info(killer, plugin.settings().prefix(),
                        "<gray>已击杀私人房间假人</gray> <dark_gray>·</dark_gray> <gray>不产生公共奖励</gray>");
            }
        }
        // 假人死了要能在原地图复活，而不是直接消失
        scheduleRespawn(kind, home);
    }

    /** 给击杀者发奖励（含双倍加成与升级提示）。 */
    private void rewardKiller(Player killer, BotKind kind) {
        Profile profile = plugin.profiles().get(killer);
        long coins = switch (kind) {
            case MASTER_ZOMBIE -> plugin.settings().botMasterCoins();
            case NOVICE_ZOMBIE -> plugin.settings().botNoviceCoins();
            case ARCHER_SKELETON -> plugin.settings().botArcherCoins();
        };
        long exp = switch (kind) {
            case MASTER_ZOMBIE -> plugin.settings().botMasterExp();
            case NOVICE_ZOMBIE -> plugin.settings().botNoviceExp();
            case ARCHER_SKELETON -> plugin.settings().botArcherExp();
        };
        int before = plugin.profiles().levelOf(profile.getExperience());
        coins = plugin.boost().applyCoins(killer, coins);
        exp = plugin.boost().applyExp(killer, exp);
        profile.addCoins(coins);
        profile.addExperience(exp);
        plugin.profiles().saveAsync(profile);

        int after = plugin.profiles().levelOf(profile.getExperience());
        long finalCoins = coins;
        long finalExp = exp;
        PlatformScheduler.runEntity(plugin, killer, () -> {
            if (!killer.isOnline()) {
                return;
            }
            Msg.info(killer, plugin.settings().prefix(),
                    "<gray>击杀</gray> %tier% <dark_gray>·</dark_gray> <green>+%coins% 硬币</green> <dark_gray>·</dark_gray> <aqua>+%exp% 经验</aqua>",
                    "tier", kind.rewardName(),
                    "coins", String.valueOf(finalCoins),
                    "exp", String.valueOf(finalExp));
            if (after > before) {
                Msg.info(killer, plugin.settings().prefix(),
                        "<gradient:#f6d365:#fda085>等级提升</gradient> <white>Lv.%level%</white>",
                        "level", String.valueOf(after));
            }
        });
    }
}
