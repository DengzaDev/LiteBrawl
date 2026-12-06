package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 死亡后观战（调研 M1）。
 *
 * <p>流程：死亡 → {@link #offer} 记一条待观战（带死亡位置与击杀者）→
 * 重生回调里 {@link #activate} 切成 SPECTATOR、传回死亡点、锁击杀者视角 →
 * 超时（{@code spectate.seconds}）或 {@code /spawn} 回大厅。</p>
 *
 * <p>为什么切成观战要等重生：Bukkit 在 {@code PlayerDeathEvent} 里改模式会被服务端覆盖，
 * 必须等 {@code PlayerRespawnEvent} 之后下一 tick 再改。</p>
 *
 * <p>清理点（缺一个就会留下「幽灵观战者」）：退出服务器 / 被踢、
 * 切图、插件 disable、主动回大厅（{@link GameService#prepareLobby} 统一收口）。
 * 观战者不在 {@code playing} 集合里，所以不计入 {@code %alive%}、
 * 不会被 {@code BotService} 锁定；即死方块本身已经跳过 SPECTATOR。</p>
 */
public final class SpectateService {

    private static final class Pending {
        private final UUID target;
        private final Location deathLocation;

        private Pending(UUID target, Location deathLocation) {
            this.target = target;
            this.deathLocation = deathLocation;
        }
    }

    private final LiteBrawlPlugin plugin;
    private final SpectateRegistry registry = new SpectateRegistry();
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> tasks = new ConcurrentHashMap<>();

    public SpectateService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.settings().spectateEnabled();
    }

    /**
     * 死亡时登记待观战。
     *
     * <p>与 {@code respawn.auto} 互斥：自动再进场开着时不进观战（否则观战刚进就被拉进战场），
     * 这条优先关系写在 docs/core-loop.md 里。</p>
     *
     * <p><b>只有战场上死的人才进观战</b>（R4）：大厅就建在地图世界里，
     * 原来只看「是不是地图世界」，于是大厅里 /kill 也会被切成观战并锁 30 秒。</p>
     *
     * @return true = 重生后会进入观战
     */
    public boolean offer(Player victim, Player killer) {
        if (victim == null || !enabled()) {
            return false;
        }
        if (plugin.settings().respawnAutoEnabled()) {
            return false;
        }
        if (!BattleDeathRules.diedInBattle(plugin.game().isPlaying(victim),
                plugin.maps().isMapWorld(victim.getWorld()))) {
            // 不在战场里（大厅 / 观战位）：不进观战
            return false;
        }
        UUID target = killer == null || !killer.isOnline() ? null : killer.getUniqueId();
        pending.put(victim.getUniqueId(), new Pending(target, victim.getLocation().clone()));
        return true;
    }

    public boolean isPending(UUID uuid) {
        return uuid != null && pending.containsKey(uuid);
    }

    /**
     * 重生回调里调用：真的进入观战返回 true（调用方就不要再把玩家送回大厅）。
     */
    public boolean activate(Player player) {
        if (player == null) {
            return false;
        }
        Pending state = pending.remove(player.getUniqueId());
        if (state == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (!player.isOnline()) {
            return false;
        }
        if (!plugin.maps().isMapWorld(player.getWorld())) {
            return false;
        }
        Location death = state.deathLocation;
        if (death == null || death.getWorld() == null) {
            return false;
        }

        // setSpectatorTarget 只有在 SPECTATOR 模式下才生效，先切模式
        player.setGameMode(GameMode.SPECTATOR);
        player.teleportAsync(death);

        Player target = null;
        if (plugin.settings().spectateFollowKiller() && state.target != null) {
            Player candidate = Bukkit.getPlayer(state.target);
            if (candidate != null && candidate.isOnline() && plugin.game().isPlaying(candidate)) {
                target = candidate;
            }
        }
        Player follow = target;
        if (follow != null) {
            // 传送是异步的，下一 tick 再锁视角，避免锁在旧位置/旧世界
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && player.getGameMode() == GameMode.SPECTATOR) {
                    player.setSpectatorTarget(follow);
                }
            });
        }

        registry.enter(id, System.currentTimeMillis() + plugin.settings().spectateSeconds() * 1000L);
        tasks.put(id, Bukkit.getScheduler().runTaskLater(plugin,
                () -> expire(player), plugin.settings().spectateSeconds() * 20L));

        if (follow != null) {
            Msg.info(player, plugin.settings().prefix(), plugin.messages().spectateEnteredFollow(),
                    "killer", follow.getName());
        } else {
            Msg.info(player, plugin.settings().prefix(), plugin.messages().spectateEnteredFree());
        }
        return true;
    }

    private void expire(Player player) {
        UUID id = player.getUniqueId();
        tasks.remove(id);
        if (!registry.isSpectating(id)) {
            return;
        }
        registry.exit(id);
        if (!player.isOnline()) {
            return;
        }
        // 观战超时：回大厅（prepareLobby 会顺手把模式与状态复位）
        plugin.game().prepareLobby(player);
        Msg.info(player, plugin.settings().prefix(), plugin.messages().spectateTimeout());
    }

    /** 只清状态（由 prepareLobby 调用，不负责传送和改模式）。 */
    public void exitState(UUID uuid) {
        if (uuid == null) {
            return;
        }
        pending.remove(uuid);
        registry.exit(uuid);
        BukkitTask task = tasks.remove(uuid);
        if (task != null) {
            task.cancel();
        }
    }

    /** 退出服务器 / 被踢：状态与任务都清掉。 */
    public void cancel(UUID uuid) {
        exitState(uuid);
    }

    public void cancelAll() {
        pending.clear();
        registry.clear();
        for (BukkitTask task : tasks.values()) {
            task.cancel();
        }
        tasks.clear();
    }

    public boolean isSpectating(UUID uuid) {
        return registry.isSpectating(uuid);
    }

    public int spectatingCount() {
        return registry.size();
    }

    public int pendingCount() {
        return pending.size();
    }
}
