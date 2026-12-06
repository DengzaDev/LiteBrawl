package com.litebrawl.chat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 语言目录：解析、回退链、坏文件处理。不启动 Bukkit 服务端。 */
class LangCatalogTest {

    private static LangCatalog catalog(List<String> warnings) {
        LangCatalog catalog = new LangCatalog(warnings::add);
        catalog.put(LangFile.parse("zh_CN", """
                meta:
                  name: "简体中文"
                  aliases: ["cn", "中文"]
                prefix: "[中文] "
                game:
                  entered: "进入战场 %player%"
                  only-zh: "只有中文有"
                lines:
                  - "第一行 %value%"
                """));
        catalog.put(LangFile.parse("en_US", """
                meta:
                  name: "English"
                  aliases: ["en"]
                prefix: "[EN] "
                game:
                  entered: "entered %player%"
                """));
        catalog.setDefault("zh_CN");
        return catalog;
    }

    @Test
    void playerLanguageWins() {
        LangCatalog catalog = catalog(new ArrayList<>());
        assertEquals("entered Bob", catalog.text("en_US", "game.entered").replace("%player%", "Bob"));
        assertEquals(LangCatalog.Source.PLAYER, catalog.resolve("en_US", "game.entered").source());
    }

    @Test
    void missingKeyFallsBackToServerDefaultThenBuiltinThenKeyName() {
        List<String> warnings = new ArrayList<>();
        LangCatalog catalog = catalog(warnings);
        // 英语文件没有 only-zh → 回退到默认语言
        assertEquals("只有中文有", catalog.text("en_US", "game.only-zh"));
        assertEquals(LangCatalog.Source.DEFAULT, catalog.resolve("en_US", "game.only-zh").source());
        // 谁都没有 → 键名，不是空白、不抛异常
        assertEquals("game.nope", catalog.text("en_US", "game.nope"));
        assertEquals(LangCatalog.Source.KEY, catalog.resolve("en_US", "game.nope").source());
        // 连玩家语言文件都没有（fr_FR 未加载）→ 仍然落到默认语言再落到键名
        assertEquals("game.nope", catalog.text("fr_FR", "game.nope"));
    }

    @Test
    void builtinIsUsedWhenDefaultFileLacksTheKey() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("en_US", "game:\n  entered: \"entered\"\n"));
        catalog.setDefault("en_US");
        catalog.setBuiltin(LangFile.parse("zh_CN", "game:\n  entered: \"进入\"\n  extra: \"兜底\"\n"));

        assertEquals("兜底", catalog.text("en_US", "game.extra"));
        assertEquals(LangCatalog.Source.BUILTIN, catalog.resolve("en_US", "game.extra").source());
    }

    @Test
    void unknownPlayerLanguageFallsBackToDefault() {
        LangCatalog catalog = catalog(new ArrayList<>());
        assertEquals("[中文] ", catalog.text("ja_JP", "prefix"));
        assertEquals(LangCatalog.Source.DEFAULT, catalog.resolve("ja_JP", "prefix").source());
    }

    @Test
    void tokenResolutionAcceptsCodeFileNameAliasAndUniqueLanguagePrefix() {
        LangCatalog catalog = catalog(new ArrayList<>());
        assertEquals("zh_CN", catalog.resolveToken("zh_CN"));
        assertEquals("zh_CN", catalog.resolveToken("zh_cn"));
        assertEquals("zh_CN", catalog.resolveToken("zh-cn"));
        assertEquals("en_US", catalog.resolveToken("en_US.yml"));
        assertEquals("en_US", catalog.resolveToken("EN"));
        assertEquals("zh_CN", catalog.resolveToken("cn"));
        assertEquals("zh_CN", catalog.resolveToken("中文"));
        assertEquals("en_US", catalog.resolveToken("English"));
        assertNull(catalog.resolveToken("fr"));
        assertNull(catalog.resolveToken(""));
        assertNull(catalog.resolveToken(null));
    }

    @Test
    void ambiguousLanguagePrefixIsRejected() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", "meta:\n  name: \"简体\"\n"));
        catalog.put(LangFile.parse("zh_TW", "meta:\n  name: \"繁體\"\n"));
        catalog.setDefault("zh_CN");
        // zh 同时匹配 zh_CN / zh_TW，不能猜
        assertNull(catalog.resolveToken("zh"));
        assertEquals("zh_TW", catalog.resolveToken("zh_TW"));
    }

    @Test
    void malformedFileIsInvalidButDoesNotThrow() {
        LangFile broken = LangFile.parse("en_US", "this: [is: not: valid: yaml");
        assertFalse(broken.valid());
        assertNotNull(broken.problem());

        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(broken);
        catalog.put(LangFile.parse("zh_CN", "prefix: \"[中] \"\n"));
        catalog.setDefault("zh_CN");
        // 英语文件坏了 → 全部回退到中文，不抛异常
        assertEquals("[中] ", catalog.text("en_US", "prefix"));
    }

    @Test
    void blankValueCountsAsMissing() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("en_US", "prefix: \"  \"\ngame:\n  entered: \"\"\n"));
        catalog.put(LangFile.parse("zh_CN", "prefix: \"[中] \"\ngame:\n  entered: \"进入\"\n"));
        catalog.setDefault("zh_CN");
        assertEquals("[中] ", catalog.text("en_US", "prefix"));
        assertEquals("进入", catalog.text("en_US", "game.entered"));
    }

    @Test
    void defaultLanguageFallsBackWhenConfiguredCodeDoesNotExist() {
        List<String> warnings = new ArrayList<>();
        LangCatalog catalog = new LangCatalog(warnings::add);
        catalog.put(LangFile.parse("en_US", "prefix: \"[EN] \"\n"));
        catalog.setDefault("de_DE");
        assertEquals("en_US", catalog.defaultCode());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("de_DE")));
    }

    @Test
    void linesFallBackThroughTheSameChain() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", "lines:\n  - \"甲\"\n  - \"乙\"\n"));
        catalog.put(LangFile.parse("en_US", "lines:\n  - \"A\"\n"));
        catalog.setDefault("zh_CN");
        assertEquals(List.of("A"), catalog.lines("en_US", "lines"));
        // 全都没有 → 一行键名（不会是空列表，调用方不会以为「这一块是空的」）
        assertEquals(List.of("zzz"), catalog.lines("en_US", "zzz"));
    }

    @Test
    void singleStringIsAcceptedWhereAListIsExpected() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", "lines: \"只有一行\"\n"));
        catalog.setDefault("zh_CN");
        assertEquals(List.of("只有一行"), catalog.lines("zh_CN", "lines"));
    }

    @Test
    void listValuedKeysCountAsConfigured() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", "sidebar:\n  lines:\n    - \"一行\"\n"));
        catalog.put(LangFile.parse("en_US", "sidebar:\n  lines:\n    - \"one\"\n"));
        catalog.setDefault("zh_CN");

        // 多行文本在语言文件里是列表：它配了，不能报成缺失
        assertTrue(catalog.missingKeys().isEmpty(), "列表键被误报成缺失：" + catalog.missingKeys());
        // 段落本身（sidebar）不是一条文案，不该出现在键集合里
        assertFalse(catalog.allKeys().contains("sidebar"));
        assertTrue(catalog.allKeys().contains("sidebar.lines"));
    }

    @Test
    void emptyListCountsAsMissing() {
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(LangFile.parse("zh_CN", "sidebar:\n  lines:\n    - \"一行\"\n"));
        catalog.put(LangFile.parse("en_US", "sidebar:\n  lines: []\n"));
        catalog.setDefault("zh_CN");

        // 空列表等于没配 → 该报缺失（这时候回退到默认语言才对）
        assertTrue(catalog.missingKeys().containsKey("en_US"));
        assertTrue(catalog.missingKeys().get("en_US").contains("sidebar.lines"));
    }

    @Test
    void missingKeysReportingComparesAgainstDefaultLanguage() {
        LangCatalog catalog = catalog(new ArrayList<>());
        assertTrue(catalog.missingKeys().containsKey("en_US"));
        assertTrue(catalog.missingKeys().get("en_US").contains("game.only-zh"));
    }

    @Test
    void moduleOverlaysLayerOverTheMainFile() {
        LangFile main = LangFile.parse("zh_CN", """
                prefix: "[中] "
                game:
                  entered: "进入"
                """);
        LangFile module = LangFile.parse("10-shop", """
                shop:
                  title: "商店"
                game:
                  entered: "覆盖后的进入"
                """);
        LangFile merged = LangFile.overlay("zh_CN", List.of(main, module));

        assertEquals("[中] ", merged.raw("prefix"));
        assertEquals("商店", merged.raw("shop.title"));
        // 后一层覆盖前一层（模块文件覆盖主文件）
        assertEquals("覆盖后的进入", merged.raw("game.entered"));
    }

    @Test
    void brokenOverlayLayerIsSkippedButOthersStillLoad() {
        LangFile main = LangFile.parse("zh_CN", "prefix: \"[中] \"\n");
        LangFile broken = LangFile.parse("99-broken", "a: [b: c");
        LangFile merged = LangFile.overlay("zh_CN", List.of(main, broken));

        assertFalse(merged.valid());
        // 坏的那层被跳过，好的层照常生效
        assertEquals("[中] ", merged.raw("prefix"));
    }

    @Test
    void overlayKeepsNestedStructureAcrossFiles() {
        LangFile main = LangFile.parse("zh_CN", "gui:\n  shop:\n    title: \"商店\"\n");
        LangFile module = LangFile.parse("20-shop", "gui:\n  shop:\n    balance:\n      name: \"硬币\"\n");
        LangFile merged = LangFile.overlay("zh_CN", List.of(main, module));

        assertEquals("商店", merged.raw("gui.shop.title"));
        assertEquals("硬币", merged.raw("gui.shop.balance.name"));
    }
}
