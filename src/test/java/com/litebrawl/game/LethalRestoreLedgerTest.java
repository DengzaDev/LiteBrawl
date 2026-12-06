package com.litebrawl.game;

import org.bukkit.GameMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N11：即死方块临时切换的游戏模式必须能清干净。
 *
 * <p>原状：创造模式的玩家踩即死方块会被临时切成生存，记录只在「重生事件」和
 * 「2 tick 兜底」两条路上清理。玩家在这两条路之间掉线，记录就永久留在内存里 ——
 * 下一次正常死亡会把他变回创造模式（竞技场里免伤 + 飞行）。</p>
 */
class LethalRestoreLedgerTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    @DisplayName("N11：玩家退出时取走记录，原来的模式被记住")
    void takeReturnsOriginalMode() {
        LethalRestoreLedger ledger = new LethalRestoreLedger();
        UUID uuid = UUID.randomUUID();

        ledger.remember(uuid, GameMode.CREATIVE, NOW);
        assertTrue(ledger.contains(uuid));
        assertEquals(GameMode.CREATIVE, ledger.take(uuid));
        assertFalse(ledger.contains(uuid), "取走之后不能再有残留");
    }

    @Test
    @DisplayName("N11：没有记录时取走返回 null（不会凭空造一个模式）")
    void takeWithoutRecordIsNull() {
        LethalRestoreLedger ledger = new LethalRestoreLedger();
        assertNull(ledger.take(UUID.randomUUID()));
    }

    @Test
    @DisplayName("N11：60 秒过期的记录会被清掉（不会在下次死亡时把人变回创造）")
    void staleRecordsArePurged() {
        LethalRestoreLedger ledger = new LethalRestoreLedger();
        UUID uuid = UUID.randomUUID();

        ledger.remember(uuid, GameMode.CREATIVE, NOW);
        assertEquals(0, ledger.purgeExpired(NOW + LethalRestoreLedger.TTL_MS - 1L),
                "还在 60 秒内的记录不能清");
        assertTrue(ledger.contains(uuid));

        assertEquals(1, ledger.purgeExpired(NOW + LethalRestoreLedger.TTL_MS + 1L));
        assertFalse(ledger.contains(uuid));
        assertEquals(0, ledger.size());
    }

    @Test
    @DisplayName("N11：清空后不留任何记录")
    void clearRemovesEverything() {
        LethalRestoreLedger ledger = new LethalRestoreLedger();
        ledger.remember(UUID.randomUUID(), GameMode.CREATIVE, NOW);
        ledger.remember(UUID.randomUUID(), GameMode.SPECTATOR, NOW);

        ledger.clear();

        assertEquals(0, ledger.size());
    }

    @Test
    @DisplayName("N11：all() 给出全部待还原的玩家")
    void allListsPendingPlayers() {
        LethalRestoreLedger ledger = new LethalRestoreLedger();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        ledger.remember(first, GameMode.CREATIVE, NOW);
        ledger.remember(second, GameMode.CREATIVE, NOW);

        assertEquals(2, ledger.all().size());
        assertTrue(ledger.all().contains(first));
        assertTrue(ledger.all().contains(second));
    }
}
