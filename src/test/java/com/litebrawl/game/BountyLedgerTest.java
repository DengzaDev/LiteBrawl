package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N5：赏金不能靠拔线洗掉。
 *
 * <p>原状：退出时 {@code bounty().reset(uuid)} 把连杀和赏金一起删了，
 * 被追杀的人拔线重连就等于把赏金洗掉，追杀者永远领不到。</p>
 */
class BountyLedgerTest {

    private static final long NOW = 1_700_000_000_000L;
    private static final long IDLE_MS = 30L * 60L * 1000L;

    @Test
    @DisplayName("N5：退出只清连杀，赏金保留")
    void quitKeepsBounty() {
        BountyLedger ledger = new BountyLedger();
        UUID uuid = UUID.randomUUID();

        // 连杀 3 次，挂上赏金
        ledger.onKill(uuid, 3, 100L, 50L, NOW);
        ledger.onKill(uuid, 3, 100L, 50L, NOW);
        ledger.onKill(uuid, 3, 100L, 50L, NOW);
        assertTrue(ledger.hasBounty(uuid));
        long bounty = ledger.bounty(uuid);
        assertEquals(100L, bounty);

        ledger.markQuit(uuid);

        assertEquals(0, ledger.streak(uuid), "退出清连杀");
        assertEquals(bounty, ledger.bounty(uuid), "赏金必须保留：追杀者还要领得到");
    }

    @Test
    @DisplayName("N5：退出后赏金仍然能被领走")
    void bountyIsClaimableAfterQuit() {
        BountyLedger ledger = new BountyLedger();
        UUID uuid = UUID.randomUUID();
        ledger.onKill(uuid, 1, 100L, 50L, NOW);
        ledger.markQuit(uuid);

        assertEquals(100L, ledger.claim(uuid, NOW + 1_000L), "重连后杀掉他仍然能领到赏金");
    }

    @Test
    @DisplayName("N5：内存治理清掉 30 分钟没人动的赏金")
    void idleBountyIsPurged() {
        BountyLedger ledger = new BountyLedger();
        UUID uuid = UUID.randomUUID();
        ledger.onKill(uuid, 1, 100L, 50L, NOW);
        assertTrue(ledger.hasBounty(uuid));

        // 还没到 30 分钟：不能清
        assertEquals(0, ledger.purgeIdle(NOW + IDLE_MS - 1_000L, IDLE_MS));
        assertTrue(ledger.hasBounty(uuid));

        // 超过 30 分钟没人管：清掉
        assertEquals(1, ledger.purgeIdle(NOW + IDLE_MS + 1_000L, IDLE_MS));
        assertFalse(ledger.hasBounty(uuid));
        assertEquals(0L, ledger.bounty(uuid));
    }

    @Test
    @DisplayName("N5：刚被领取过的赏金不会被治理清掉（领取算一次活动）")
    void claimRefreshesActivity() {
        BountyLedger ledger = new BountyLedger();
        UUID uuid = UUID.randomUUID();
        ledger.onKill(uuid, 1, 100L, 50L, NOW);

        long claimAt = NOW + 20L * 60L * 1000L;
        ledger.claim(uuid, claimAt);

        assertEquals(0, ledger.purgeIdle(claimAt + IDLE_MS - 1_000L, IDLE_MS),
                "刚领过的赏金不该在空闲窗口内被清掉");
    }

    @Test
    @DisplayName("N5：reset 仍然能彻底清零（管理员踢出对局）")
    void resetClearsEverything() {
        BountyLedger ledger = new BountyLedger();
        UUID uuid = UUID.randomUUID();
        ledger.onKill(uuid, 1, 100L, 50L, NOW);

        ledger.reset(uuid);

        assertFalse(ledger.hasBounty(uuid));
        assertEquals(0, ledger.streak(uuid));
    }

    @Test
    @DisplayName("赏金按连杀叠加：首个是基础值，之后每个击杀加 per-kill")
    void bountyAccumulates() {
        BountyLedger ledger = new BountyLedger();
        UUID uuid = UUID.randomUUID();

        assertEquals(0L, ledger.onKill(uuid, 3, 100L, 50L, NOW), "没到悬赏线不加钱");
        assertEquals(0L, ledger.onKill(uuid, 3, 100L, 50L, NOW));
        assertEquals(100L, ledger.onKill(uuid, 3, 100L, 50L, NOW), "到线的那次给基础值");
        assertEquals(50L, ledger.onKill(uuid, 3, 100L, 50L, NOW), "之后每次加 per-kill");
        assertEquals(150L, ledger.bounty(uuid));
        assertEquals(4, ledger.streak(uuid));
    }
}
