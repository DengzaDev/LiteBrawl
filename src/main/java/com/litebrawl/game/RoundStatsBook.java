package com.litebrawl.game;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 结算统计表：每个在场玩家一条 {@link RoundStats}。
 *
 * <p>生命周期只有三种出口：死亡时 {@link #finish(UUID, long)}、退出时 {@link #clear(UUID)}、
 * 全服收尾 / 插件 disable 时 {@link #clearAll()}。三种出口都会把对象移出表，
 * 不落库，也不留离线玩家的统计数据（D6 的教训：按玩家维度的状态不清就会永久残留）。</p>
 */
public final class RoundStatsBook {

    private final Map<UUID, RoundStats> stats = new HashMap<>();
    private final long comboWindowMillis;

    public RoundStatsBook() {
        this(RoundStats.DEFAULT_COMBO_WINDOW_MILLIS);
    }

    public RoundStatsBook(long comboWindowMillis) {
        this.comboWindowMillis = comboWindowMillis;
    }

    /** 开始一局；同一玩家重复调用会重置（重新进场就是新的一局）。 */
    public RoundStats begin(UUID uuid, long nowMillis) {
        RoundStats fresh = new RoundStats(nowMillis, comboWindowMillis);
        if (uuid != null) {
            stats.put(uuid, fresh);
        }
        return fresh;
    }

    public RoundStats get(UUID uuid) {
        return uuid == null ? null : stats.get(uuid);
    }

    /** 结束并取走：返回的统计已经标记结束时间，之后表里就没有这个人了。 */
    public RoundStats finish(UUID uuid, long nowMillis) {
        RoundStats value = uuid == null ? null : stats.remove(uuid);
        if (value != null) {
            value.end(nowMillis);
        }
        return value;
    }

    public void clear(UUID uuid) {
        if (uuid != null) {
            stats.remove(uuid);
        }
    }

    public void clearAll() {
        stats.clear();
    }

    public int size() {
        return stats.size();
    }
}
