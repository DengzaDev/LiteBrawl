package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R4：观战 / 自动再进场只认「死在战场上」。
 *
 * <p>大厅就建在地图世界里，所以只看「是不是地图世界」是不够的：
 * 大厅里 /kill 会被切成观战并锁 30 秒（开了 respawn.auto 还会被直接送进战场）。</p>
 */
class BattleDeathRulesTest {

    @Test
    @DisplayName("R4：在战场上、且在地图世界里：算战场死亡")
    void battleDeathQualifies() {
        assertTrue(BattleDeathRules.diedInBattle(true, true));
    }

    @Test
    @DisplayName("R4：在大厅里死亡（在地图世界但不在战场）：不算战场死亡")
    void lobbyDeathDoesNotQualify() {
        assertFalse(BattleDeathRules.diedInBattle(false, true),
                "大厅就在地图世界里，只看地图世界会误判");
    }

    @Test
    @DisplayName("R4：不在地图世界：不算战场死亡")
    void otherWorldDoesNotQualify() {
        assertFalse(BattleDeathRules.diedInBattle(true, false));
        assertFalse(BattleDeathRules.diedInBattle(false, false));
    }
}
