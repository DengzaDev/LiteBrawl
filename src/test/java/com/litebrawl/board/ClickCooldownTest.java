package com.litebrawl.board;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R2：点全息榜必须加冷却。
 *
 * <p>原状：点一下就 {@code save() + refreshAll()}（一次主线程写盘 + 一次查库刷榜），
 * 狂点就能把磁盘、主线程和 SqlStorage 的那条单连接一起压垮。</p>
 */
class ClickCooldownTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    @DisplayName("R2：1 秒内的重复点击被拦下")
    void repeatedClicksAreBlocked() {
        ClickCooldown cooldown = new ClickCooldown(1_000L);
        UUID uuid = UUID.randomUUID();

        assertTrue(cooldown.allow(uuid, NOW), "第一次点击放行");
        assertFalse(cooldown.allow(uuid, NOW + 100L), "100 ms 内的第二次点击必须被拦");
        assertFalse(cooldown.allow(uuid, NOW + 999L), "999 ms 内的点击仍然被拦");
        assertTrue(cooldown.allow(uuid, NOW + 1_000L), "满 1 秒后放行");
    }

    @Test
    @DisplayName("R2：不同玩家互不影响")
    void cooldownIsPerPlayer() {
        ClickCooldown cooldown = new ClickCooldown(1_000L);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        assertTrue(cooldown.allow(first, NOW));
        assertTrue(cooldown.allow(second, NOW), "别人的点击不该被我连坐");
        assertFalse(cooldown.allow(first, NOW + 100L));
    }

    @Test
    @DisplayName("R2：过期的冷却记录会被清掉（免得只增不减）")
    void staleEntriesArePruned() {
        ClickCooldown cooldown = new ClickCooldown(1_000L);
        UUID uuid = UUID.randomUUID();
        cooldown.allow(uuid, NOW);
        assertEquals(1, cooldown.size());

        assertEquals(0, cooldown.prune(NOW + 500L), "还在窗口内的记录不能清");
        assertEquals(1, cooldown.size());

        assertEquals(1, cooldown.prune(NOW + 1_001L));
        assertEquals(0, cooldown.size());
    }

    @Test
    @DisplayName("R2：空 id 不放行")
    void nullUuidIsRejected() {
        ClickCooldown cooldown = new ClickCooldown(1_000L);
        assertFalse(cooldown.allow(null, NOW));
    }
}
