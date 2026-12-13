package com.litebrawl.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigMergerTest {

    @TempDir
    Path temp;

    @Test
    void addsOnlyMissingKeysAndPreservesUserValuesAndComments() throws Exception {
        Path file = temp.resolve("config.yml");
        Files.writeString(file, """
                # keep this comment
                web:
                  enabled: true
                  bind: 127.0.0.1
                  token: keep-me
                shop:
                  items:
                    old:
                      price: 9
                """, StandardCharsets.UTF_8);
        String defaults = """
                web:
                  enabled: false
                  bind: 0.0.0.0
                  port: 8787
                  allowed-hosts: []
                shop:
                  items:
                    old:
                      price: 1
                    new:
                      price: 5
                """;

        YamlConfiguration current = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigMerger.Result result = ConfigMerger.mergeMissing(
                file.toFile(),
                new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)),
                current);

        assertEquals(3, result.added());
        assertTrue(Files.exists(result.backup()));
        String merged = Files.readString(file);
        assertTrue(merged.contains("# keep this comment"));
        assertTrue(merged.contains("bind: 127.0.0.1"));
        assertTrue(merged.contains("token: keep-me"));
        assertTrue(merged.contains("price: 9"));
        assertTrue(merged.contains("port: 8787"));
        assertTrue(merged.contains("allowed-hosts: []"));
        assertTrue(merged.contains("new:"));

        YamlConfiguration loaded = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals("127.0.0.1", loaded.getString("web.bind"));
        assertEquals("keep-me", loaded.getString("web.token"));
        assertEquals(8787, loaded.getInt("web.port"));
        assertEquals(9, loaded.getInt("shop.items.old.price"));
        assertEquals(5, loaded.getInt("shop.items.new.price"));
    }

    @Test
    void secondMergeIsNoOp() throws Exception {
        Path file = temp.resolve("messages.yml");
        Files.writeString(file, "kill: old\n", StandardCharsets.UTF_8);
        String defaults = "kill: default\ndeath: default\n";

        YamlConfiguration first = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(1, ConfigMerger.mergeMissing(
                file.toFile(),
                new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)),
                first).added());

        YamlConfiguration second = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(0, ConfigMerger.mergeMissing(
                file.toFile(),
                new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)),
                second).added());
    }
}
