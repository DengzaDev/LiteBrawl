package com.litebrawl.npc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * NPC id 生成。
 *
 * <p>审计 D5：原来用 {@code npcs.size() + 1}，建两个、删一个、再建一个会复用已有 id，
 * {@code npcs.put} 直接覆盖旧 NPC 的位置，存档里丢一条记录。</p>
 */
class NpcIdTest {

    @Test
    @DisplayName("按最大序号递增，不复用被删掉的 id")
    void neverReusesDeletedId() {
        Set<String> ids = new HashSet<>();
        // 建 shop_1、shop_2
        NpcService.GeneratedId first = NpcService.nextId("shop", 0, ids::contains);
        assertEquals("shop_1", first.id());
        ids.add(first.id());
        NpcService.GeneratedId second = NpcService.nextId("shop", first.seq(), ids::contains);
        assertEquals("shop_2", second.id());
        ids.add(second.id());

        // 删掉 shop_1（不减少序号），再建一个：必须是 shop_3，不能是 shop_2
        ids.remove("shop_1");
        NpcService.GeneratedId third = NpcService.nextId("shop", second.seq(), ids::contains);
        assertEquals("shop_3", third.id());
        assertFalse(ids.contains(third.id()));
    }

    @Test
    @DisplayName("序号被占用时继续往后找")
    void skipsTakenIds() {
        Set<String> ids = Set.of("shop_1", "shop_2", "shop_3");
        NpcService.GeneratedId generated = NpcService.nextId("shop", 1, ids::contains);
        assertEquals("shop_4", generated.id());
        assertEquals(4, generated.seq());
    }

    @Test
    @DisplayName("不同 NPC 类型互不影响")
    void differentPrefixesAreIndependent() {
        Set<String> ids = new HashSet<>();
        NpcService.GeneratedId shop = NpcService.nextId("shop", 0, ids::contains);
        NpcService.GeneratedId cosmetic = NpcService.nextId("cosmetic", 0, ids::contains);
        assertEquals("shop_1", shop.id());
        assertEquals("cosmetic_1", cosmetic.id());
    }

    @Test
    @DisplayName("重启后从已有 id 的最大后缀接着排")
    void trailingNumberParsesExistingIds() {
        assertEquals(3, NpcService.trailingNumber("shop_3"));
        assertEquals(12, NpcService.trailingNumber("cosmetic_12"));
        assertEquals(0, NpcService.trailingNumber("shop"));
        assertEquals(0, NpcService.trailingNumber("shop_"));
        assertEquals(0, NpcService.trailingNumber("shop_abc"));
        assertEquals(0, NpcService.trailingNumber(null));
    }

    @Test
    @DisplayName("脏 id（shop_abc）不会让序号卡住")
    void dirtyIdsDoNotBreakSequence() {
        Set<String> ids = Set.of("shop_abc", "shop_1");
        NpcService.GeneratedId generated = NpcService.nextId("shop", 1, ids::contains);
        assertEquals("shop_2", generated.id());
    }
}
