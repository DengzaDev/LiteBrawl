package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 结算表的累计与清零：三种出口（死亡 / 退出 / 全清）都必须把记录摘掉。 */
class RoundStatsBookTest {

    private final UUID player = UUID.randomUUID();

    @Test
    @DisplayName("累计同一个对象：伤害、击杀、硬币都落在同一局里")
    void accumulatesWithinRound() {
        RoundStatsBook book = new RoundStatsBook();
        RoundStats stats = book.begin(player, 1_000L);
        stats.dealtDamage(6.0D, 2_000L);
        stats.tookDamage(2.5D);
        stats.kill();
        stats.earnCoins(5L);
        stats.spendCoins(3L);

        RoundStats same = book.get(player);
        assertNotNull(same);
        assertEquals(6.0D, same.damageDealt(), 1e-9);
        assertEquals(2.5D, same.damageTaken(), 1e-9);
        assertEquals(1, same.kills());
        assertEquals(5L, same.coinsEarned());
        assertEquals(3L, same.coinsSpent());
        assertEquals(1, book.size());
    }

    @Test
    @DisplayName("死亡结算取走后表里就没有这个人，第二次取是 null")
    void finishRemovesAndIsIdempotent() {
        RoundStatsBook book = new RoundStatsBook();
        RoundStats stats = book.begin(player, 1_000L);
        stats.kill();

        RoundStats finished = book.finish(player, 9_000L);
        assertNotNull(finished);
        assertEquals(1, finished.kills());
        assertEquals(8_000L, finished.survivedMillis(50_000L));
        assertEquals(0, book.size());

        assertNull(book.finish(player, 10_000L));
        assertNull(book.get(player));
    }

    @Test
    @DisplayName("退出时 clear 掉，不留离线玩家的统计")
    void clearOnQuit() {
        RoundStatsBook book = new RoundStatsBook();
        book.begin(player, 1_000L);
        book.clear(player);
        assertEquals(0, book.size());
        // 重复 clear 不抛异常
        book.clear(player);
        book.clear(null);
        assertNull(book.get(null));
    }

    @Test
    @DisplayName("重新进场 begin 会重置上一局，不会把两局相加")
    void beginResetsPreviousRound() {
        RoundStatsBook book = new RoundStatsBook();
        RoundStats first = book.begin(player, 1_000L);
        first.dealtDamage(40.0D, 2_000L);
        first.kill();

        RoundStats second = book.begin(player, 100_000L);
        assertEquals(0, second.kills());
        assertEquals(0.0D, second.damageDealt(), 1e-9);
        assertEquals(100_000L, second.startedAtMillis());
        assertEquals(1, book.size());
    }

    @Test
    @DisplayName("clearAll 把所有人一次清空（切图 / 插件 disable）")
    void clearAllRemovesEveryone() {
        RoundStatsBook book = new RoundStatsBook();
        book.begin(player, 1_000L);
        book.begin(UUID.randomUUID(), 1_000L);
        book.begin(UUID.randomUUID(), 1_000L);
        assertEquals(3, book.size());
        book.clearAll();
        assertEquals(0, book.size());
        assertNull(book.get(player));
    }

    @Test
    @DisplayName("组合窗口可以由外部配置（构造参数）决定")
    void comboWindowIsConfigurable() {
        RoundStatsBook book = new RoundStatsBook(1_000L);
        RoundStats stats = book.begin(player, 0L);
        stats.dealtDamage(1.0D, 1_000L);
        stats.dealtDamage(1.0D, 2_500L); // 距上次 1500ms > 1000ms
        assertEquals(1, stats.combo());
        assertTrue(RoundStats.DEFAULT_COMBO_WINDOW_MILLIS > 1_000L);
    }
}
