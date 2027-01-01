package com.litebrawl.map;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class BattleSpawnsTest {
    @Test
    void sampleIsBoundedEvenForLargeMapsAndHasNoDuplicatePoints() {
        var many = IntStream.range(0, 50_000).mapToObj(i -> new int[]{i, 50, 0}).toList();
        var sample = BattleSpawns.sample(many, new Random(42));
        assertEquals(16, sample.size());
        assertEquals(16, new HashSet<>(sample).size());
        assertTrue(sample.stream().anyMatch(point -> point.x() > 100));
        assertEquals(1, BattleSpawns.sample(List.of(new int[]{1, 2, 3}, new int[]{1, 2, 3}),
                new Random(42)).size());
        assertTrue(BattleSpawns.sample(List.of(), new Random()).isEmpty());
    }

    @Test
    void nearestThreatWinsAndSafePointsTie() {
        var threats = List.of(new BattleSpawns.Position(0.5, 65, 0.5),
                new BattleSpawns.Position(10.5, 65, 0.5));
        assertEquals(0, BattleSpawns.score(new BattleSpawns.Point(0, 64, 0), threats, 12));
        assertEquals(1, BattleSpawns.score(new BattleSpawns.Point(9, 64, 0), threats, 12));
        assertEquals(25, BattleSpawns.score(new BattleSpawns.Point(5, 64, 0), threats, 12));
        assertEquals(144, BattleSpawns.score(new BattleSpawns.Point(80, 64, 0), threats, 12));
        assertEquals(144, BattleSpawns.score(new BattleSpawns.Point(-22, 64, 0), threats, 12));
        assertEquals(0, BattleSpawns.score(new BattleSpawns.Point(5, 64, 0), threats, 0));
    }
}
