package com.litebrawl.progress;

import com.litebrawl.data.Profile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgressionServiceTest {

    @Test
    void equalRatingEloChangeIsZeroSum() {
        int[] after = ProgressionService.eloAfter(1000, 1000);

        assertEquals(1016, after[0]);
        assertEquals(984, after[1]);
        assertEquals(2000, after[0] + after[1]);
    }

    @Test
    void upsetRewardsMoreAndHighRatedPlayerLosesMore() {
        int[] upset = ProgressionService.eloAfter(1200, 1400);
        int[] expectedWin = ProgressionService.eloAfter(1400, 1200);

        assertTrue(upset[0] - 1200 > expectedWin[0] - 1400);
        assertEquals(2600, upset[0] + upset[1]);
    }

    @Test
    void eloNeverDropsBelowZero() {
        int[] after = ProgressionService.eloAfter(2000, 0);

        assertTrue(after[0] >= 0);
        assertEquals(0, after[1]);
    }

    @Test
    void rankBoundariesMatchConfiguredTiers() {
        ProgressionService service = new ProgressionService(null);

        assertEquals("青铜", service.rankInfo(1099).name());
        assertEquals("白银", service.rankInfo(1100).name());
        assertEquals("黄金", service.rankInfo(1250).name());
        assertEquals("宗师", service.rankInfo(1900).name());
    }

    @Test
    void duelHistoryKeepsNewestEightAndSanitizesFormatting() {
        ProgressionService service = new ProgressionService(null);
        Profile profile = new Profile(UUID.randomUUID(), "Tester");
        for (int i = 0; i < 10; i++) {
            service.appendHistory(profile, i == 0 ? "<red>Bad|Name;X" : "Opponent" + i,
                    i % 2 == 0, i + 1);
        }

        var history = ProgressionService.parseHistory(
                profile.setting("progress.duel-history", ""));
        assertEquals(8, history.size());
        assertEquals("Opponent9", history.getFirst().opponent());
        assertTrue(profile.setting("progress.duel-history", "").indexOf('<') < 0);
    }

    @Test
    void seasonRewardScalesWithRank() {
        assertEquals(100L, ProgressionService.seasonRewardCoins("青铜"));
        assertEquals(550L, ProgressionService.seasonRewardCoins("铂金"));
        assertEquals(2000L, ProgressionService.seasonRewardCoins("宗师"));
    }

    @Test
    void dailyRewardScalesAndClampsAtSevenDays() {
        assertEquals(60L, ProgressionService.dailyCoins(1));
        assertEquals(180L, ProgressionService.dailyCoins(7));
        assertEquals(180L, ProgressionService.dailyCoins(99));
        assertEquals(30L, ProgressionService.dailyExp(1));
        assertEquals(90L, ProgressionService.dailyExp(7));
    }
}
