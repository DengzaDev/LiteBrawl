package com.litebrawl.data;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LevelProgressTest {

    @Test
    void computesRemainingExperienceInOnePass() {
        ProfileService.LevelProgress start =
                ProfileService.computeLevelProgress(0L, 50, 100.0D, 1.35D);
        assertEquals(1, start.level());
        assertEquals(100L, start.required());
        assertEquals(100L, start.remaining());
        assertEquals(0, start.percent());

        ProfileService.LevelProgress mid =
                ProfileService.computeLevelProgress(84L, 50, 100.0D, 1.35D);
        assertEquals(1, mid.level());
        assertEquals(16L, mid.remaining());
        assertEquals(84, mid.percent());

        ProfileService.LevelProgress next =
                ProfileService.computeLevelProgress(100L, 50, 100.0D, 1.35D);
        assertEquals(2, next.level());
        assertEquals(135L, next.required());
        assertEquals(135L, next.remaining());
    }

    @Test
    void maxLevelHasNoRemainingExperience() {
        ProfileService.LevelProgress max =
                ProfileService.computeLevelProgress(Long.MAX_VALUE, 3, 100.0D, 2.0D);
        assertEquals(3, max.level());
        assertEquals(0L, max.required());
        assertEquals(0L, max.remaining());
        assertEquals(100, max.percent());
    }
}
