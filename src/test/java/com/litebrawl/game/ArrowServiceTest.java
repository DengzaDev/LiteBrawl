package com.litebrawl.game;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArrowServiceTest {

    @Test
    void airborneProjectilesExpireAfterFifteenSeconds() {
        assertFalse(ArrowService.projectileExpired(1_000L, 15_999L));
        assertTrue(ArrowService.projectileExpired(1_000L, 16_000L));
    }
}
