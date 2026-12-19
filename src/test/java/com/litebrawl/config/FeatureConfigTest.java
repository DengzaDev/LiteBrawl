package com.litebrawl.config;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FeatureConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void defaultFeatureSwitchesAreSafe() throws Exception {
        Map<String, Object> root;
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/features.yml"))) {
            root = new Yaml().load(reader);
        }
        Map<String, Object> features = (Map<String, Object>) root.get("features");
        assertEquals(false, features.get("permanent-quiver"));
        assertEquals(true, features.get("weapon-rename"));
        assertEquals(true, features.get("projectile-trails"));
        assertEquals(true, features.get("extensions-enabled"));
        assertEquals(true, features.get("extensions-load-on-start"));
    }
}
