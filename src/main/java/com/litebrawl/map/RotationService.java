package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.api.event.LiteBrawlMapSwitchEvent;

import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;

/**
 * 多地图轮换。
 *
 * <p>按注册顺序循环切换当前地图，换图时把所有在线玩家送回地图出生点（大厅状态），
 * 让他们重新点「开始游戏」，避免出现「人被传走了还带着上一张图的装备」。</p>
 */
public final class RotationService {

    private final LiteBrawlPlugin plugin;
    private int remainingSeconds;
    private PlatformScheduler.Handle task;

    public RotationService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!plugin.settings().rotationEnabled()) {
            return;
        }
        if (plugin.maps().all().size() < 2) {
            plugin.getLogger().info("注册地图少于 2 张，暂不启用自动轮换。");
            return;
        }
        remainingSeconds = plugin.settings().rotationSeconds();
        task = PlatformScheduler.runTimer(plugin, 20L, 20L, this::tick);
        plugin.getLogger().info("地图轮换已启用：每 " + remainingSeconds + " 秒切换一次");
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    public void restart() {
        stop();
        start();
    }

    public void refreshMapCount() {
        boolean needed = plugin.settings().rotationEnabled() && plugin.maps().all().size() >= 2;
        if (needed && task == null) {
            start();
        } else if (!needed && task != null) {
            stop();
            plugin.game().startQueued();
        }
    }

    /** 距离下一次轮换还剩多少秒（未启用时返回 -1）。 */
    public int remainingSeconds() {
        return task == null ? -1 : remainingSeconds;
    }

    /** 当前是否处于禁止加入旧地图、只能预约下一张地图的窗口。 */
    public boolean joinLocked() {
        int lock = plugin.settings().rotationJoinLockSeconds();
        return lock > 0 && remainingSeconds() > 0 && remainingSeconds() <= lock;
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
            String error = tryRotate();
            if (error != null) {
                remainingSeconds = plugin.settings().rotationSeconds();
                plugin.getLogger().warning(error);
                broadcast("<yellow>暂无可用的下一张地图，继续当前战场。</yellow>");
                plugin.game().startQueued();
            }
        }
    }

    /** 立刻切到下一张地图。 */
    public void rotate() {
        String error = tryRotate();
        if (error != null) {
            plugin.getLogger().warning(error);
        }
    }

    /** 只在选出有效目标后才改活动地图、清票和触发结算。 */
    public String tryRotate() {
        String previousId = plugin.maps().activeId();
        var all = plugin.maps().all().stream().map(LiteMap::id).toList();
        var order = candidates(all, previousId, plugin.settings().rotationVoteMode()
                ? plugin.votes().tally() : List.of());
        for (String id : order) {
            LiteMap next = plugin.maps().byId(id).orElse(null);
            if (next == null) {
                continue;
            }
            List<String> issues = plugin.maps().issues(next);
            if (!issues.isEmpty()) {
                plugin.getLogger().warning("跳过地图 " + id + "：" + String.join("，", issues));
                continue;
            }
            if (!plugin.maps().setActive(id)) {
                continue;
            }
            remainingSeconds = plugin.settings().rotationSeconds();
            plugin.votes().reset();
            plugin.callApiEvent(new LiteBrawlMapSwitchEvent(plugin, previousId, id));
            broadcast(plugin.settings().rotationSwitched()
                    .replace("%map%", next.displayName())
                    .replace("%world%", next.worldName()));
            plugin.afterMapSwitch(previousId, id);
            return null;
        }
        return "没有可轮换的地图，已保留当前地图和票数，请用 /maps check 检查。";
    }

    /** 先取有票的候选（按票数），无票的按当前地图之后的注册顺序补齐。 */
    static List<String> candidates(List<String> all, String active,
                                   List<Map.Entry<String, Integer>> tally) {
        var result = new LinkedHashSet<String>();
        for (var entry : tally) {
            if (entry.getValue() > 0 && all.contains(entry.getKey())) {
                result.add(entry.getKey());
            }
        }
        int start = active == null ? 0 : all.indexOf(active) + 1;
        for (int i = 0; i < all.size(); i++) {
            result.add(all.get((start + i) % all.size()));
        }
        result.remove(active);
        return List.copyOf(result);
    }

    private void broadcast(String miniText) {
        plugin.roomMessages().broadcastPublic(miniText);
    }
}
