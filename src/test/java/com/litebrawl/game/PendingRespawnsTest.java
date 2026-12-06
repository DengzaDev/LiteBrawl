package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 延迟传送的取消路径：取消之后旧任务必须无效，重排之后只能传送一次。
 * 这是自动再进场最容易写错的地方（退出/切图/回大厅/重复排程）。
 */
class PendingRespawnsTest {

    private final UUID player = UUID.randomUUID();

    @Test
    @DisplayName("排程后处于待执行，令牌匹配才会放行一次")
    void scheduleThenConsumeOnce() {
        PendingRespawns pending = new PendingRespawns();
        long token = pending.schedule(player);
        assertTrue(pending.isPending(player));
        assertTrue(pending.consume(player, token));
        assertFalse(pending.isPending(player));
        assertFalse(pending.consume(player, token), "同一个令牌不能执行第二次");
    }

    @Test
    @DisplayName("取消之后旧令牌失效（玩家退出 / 回大厅 / 切图）")
    void cancelInvalidatesToken() {
        PendingRespawns pending = new PendingRespawns();
        long token = pending.schedule(player);
        assertTrue(pending.cancel(player));
        assertFalse(pending.consume(player, token));
        assertFalse(pending.cancel(player), "没有待执行时 cancel 返回 false");
        assertEquals(0, pending.size());
    }

    @Test
    @DisplayName("重复排程只保留最后一次，旧任务不会补一次额外传送")
    void rescheduleKeepsLatestOnly() {
        PendingRespawns pending = new PendingRespawns();
        long first = pending.schedule(player);
        long second = pending.schedule(player);

        assertFalse(pending.consume(player, first), "旧令牌必须失效");
        assertTrue(pending.consume(player, second));
        assertFalse(pending.isPending(player));
        assertEquals(0, pending.size());
    }

    @Test
    @DisplayName("不同玩家互不影响")
    void playersAreIndependent() {
        PendingRespawns pending = new PendingRespawns();
        UUID other = UUID.randomUUID();
        long mine = pending.schedule(player);
        long theirs = pending.schedule(other);
        assertTrue(pending.cancel(other));
        assertFalse(pending.consume(other, theirs));
        assertTrue(pending.consume(player, mine));
    }

    @Test
    @DisplayName("clear 后全部失效（插件 disable）")
    void clearInvalidatesEverything() {
        PendingRespawns pending = new PendingRespawns();
        long a = pending.schedule(player);
        long b = pending.schedule(UUID.randomUUID());
        pending.clear();
        assertEquals(0, pending.size());
        assertFalse(pending.consume(player, a));
        assertFalse(pending.consume(UUID.randomUUID(), b));
    }

    @Test
    @DisplayName("null 玩家不会制造状态，也不会 NPE")
    void nullIsSafe() {
        PendingRespawns pending = new PendingRespawns();
        pending.schedule(null);
        assertFalse(pending.isPending(null));
        assertFalse(pending.cancel(null));
        assertFalse(pending.consume(null, 1L));
    }
}
