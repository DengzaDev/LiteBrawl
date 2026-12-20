package com.litebrawl.config;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RoomMessageConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void privateRoomMessagesAreIsolatedByDefault() throws Exception {
        Map<String, Object> root;
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/config.yml"))) {
            root = new Yaml().load(reader);
        }
        Map<String, Object> privateRoom = (Map<String, Object>) root.get("private-room");
        assertEquals(true, privateRoom.get("isolate-messages"));
    }
}
