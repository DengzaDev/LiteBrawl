package com.litebrawl.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformSchedulerTest {

    @Test
    void detectsPaperAndFoliaRuntimeNames() {
        assertFalse(PlatformScheduler.isFoliaRuntime(
                "io.papermc.paper.PaperPluginManagerImpl", "git-Paper-133 (MC: 1.21.1)"));
        assertTrue(PlatformScheduler.isFoliaRuntime(
                "io.papermc.paper.threadedregions.RegionizedServer", "Folia 1.21.1"));
        assertTrue(PlatformScheduler.isFoliaRuntime(
                "example.Server", "42-Folia (MC: 1.21.1)"));
    }
}
