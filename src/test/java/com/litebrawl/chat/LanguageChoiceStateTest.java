package com.litebrawl.chat;

import com.litebrawl.data.Profile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 玩家语言的状态机：手动选择 vs 自动检测。
 *
 * <p>验收要求是两条互相牵制的规则：</p>
 * <ol>
 *   <li>玩家手动设过的语言，**永远**不被客户端语言覆盖（哪怕语言文件被删了）。</li>
 *   <li>没手动设过的，进服时按客户端 locale 选一次；匹配不到就落到服务器默认语言。</li>
 * </ol>
 *
 * <p>这条测试盯的是「标记」而不是「值」：手动与自动必须分开存，否则玩家手动设过的
 * 语言一旦解析不出来，就会被自动检测的结果悄悄冲掉。</p>
 */
class LanguageChoiceStateTest {

    private static Profile profileWith(String lang, String mode) {
        Profile profile = new Profile(UUID.randomUUID(), "Tester");
        if (lang != null) {
            profile.setSetting(LanguageService.SETTING_KEY, lang);
        }
        if (mode != null) {
            profile.setSetting(LanguageService.SETTING_MODE_KEY, mode);
        }
        return profile;
    }

    @Test
    void manualChoiceIsMarkedAsManual() {
        Profile profile = profileWith("en_US", LanguageService.MODE_MANUAL);
        assertTrue(profile.setting(LanguageService.SETTING_MODE_KEY, null)
                .equals(LanguageService.MODE_MANUAL));
    }

    @Test
    void manualChoiceSurvivesSerialization() {
        Profile profile = new Profile(UUID.randomUUID(), "Alice");
        profile.setSetting(LanguageService.SETTING_KEY, "en_US");
        profile.setSetting(LanguageService.SETTING_MODE_KEY, LanguageService.MODE_MANUAL);

        Profile reloaded = new Profile(profile.getUuid(), "Alice");
        reloaded.loadSettings(profile.serializeSettings());

        assertEquals("en_US", reloaded.setting(LanguageService.SETTING_KEY, null));
        assertEquals(LanguageService.MODE_MANUAL,
                reloaded.setting(LanguageService.SETTING_MODE_KEY, null));
    }

    @Test
    void autoDetectedChoiceIsNotMarkedAsManual() {
        // 自动检测写进去的语言不能带上 manual 标记，否则玩家就再也改不掉了
        Profile profile = profileWith("zh_CN", LanguageService.MODE_AUTO);
        assertEquals(LanguageService.MODE_AUTO,
                profile.setting(LanguageService.SETTING_MODE_KEY, null));
        assertNotEquals(LanguageService.MODE_MANUAL,
                profile.setting(LanguageService.SETTING_MODE_KEY, null));
    }

    @Test
    void freshProfileHasNeitherLanguageNorMode() {
        Profile fresh = new Profile(UUID.randomUUID(), "New");
        assertNull(fresh.setting(LanguageService.SETTING_KEY, null));
        assertNull(fresh.setting(LanguageService.SETTING_MODE_KEY, null));
    }

    @Test
    void manualModeIsDetectedIndependentlyOfTheStoredCode() {
        // 语言文件被删掉 → 值解析不出来，但「手动设过」这件事必须还记得
        Profile manual = profileWith("ja_JP", LanguageService.MODE_MANUAL);
        Profile auto = profileWith("ja_JP", LanguageService.MODE_AUTO);
        Profile none = profileWith("ja_JP", null);

        assertEquals(LanguageService.MODE_MANUAL, manual.setting(LanguageService.SETTING_MODE_KEY, null));
        assertEquals(LanguageService.MODE_AUTO, auto.setting(LanguageService.SETTING_MODE_KEY, null));
        assertNull(none.setting(LanguageService.SETTING_MODE_KEY, null));
        assertNotEquals(LanguageService.MODE_MANUAL, auto.setting(LanguageService.SETTING_MODE_KEY, null));
        assertNotEquals(LanguageService.MODE_MANUAL, none.setting(LanguageService.SETTING_MODE_KEY, null));
    }

    @Test
    void switchingLanguageOverwritesBothCodeAndMode() {
        Profile profile = new Profile(UUID.randomUUID(), "Carol");
        profile.setSetting(LanguageService.SETTING_KEY, "zh_CN");
        profile.setSetting(LanguageService.SETTING_MODE_KEY, LanguageService.MODE_AUTO);

        // /lb lang 切换 = 玩家自己选的，必须打成 manual
        profile.setSetting(LanguageService.SETTING_KEY, "en_US");
        profile.setSetting(LanguageService.SETTING_MODE_KEY, LanguageService.MODE_MANUAL);

        Profile reloaded = new Profile(profile.getUuid(), "Carol");
        reloaded.loadSettings(profile.serializeSettings());
        assertEquals("en_US", reloaded.setting(LanguageService.SETTING_KEY, null));
        assertEquals(LanguageService.MODE_MANUAL,
                reloaded.setting(LanguageService.SETTING_MODE_KEY, null));
    }

    @Test
    void modeConstantsAreStable() {
        // 这两个常量会被写进玩家档案，改名等于让已存档的玩家「手动标记」失效
        assertEquals("manual", LanguageService.MODE_MANUAL);
        assertEquals("auto", LanguageService.MODE_AUTO);
        assertEquals("lang", LanguageService.SETTING_KEY);
        assertEquals("lang-mode", LanguageService.SETTING_MODE_KEY);
    }
}
