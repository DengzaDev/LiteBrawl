package com.litebrawl.duel;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DuelQueueTest {
    private final DuelQueue queue = new DuelQueue();
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID c = UUID.randomUUID();
    private final UUID d = UUID.randomUUID();

    @Test
    void matchesExistingTicketsAsWindowWidensWithoutAnotherJoin() {
        queue.add(a, 0L, false);
        queue.add(b, 1_000L, false);
        var ratings = Map.of(a, 1000, b, 1330);
        assertNull(DuelQueue.find(queue.snapshot(), ratings, 9_999L));
        var pair = DuelQueue.find(queue.snapshot(), ratings, 10_000L);
        assertEquals(a, pair.first().player());
        assertEquals(b, pair.second().player());
        assertTrue(queue.claim(pair));
        assertFalse(queue.claim(pair));
        assertEquals(0, queue.size());
    }

    @Test
    void oldestGetsClosestThenEarliestTie() {
        queue.add(a, 0L, false);
        queue.add(b, 500L, false);
        queue.add(c, 1000L, false);
        queue.add(d, 1500L, false);
        var ratings = Map.of(a, 1000, b, 912, c, 970, d, 1030);
        var pair = DuelQueue.find(queue.snapshot(), ratings, 3_000L);
        assertEquals(a, pair.first().player());
        assertEquals(c, pair.second().player());
        assertTrue(queue.claim(pair));
        assertEquals(2, queue.size());
    }

    @Test
    void ignoresMissingOrIneligiblePlayersAndKeepsMaximumWindow() {
        queue.add(a, 0L, false);
        queue.add(b, 0L, false);
        queue.add(c, 0L, false);
        assertNull(DuelQueue.find(queue.snapshot(), Map.of(a, 0, b, 651), Long.MAX_VALUE));
        var pair = DuelQueue.find(queue.snapshot(), Map.of(b, 651, c, 652), 5_000L);
        assertEquals(b, pair.first().player());
        assertEquals(c, pair.second().player());
    }

    @Test
    void casualSkipsEloAndNeverMatchesRanked() {
        queue.add(a, 0L, false);
        queue.add(b, 1L, true);
        assertNull(DuelQueue.find(queue.snapshot(), Map.of(a, 1000, b, 1000), 60_000L));
        queue.add(c, 2L, true);
        var pair = DuelQueue.find(queue.snapshot(), Map.of(a, 1000, b, 1000, c, 2000), 3L);
        assertEquals(b, pair.first().player());
        assertEquals(c, pair.second().player());
    }

    @Test
    void oldClaimsCannotConsumeCancelledAndRejoinedTickets() {
        assertTrue(queue.add(a, 0L, false));
        assertFalse(queue.add(a, 1L, true));
        queue.add(b, 0L, false);
        var pair = DuelQueue.find(queue.snapshot(), Map.of(a, 1000, b, 1010), 0L);
        assertTrue(queue.remove(b));
        queue.add(b, 0L, false);
        assertFalse(queue.claim(pair));
        assertFalse(queue.discard(pair.second()));
        assertEquals(2, queue.size());
    }

    @Test
    void timeoutCanBeDisabledAndExpiresExactlyAtDeadline() {
        queue.add(a, 2000L, false);
        DuelQueue.Ticket ticket = queue.get(a);
        assertEquals(0, ticket.seconds(1000L));
        assertFalse(ticket.expired(181999L, 180));
        assertTrue(ticket.expired(182000L, 180));
        assertFalse(ticket.expired(999999L, 0));
        assertTrue(queue.discard(ticket));
        assertEquals(0, queue.size());
    }
}
