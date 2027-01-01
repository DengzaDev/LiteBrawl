package com.litebrawl.game;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BattleReportTest {
    private final UUID player = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @Test
    void longestLifeIgnoresLobbyAndBotDeaths() {
        BattleStats stats = new BattleStats();
        stats.enter(0);
        stats.enter(5000);
        stats.death(false, 7500);
        stats.enter(20000);
        assertEquals(7, stats.snapshot("A", 21000, false).longestSeconds());
        stats.death(true, 32000);
        BattleReport report = stats.snapshot("A", 99999, true);
        assertEquals(12, report.longestSeconds());
        assertEquals(1, report.deaths());
        assertEquals(99999, report.endedAt());
    }

    @Test
    void arrowAccuracyDeduplicatesAndDoesNotCountOldLives() {
        BattleStats stats = new BattleStats();
        UUID arrow = UUID.randomUUID();
        UUID missed = UUID.randomUUID();
        stats.shoot(arrow);
        stats.shoot(arrow);
        stats.shoot(missed);
        stats.hit(target, 2, arrow, 100);
        stats.hit(target, 2, arrow, 200);
        stats.leave(300);
        stats.hit(target, 2, missed, 400);
        BattleReport report = stats.snapshot("A", 1000, false);
        assertEquals(2, report.shots());
        assertEquals(1, report.hits());
        assertEquals(50.0, report.accuracy());
        assertEquals("A 50.0% 0.00 6.0", report.placeholders("%map% %accuracy% %kd% %dealt%"));
    }

    @Test
    void comboResetsOnHitTimeoutOrSwitchingTarget() {
        BattleStats stats = new BattleStats();
        stats.hit(target, 3, null, 0);
        stats.hit(target, 1, null, 3000);
        stats.hurt(2);
        stats.hit(target, 1, null, 3001);
        stats.hit(target, 1, null, 3002);
        stats.hit(target, 1, null, 6003);
        stats.hit(target, Double.NaN, null, 6004);
        stats.hit(player, 1, null, 6100);
        stats.hit(player, 1, null, 6200);
        stats.hurt(Double.POSITIVE_INFINITY);
        BattleReport report = stats.snapshot("A", 8000, false);
        assertEquals(2, report.bestCombo());
        assertEquals(9, report.dealt());
        assertEquals(2, report.taken());
        assertEquals("—", report.placeholders("%accuracy%"));
    }

    @Test
    void rankingAndRewardsUseSameSnapshotAndIncludeZeroKillPlayers() {
        MatchSummaryService service = new MatchSummaryService(null);
        service.enter(player, "Alpha", "Battle");
        service.enter(target, "Bravo", "Battle");
        service.damage(player, target, 4, null);
        service.damage(target, target, 8, null);
        service.recordKill(player, true, 15, 3);
        service.recordKill(player, false, 5, 1);
        service.recordAssist(player, 3, 2);
        service.recordDeath(target, true);
        assertEquals(4, service.reports(target).current().taken());
        var round = service.archive(100);
        assertEquals(2, round.ranking().size());
        assertEquals("Alpha", round.ranking().getFirst().name());
        assertNull(service.reports(player).current());
        var report = service.reports(player).recent().getFirst();
        assertEquals(23, report.coins());
        assertEquals(6, report.experience());
        assertEquals(1, report.assists());
        assertEquals(1, report.bestStreak());
        assertEquals(2, report.kills());
        assertEquals(1, service.reports(target).recent().getFirst().deaths());
    }

    @Test
    void historyIsBoundedAndPrivateAndSkipsEmptyMaps() {
        MatchSummaryService service = new MatchSummaryService(null);
        for (int i = 1; i <= 6; i++) {
            service.enter(player, "Alpha", "map-" + i);
            service.archive(i);
            service.archive(100);
        }
        var recent = service.reports(player).recent();
        assertEquals(5, recent.size());
        assertEquals("map-6", recent.getFirst().map());
        assertEquals("map-2", recent.getLast().map());
        assertTrue(service.reports(target).recent().isEmpty());
        assertThrows(UnsupportedOperationException.class, recent::clear);
    }
}
