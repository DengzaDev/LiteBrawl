package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 死亡后自动再进场（调研 S4）。
 *
 * <p>默认关闭（{@code respawn.auto.enabled: false}）。开启后：死亡 → N 秒
 * （{@code respawn.auto.delay-seconds}，默认 3）→ {@link GameService#start}，
 * 随机出生点 + 现有入场保护照旧生效。手动「开始」与「返回大厅」两条路径不受影响。</p>
 *
 * <p>取消路径（任何一条命中都不再传送，且只会传送一次）：</p>
 * <ul>
 *   <li>玩家退出 / 被踢 → {@link #cancel(UUID)}；</li>
 *   <li>切图（{@code afterMapSwitch}）与插件 disable → {@link #cancelAll()}；</li>
 *   <li>延迟期间主动回大厅（{@link LobbyService#send} 与 {@code /spawn}）→ {@link #cancel(UUID)}；</li>
 *   <li>手动开始或进入观战 → {@code start()} / {@code SpectateService} 内取消。</li>
 * </ul>
 *
 * <p>「只会传送一次」由 {@link PendingRespawns} 的令牌保证：即使任务已经被调度、
 * 取消也发生了，回调里令牌对不上就直接放弃。</p>
 */
public final class AutoRespawnService {

    private final LiteBrawlPlugin plugin;
    private final PendingRespawns pending = new PendingRespawns();
    private final Map<UUID, BukkitTask> tasks = new ConcurrentHashMap<>();

    public AutoRespawnService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.settings().respawnAutoEnabled();
    }

    /**
     * 给刚死亡的玩家排一条自动再进场。
     *
     * <p><b>只有战场上死的人才排</b>（R4）：大厅就建在地图世界里，
     * 原来只看「是不是地图世界」，于是大厅里 /kill 也会被直接送进战场。</p>
     *
     * @return true = 已排程（调用方可以据此提示玩家）
     */
    public boolean schedule(Player player) {
        if (!enabled() || player == null) {
            return false;
        }
        if (!BattleDeathRules.diedInBattle(plugin.game().isPlaying(player),
                plugin.maps().isMapWorld(player.getWorld()))) {
            // 不在战场里（大厅 / 观战位）：不排自动再进场
            return false;
        }
        UUID id = player.getUniqueId();
        cancel(id);
        long token = pending.schedule(id);
        long ticks = Math.max(1L, plugin.settings().respawnAutoDelaySeconds() * 20L);
        tasks.put(id, Bukkit.getScheduler().runTaskLater(plugin, () -> fire(player, token), ticks));
        return true;
    }

    private void fire(Player player, long token) {
        UUID id = player.getUniqueId();
        tasks.remove(id);
        if (!pending.consume(id, token)) {
            return; // 已被取消或被重新排程
        }
        if (!player.isOnline() || player.isDead()) {
            return;
        }
        if (!plugin.maps().isMapWorld(player.getWorld())) {
            return; // 期间被传到了别的世界
        }
        plugin.game().start(player);
    }

    public void cancel(UUID uuid) {
        if (uuid == null) {
            return;
        }
        pending.cancel(uuid);
        BukkitTask task = tasks.remove(uuid);
        if (task != null) {
            task.cancel();
        }
    }

    public void cancelAll() {
        pending.clear();
        for (BukkitTask task : tasks.values()) {
            task.cancel();
        }
        tasks.clear();
    }

    public boolean isPending(UUID uuid) {
        return pending.isPending(uuid);
    }

    public int pendingCount() {
        return pending.size();
    }
}
