package com.litebrawl.scoreboard;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SidebarTemplateTest {

    @Test
    void legacyDefaultLevelLineGetsRemainingExperienceHint() {
        String migrated = ScoreboardService.upgradeTemplate(
                "<gray>等级 <yellow>Lv.%level%</yellow> <dark_gray>(%exp% exp)</dark_gray></gray>");
        assertTrue(migrated.contains("%exp_left%"));
        assertTrue(migrated.contains("升级还差"));
    }

    @Test
    void customTemplateIsNotModified() {
        String custom = "<gray>我的等级 %level%</gray>";
        assertEquals(custom, ScoreboardService.upgradeTemplate(custom));
    }
}
