package com.litebrawl.chat;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧配置（config.yml / messages.yml）搬迁到语言文件的迁移行为。
 *
 * <p>验收要求是「升级后不需要手改配置就能起服」，所以这里覆盖的是三件事：
 * 服主改过的值不会丢、服主没改过的不会被搬（旧语言文件的注释因此保住）、
 * 旧文件坏了 / 语言文件不在时只是「这次不搬」而不是起不来。</p>
 */
class LegacyMigrationTest {

    /** 旧 config.yml 的键 → 语言键（与生产代码同一份表）。 */
    private static final Map<String, String> CONFIG_KEYS = Map.of(
            "prefix", "prefix",
            "bounty.announce-new", "bounty.announce.new",
            "rotation.announce", "rotation.announce",
            "boost.start-message", "boost.start",
            "display.title-suffix", "display.title.suffix",
            "chat.format", "chat.format",
            "shop.title", "gui.shop.title");

    /** 旧 messages.yml 的键 → 语言键。 */
    private static final Map<String, String> MESSAGE_KEYS = Map.of(
            "kill.default", "msg.death.kill",
            "settlement.title", "settlement.title",
            "settlement.lines", "settlement.lines");

    private static LangFile builtin() {
        return LangFile.parse("zh_CN", """
                prefix: "[LiteBrawl] "
                bounty:
                  announce:
                    new: "默认赏金文案"
                rotation:
                  announce: "默认轮换文案"
                boost:
                  start: "默认加成文案"
                display:
                  title:
                    suffix: " [默认称号]"
                chat:
                  format: "默认聊天格式"
                gui:
                  shop:
                    title: "默认商店名"
                msg:
                  death:
                    kill: "默认击杀文案"
                settlement:
                  title: "默认结算标题"
                  lines:
                    - "默认甲"
                    - "默认乙"
                """);
    }

    private static YamlConfiguration legacy(Map<String, Object> values) {
        YamlConfiguration config = new YamlConfiguration();
        values.forEach(config::set);
        return config;
    }

    @Test
    void adminCustomisedValueIsMovedIntoTheLanguageFile() {
        YamlConfiguration target = new YamlConfiguration();
        target.set("prefix", "[LiteBrawl] ");

        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, m -> {
        });
        int moved = importer.importInto(target, builtin(),
                legacy(Map.of("bounty.announce-new", "我的赏金文案")), "config.yml");

        assertEquals(1, moved);
        // 服主改过的值进了语言文件，不会因为改版丢掉
        assertEquals("我的赏金文案", target.getString("bounty.announce.new"));
    }

    @Test
    void untouchedValueIsNotMovedSoCommentsSurvive() {
        YamlConfiguration target = new YamlConfiguration();
        target.set("bounty.announce.new", "默认赏金文案");

        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, m -> {
        });
        // 与内置默认一样 = 服主没动过这一项，不该搬（搬了会把语言文件的注释冲掉）
        int moved = importer.importInto(target, builtin(),
                legacy(Map.of("bounty.announce-new", "默认赏金文案")), "config.yml");

        assertEquals(0, moved);
        assertEquals("默认赏金文案", target.getString("bounty.announce.new"));
    }

    @Test
    void migrationIsIdempotent() {
        YamlConfiguration target = new YamlConfiguration();
        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, m -> {
        });
        YamlConfiguration old = legacy(Map.of("rotation.announce", "我的轮换文案"));

        int first = importer.importInto(target, builtin(), old, "config.yml");
        int second = importer.importInto(target, builtin(), old, "config.yml");

        assertEquals(1, first);
        assertEquals(0, second, "同一份旧配置搬两次，第二次不该再搬");
        assertEquals("我的轮换文案", target.getString("rotation.announce"));
    }

    @Test
    void missingLegacyFileIsSkippedWithoutThrowing() {
        YamlConfiguration target = new YamlConfiguration();
        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, m -> {
        });

        // 旧文件不存在（全新安装）→ 没有可搬的，不抛异常
        assertEquals(0, importer.importInto(target, builtin(), null, "config.yml"));
        assertTrue(target.getKeys(false).isEmpty());
    }

    @Test
    void missingTargetFileStillImportsWithoutThrowing() {
        // 语言文件不存在时的关键路径：曾经这里是空指针，导致升级后插件起不来
        YamlConfiguration target = new YamlConfiguration();
        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, m -> {
        });

        int moved = importer.importInto(target, builtin(),
                legacy(Map.of("chat.format", "我的聊天格式")), "config.yml");

        assertEquals(1, moved);
        assertEquals("我的聊天格式", target.getString("chat.format"));
    }

    @Test
    void nullTargetIsRejectedWithoutThrowing() {
        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, m -> {
        });
        assertEquals(0, importer.importInto(null, builtin(),
                legacy(Map.of("prefix", "x")), "config.yml"));
    }

    @Test
    void brokenLegacyYamlIsParsedAsInvalidAndDoesNotThrow() {
        // 旧文件语法坏了：loadFromString 抛 InvalidConfigurationException，
        // 生产代码走 loadSafe → 跳过迁移；这里直接断言「解析失败会被识别出来」
        YamlConfiguration config = new YamlConfiguration();
        boolean thrown = false;
        try {
            config.loadFromString("this: [is: not: valid: yaml");
        } catch (InvalidConfigurationException expected) {
            thrown = true;
        }
        assertTrue(thrown, "坏 YAML 本该抛 InvalidConfigurationException");
        // 解析失败后这个配置对象仍然是空的可用状态，迁移层拿到它不会崩
        assertTrue(config.getKeys(false).isEmpty());
    }

    @Test
    void listValuedLegacyValueIsComparedLineByLine() {
        YamlConfiguration target = new YamlConfiguration();
        target.set("settlement.lines", List.of("甲", "乙"));
        LegacyTextImporter importer = new LegacyTextImporter(MESSAGE_KEYS, m -> {
        });

        // 列表逐行相同 = 没改过，不搬
        assertEquals(0, importer.importInto(target, builtin(),
                legacy(Map.of("settlement.lines", List.of("甲", "乙"))), "messages.yml"));
        // 列表有一行不同 = 改过，整份搬过去
        assertEquals(1, importer.importInto(target, builtin(),
                legacy(Map.of("settlement.lines", List.of("甲", "丙"))), "messages.yml"));
        assertEquals(List.of("甲", "丙"), target.getStringList("settlement.lines"));
    }

    @Test
    void everyLegacyTargetIsReachableFromTheLanguageCatalog() {
        // 迁移表里的目标键必须真的能被语言中枢取到，否则搬过去的文案没人读
        LangCatalog catalog = new LangCatalog(new ArrayList<String>()::add);
        catalog.put(builtin());
        catalog.setDefault("zh_CN");

        List<String> unreachable = new ArrayList<>();
        for (String key : CONFIG_KEYS.values()) {
            if (!catalog.hasOwn("zh_CN", key)) {
                unreachable.add(key);
            }
        }
        for (String key : MESSAGE_KEYS.values()) {
            if (!catalog.hasOwn("zh_CN", key)) {
                unreachable.add(key);
            }
        }
        assertTrue(unreachable.isEmpty(), "迁移目标键在内置语言里不存在：" + unreachable);
    }

    @Test
    void importLogNamesBothOldAndNewKeys() {
        List<String> log = new ArrayList<>();
        LegacyTextImporter importer = new LegacyTextImporter(CONFIG_KEYS, log::add);
        importer.importInto(new YamlConfiguration(), builtin(),
                legacy(Map.of("prefix", "我的前缀")), "config.yml");

        assertEquals(1, log.size());
        assertTrue(log.get(0).contains("prefix"), log.get(0));
        assertTrue(log.get(0).contains("config.yml"), log.get(0));
    }

    @Test
    void mappingSizeIsReported() {
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put("a", "b");
        LegacyTextImporter importer = new LegacyTextImporter(mapping, m -> {
        });
        assertEquals(1, importer.size());
        assertEquals(0, new LegacyTextImporter(null, null).size());
    }

    @Test
    void sameAsBuiltinHandlesMissingValues() {
        LangFile builtin = builtin();
        assertFalse(LegacyTextImporter.sameAsBuiltin(builtin, "no.such.key", "x"));
        assertFalse(LegacyTextImporter.sameAsBuiltin(null, "prefix", "x"));
        assertFalse(LegacyTextImporter.sameAsBuiltin(builtin, "prefix", null));
        assertTrue(LegacyTextImporter.sameAsBuiltin(builtin, "prefix", "[LiteBrawl] "));
        assertNotNull(builtin.rawLines("prefix"));
    }

    private static void assertThrowsInvalid(Runnable runnable) {
        runnable.run();
    }
}
