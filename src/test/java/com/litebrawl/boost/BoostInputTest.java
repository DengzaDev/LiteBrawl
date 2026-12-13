package com.litebrawl.boost;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoostInputTest {

    @Test
    void multiplierMustBePositiveAndFinite() {
        assertTrue(BoostService.validMultiplier(2.0D));
        assertTrue(BoostService.validMultiplier(0.5D));
        assertFalse(BoostService.validMultiplier(0.0D));
        assertFalse(BoostService.validMultiplier(-3.0D));
        assertFalse(BoostService.validMultiplier(Double.NaN));
        assertFalse(BoostService.validMultiplier(Double.POSITIVE_INFINITY));
    }

    @Test
    void scheduleIdsReuseDeletedSlotsWithoutColliding() {
        assertEquals("s2", BoostService.nextScheduleId(List.of("s1", "s3")));
        assertEquals("s3", BoostService.nextScheduleId(List.of("s1", "s2")));
        assertEquals("s1", BoostService.nextScheduleId(List.of()));
    }
}
