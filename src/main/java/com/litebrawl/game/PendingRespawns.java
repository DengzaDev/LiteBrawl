package com.litebrawl.game;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 待执行的自动再进场：每个玩家最多一条，重复排程会让旧的那条失效。
 *
 * <p>用「令牌」判断一次延迟任务还能不能执行：排程时发一个递增令牌，
 * 执行时只有令牌仍然是最新的才放行。这样取消、重排、退出、切图
 * 都不会留下「已经取消了但又传送了一次」的重复传送。</p>
 */
public final class PendingRespawns {

    private final Map<UUID, Long> tokens = new HashMap<>();
    private long sequence;

    /** 排一条，返回本次令牌；同一玩家之前的令牌立即作废。 */
    public long schedule(UUID uuid) {
        long token = ++sequence;
        if (uuid != null) {
            tokens.put(uuid, token);
        }
        return token;
    }

    /** @return 是否真的取消了一条（没有待执行时返回 false） */
    public boolean cancel(UUID uuid) {
        return uuid != null && tokens.remove(uuid) != null;
    }

    public boolean isPending(UUID uuid) {
        return uuid != null && tokens.containsKey(uuid);
    }

    /**
     * 延迟任务触发时调用：令牌匹配才放行，并顺带把记录摘掉。
     *
     * @return true = 这次应该真的执行传送（且只会成功一次）
     */
    public boolean consume(UUID uuid, long token) {
        if (uuid == null) {
            return false;
        }
        Long current = tokens.get(uuid);
        if (current == null || current != token) {
            return false;
        }
        tokens.remove(uuid);
        return true;
    }

    public void clear() {
        tokens.clear();
    }

    public int size() {
        return tokens.size();
    }
}
