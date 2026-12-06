package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 已付费内容（商店待发放物品、箭袋扩容）的持久化往返。
 *
 * <p>D1 的核心回归：这两类状态原来只存在内存里，硬币却已经落库，
 * 服务器一重启玩家花钱买的东西就消失了。</p>
 */
class ProfilePurchasePersistenceTest {

    @Test
    @DisplayName("待发放物品：序列化到一列再读回来，内容与顺序都不变")
    void pendingItemsRoundTrip() {
        Profile profile = new Profile(UUID.randomUUID(), "测试玩家");
        profile.addPendingItem("apple|APPLE|3|-|0|0");
        profile.addPendingItem("speed|POTION|1|speed|200|1");

        String raw = profile.serializePendingItems();
        assertEquals("apple|APPLE|3|-|0|0;speed|POTION|1|speed|200|1", raw);

        Profile loaded = new Profile(profile.getUuid(), "测试玩家");
        loaded.loadPendingItems(raw);

        assertEquals(List.of("apple|APPLE|3|-|0|0", "speed|POTION|1|speed|200|1"), loaded.pendingItems());
    }

    @Test
    @DisplayName("待发放物品：取走一次就没了，再取为空")
    void drainPendingIsOneShot() {
        Profile profile = new Profile(UUID.randomUUID(), "测试玩家");
        profile.addPendingItem("apple|APPLE|3|-|0|0");

        assertEquals(1, profile.drainPendingItems().size());
        assertTrue(profile.pendingItems().isEmpty(), "发过一次就不能再发第二次");
        assertTrue(profile.drainPendingItems().isEmpty());
    }

    @Test
    @DisplayName("待发放物品：空列/脏数据不会炸")
    void pendingItemsToleratesEmptyColumns() {
        Profile profile = new Profile(UUID.randomUUID(), "测试玩家");
        profile.loadPendingItems("");
        assertTrue(profile.pendingItems().isEmpty());
        profile.loadPendingItems(null);
        assertTrue(profile.pendingItems().isEmpty());
        // 空段（;;）来自手改库或旧数据，必须被跳过而不是塞一个空字符串
        profile.loadPendingItems("a|STONE|1|-|0|0;;");
        assertEquals(1, profile.pendingItems().size());
    }

    @Test
    @DisplayName("箭袋扩容：写进去、读出来、快照里也带着")
    void quiverBonusRoundTrip() {
        Profile profile = new Profile(UUID.randomUUID(), "测试玩家");
        profile.setQuiverBonus(2);

        Profile loaded = new Profile(profile.getUuid(), "测试玩家");
        loaded.setQuiverBonus(2);
        assertEquals(2, loaded.quiverBonus());

        Profile.Snapshot snapshot = profile.snapshot();
        assertEquals(2, snapshot.quiverBonus);
    }

    @Test
    @DisplayName("扩容不会变成负数")
    void quiverBonusNeverNegative() {
        Profile profile = new Profile(UUID.randomUUID(), "测试玩家");
        profile.setQuiverBonus(-5);
        assertEquals(0, profile.quiverBonus());
    }

    @Test
    @DisplayName("载入：占位对象被灌入库里的真实数据，且标记为已载入")
    void hydrateFromFillsPlaceholder() {
        UUID uuid = UUID.randomUUID();
        // 主线程 get() 先建出来的占位对象：余额全 0、未载入
        Profile placeholder = new Profile(uuid, "测试玩家");
        assertFalse(placeholder.isHydrated());

        // 异步线程从库里读到的那份
        Profile stored = new Profile(uuid, "测试玩家");
        stored.setCoins(1200);
        stored.setExperience(340);
        stored.addCosmetic("title_slayer");
        stored.setQuiverBonus(1);
        stored.addPendingItem("apple|APPLE|3|-|0|0");
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertTrue(placeholder.isHydrated());
        assertEquals(1200, placeholder.getCoins());
        assertEquals(340, placeholder.getExperience());
        assertTrue(placeholder.ownsCosmetic("title_slayer"));
        assertEquals(1, placeholder.quiverBonus());
        assertEquals(List.of("apple|APPLE|3|-|0|0"), placeholder.pendingItems());
        assertFalse(placeholder.isDirty(), "刚和库同步完不该是脏的");
    }

    @Test
    @DisplayName("新玩家：库里没有这行时也要能入库（否则永远存不进去）")
    void newPlayerCanBeMarkedHydrated() {
        Profile profile = new Profile(UUID.randomUUID(), "新玩家");
        assertFalse(profile.isHydrated());
        profile.markHydrated();
        assertTrue(profile.isHydrated());
    }
}
