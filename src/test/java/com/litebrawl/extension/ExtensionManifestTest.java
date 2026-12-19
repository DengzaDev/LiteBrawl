package com.litebrawl.extension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtensionManifestTest {

    @Test
    void parsesValidManifest() {
        ExtensionManifest manifest = ExtensionManifest.parse("""
                id: example-tools
                name: Example Tools
                version: 2.1.0
                main: com.example.tools.ExampleExtension
                api: 1
                description: test extension
                authors: [ Alice, Bob ]
                """);

        assertEquals("example-tools", manifest.id());
        assertEquals("Example Tools", manifest.name());
        assertEquals("2.1.0", manifest.version());
        assertEquals("com.example.tools.ExampleExtension", manifest.main());
        assertEquals(List.of("Alice", "Bob"), manifest.authors());
    }

    @Test
    void rejectsUnsafeIdAndUnsupportedApi() {
        assertThrows(IllegalArgumentException.class, () -> ExtensionManifest.parse("""
                id: ../escape
                main: com.example.Example
                """));
        assertThrows(IllegalArgumentException.class, () -> ExtensionManifest.parse("""
                id: example
                main: com.example.Example
                api: 99
                """));
    }

    @Test
    void rejectsInvalidMainClass() {
        assertThrows(IllegalArgumentException.class, () -> ExtensionManifest.parse("""
                id: example
                main: com.example.Bad Name
                """));
    }

    @Test
    void sha256MatchesKnownVector(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("abc.txt");
        Files.writeString(file, "abc");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                ExtensionManager.sha256(file));
    }

    @Test
    void pluginYmlDeclaresExtensionPermission() {
        YamlConfiguration plugin = YamlConfiguration.loadConfiguration(
                Path.of("src/main/resources/plugin.yml").toFile());
        assertEquals("op", plugin.getString("permissions.litebrawl.extension.default"));
        assertTrue(plugin.contains("permissions.litebrawl.extension.description"));
    }

    @Test
    void rejectsTraversalJarNames() {
        assertTrue(ExtensionManager.isSafeJarName("example.jar"));
        assertFalse(ExtensionManager.isSafeJarName("../example.jar"));
        assertFalse(ExtensionManager.isSafeJarName("sub/example.jar"));
        assertFalse(ExtensionManager.isSafeJarName("C:example.jar"));
        assertFalse(ExtensionManager.isSafeJarName(null));
    }
}
