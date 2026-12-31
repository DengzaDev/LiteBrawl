package com.litebrawl.web;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class LinkCodesTest {
    private final LinkCodes codes = new LinkCodes();
    private final UUID player = UUID.randomUUID();

    @Test
    void reissueRevokesPreviousCodeAndRedemptionIsSingleUse() {
        String old = codes.issue(player, 0);
        String fresh = codes.issue(player, 1);
        assertNotEquals(old, fresh);
        assertTrue(fresh.matches("[0-9]{6}"));
        assertNull(codes.redeem("local", old, 2).player());
        assertEquals(player, codes.redeem("local", fresh, 2).player());
        assertNull(codes.redeem("local", fresh, 2).player());
    }

    @Test
    void expiryIsEnforcedWithoutPurge() {
        String code = codes.issue(player, 0);
        assertNull(codes.redeem("local", code, 300_000).player());
        codes.issue(player, 1);
        assertEquals(0, codes.purge(300_000));
        assertEquals(1, codes.purge(300_001));
    }

    @Test
    void concurrentFailuresShareOneWindow() throws Exception {
        try (var pool = Executors.newFixedThreadPool(8)) {
            var results = IntStream.range(0, 32)
                    .mapToObj(i -> pool.submit(() -> codes.redeem("local", "", 0)))
                    .toList();
            int allowed = 0;
            for (Future<LinkCodes.Result> result : results) {
                if (!result.get().limited()) {
                    allowed++;
                }
            }
            assertEquals(10, allowed);
        }
        String code = codes.issue(player, 10);
        assertTrue(codes.redeem("local", code, 11).limited());
        assertFalse(codes.redeem("other", "", 11).limited());
        assertEquals(player, codes.redeem("local", code, 300_000).player());
    }
}
