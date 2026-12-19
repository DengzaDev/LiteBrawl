package com.litebrawl.bot;

import com.litebrawl.LiteBrawlPlugin;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
    private final Map<UUID, BotKind> bots = new HashMap<>();
    private volatile boolean spawning;
    /** 正在等待复活的假人数量（避免自动补员和复活重复生成） */
    private int pendingRespawns;
    private int respawnGeneration;
    private int botCounter;
    private BukkitTask task;

    private record TargetCandidate(Player player, Location location) {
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
        warnIfPeaceful();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 20L);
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

    private void tick() {
        if (!plugin.settings().botsEnabled()) {
            return;
        }
        reconcile();
        if (plugin.settings().botsAuto()) {
            int online = Bukkit.getOnlinePlayers().size();
            int threshold = plugin.settings().botsMinPlayers();
            int wanted = plugin.settings().botsCount();
            // 一个人都没有时不需要假人：非持久实体在区块卸载时会被抹掉
            if (online > 0 && online < threshold && count() + pendingRespawns < wanted) {
                // 有假人被杀了就补到配置数量，而不是只在 0 个时才补
                spawnBots(wanted - count() - pendingRespawns);
            } else if (online >= threshold && count() > 0) {
                removeAll();
            }
        }
        targetPlayers();
    }

    // ---------------- 生成 ----------------

    public int spawnBots(int amount) {
        return spawnBots(amount, null);
    }

    /** 手动生成指定数量的骷髅弓箭手。 */
    public int spawnArchers(int amount) {
        return spawnBots(amount, BotKind.ARCHER_SKELETON);
    }

    private int spawnBots(int amount, BotKind forcedKind) {
        amount = Math.min(amount, MAX_BOTS);
        if (amount <= 0) {
            return 0;
        }
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null || map.world() == null) {
            return 0;
        }
        int created = 0;
        spawning = true;
        try {
            for (int i = 0; i < amount; i++) {
                Location location = plugin.maps().randomSpawn();
                if (location == null || location.getWorld() == null) {
                    continue;
                }
                BotKind kind = forcedKind == null ? randomKind() : forcedKind;
                if (spawnOne(location, kind, ++botCounter)) {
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

        bots.put(mob.getUniqueId(), kind);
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
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!plugin.playerSettings().bots(player)) {
                player.hideEntity(plugin, bot);
            }
        }
    }

    /** 玩家切换开关后刷新可见性。 */
    public void refreshVisibility(Player player) {
        boolean visible = plugin.playerSettings().bots(player);
        for (org.bukkit.entity.Entity entity : entities()) {
            if (visible) {
                player.showEntity(plugin, entity);
            } else {
                player.hideEntity(plugin, entity);
                if (entity instanceof Mob mob && player.equals(mob.getTarget())) {
                    mob.setTarget(null);
                }
            }
        }
    }

    public void removeAll() {
        respawnGeneration++;
        pendingRespawns = 0;
        for (UUID id : new ArrayList<>(bots.keySet())) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) {
                entity.remove();
            }
        }
        bots.clear();
    }

    // ---------------- 行为 ----------------

    /** 大师与弓箭手追击最近的玩家；新手不设目标。 */
    private void targetPlayers() {
        if (bots.isEmpty()) {
            return;
        }
        // 每 tick 只统计一次可被追击的玩家与位置，避免每只假人重复读取设置/坐标。
        Map<org.bukkit.World, List<TargetCandidate>> candidatesByWorld = new HashMap<>();
        Set<UUID> eligibleIds = new HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!plugin.game().isPlaying(player) || !plugin.playerSettings().bots(player)) {
                continue;
            }
            eligibleIds.add(player.getUniqueId());
            candidatesByWorld.computeIfAbsent(player.getWorld(), ignored -> new ArrayList<>())
                    .add(new TargetCandidate(player, player.getLocation()));
        }
        for (Map.Entry<UUID, BotKind> entry : bots.entrySet()) {
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (!(entity instanceof Mob mob) || !mob.isValid()) {
                continue;
            }
            if (!entry.getValue().hostile()) {
                mob.setTarget(null);
                continue;
            }
            if (mob.getTarget() != null && mob.getTarget().isValid()
                    && mob.getTarget() instanceof Player target
                    && eligibleIds.contains(target.getUniqueId())) {
                continue;
            }
            List<TargetCandidate> candidates = candidatesByWorld.get(mob.getWorld());
            if (candidates == null || candidates.isEmpty()) {
                mob.setTarget(null);
                continue;
            }
            Player nearest = null;
            double best = 24 * 24;
            Location mobLocation = mob.getLocation();
            for (TargetCandidate candidate : candidates) {
                double distance = candidate.location().distanceSquared(mobLocation);
                if (distance < best) {
                    best = distance;
                    nearest = candidate.player();
                }
            }
            mob.setTarget(nearest);
        }
    }

    /**
     * 对齐内存表和实际实体。
     *
     * <p>假人是非持久实体：区块卸载时会被服务端直接抹掉，且不会触发死亡事件，
     * 所以必须定期核对，把「已经不存在的」清出表并按需复活。</p>
     */
    private void reconcile() {
        for (UUID id : new ArrayList<>(bots.keySet())) {
            org.bukkit.entity.Entity entity = Bukkit.getEntity(id);
            if (entity != null && entity.isValid()) {
                continue;
            }
            BotKind kind = bots.remove(id);
            if (kind != null && isActive()) {
                scheduleRespawn(kind);
            }
        }
    }

    /** 假人死亡后延迟复活，并保留原类型。 */
    private void scheduleRespawn(BotKind kind) {
        if (!plugin.settings().botsRespawn()) {
            return;
        }
        int seconds = plugin.settings().botsRespawnSeconds();
        int generation = respawnGeneration;
        pendingRespawns++;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (generation != respawnGeneration) {
                return;
            }
            try {
                if (!isActive()) {
                    return;
                }
                org.bukkit.Location location = plugin.maps().randomSpawn();
                if (location == null || location.getWorld() == null) {
                    return;
                }
                spawning = true;
                try {
                    spawnOne(location, kind, ++botCounter);
                } finally {
                    spawning = false;
                }
            } finally {
                pendingRespawns = Math.max(0, pendingRespawns - 1);
            }
        }, seconds * 20L);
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
                LegacyAttackSoundService.play(plugin, event.getEntity().getLocation());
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
                && !plugin.playerSettings().bots(player);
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
        BotKind kind = bots.remove(event.getEntity().getUniqueId());
        if (kind == null) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);

        Player killer = event.getEntity().getKiller();
        if (killer != null) {
            rewardKiller(killer, kind);
        }
        // 假人死了要能在原地图复活，而不是直接消失
        scheduleRespawn(kind);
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

        Msg.info(killer, plugin.settings().prefix(),
                "<gray>击杀</gray> %tier% <dark_gray>·</dark_gray> <green>+%coins% 硬币</green> <dark_gray>·</dark_gray> <aqua>+%exp% 经验</aqua>",
                "tier", kind.rewardName(),
                "coins", String.valueOf(coins),
                "exp", String.valueOf(exp));

        int after = plugin.profiles().levelOf(profile.getExperience());
        if (after > before) {
            Msg.info(killer, plugin.settings().prefix(),
                    "<gradient:#f6d365:#fda085>等级提升</gradient> <white>Lv.%level%</white>",
                    "level", String.valueOf(after));
        }
    }
}
