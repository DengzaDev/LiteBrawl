package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 观战状态的清理：退出服务器、切图、超时三条路径都不能留下「幽灵观战者」。 */
class SpectateRegistryTest {

    private final UUID player = UUID.randomUUID();

    @Test
    @DisplayName("进入后视为观战者，退出后立刻不再是")
    void enterAndExit() {
        SpectateRegistry registry = new SpectateRegistry();
        registry.enter(player, 60_000L);
        assertTrue(registry.isSpectating(player));
        assertTrue(registry.exit(player));
        assertFalse(registry.isSpectating(player));
        assertFalse(registry.exit(player), "重复退出返回 false（幂等）");
    }

    @Test
    @DisplayName("只有到期的会被挑出来，并且挑完就从表里移除")
    void expiredOnlyReturnsDue() {
        SpectateRegistry registry = new SpectateRegistry();
        UUID soon = UUID.randomUUID();
        UUID later = UUID.randomUUID();
        registry.enter(player, 10_000L);
        registry.enter(soon, 20_000L);
        registry.enter(later, 90_000L);

        List<UUID> expired = registry.expired(25_000L);
        assertEquals(2, expired.size());
        assertTrue(expired.contains(player));
        assertTrue(expired.contains(soon));
        assertFalse(expired.contains(later), "没到期的不能被踢出观战");

        assertEquals(1, registry.size());
        assertTrue(registry.isSpectating(later));
        assertFalse(registry.isSpectating(player));
        assertTrue(registry.expired(25_000L).isEmpty(), "同一批不会被重复挑出");
    }

    @Test
    @DisplayName("退出服务器 / 切图用 clear 一次清空")
    void clearAll() {
        SpectateRegistry registry = new SpectateRegistry();
        registry.enter(player, 10_000L);
        registry.enter(UUID.randomUUID(), 10_000L);
        assertEquals(2, registry.size());
        registry.clear();
        assertEquals(0, registry.size());
        assertFalse(registry.isSpectating(player));
        assertTrue(registry.expired(999_999L).isEmpty());
    }

    @Test
    @DisplayName("重复进入刷新截止时间（同一玩家只保留一条）")
    void reEnterRefreshesDeadline() {
        SpectateRegistry registry = new SpectateRegistry();
        registry.enter(player, 10_000L);
        registry.enter(player, 50_000L);
        assertEquals(1, registry.size());
        assertEquals(50_000L, registry.deadline(player));
        assertTrue(registry.expired(20_000L).isEmpty());
    }

    @Test
    @DisplayName("null 与未知玩家返回安全的默认值")
    void unknownPlayerIsSafe() {
        SpectateRegistry registry = new SpectateRegistry();
        assertFalse(registry.isSpectating(null));
        assertFalse(registry.isSpectating(UUID.randomUUID()));
        assertFalse(registry.exit(null));
        assertEquals(null, registry.deadline(null));
    }
}
