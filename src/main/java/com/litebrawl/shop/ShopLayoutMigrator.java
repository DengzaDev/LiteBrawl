package com.litebrawl.shop;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** 将旧版分散的商店槽位一次性迁移到按页连续排列的新布局。 */
final class ShopLayoutMigrator {

    static final int CURRENT_VERSION = 2;
    private static final int MAX_PAGES = 65;

    private ShopLayoutMigrator() {
    }

    static boolean migrate(YamlConfiguration current, InputStream defaults,
                           String root, int targetVersion) throws IOException {
        if (current == null || defaults == null) {
            return false;
        }
        YamlConfiguration bundled;
        try (InputStreamReader reader = new InputStreamReader(defaults, StandardCharsets.UTF_8)) {
            bundled = YamlConfiguration.loadConfiguration(reader);
        }
        ConfigurationSection bundledItems =
                bundled.getConfigurationSection(root + ".items");
        ConfigurationSection items = current.getConfigurationSection(root + ".items");
        if (bundledItems == null || items == null) {
            return false;
        }

        int rows = clamp(bundled.getInt(root + ".rows", 3), 2, 6);
        int contentSize = (rows - 1) * 9;
        current.set(root + ".rows", rows);
        Set<Integer> occupied = new HashSet<>();

        // 先按内置布局占住官方商品槽位；已有配置中的自定义商品随后自动避让。
        for (String key : bundledItems.getKeys(false)) {
            ConfigurationSection bundledItem = bundledItems.getConfigurationSection(key);
            ConfigurationSection item = items.getConfigurationSection(key);
            if (bundledItem == null || item == null) {
                continue;
            }
            int page = clamp(bundledItem.getInt("page", 0), 0, MAX_PAGES - 1);
            int slot = clamp(bundledItem.getInt("slot", 0), 0, contentSize - 1);
            Placement placement = firstFree(occupied, page, slot, contentSize);
            if (placement == null) {
                continue;
            }
            setLocation(items, key, placement);
            occupied.add(index(placement, contentSize));
        }

        for (String key : new ArrayList<>(items.getKeys(false))) {
            if (bundledItems.contains(key)) {
                continue;
            }
            ConfigurationSection item = items.getConfigurationSection(key);
            if (item == null) {
                continue;
            }
            int page = item.getInt("page", 0);
            int slot = item.getInt("slot", 0);
            if (page >= 0 && page < MAX_PAGES && slot >= 0 && slot < contentSize) {
                Placement kept = new Placement(page, slot);
                if (occupied.add(index(kept, contentSize))) {
                    continue;
                }
            }
            Placement placement = nextFree(occupied, contentSize);
            if (placement == null) {
                continue;
            }
            setLocation(items, key, placement);
            occupied.add(index(placement, contentSize));
        }

        current.set(root + ".layout-version", targetVersion);
        return true;
    }

    private static void setLocation(ConfigurationSection items, String key, Placement placement) {
        if (placement.page() == 0) {
            items.set(key + ".page", null);
        } else {
            items.set(key + ".page", placement.page());
        }
        items.set(key + ".slot", placement.slot());
    }

    private static Placement firstFree(Set<Integer> occupied, int page, int slot,
                                       int contentSize) {
        int total = MAX_PAGES * contentSize;
        int start = index(new Placement(page, slot), contentSize);
        for (int i = start; i < total; i++) {
            if (!occupied.contains(i)) {
                return placementOf(i, contentSize);
            }
        }
        for (int i = 0; i < start; i++) {
            if (!occupied.contains(i)) {
                return placementOf(i, contentSize);
            }
        }
        return null;
    }

    private static Placement nextFree(Set<Integer> occupied, int contentSize) {
        int total = MAX_PAGES * contentSize;
        for (int i = 0; i < total; i++) {
            if (!occupied.contains(i)) {
                return placementOf(i, contentSize);
            }
        }
        return null;
    }

    private static int index(Placement placement, int contentSize) {
        return placement.page() * contentSize + placement.slot();
    }

    private static Placement placementOf(int index, int contentSize) {
        return new Placement(index / contentSize, index % contentSize);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private record Placement(int page, int slot) {
    }
}
