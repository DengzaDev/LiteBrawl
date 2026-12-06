package com.litebrawl.combat;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 战斗标签的纯逻辑部分（不依赖 Bukkit，可以直接单测）。
 *
 * <p>N5：原来玩家退出时 {@code combatTag().clear(uuid)} 把战斗标签直接删掉，
 * 于是「被追杀 → 拔线重连 → /spawn 跑掉」成了免费的脱战手段。
 * 现在退出时**保留**标签并记下退出时刻：重连后只要还在退出后的
 * {@link #RECONNECT_WINDOW_MS} 窗口内，就仍然算「战斗中」，
 * /spawn、返回大厅这些跑路操作照样被拦。</p>
 */
public final class CombatTagLedger {

    /**
     * 退出后仍然算「战斗中」的窗口。
     *
     * <p>30 秒足够玩家重连并被追上，又不至于让正常下线的人回来还要等半天。</p>
     */
    public static final long RECONNECT_WINDOW_MS = 30_000L;

    /** 战斗标签的到期时刻。 */
    private final Map<UUID, Long> tags = new ConcurrentHashMap<>();
    /** 退出时刻：重连后在这个窗口内仍然算战斗中。 */
    private final Map<UUID, Long> quitAt = new ConcurrentHashMap<>();

    /** 标签的三种状态。 */
    public enum TagState {
        /** 标签仍然有效。 */
        ACTIVE,
        /** 标签刚刚到期（调用方据此提示玩家「已脱离战斗模式」）。 */
        JUST_EXPIRED,
        /** 压根没有标签。 */
        NONE
    }

    /** 打上战斗标签（到期时刻由调用方算好）。 */
    public void tag(UUID uuid, long untilMillis) {
        tags.put(uuid, untilMillis);
    }

    /**
     * 玩家退出：保留战斗标签，并记下退出时刻（N5）。
     *
     * <p>只在「退出时确实还在战斗」时才记 —— 平时没打架的玩家退出不该留下痕迹。</p>
     */
    public void markQuit(UUID uuid, long now) {
        Long until = tags.get(uuid);
        if (until != null && until > now) {
            quitAt.put(uuid, now);
        }
        pruneQuitRecords(now);
    }

    /** 查询标签状态；顺带把已过期的标签清掉。 */
    public TagState tagState(UUID uuid, long now) {
        Long until = tags.get(uuid);
        if (until == null) {
            return TagState.NONE;
        }
        if (now < until) {
            return TagState.ACTIVE;
        }
        tags.remove(uuid);
        return TagState.JUST_EXPIRED;
    }

    /**
     * 是否处于「战斗中」：标签有效，或落在退出后的重连窗口里。
     *
     * @param now 当前时刻（毫秒）
     */
    public boolean inCombat(UUID uuid, long now) {
        if (tagState(uuid, now) == TagState.ACTIVE) {
            return true;
        }
        Long quit = quitAt.get(uuid);
        if (quit == null) {
            return false;
        }
        if (now - quit <= RECONNECT_WINDOW_MS) {
            return true;
        }
        quitAt.remove(uuid);
        return false;
    }

    /** 标签剩余秒数（0 = 不在战斗中）。 */
    public int remainingSeconds(UUID uuid, long now) {
        Long until = tags.get(uuid);
        if (until == null) {
            return 0;
        }
        long left = (until - now) / 1000L;
        return left <= 0 ? 0 : (int) left + 1;
    }

    /** 清掉某个玩家的全部战斗状态（死亡 / 管理员操作时用）。 */
    public void clear(UUID uuid) {
        tags.remove(uuid);
        quitAt.remove(uuid);
    }

    public void clearAll() {
        tags.clear();
        quitAt.clear();
    }

    /**
     * 清理早就没用的退出记录。
     *
     * <p>窗口只有 30 秒，超过就再也用不上了；每次有人退出顺手清一遍，
     * 免得长服上这些记录只增不减。窗口内的记录必须留着 ——
     * 玩家在第 29 秒重连时仍然要算战斗中。</p>
     */
    private void pruneQuitRecords(long now) {
        quitAt.entrySet().removeIf(entry -> now - entry.getValue() > RECONNECT_WINDOW_MS);
    }
}
