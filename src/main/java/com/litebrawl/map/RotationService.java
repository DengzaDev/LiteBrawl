package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;

/**
 * 多地图轮换。
 *
 * <p>按注册顺序循环切换当前地图，换图时把所有在线玩家送回地图出生点（大厅状态），
 * 让他们重新点「开始游戏」，避免出现「人被传走了还带着上一张图的装备」。</p>
 */
public final class RotationService {

    private final LiteBrawlPlugin plugin;
    private int remainingSeconds;
    /** 上一次生效的周期；用来判断 reload 时该不该重置倒计时（D10）。 */
    private int configuredSeconds = -1;
    private BukkitTask task;

    public RotationService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        startInternal(-1);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    /**
     * 重启定时器。
     *
     * <p>{@code /lb reload} 与网页保存都会走这里：把还没走完的倒计时带过去，
     * 只有 {@code rotation.seconds} 真的改了才重置，否则玩家会看到
     * 「提示 30 秒后轮换」然后倒计时被打回满值（D10）。</p>
     */
    public void restart() {
        int carried = task == null ? -1 : remainingSeconds;
        stop();
        startInternal(carried);
    }

    /**
     * @param carried 需要沿用的剩余秒数；&lt;= 0 表示重置为配置值
     */
    private void startInternal(int carried) {
        if (!plugin.settings().rotationEnabled()) {
            return;
        }
        if (plugin.maps().all().size() < 2) {
            plugin.getLogger().info("注册地图少于 2 张，自动轮换不启用（加了第二张图 reload 即可生效）。");
            return;
        }
        int configured = plugin.settings().rotationSeconds();
        if (carried > 0 && configuredSeconds == configured) {
            remainingSeconds = Math.min(carried, configured);
        } else {
            remainingSeconds = configured;
        }
        configuredSeconds = configured;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
        plugin.getLogger().info("地图轮换已启用：每 " + configured + " 秒切换一次");
    }

    /** 距离下一次轮换还剩多少秒（未启用时返回 -1）。 */
    public int remainingSeconds() {
        return task == null ? -1 : remainingSeconds;
    }

    private void tick() {
        remainingSeconds--;
        int announce = plugin.settings().rotationAnnounceSeconds();
        if (announce > 0 && remainingSeconds == announce) {
            String message = plugin.settings().rotationAnnounce()
                    .replace("%seconds%", String.valueOf(announce));
            String winner = plugin.votes().winner();
            if (plugin.settings().rotationVoteMode() && winner != null) {
                message = message + " <gray>当前票数最高：</gray><white>" + winner + "</white>";
            }
            broadcast(message);
        }
        if (remainingSeconds <= 0) {
            rotate();
            remainingSeconds = plugin.settings().rotationSeconds();
        }
    }

    /** 立刻切到下一张地图。 */
    public void rotate() {
        List<LiteMap> all = new ArrayList<>(plugin.maps().all());
        if (all.size() < 2) {
            return;
        }
        LiteMap current = plugin.maps().active().orElse(null);
        int index = current == null ? -1 : indexOf(all, current.id());
        LiteMap next = all.get((index + 1) % all.size());
        // VOTE 模式下优先切到票数最高的地图
        if (plugin.settings().rotationVoteMode()) {
            String winner = plugin.votes().winner();
            if (winner != null) {
                LiteMap voted = plugin.maps().byId(winner).orElse(null);
                if (voted != null) {
                    next = voted;
                }
            }
        }

        plugin.maps().setActive(next.id());
        plugin.votes().reset();
        broadcast(plugin.settings().rotationSwitched()
                .replace("%map%", next.displayName())
                .replace("%world%", next.worldName()));

        // 应用世界规则 + 把所有人送回新地图大厅（与 /maps select 走同一条收尾逻辑）
        plugin.afterMapSwitch();
    }

    private int indexOf(List<LiteMap> maps, String id) {
        for (int i = 0; i < maps.size(); i++) {
            if (maps.get(i).id().equalsIgnoreCase(id)) {
                return i;
            }
        }
        return -1;
    }

    private void broadcast(String miniText) {
        var component = Msg.mini(plugin.settings().prefix() + miniText);
        Bukkit.getConsoleSender().sendMessage(component);
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendMessage(component);
        }
    }
}
