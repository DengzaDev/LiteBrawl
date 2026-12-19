package com.litebrawl.shop;

import org.bukkit.Particle;
import org.bukkit.Sound;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopCosmeticConfigTest {

    @Test
    @DisplayName("默认商店：槽位唯一，外观引用存在，特效名有效")
    @SuppressWarnings("unchecked")
    void defaultShopAndCosmeticsAreValid() throws Exception {
        Map<String, Object> root;
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/config.yml"))) {
            root = new Yaml().load(reader);
        }
        assertFalse(root.containsKey("shop"), "普通商店应位于 shop.yml");
        assertFalse(root.containsKey("cosmetics"), "外观定义应位于 cosmetics.yml");
        Map<String, Object> shopRoot;
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/shop.yml"))) {
            shopRoot = new Yaml().load(reader);
        }
        Map<String, Object> cosmeticShopRoot;
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/cosmetics-shop.yml"))) {
            cosmeticShopRoot = new Yaml().load(reader);
        }
        Map<String, Object> cosmeticsRoot;
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/cosmetics.yml"))) {
            cosmeticsRoot = new Yaml().load(reader);
        }

        Map<String, Object> shop = (Map<String, Object>) shopRoot.get("shop");
        Map<String, Object> items = (Map<String, Object>) shop.get("items");
        int rows = ((Number) shop.get("rows")).intValue();
        Map<String, Object> cosmeticShop = (Map<String, Object>) cosmeticShopRoot.get("cosmetics-shop");
        Map<String, Object> cosmeticItems = (Map<String, Object>) cosmeticShop.get("items");
        int cosmeticRows = ((Number) cosmeticShop.get("rows")).intValue();
        Map<String, Object> cosmetics = (Map<String, Object>)
                cosmeticsRoot.get("cosmetics");
        cosmetics = (Map<String, Object>) cosmetics.get("items");
        assertEquals(2, ((Number) shop.get("layout-version")).intValue());
        assertEquals(2, ((Number) cosmeticShop.get("layout-version")).intValue());
        assertEquals(3, rows);
        assertEquals(4, cosmeticRows);
        Set<String> shopSlots = new HashSet<>();
        Set<Integer> shopPages = new HashSet<>();
        for (Object value : items.values()) {
            Map<String, Object> item = (Map<String, Object>) value;
            int page = item.containsKey("page") ? ((Number) item.get("page")).intValue() : 0;
            int slot = ((Number) item.get("slot")).intValue();
            assertTrue(page >= 0, "商店页码不能为负数: " + page);
            assertTrue(slot >= 0 && slot < (rows - 1) * 9,
                    "商店槽位超出商品区: page=" + page + ", slot=" + slot);
            assertTrue(shopSlots.add(page + ":" + slot),
                    "商店槽位重复: page=" + page + ", slot=" + slot);
            shopPages.add(page);
            assertFalse("cosmetic".equals(item.get("special")),
                    "普通物品商店不应包含外观商品: " + item.get("cosmetic"));
            if (item.containsKey("particle")) {
                assertFalse(Particle.valueOf(String.valueOf(item.get("particle"))).getDataType() != Void.class);
            }
        }
        Set<String> cosmeticSlots = new HashSet<>();
        Set<Integer> cosmeticPages = new HashSet<>();
        Map<Integer, Integer> cosmeticPageCounts = new HashMap<>();
        for (Object value : cosmeticItems.values()) {
            Map<String, Object> item = (Map<String, Object>) value;
            int page = item.containsKey("page") ? ((Number) item.get("page")).intValue() : 0;
            int slot = ((Number) item.get("slot")).intValue();
            assertTrue(slot >= 0 && slot < (cosmeticRows - 1) * 9);
            assertTrue(cosmeticSlots.add(page + ":" + slot));
            assertTrue(cosmetics.containsKey(item.get("cosmetic")),
                    "特效商店引用了不存在的外观: " + item.get("cosmetic"));
            cosmeticPages.add(page);
            cosmeticPageCounts.merge(page, 1, Integer::sum);
        }

        for (Object value : cosmetics.values()) {
            Map<String, Object> cosmetic = (Map<String, Object>) value;
            if (cosmetic.containsKey("particle")) {
                Particle particle = Particle.valueOf(String.valueOf(cosmetic.get("particle")));
                assertEquals(Void.class, particle.getDataType(), "粒子需要额外数据: " + particle);
            }
            if (cosmetic.containsKey("sound")) {
                assertNotNull(Sound.valueOf(String.valueOf(cosmetic.get("sound"))));
            }
        }

        Map<String, Object> kit = (Map<String, Object>) root.get("kit");
        assertTrue(kit.containsKey("sword-name"));
        assertTrue(kit.containsKey("sword-lore"));
        assertTrue(kit.containsKey("bow-name"));
        assertTrue(kit.containsKey("bow-lore"));
        assertEquals(14, items.size());
        assertEquals(54, cosmeticItems.size());
        assertEquals(Set.of(0), shopPages);
        assertEquals(Set.of(0, 1), cosmeticPages);
        assertEquals(27, cosmeticPageCounts.get(0));
        assertEquals(27, cosmeticPageCounts.get(1));
        assertTrue(cosmetics.size() >= 46, "应包含新增粒子特效");
        assertEquals("weapon_rename",
                ((Map<String, Object>) items.get("weapon_rename")).get("special"));
        Map<String, Object> rename = (Map<String, Object>) root.get("weapon-rename");
        assertEquals(499, ((Number) rename.get("initial-cost")).intValue());
        assertEquals(99, ((Number) rename.get("change-cost")).intValue());
        assertEquals(2400, ((Map<String, Object>) items.get("swiftness")).get("duration"));
        assertEquals(600, ((Map<String, Object>) items.get("strength")).get("duration"));

        Map<String, Object> bots = (Map<String, Object>) root.get("bots");
        assertEquals(30, bots.get("archer-percent"));
        assertEquals(3.0, ((Number) bots.get("archer-damage")).doubleValue());
        Map<String, Object> archerReward =
                (Map<String, Object>) ((Map<String, Object>) bots.get("reward")).get("archer");
        assertEquals(2, archerReward.get("coins"));
        assertEquals(2, archerReward.get("exp"));
    }
}
