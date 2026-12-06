package com.litebrawl.data;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 语言偏好的持久化：/lb lang 的选择存在 Profile 的 settings 列里，
 * 重启、换服都还在；这条路径不能依赖服务端运行时。
 */
class LanguagePreferencePersistenceTest {

    @Test
    void chosenLanguageSurvivesSerialization() {
        UUID id = UUID.randomUUID();
        Profile profile = new Profile(id, "Alice");
        profile.setSetting("lang", "en_US");

        // 模拟「存库 → 重启 → 读库」：只走文本序列化这一段
        String stored = profile.serializeSettings();

        Profile reloaded = new Profile(id, "Alice");
        reloaded.loadSettings(stored);

        assertEquals("en_US", reloaded.setting("lang", null));
    }

    @Test
    void languageCoexistsWithOtherPlayerSettings() {
        UUID id = UUID.randomUUID();
        Profile profile = new Profile(id, "Bob");
        profile.setSetting("sidebar", "false");
        profile.setSetting("lang", "zh_CN");
        profile.setSetting("layout", "pvp");
        profile.setSetting("layout-sword", "3");

        Profile reloaded = new Profile(id, "Bob");
        reloaded.loadSettings(profile.serializeSettings());

        assertEquals("zh_CN", reloaded.setting("lang", null));
        assertEquals("false", reloaded.setting("sidebar", null));
        assertEquals("pvp", reloaded.setting("layout", null));
        assertEquals("3", reloaded.setting("layout-sword", null));
    }

    @Test
    void playerWithoutLanguageSettingIsRecognisable() {
        Profile fresh = new Profile(UUID.randomUUID(), "New");
        // null = 没选过语言 → 首次进服按客户端语言自动选
        assertNull(fresh.setting("lang", null));
    }

    @Test
    void changingLanguageOverwritesTheOldChoice() {
        UUID id = UUID.randomUUID();
        Profile profile = new Profile(id, "Carol");
        profile.setSetting("lang", "zh_CN");
        profile.setSetting("lang", "en_US");

        Profile reloaded = new Profile(id, "Carol");
        reloaded.loadSettings(profile.serializeSettings());
        assertEquals("en_US", reloaded.setting("lang", null));
    }
}
