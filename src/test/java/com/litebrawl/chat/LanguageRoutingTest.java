package com.litebrawl.chat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 客户端 locale 匹配 + 广播按人本地化 + 语言偏好持久化。 */
class LanguageRoutingTest {

    private static LangCatalog catalog() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", """
                meta:
                  name: "简体中文"
                  aliases: ["cn"]
                prefix: "[中] "
                msg:
                  death:
                    kill: "%killer% 击杀了 %victim%"
                """));
        catalog.put(LangFile.parse("en_US", """
                meta:
                  name: "English"
                prefix: "[EN] "
                msg:
                  death:
                    kill: "%killer% killed %victim%"
                """));
        catalog.setDefault("zh_CN");
        return catalog;
    }

    @Test
    void clientLocaleMapsToLanguageFile() {
        LangCatalog catalog = catalog();
        assertEquals("zh_CN", ClientLocale.match(catalog, "zh_cn"));
        assertEquals("zh_CN", ClientLocale.match(catalog, "zh-CN"));
        assertEquals("en_US", ClientLocale.match(catalog, "en_us"));
        // 英式英语没有独立文件：按语言部分落到 en_US，而不是掉回中文
        assertEquals("en_US", ClientLocale.match(catalog, "en_gb"));
        // 完全没见过的语言 → null，调用方落回服务器默认
        assertNull(ClientLocale.match(catalog, "ja_jp"));
        assertNull(ClientLocale.match(catalog, ""));
        assertNull(ClientLocale.match(catalog, null));
    }

    @Test
    void broadcastIsRenderedPerRecipientLanguage() {
        LangCatalog catalog = catalog();
        Map<String, String> recipients = new LinkedHashMap<>();
        recipients.put("Alice", "zh_CN");
        recipients.put("Bob", "en_US");
        recipients.put("Carol", "ja_JP");

        Map<String, String> rendered = MessageService.renderPerRecipient(catalog, recipients,
                "msg.death.kill", "killer", "Zed", "victim", "%victim%");

        // 占位符替换在两门语言里都生效
        assertEquals("Zed 击杀了 %victim%", rendered.get("Alice"));
        assertEquals("Zed killed %victim%", rendered.get("Bob"));
        // 未知语言的人拿到服务器默认语言那一条，不会看到键名或空白
        assertEquals("Zed 击杀了 %victim%", rendered.get("Carol"));
    }

    @Test
    void broadcastKeepsOneEntryPerRecipient() {
        LangCatalog catalog = catalog();
        Map<String, String> recipients = new LinkedHashMap<>();
        recipients.put("A", "zh_CN");
        recipients.put("B", "zh_CN");
        Map<String, String> rendered = MessageService.renderPerRecipient(catalog, recipients, "prefix");
        assertEquals(2, rendered.size());
        assertEquals("[中] ", rendered.get("A"));
        assertEquals("[中] ", rendered.get("B"));
    }

    @Test
    void missingLanguageFileFallsBackWithoutLosingTheMessage() {
        LangCatalog catalog = catalog();
        Map<String, String> recipients = new LinkedHashMap<>();
        recipients.put("Ghost", "de_DE");
        Map<String, String> rendered = MessageService.renderPerRecipient(catalog, recipients, "prefix");
        assertEquals("[中] ", rendered.get("Ghost"));
    }

    /**
     * 分流策略的第二半：全息榜与 NPC 名**固定用服务器默认语言**，不按玩家切。
     *
     * <p>它们是一份实体/一块牌子，按人切要拆成每玩家一份，成本不划算。
     * {@code MessageService.server(...)} 走的就是这条路径——取的是 defaultCode，
     * 与收件人的语言无关。</p>
     */
    @Test
    void serverDefaultRoutingIgnoresThePlayerLanguage() {
        LangCatalog catalog = catalog();
        // 模拟一个玩家选了英文，但服务端默认是中文
        assertEquals("[EN] ", catalog.text("en_US", "prefix"));

        // 取服务器默认语言那一份（= 全息榜 / NPC 名走的路径）
        assertEquals("[中] ", catalog.text(catalog.defaultCode(), "prefix"));
        assertEquals("%killer% 击杀了 %victim%",
                catalog.text(catalog.defaultCode(), "msg.death.kill"));
        // 英文玩家的那条仍然是英文——只是这条路径不取它
        assertEquals("[EN] ", catalog.text("en_US", "prefix"));
    }

    /**
     * 服务器默认语言写错时不能崩，也不能让玩家看到满屏键名。
     */
    @Test
    void misconfiguredServerDefaultFallsBackToAnAvailableLanguage() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", "prefix: \"[中] \"\n"));
        catalog.put(LangFile.parse("en_US", "prefix: \"[EN] \"\n"));
        catalog.setDefault("de_DE");

        // 退回第一门可用语言，而不是保留一个不存在的 de_DE
        assertEquals("zh_CN", catalog.defaultCode());
        // 取值仍然正常，不会显示键名
        assertEquals("[中] ", catalog.text(catalog.defaultCode(), "prefix"));
    }
}
