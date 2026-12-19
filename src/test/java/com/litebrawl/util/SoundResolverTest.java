package com.litebrawl.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置音效同时兼容旧枚举名、原版资源路径和带命名空间的写法。 */
class SoundResolverTest {

    @Test
    @DisplayName("三种音效写法都会生成统一候选键")
    void normalizesSupportedSoundFormats() {
        for (String raw : new String[]{
                "ENTITY_PLAYER_LEVELUP",
                "entity.player.levelup",
                "minecraft:entity.player.levelup"
        }) {
            assertTrue(SoundResolver.candidateKeys(raw).contains("entity_player_levelup"),
                    () -> "缺少统一候选键: " + raw);
        }
    }

    @Test
    @DisplayName("空输入不会查询服务端音效注册表")
    void blankInputReturnsNull() {
        assertNull(SoundResolver.resolve(null));
        assertNull(SoundResolver.resolve("   "));
    }
}
