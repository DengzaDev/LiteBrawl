package com.litebrawl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MapSwitchTeleportTest {

    @Test
    void teleportsAreStaggeredInBatchesOfFour() {
        assertEquals(0L, LiteBrawlPlugin.mapSwitchTeleportDelay(-1));
        assertEquals(0L, LiteBrawlPlugin.mapSwitchTeleportDelay(0));
        assertEquals(0L, LiteBrawlPlugin.mapSwitchTeleportDelay(3));
        assertEquals(2L, LiteBrawlPlugin.mapSwitchTeleportDelay(4));
        assertEquals(2L, LiteBrawlPlugin.mapSwitchTeleportDelay(7));
        assertEquals(4L, LiteBrawlPlugin.mapSwitchTeleportDelay(8));
    }
}
