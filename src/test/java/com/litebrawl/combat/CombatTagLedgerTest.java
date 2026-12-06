package com.litebrawl.combat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N5：战斗标签在玩家退出后不能被清掉。
 *
 * <p>原状：{@code PlayerListener.onQuit} 直接 {@code combatTag().clear(uuid)}，
 * 于是「被追杀 → 拔线重连 → /spawn 跑掉」成了免费的脱战手段。
 * 现在退出时保留标签并记下退出时刻，重连后 30 秒内仍然算战斗中。</p>
 */
class CombatTagLedgerTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    @DisplayName("N5：退出不清战斗标签：重连后仍在战斗中")
    void quitKeepsCombatTag() {
        CombatTagLedger ledger = new CombatTagLedger();
        UUID uuid = UUID.randomUUID();
        ledger.tag(uuid, NOW + 15_000L);

        assertTrue(ledger.inCombat(uuid, NOW), "打上标签后当然在战斗中");

        // 玩家退出：只记退出时刻，不清标签
        ledger.markQuit(uuid, NOW);
        assertTrue(ledger.inCombat(uuid, NOW + 1_000L),
                "退出后重连仍然算战斗中（不能靠拔线脱战）");
    }

    @Test
    @DisplayName("N5：重连窗口是 30 秒：窗口内仍算战斗，窗口外才算脱战")
    void reconnectWindowIsBounded() {
        CombatTagLedger ledger = new CombatTagLedger();
        UUID uuid = UUID.randomUUID();
        ledger.tag(uuid, NOW + 15_000L);
        ledger.markQuit(uuid, NOW);

        // 标签本身只持续 15 秒，但退出窗口把它延长到 30 秒
        assertTrue(ledger.inCombat(uuid, NOW + 20_000L),
                "退出后 20 秒重连仍算战斗中");
        assertTrue(ledger.inCombat(uuid, NOW + 29_000L),
                "退出后 29 秒重连仍算战斗中");
        assertFalse(ledger.inCombat(uuid, NOW + 31_000L),
                "退出超过 30 秒就不算战斗了");
    }

    @Test
    @DisplayName("N5：本来就没在战斗的玩家退出，不留任何痕迹")
    void quitWithoutCombatLeavesNothing() {
        CombatTagLedger ledger = new CombatTagLedger();
        UUID uuid = UUID.randomUUID();

        ledger.markQuit(uuid, NOW);

        assertFalse(ledger.inCombat(uuid, NOW + 1_000L),
                "没打过架的人退出不该被算成战斗中");
    }

    @Test
    @DisplayName("N5：标签到期会清掉，剩余秒数归零")
    void tagExpires() {
        CombatTagLedger ledger = new CombatTagLedger();
        UUID uuid = UUID.randomUUID();
        ledger.tag(uuid, NOW + 15_000L);

        // 与原来的显示口径一致：剩余秒数向上取整（15 秒的标签显示 16）
        assertEquals(16, ledger.remainingSeconds(uuid, NOW));
        assertEquals(CombatTagLedger.TagState.ACTIVE, ledger.tagState(uuid, NOW));

        assertEquals(CombatTagLedger.TagState.JUST_EXPIRED, ledger.tagState(uuid, NOW + 16_000L));
        assertEquals(0, ledger.remainingSeconds(uuid, NOW + 16_000L));
        assertFalse(ledger.inCombat(uuid, NOW + 16_000L));
    }

    @Test
    @DisplayName("N5：clear() 会把标签和退出记录一起清掉（死亡 / 管理员操作）")
    void clearRemovesEverything() {
        CombatTagLedger ledger = new CombatTagLedger();
        UUID uuid = UUID.randomUUID();
        ledger.tag(uuid, NOW + 15_000L);
        ledger.markQuit(uuid, NOW);

        ledger.clear(uuid);

        assertFalse(ledger.inCombat(uuid, NOW + 1_000L));
        assertEquals(CombatTagLedger.TagState.NONE, ledger.tagState(uuid, NOW + 1_000L));
    }
}
