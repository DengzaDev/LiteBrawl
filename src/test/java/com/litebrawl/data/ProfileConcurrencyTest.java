package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 异步保存与主线程修改并发时的安全性。 */
class ProfileConcurrencyTest {

    @Test
    @DisplayName("主线程改数据 + 保存线程取快照，不会抛 ConcurrentModificationException")
    void snapshotWhileMutating() throws Exception {
        Profile profile = new Profile(UUID.randomUUID(), "并发测试");
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicInteger round = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = pool.submit(() -> {
                while (!stop.get()) {
                    int n = round.incrementAndGet();
                    profile.addCoins(1);
                    profile.addExperience(2);
                    profile.addKills(1);
                    profile.addCosmetic("c" + (n % 5));
                    profile.equipCosmetic("TITLE", "t" + (n % 3));
                    profile.setSetting("layout", "l" + (n % 4));
                }
            });

            // 保存线程：反复取快照（等价于 SqlStorage.save 的行为）
            assertDoesNotThrow(() -> {
                for (int i = 0; i < 3000; i++) {
                    Profile.Snapshot snap = profile.snapshot();
                    assertNotNull(snap.cosmetics);
                    assertNotNull(snap.settings);
                    assertTrue(snap.coins >= 0);
                }
            });
            stop.set(true);
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            stop.set(true);
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("快照是独立副本：之后修改不会影响已取得的快照")
    void snapshotIsImmutable() {
        Profile profile = new Profile(UUID.randomUUID(), "快照");
        profile.addCoins(100);
        Profile.Snapshot snap = profile.snapshot();

        profile.addCoins(50);
        assertEquals(100L, snap.coins, "快照里的金币应停在取快照那一刻");
        assertEquals(150L, profile.getCoins());
    }

    @Test
    @DisplayName("保存期间又有修改时，不能清掉脏标记（否则那次改动会丢）")
    void markSavedRespectsRevision() {
        Profile profile = new Profile(UUID.randomUUID(), "版本");
        profile.addCoins(1);

        Profile.Snapshot snap = profile.snapshot();
        profile.addCoins(1);          // 模拟保存过程中主线程又加钱
        profile.markSaved(snap.revision);
        assertTrue(profile.isDirty(), "有新修改，必须保持脏标记");

        Profile.Snapshot again = profile.snapshot();
        profile.markSaved(again.revision);
        assertFalse(profile.isDirty(), "没有再改动，才可以清脏标记");
    }

    @Test
    @DisplayName("ownedCosmetics() 返回副本，外部改动不影响内部")
    void ownedCosmeticsIsCopy() {
        Profile profile = new Profile(UUID.randomUUID(), "副本");
        profile.addCosmetic("kill_blood");

        var copy = profile.ownedCosmetics();
        copy.clear();

        assertTrue(profile.ownsCosmetic("kill_blood"), "清空副本不应影响真实数据");
    }
}
