package com.litebrawl.duel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DuelServiceTest {

    @Test
    void matchmakingWindowWidensWithWaitAndCaps() {
        assertEquals(180, DuelService.queueEloWindow(0));
        assertEquals(255, DuelService.queueEloWindow(5));
        assertEquals(650, DuelService.queueEloWindow(60));
        assertEquals(650, DuelService.queueEloWindow(10_000));
    }
}
