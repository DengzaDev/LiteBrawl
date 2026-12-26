package com.litebrawl.extensions.fullbag;

import com.litebrawl.extension.ExtensionManifest;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtensionResourcesTest {

    @Test
    void manifestMatchesMainClassAndApiVersion() throws Exception {
        ExtensionManifest manifest = ExtensionManifest.parse(Files.readString(
                Path.of("src/main/resources/litebrawl-extension.yml")));

        assertEquals("full-inventory-respawn", manifest.id());
        assertEquals("1.3.0", manifest.version());
        assertEquals(1, manifest.api());
        assertEquals(FullInventoryRespawnExtension.class.getName(), manifest.main());
    }

    @Test
    void defaultConfigEnablesPlayerControlledAutoBuyAndImmediateRespawn() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                Path.of("src/main/resources/config.yml").toFile());

        assertTrue(config.getBoolean("immediate-respawn.enabled"));
        assertTrue(config.getBoolean("auto-buy.enabled"));
        assertTrue(config.getBoolean("auto-buy.players-enabled-by-default"));
        assertTrue(config.getBoolean("auto-buy.show-in-personal-gui"));
        assertEquals("after-death", config.getString("auto-buy.timing"));
        assertTrue(config.getBoolean("room-tools.enabled"));
        assertEquals(10, config.getInt("room-tools.countdown-max-seconds"));
        assertEquals(false, config.getBoolean("auto-buy.require-full-balance"));
        assertEquals(java.util.List.of("golden_apple", "healing"),
                config.getStringList("auto-buy.items"));
        assertTrue(config.getBoolean("editor.show-in-personal-gui"));
        assertEquals(5, config.getInt("config-version"));
        assertEquals(0, config.getInt("auto-buy.delay-ticks"));
        assertEquals(35, config.getInt("editor.button-slot"));
        assertEquals(36, config.getInt("auto-buy.button-slot"));
    }

    @Test
    void legacySlotsMoveAwayFromPrivateRoomButton() {
        assertEquals(35, FullInventoryRespawnExtension.migrateFullBagSlot(33));
        assertEquals(36, FullInventoryRespawnExtension.migrateAutoBuySlot(35));
        assertEquals(40, FullInventoryRespawnExtension.migrateFullBagSlot(40));
        assertEquals(41, FullInventoryRespawnExtension.migrateAutoBuySlot(41));
    }

    @Test
    void oldEmptyAutoBuyListGetsUsableDefaults() {
        assertTrue(FullInventoryRespawnExtension.needsDefaultAutoBuyItems(
                2, true, java.util.List.of()));
        assertEquals(false, FullInventoryRespawnExtension.needsDefaultAutoBuyItems(
                3, true, java.util.List.of()));
        assertEquals(false, FullInventoryRespawnExtension.needsDefaultAutoBuyItems(
                2, false, java.util.List.of()));
        assertEquals(false, FullInventoryRespawnExtension.needsDefaultAutoBuyItems(
                2, true, java.util.List.of("golden_apple")));
    }
}
