package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 一局的累计口径：数字必须是「护甲结算后的最终伤害」，连击按命中计、挨打断连。 */
class RoundStatsTest {

    @Test
    @DisplayName("造成/受到伤害按次累计，非正数被忽略")
    void accumulatesDamage() {
        RoundStats stats = new RoundStats(0L);
        stats.dealtDamage(4.5D, 1_000L);
        stats.dealtDamage(2.25D, 1_500L);
        stats.dealtDamage(0.0D, 1_600L);
        stats.dealtDamage(-3.0D, 1_700L);
        stats.tookDamage(7.0D);

        assertEquals(6.75D, stats.damageDealt(), 1e-9);
        assertEquals(7.0D, stats.damageTaken(), 1e-9);
        assertEquals(2, stats.hits(), "0 与负数不算命中");
    }

    @Test
    @DisplayName("连续命中在窗口内累加，超过窗口重新从 1 数")
    void comboWindow() {
        RoundStats stats = new RoundStats(0L, 3_000L);
        stats.dealtDamage(1.0D, 1_000L);
        stats.dealtDamage(1.0D, 2_000L);
        stats.dealtDamage(1.0D, 4_000L); // 距上次 2000ms，仍在窗口内
        assertEquals(3, stats.combo());
        stats.dealtDamage(1.0D, 8_000L); // 距上次 4000ms，超窗口
        assertEquals(1, stats.combo());
        assertEquals(3, stats.longestCombo(), "最长连击保留历史峰值");
    }

    @Test
    @DisplayName("挨打会断连，但最长连击不会被抹掉")
    void takingDamageBreaksCombo() {
        RoundStats stats = new RoundStats(0L, 3_000L);
        stats.dealtDamage(1.0D, 1_000L);
        stats.dealtDamage(1.0D, 1_100L);
        assertEquals(2, stats.combo());
        stats.tookDamage(3.0D);
        assertEquals(0, stats.combo());
        assertEquals(2, stats.longestCombo());
        stats.dealtDamage(1.0D, 1_200L);
        assertEquals(1, stats.combo());
    }

    @Test
    @DisplayName("硬币获得与失去分开记，负数走 lose 侧")
    void coinsAreSplit() {
        RoundStats stats = new RoundStats(0L);
        stats.earnCoins(15L);
        stats.earnCoins(-5L); // 负数不该被算成收入
        stats.spendCoins(7L);
        assertEquals(15L, stats.coinsEarned());
        assertEquals(7L, stats.coinsSpent());
    }

    @Test
    @DisplayName("存活时长在 end 之后固定，不随调用时间漂移")
    void survivedMillisIsFrozenAfterEnd() {
        RoundStats stats = new RoundStats(10_000L);
        assertEquals(5_000L, stats.survivedMillis(15_000L));
        stats.end(20_000L);
        stats.end(99_000L); // 幂等：保留第一次的结束时间
        assertEquals(10_000L, stats.survivedMillis(500_000L));
        assertTrue(stats.ended());
    }

    @Test
    @DisplayName("游戏开始时间早于当前时间之外的负值被夹到 0")
    void survivedNeverNegative() {
        RoundStats stats = new RoundStats(10_000L);
        assertEquals(0L, stats.survivedMillis(1_000L));
    }
}
