package com.litebrawl.map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MapWorldTest {
    @Test
    void requiresExistingWorldMetadata(@TempDir Path root) throws IOException {
        assertFalse(MapService.existingWorld(root, "arena-1"));
        Path arena = Files.createDirectory(root.resolve("arena-1"));
        assertFalse(MapService.existingWorld(root, "arena-1"));
        Path metadata = Files.createFile(arena.resolve("level.dat"));
        assertFalse(MapService.existingWorld(root, "arena-1"));
        Files.writeString(metadata, "data");
        assertTrue(MapService.existingWorld(root, "arena-1"));
    }

    @Test
    void onlyAcceptsSingleMapDirectory(@TempDir Path root) throws IOException {
        Path child = Files.createDirectory(root.resolve("world"));
        Files.writeString(child.resolve("level.dat"), "data");
        assertFalse(MapService.existingWorld(root, "./world"));
        assertFalse(MapService.existingWorld(root, "world/../world"));
        assertFalse(MapService.existingWorld(root, child.toString()));
        assertFalse(MapService.existingWorld(root, null));
    }
}
