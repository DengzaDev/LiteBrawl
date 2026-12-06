package com.litebrawl.shop;

import com.litebrawl.data.Profile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N13：待发放必须是「先落库成功、再发放」。
 *
 * <p>原状是 {@code drainPendingItems()} → {@code saveAsync}（只是排队）→ 立刻 decode 发放；
 * 异步落库前进程被杀就重复发放，库不可写时每一局都重复发。</p>
 */
class PendingDeliveryTest {

    private static Profile withItems(String... items) {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        profile.markHydrated();
        for (String item : items) {
            profile.addPendingItem(item);
        }
        return profile;
    }

    @Test
    @DisplayName("落库成功：物品可以发放，队列已清空，且落库发生在交付之前")
    void successDeliversAfterSave() {
        Profile profile = withItems("apple|APPLE|3|-|0|0");
        AtomicInteger calls = new AtomicInteger();
        StringBuilder seenAtSave = new StringBuilder();

        PendingDelivery.Outcome outcome = PendingDelivery.take(profile, p -> {
            calls.incrementAndGet();
            // 落库这一刻看到的内容必须是"已清空"的那一版，否则发完崩服会重复发
            seenAtSave.append(p.pendingItems().isEmpty() ? "empty" : "not-empty");
            return true;
        });

        assertFalse(outcome.saveFailed());
        assertEquals(List.of("apple|APPLE|3|-|0|0"), outcome.items());
        assertEquals(1, calls.get(), "必须真的落了一次库");
        assertEquals("empty", seenAtSave.toString(), "落库写的应该是清空后的队列");
        assertTrue(profile.pendingItems().isEmpty());
    }

    @Test
    @DisplayName("落库失败：一件都不发，队列原样放回")
    void failureRestoresQueue() {
        Profile profile = withItems("apple|APPLE|3|-|0|0", "speed|POTION|1|speed|200|1");

        PendingDelivery.Outcome outcome = PendingDelivery.take(profile, p -> false);

        assertTrue(outcome.saveFailed());
        assertTrue(outcome.items().isEmpty(), "落库失败还发东西，就是每局重复发");
        assertEquals(List.of("apple|APPLE|3|-|0|0", "speed|POTION|1|speed|200|1"), profile.pendingItems(),
                "队列必须原样放回，不能丢件也不能清空");
    }

    @Test
    @DisplayName("空队列：不触发落库，也不算失败")
    void emptyQueueDoesNotSave() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        profile.markHydrated();
        AtomicInteger calls = new AtomicInteger();

        PendingDelivery.Outcome outcome = PendingDelivery.take(profile, p -> {
            calls.incrementAndGet();
            return true;
        });

        assertFalse(outcome.saveFailed());
        assertTrue(outcome.items().isEmpty());
        assertEquals(0, calls.get(), "没东西可发时不该白写一次库");
    }

    @Test
    @DisplayName("落库失败后再成功：第二次能正常发放且不重复")
    void retryAfterFailureDeliversOnce() {
        Profile profile = withItems("apple|APPLE|3|-|0|0");
        AtomicInteger failures = new AtomicInteger(1);

        PendingDelivery.Outcome first = PendingDelivery.take(profile, p -> failures.getAndDecrement() <= 0);
        assertTrue(first.saveFailed());
        assertEquals(1, profile.pendingItems().size());

        PendingDelivery.Outcome second = PendingDelivery.take(profile, p -> true);
        assertFalse(second.saveFailed());
        assertEquals(List.of("apple|APPLE|3|-|0|0"), second.items());
        assertTrue(profile.pendingItems().isEmpty(), "成功那一次必须把队列清干净");

        PendingDelivery.Outcome third = PendingDelivery.take(profile, p -> true);
        assertTrue(third.items().isEmpty(), "已经发过的不可能再发第二次");
    }

    @Test
    @DisplayName("R3：批次号与队列在同一次落库里写进去；落库失败时批次号一起回滚")
    void batchIsRecordedWithTheQueue() {
        Profile profile = withItems("apple|APPLE|3|-|0|0");
        long batch = profile.nextDeliveryBatch();
        StringBuilder seenAtSave = new StringBuilder();

        PendingDelivery.Outcome outcome = PendingDelivery.takeWithBatch(profile, batch, p -> {
            // 落库这一刻：队列已清空、批次号已登记，两者必须同时可见
            seenAtSave.append(p.pendingItems().isEmpty() ? "empty" : "not-empty");
            seenAtSave.append('/').append(p.deliveredBatch());
            return true;
        });

        assertFalse(outcome.saveFailed());
        assertEquals("empty/" + batch, seenAtSave.toString(),
                "批次号必须与清空后的队列写在同一次落库里");
        assertEquals(batch, profile.deliveredBatch());
        assertTrue(profile.isCurrentBatch(batch), "刚发的这一批就是当前批次");
    }

    @Test
    @DisplayName("R3：落库失败时批次号回滚，下一批重新分配更大的号")
    void failedBatchIsRolledBack() {
        Profile profile = withItems("apple|APPLE|3|-|0|0");
        long batch = profile.nextDeliveryBatch();

        PendingDelivery.Outcome outcome = PendingDelivery.takeWithBatch(profile, batch, p -> false);

        assertTrue(outcome.saveFailed());
        assertEquals(0L, profile.deliveredBatch(), "没发成的批次不能算已发放");
        assertFalse(profile.isCurrentBatch(batch));
        assertEquals(1, profile.pendingItems().size(), "队列要放回去");

        long next = profile.nextDeliveryBatch();
        assertTrue(next > batch, "批次号必须单调递增");
    }

    @Test
    @DisplayName("R3：更晚的批次提交后，先前那一批被判定为过期（重复批次直接丢弃）")
    void olderBatchIsDroppedAfterNewerOne() {
        Profile profile = withItems("apple|APPLE|3|-|0|0");
        long first = profile.nextDeliveryBatch();
        PendingDelivery.takeWithBatch(profile, first, p -> true);
        assertTrue(profile.isCurrentBatch(first));

        long second = profile.nextDeliveryBatch();
        profile.setDeliveredBatch(second);

        assertFalse(profile.isCurrentBatch(first), "旧批次必须被丢弃，不能再发一遍");
        assertTrue(profile.isCurrentBatch(second));
    }
}
