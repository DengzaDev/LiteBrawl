package com.litebrawl.game;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldBorderPearlServiceTest {

    @Test
    void restoresTheLegacyExpandedBorderToItsOriginalSize() {
        assertEquals(200.0D, WorldBorderPearlService.restoredSize(
                200.0D, 328.0D, 60_000_000.0D, 128.0D));
        assertEquals(59_999_990.0D, WorldBorderPearlService.restoredSize(
                59_999_990.0D, 60_000_000.0D, 60_000_000.0D, 128.0D));
    }

    @Test
    void doesNotOverwriteABorderChangedLaterByAnAdministrator() {
        assertEquals(1_000.0D, WorldBorderPearlService.restoredSize(
                200.0D, 1_000.0D, 60_000_000.0D, 128.0D));
        assertEquals(100.0D, WorldBorderPearlService.restoredSize(
                200.0D, 100.0D, 60_000_000.0D, 128.0D));
    }

    @Test
    void pearlDestinationCoordinatesAreClampedInsideTheBorder() {
        assertEquals(99.0D, WorldBorderPearlService.insetHalfSize(200.0D));
        assertEquals(100.0D, WorldBorderPearlService.clampCoordinate(
                500.0D, 0.0D, 100.0D));
        assertEquals(-100.0D, WorldBorderPearlService.clampCoordinate(
                -500.0D, 0.0D, 100.0D));
        assertEquals(25.0D, WorldBorderPearlService.clampCoordinate(
                25.0D, 0.0D, 100.0D));
        assertEquals(99.0D, WorldBorderPearlService.clampCoordinate(
                99.5D, 0.0D, WorldBorderPearlService.insetHalfSize(200.0D)));
        assertEquals(50.0D, WorldBorderPearlService.safeDestinationY(
                50.0D, -64, 320, y -> y == 50 || y == 51));
        assertEquals(64.0D, WorldBorderPearlService.safeDestinationY(
                50.0D, -64, 320, y -> y == 64 || y == 65));
        assertEquals(50.0D, WorldBorderPearlService.safeDestinationY(
                50.0D, -64, 320, y -> y >= 20));
    }
}
