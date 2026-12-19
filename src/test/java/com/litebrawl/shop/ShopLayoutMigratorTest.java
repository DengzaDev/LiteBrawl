package com.litebrawl.shop;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopLayoutMigratorTest {

    @Test
    @DisplayName("旧槽位会被重排，自定义商品保留空位并在冲突时自动避让")
    void migratesLegacySlotsAndKeepsCustomItems() throws Exception {
        String defaults = """
                shop:
                  layout-version: 2
                  rows: 3
                  items:
                    first:
                      slot: 1
                    second:
                      slot: 2
                """;
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("""
                shop:
                  layout-version: 2
                  rows: 6
                  items:
                    first:
                      page: 1
                      slot: 42
                    second:
                      slot: 1
                    custom_free:
                      slot: 17
                    custom_conflict:
                      slot: 1
                """);

        assertTrue(ShopLayoutMigrator.migrate(
                config,
                new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)),
                "shop",
                ShopLayoutMigrator.CURRENT_VERSION));

        assertEquals(3, config.getInt("shop.rows"));
        assertEquals(1, config.getInt("shop.items.first.slot"));
        assertFalse(config.contains("shop.items.first.page"));
        assertEquals(2, config.getInt("shop.items.second.slot"));
        assertEquals(17, config.getInt("shop.items.custom_free.slot"));
        assertEquals(0, config.getInt("shop.items.custom_conflict.slot"));
        assertEquals(2, config.getInt("shop.layout-version"));
    }
}
