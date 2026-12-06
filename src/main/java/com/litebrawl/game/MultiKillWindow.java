package com.litebrawl.game;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 多杀窗口：同一个玩家在窗口内连续击杀，chain 依次是 1、2、3、4…
 *
 * <p>只做「数到第几个」这一件事，不碰 Bukkit、不碰文案，方便单测。
 * 窗口时长每次调用传入，所以 {@code /lb reload} 改配置后立即生效，
 * 不需要重建对象、也不会把正在进行的连杀链清掉。</p>
 */
public final class MultiKillWindow {

    private static final class State {
        private long lastKill;
        private int chain;
    }

    private final Map<UUID, State> states = new HashMap<>();

    /**
     * 记一次击杀，返回这条链上的第几次（1 = 不是多杀）。
     *
     * @param nowMillis    当前时间（毫秒）
     * @param windowMillis 窗口时长：与上一次击杀的间隔 <b>超过</b> 它就从 1 重新数
     */
    public int record(UUID uuid, long nowMillis, long windowMillis) {
        if (uuid == null) {
            return 1;
        }
        long window = Math.max(1L, windowMillis);
        State state = states.get(uuid);
        if (state == null) {
            state = new State();
            states.put(uuid, state);
        } else if (nowMillis - state.lastKill > window) {
            state.chain = 0;
        }
        state.lastKill = nowMillis;
        state.chain++;
        return state.chain;
    }

    /** 当前链上的次数；已经超出窗口（或没有记录）时返回 0。 */
    public int chain(UUID uuid, long nowMillis, long windowMillis) {
        State state = uuid == null ? null : states.get(uuid);
        if (state == null) {
            return 0;
        }
        return nowMillis - state.lastKill > Math.max(1L, windowMillis) ? 0 : state.chain;
    }

    /** 死亡 / 退出时清掉这个人的链。 */
    public void clear(UUID uuid) {
        if (uuid != null) {
            states.remove(uuid);
        }
    }

    public void clearAll() {
        states.clear();
    }

    public int size() {
        return states.size();
    }
}
