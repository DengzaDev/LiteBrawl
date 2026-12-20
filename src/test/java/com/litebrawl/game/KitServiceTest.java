package com.litebrawl.game;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KitServiceTest {

    @Test
    void permanentQuiverBonusIsIncludedInStartingArrows() {
        assertEquals(6, KitService.initialArrows(4, 2));
        assertEquals(1, KitService.initialArrows(1, -5));
    }
}
