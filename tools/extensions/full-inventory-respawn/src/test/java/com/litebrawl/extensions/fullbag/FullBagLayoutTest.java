package com.litebrawl.extensions.fullbag;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FullBagLayoutTest {

    @Test
    void acceptsSlotsAcrossHotbarAndMainInventory() {
        FullBagLayout layout = FullBagLayout.fromMap(Map.of(
                "sword", 35,
                "bow", 9,
                "arrows", 27,
                "food", 0));

        assertEquals(35, layout.slot("sword"));
        assertEquals(9, layout.slot("bow"));
        assertEquals(27, layout.slot("arrows"));
        assertEquals(0, layout.slot("food"));
    }

    @Test
    void movingOntoOccupiedSlotSwapsBothItems() {
        FullBagLayout layout = FullBagLayout.fromMap(Map.of(
                "sword", 0,
                "bow", 20,
                "arrows", 8,
                "food", 35));

        layout.moveOrSwap("sword", 20);

        assertEquals(20, layout.slot("sword"));
        assertEquals(0, layout.slot("bow"));
        assertEquals("sword", layout.keyAt(20));
        assertEquals("bow", layout.keyAt(0));
    }

    @Test
    void duplicateSlotsAreNormalizedWithoutLosingItems() {
        FullBagLayout layout = FullBagLayout.fromMap(Map.of(
                "sword", 5,
                "bow", 5,
                "arrows", 5,
                "food", 5));

        Set<Integer> slots = new HashSet<>();
        for (String key : FullBagLayout.KEYS) {
            slots.add(layout.slot(key));
        }

        assertEquals(4, slots.size());
        assertEquals(5, layout.slot("sword"));
    }

    @Test
    void clampsCorruptedValuesToStorageRange() {
        FullBagLayout layout = FullBagLayout.fromMap(Map.of(
                "sword", 999,
                "bow", -20,
                "arrows", 18,
                "food", 4));

        assertEquals(35, layout.slot("sword"));
        assertEquals(0, layout.slot("bow"));
        assertEquals(18, layout.slot("arrows"));
        assertEquals(4, layout.slot("food"));
    }

    @Test
    void autoBuyItemsShareTheSame36SlotGrid() {
        Map<String, Integer> source = new LinkedHashMap<>();
        source.put("sword", 0);
        source.put("bow", 1);
        source.put("arrows", 2);
        source.put("food", 3);
        source.put("buy:golden_apple", 20);
        source.put("buy:healing", 21);

        FullBagLayout layout = FullBagLayout.fromEntries(
                List.of("sword", "bow", "arrows", "food",
                        "buy:golden_apple", "buy:healing"),
                source);

        assertEquals(20, layout.slot("buy:golden_apple"));
        assertEquals(21, layout.slot("buy:healing"));
        assertEquals("buy:golden_apple", layout.keyAt(20));
    }

    @Test
    void autoBuyPlacementSettingRoundTrips() {
        Map<String, Integer> placements = new LinkedHashMap<>();
        placements.put("golden_apple", 4);
        placements.put("healing", 35);

        String encoded = FullBagService.encodePlacements(placements);

        assertEquals("golden_apple:4,healing:35", encoded);
        assertEquals(placements, FullBagService.decodePlacements(encoded));
    }
}
