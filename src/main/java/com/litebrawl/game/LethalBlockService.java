package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;

/**
 * 即死方块（默认竹马赛克）。
 *
 * <p>不用 PlayerMoveEvent 判定，改成每 5 tick 轮询一次当前位置。
 * 原因：站在方块上不动、被传送、方块被人塞到脚下时都不会触发移动事件，
 * 事件驱动的写法在这些情况下会静默失效。轮询的代价是每个在线玩家每 0.25 秒
 * 两次 getBlockAt，可以忽略。</p>
 */
public final class LethalBlockService implements Listener {

    private static final int CHECK_TICKS = 5;

    private final LiteBrawlPlugin plugin;
    private BukkitTask task;
    /**
     * 为了吃伤害而临时切成生存的玩家，记住他原来的模式，死亡/重生后要还回去。
     *
     * <p>原来切完就不管了：管理员用创造模式做地图时踩到竹马赛克，会被永久降成生存（D14）。
     * 纯逻辑在 {@link LethalRestoreLedger} 里（不依赖服务端，可直接单测）。</p>
     */
    private final LethalRestoreLedger restoreMode = new LethalRestoreLedger();

    public LethalBlockService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, CHECK_TICKS);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        // N11：停服/插件卸载时把所有人的模式还回去，别把创造模式落在别人身上
        for (UUID uuid : java.util.List.copyOf(restoreMode.all())) {
            restore(uuid);
        }
        restoreMode.clear();
    }

    private void tick() {
        // N11：过期记录顺手清掉，别让陈年记录在玩家下次死亡时把他变回创造模式
        restoreMode.purgeExpired(System.currentTimeMillis());
        if (plugin.settings().lethalBlocks().isEmpty()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            if (player.hasPermission("litebrawl.bypass.lethal")) {
                continue;
            }
            Location location = player.getLocation();
            World world = location.getWorld();
            if (world == null) {
                continue;
            }
            Material below = world.getBlockAt(location.getBlockX(), location.getBlockY() - 1,
                    location.getBlockZ()).getType();
            Material feet = world.getBlockAt(location.getBlockX(), location.getBlockY(),
                    location.getBlockZ()).getType();
            if (plugin.settings().isLethal(below) || plugin.settings().isLethal(feet)) {
                kill(player);
            }
        }
        checkBots();
    }

    /** 假人踩到即死方块也要死（僵尸走位同样吃这条规则）。 */
    private void checkBots() {
        if (!plugin.settings().lethalAffectsBots()) {
            return;
        }
        for (Entity entity : plugin.bots().entities()) {
            if (!(entity instanceof LivingEntity living) || !living.isValid()) {
                continue;
            }
            Location location = living.getLocation();
            World world = location.getWorld();
            if (world == null) {
                continue;
            }
            Material below = world.getBlockAt(location.getBlockX(), location.getBlockY() - 1,
                    location.getBlockZ()).getType();
            Material feet = world.getBlockAt(location.getBlockX(), location.getBlockY(),
                    location.getBlockZ()).getType();
            if (plugin.settings().isLethal(below) || plugin.settings().isLethal(feet)) {
                living.setHealth(0.0D);
            }
        }
    }

    private void kill(Player player) {
        if (player.isDead()) {
            return;
        }
        player.setHealth(0.0D);
        if (player.isDead()) {
            return;
        }
        // 创造模式对伤害免疫，这里临时切回生存再判定，否则这条规则对被 op 的测试账号永远无效
        if (player.getGameMode() == GameMode.CREATIVE) {
            restoreMode.remember(player.getUniqueId(), GameMode.CREATIVE, System.currentTimeMillis());
            player.setGameMode(GameMode.SURVIVAL);
        }
        player.damage(1.0E9D);
        // 兜底：万一本 tick 没死（被别的插件取消了伤害），2 tick 后还活着就把模式还回去
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!restoreMode.contains(player.getUniqueId())) {
                return;
            }
            if (player.isOnline() && !player.isDead()) {
                restoreGameMode(player);
            }
        }, 2L);
    }

    /** 重生后把临时切成生存的创造模式玩家还原（死亡时兜底那条不会执行）。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (!restoreMode.contains(player.getUniqueId())) {
            return;
        }
        // 重生事件期间改模式会被服务端覆盖，放到下一 tick
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                restoreGameMode(player);
            }
        });
    }

    private void restoreGameMode(Player player) {
        GameMode original = restoreMode.take(player.getUniqueId());
        if (original != null && player.getGameMode() != original) {
            player.setGameMode(original);
        }
    }

    /** 把某个玩家的模式还回去（离线就只清记录）。 */
    private void restore(UUID uuid) {
        GameMode original = restoreMode.take(uuid);
        if (original == null) {
            return;
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player != null && player.isOnline() && player.getGameMode() != original) {
            player.setGameMode(original);
        }
    }

    /**
     * 清掉某个玩家的模式记录（N11）。
     *
     * <p>玩家退出时调用：在线就把模式还回去，不在线就只删记录。
     * 原来退出不清这条记录，于是「创造模式踩即死方块 → 死亡 → 重生前掉线」
     * 会把残留留到下一次正常死亡，把玩家变回创造模式（竞技场里免伤 + 飞行）。</p>
     */
    public void clearRestore(UUID uuid) {
        if (uuid == null) {
            return;
        }
        GameMode original = restoreMode.take(uuid);
        if (original == null) {
            return;
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player != null && player.isOnline() && player.getGameMode() != original) {
            player.setGameMode(original);
        }
    }

    /** 当前有多少条待还原的模式记录（过期的不算）。 */
    public int restoreCount() {
        restoreMode.purgeExpired(System.currentTimeMillis());
        return restoreMode.size();
    }
}
