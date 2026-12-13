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
}
