package com.litebrawl.bot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BotKindTest {

    @Test
    void archerRollComesFirstAndZombieRemainderUsesMasterPercent() {
        assertEquals(BotKind.ARCHER_SKELETON, BotService.chooseKind(30, 50, 0));
        assertEquals(BotKind.ARCHER_SKELETON, BotService.chooseKind(30, 50, 29));
        assertEquals(BotKind.MASTER_ZOMBIE, BotService.chooseKind(30, 50, 30));
        assertEquals(BotKind.MASTER_ZOMBIE, BotService.chooseKind(30, 50, 64));
        assertEquals(BotKind.NOVICE_ZOMBIE, BotService.chooseKind(30, 50, 65));
        assertEquals(BotKind.NOVICE_ZOMBIE, BotService.chooseKind(30, 50, 99));
    }

    @Test
    void percentagesAreClampedAndSupportPureArchetypes() {
        assertEquals(BotKind.MASTER_ZOMBIE, BotService.chooseKind(0, 100, 0));
        assertEquals(BotKind.MASTER_ZOMBIE, BotService.chooseKind(0, 100, 99));
        assertEquals(BotKind.ARCHER_SKELETON, BotService.chooseKind(150, 50, 99));
        assertEquals(BotKind.NOVICE_ZOMBIE, BotService.chooseKind(-10, 0, 0));
    }

    @Test
    void mapSwitchPreservesBotsAndRecoversAutoCountWhenSnapshotWasZero() {
        assertEquals(4, BotService.wantedBotsAfterSwitch(4, false, 6, 3, 8));
        assertEquals(6, BotService.wantedBotsAfterSwitch(0, true, 6, 3, 2));
        assertEquals(0, BotService.wantedBotsAfterSwitch(0, true, 6, 3, 3));
        assertEquals(0, BotService.wantedBotsAfterSwitch(0, false, 6, 3, 2));
        assertEquals(1, BotService.roomBotCount(0));
        assertEquals(4, BotService.roomBotCount(4));
        assertEquals(16, BotService.roomBotCount(99));
    }
}
