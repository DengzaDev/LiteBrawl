package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 多杀窗口：判定错一次就会把「单杀」播成双杀，或者永远数不到四杀。 */
class MultiKillWindowTest {

    private static final long WINDOW = 5000L;

    private final UUID player = UUID.randomUUID();

    @Test
    @DisplayName("窗口内连续三次击杀计数为 1、2、3")
    void countsWithinWindow() {
        MultiKillWindow window = new MultiKillWindow();
        assertEquals(1, window.record(player, 1_000L, WINDOW));
        assertEquals(2, window.record(player, 2_000L, WINDOW));
        assertEquals(3, window.record(player, 3_000L, WINDOW));
    }

    @Test
    @DisplayName("两次击杀间隔等于窗口仍算同一条链（只有严格超过才重置）")
    void boundaryIsInclusive() {
        MultiKillWindow window = new MultiKillWindow();
        window.record(player, 1_000L, WINDOW);
        assertEquals(2, window.record(player, 1_000L + WINDOW, WINDOW));
    }

    @Test
    @DisplayName("超过窗口后从 1 重新数")
    void resetsAfterWindow() {
        MultiKillWindow window = new MultiKillWindow();
        window.record(player, 1_000L, WINDOW);
        window.record(player, 2_000L, WINDOW);
        assertEquals(1, window.record(player, 2_000L + WINDOW + 1L, WINDOW));
    }

    @Test
    @DisplayName("窗口时长每次传入：改配置立刻生效，不需要重建对象")
    void windowIsPerCall() {
        MultiKillWindow window = new MultiKillWindow();
        window.record(player, 1_000L, WINDOW);
        // 同一时间点，用 1 秒窗口 → 已经超时
        assertEquals(1, window.record(player, 3_000L, 1_000L));
    }

    @Test
    @DisplayName("chain() 在窗口外返回 0，窗口内返回当前链长")
    void chainRespectsWindow() {
        MultiKillWindow window = new MultiKillWindow();
        window.record(player, 1_000L, WINDOW);
        window.record(player, 2_000L, WINDOW);
        assertEquals(2, window.chain(player, 2_500L, WINDOW));
        assertEquals(0, window.chain(player, 2_000L + WINDOW + 1L, WINDOW));
    }

    @Test
    @DisplayName("不同玩家互不影响")
    void playersAreIndependent() {
        MultiKillWindow window = new MultiKillWindow();
        UUID other = UUID.randomUUID();
        assertEquals(1, window.record(player, 1_000L, WINDOW));
        assertEquals(1, window.record(other, 1_000L, WINDOW));
        assertEquals(2, window.record(player, 1_100L, WINDOW));
        assertEquals(1, window.chain(other, 1_100L, WINDOW));
    }

    @Test
    @DisplayName("clear / clearAll 之后重新从 1 开始")
    void clearResets() {
        MultiKillWindow window = new MultiKillWindow();
        UUID other = UUID.randomUUID();
        window.record(player, 1_000L, WINDOW);
        window.record(player, 1_100L, WINDOW);
        window.clear(player);
        assertEquals(0, window.chain(player, 1_200L, WINDOW));
        assertEquals(1, window.record(player, 1_300L, WINDOW));

        window.record(other, 1_300L, WINDOW);
        assertEquals(2, window.size());
        window.clearAll();
        assertEquals(0, window.size());
    }
}
