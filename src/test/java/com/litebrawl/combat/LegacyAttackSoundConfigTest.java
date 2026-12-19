package com.litebrawl.combat;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyAttackSoundConfigTest {

    @Test
    void legacyAttackSoundIsEnabledWithSafeGain() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                Path.of("src/main/resources/config.yml").toFile());
        assertTrue(config.getBoolean("combat.legacy-attack-sound"));
        assertEquals(0.65D, config.getDouble("combat.legacy-attack-sound-volume"));
        assertEquals(1.0D, config.getDouble("combat.legacy-attack-sound-pitch"));
    }
}
