package com.litebrawl.map;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RotationServiceTest {
    @Test
    void orderedRotationWrapsWithoutRepeatingCurrentMap() {
        var all = List.of("a", "b", "c");
        assertEquals(List.of("c", "a"), RotationService.candidates(all, "b", List.of()));
        assertEquals(all, RotationService.candidates(all, null, List.of()));
        assertTrue(RotationService.candidates(List.of("a"), "a", List.of()).isEmpty());
        assertTrue(RotationService.candidates(List.of(), null, List.of()).isEmpty());
    }

    @Test
    void voteFallbackUsesRemainingVotedMapsThenRotationOrder() {
        var votes = List.of(Map.entry("deleted", 20), Map.entry("a", 8), Map.entry("e", 3),
                Map.entry("c", 2), Map.entry("b", 0), Map.entry("d", 0));
        assertEquals(List.of("e", "c", "b", "d"),
                RotationService.candidates(List.of("a", "b", "c", "d", "e"), "a", votes));
    }

    @Test
    void standardMapNeedsNoRegionButResetRequiresCornersAndSnapshot() {
        var map = new LiteMap("a", "A", "world");
        assertEquals(2, issues(map, false).size());
        map.setSpawnRaw(0, 70, 0, 0, 0);
        map.setSpawnPoints(List.of(new int[]{1, 64, 1}));
        assertTrue(issues(map, false).isEmpty());
        map.setRegionResetEnabled(true);
        assertEquals(2, issues(map, false).size());
        map.setRegionCornerA(new int[]{1, -64, 1});
        map.setRegionCornerB(new int[]{2, 30, 2});
        assertEquals(1, issues(map, false).size());
        assertTrue(issues(map, true).isEmpty());
        map.setRegionCornerB(new int[]{2, 320, 2});
        assertFalse(issues(map, true).isEmpty());
        map.setRegionCornerB(new int[]{200, 30, 200});
        assertFalse(issues(map, true).isEmpty());
    }

    @Test
    void rejectsNonFiniteLobbyAndRequiresHeadroomAtActualOffset() {
        var map = new LiteMap("a", "A", "world");
        map.setSpawnRaw(Double.NaN, 73, 0, 0, 0);
        map.setSpawnPoints(List.of(new int[]{1, 317, 1}));
        assertEquals(2, issues(map, false).size());
        assertTrue(MapService.validHeight(316, 2, -64, 320));
        assertTrue(MapService.validHeight(-64, 1, -64, 320));
        assertFalse(MapService.validHeight(-65, 1, -64, 320));
        assertFalse(MapService.validHeight(60, Integer.MAX_VALUE, -64, 320));
    }

    private static List<String> issues(LiteMap map, boolean snapshot) {
        return MapService.checkMap(map, -64, 320, 2, 10_000, snapshot);
    }
}
