package com.litebrawl.hotfix;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseHotfixTemplateTest {

    @Test
    void releaseHotfixTemplateIsPackagedAndSafe() {
        YamlConfiguration manifest = YamlConfiguration.loadConfiguration(
                Path.of("tools/hotfix-src/hotfix.yml").toFile());
        assertEquals("example-balance", manifest.getString("id"));
        assertEquals(2, manifest.getInt("api"));
        assertTrue(manifest.getBoolean("enabled"));
        assertFalse(manifest.isConfigurationSection("rules"));
        assertFalse(manifest.getStringList("actions").isEmpty());
        assertTrue(java.nio.file.Files.isRegularFile(
                Path.of("tools/hotfix-src/README.txt")));
    }
}
