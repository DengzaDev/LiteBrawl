package com.litebrawl.chat;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语言文件本身的体检：两份语言文件必须键对键一致，代码里用到的键必须真的存在。
 *
 * <p>这一条是外置文案的护栏：语言文件里少一个键，插件不会崩，但玩家会看到键名
 * （例如 {@code gui.team.info.size}）。把它变成测试，就能在提交前发现。</p>
 */
class LangFileCoverageTest {

    private static final Path LANG_DIR = Path.of("src", "main", "resources", "lang");
    private static final Path SRC_DIR = Path.of("src", "main", "java");

    /**
     * 语言 API 的调用形态（键是<b>第一个</b>参数）：{@code broadcast("key")} / {@code server("key")}。
     *
     * <p>只认这些入口，不做「所有带点的字符串都算键」的粗暴匹配——那样
     * {@code storage.mysql.host} 这类 config.yml 键也会被算进来，测试就成了噪音。</p>
     */
    private static final Pattern API_CALL = Pattern.compile(
            "(?:messages\\(\\)|catalog\\(\\)|catalog)\\.(?:broadcast|broadcastWith"
                    + "|server|serverLines|lines)\\(\\s*\"([^\"]+)\"");

    /**
     * 收件人优先的形态：{@code send(to, "key")} / {@code text(to, "key")} / {@code textFor(lang, "key")}。
     *
     * <p>这是本仓库<b>最常见</b>的调用写法（键是第二个参数），只靠上面那条正则的话，
     * 这些调用根本扫不到，护栏等于形同虚设。</p>
     *
     * <p>第一个参数用 {@code [^,"]*}：允许里面有括号（{@code text(getSender(), "key")}），
     * 但<b>不允许出现引号</b>。这一条是关键：</p>
     * <ul>
     *   <li>{@code send(to, "cmd.x", "player", name)} 里的 {@code "player"} 是<b>占位符名</b>
     *       （第三个参数），不会被误当成键。</li>
     *   <li>键是<b>变量</b>的写法（{@code broadcast(key, "player", name)}）扫不到——
     *       键名运行时才知道，本来就没法静态核对。</li>
     * </ul>
     * <p>键必须出现在<b>第二个</b>参数位。</p>
     *     
     */
    private static final Pattern API_CALL_SECOND_ARG = Pattern.compile(
            "(?:messages\\(\\)|catalog\\(\\)|catalog)\\.(?:text|send|sendRaw|sendLines"
                    + "|textFor|sendEach)\\(\\s*[^,\"]*,\\s*\"([^\"]+)\"");

    /** 业务层的小helper（TeamService.error 之类），第一个参数是收件人、第二个是键。 */
    private static final Pattern HELPER_CALL = Pattern.compile(
            "langText\\(\\s*[^,()]+,\\s*\"([^\"]+)\"");

    @Test
    void bothLanguageFilesDefineTheSameKeys() throws IOException {
        Set<String> zh = keysOf(LANG_DIR.resolve("zh_CN.yml"));
        Set<String> en = keysOf(LANG_DIR.resolve("en_US.yml"));

        List<String> onlyZh = new ArrayList<>(zh);
        onlyZh.removeAll(en);
        List<String> onlyEn = new ArrayList<>(en);
        onlyEn.removeAll(zh);

        assertTrue(onlyZh.isEmpty(), "只在 zh_CN.yml 里有的键（en_US.yml 缺）：" + onlyZh);
        assertTrue(onlyEn.isEmpty(), "只在 en_US.yml 里有的键（zh_CN.yml 缺）：" + onlyEn);
        assertFalse(zh.isEmpty(), "语言文件里一个键都没有");
    }

    @Test
    void everyKeyUsedInCodeExistsInTheLanguageFiles() throws IOException {
        Set<String> zh = keysOf(LANG_DIR.resolve("zh_CN.yml"));
        Set<String> en = keysOf(LANG_DIR.resolve("en_US.yml"));
        Set<String> codeKeys = codeReferencedKeys();

        List<String> missing = new ArrayList<>();
        for (String key : codeKeys) {
            if (!zh.contains(key) || !en.contains(key)) {
                missing.add(key);
            }
        }
        assertTrue(missing.isEmpty(), "代码里引用了但语言文件里没有的键：" + missing);
        assertFalse(codeKeys.isEmpty(), "一条语言键都没扫到，扫描规则本身坏了");
    }

    /**
     * 动态拼出来的键（{@code "npc.name." + type}）扫不到，这里逐个点名核对。
     *
     * <p>这些键拼错了不会报错，只会静默显示键名——正是最容易漏的一类。</p>
     */
    @Test
    void dynamicallyBuiltKeysExist() throws IOException {
        Set<String> zh = keysOf(LANG_DIR.resolve("zh_CN.yml"));
        Set<String> en = keysOf(LANG_DIR.resolve("en_US.yml"));

        List<String> expected = new ArrayList<>();
        // npc.name.<类型>
        for (String type : List.of("shop", "cosmetic", "board")) {
            expected.add("npc.name." + type);
        }
        // board.type.<榜单> 与 board.stat.<统计项>
        for (String id : List.of("kills", "kills_day", "kills_week", "kills_month", "kills_year",
                "deaths", "deaths_day", "deaths_week", "deaths_month", "deaths_year",
                "level", "coins")) {
            expected.add("board.type." + id);
        }
        for (String id : List.of("kills", "deaths", "level", "coins")) {
            expected.add("board.stat." + id);
        }
        // board.period.<维度>
        for (String id : List.of("day", "week", "month", "year", "all")) {
            expected.add("board.period." + id);
        }
        // cosmetic.type.<类别>
        for (String type : List.of("KILL_MESSAGE", "DEATH_MESSAGE", "KILL_EFFECT",
                "CHAT_EFFECT", "NAME_STYLE", "TITLE")) {
            expected.add("cosmetic.type." + type);
        }
        // msg.killstreak.tier.<N> 与 msg.multikill.tier.<N>
        for (int tier : new int[]{1, 3, 5, 10, 15, 20}) {
            expected.add("msg.killstreak.tier." + tier);
        }
        for (int tier : new int[]{2, 3, 4}) {
            expected.add("msg.multikill.tier." + tier);
        }
        // boost.type.<加成类型>
        expected.add("boost.type.coins");
        expected.add("boost.type.exp");

        List<String> missing = new ArrayList<>();
        for (String key : expected) {
            if (!zh.contains(key) || !en.contains(key)) {
                missing.add(key);
            }
        }
        assertTrue(missing.isEmpty(), "动态拼接的语言键不存在：" + missing);
    }

    @Test
    void legacyMigrationTargetsAllExist() throws IOException {
        Set<String> zh = keysOf(LANG_DIR.resolve("zh_CN.yml"));
        // 迁移表的目标键必须存在，否则服主改过的旧文案会被搬到一个没人读的地方
        List<String> missing = new ArrayList<>();
        for (String key : LanguageService.legacyConfigKeysForTest().values()) {
            if (!zh.contains(key)) {
                missing.add(key);
            }
        }
        for (String key : LanguageService.legacyMessageKeysForTest().values()) {
            if (!zh.contains(key)) {
                missing.add(key);
            }
        }
        assertTrue(missing.isEmpty(), "迁移表指向的语言键不存在：" + missing);
    }

    @Test
    void keyNamingRuleHolds() throws IOException {
        // 键名统一小写 + 中划线分段（不允许驼峰、不允许空格），避免两门语言写法不一致
        Pattern camel = Pattern.compile(".*[a-z][A-Z].*");
        for (Path file : List.of(LANG_DIR.resolve("zh_CN.yml"), LANG_DIR.resolve("en_US.yml"))) {
            List<String> bad = new ArrayList<>();
            for (String key : keysOf(file)) {
                if (camel.matcher(key).matches() || key.contains(" ")) {
                    bad.add(key);
                }
            }
            assertTrue(bad.isEmpty(), file.getFileName() + " 里键名不符合命名规则：" + bad);
        }
    }

    @Test
    void bothLanguagesHaveTheSameNumberOfKeys() throws IOException {
        assertEquals(keysOf(LANG_DIR.resolve("zh_CN.yml")).size(),
                keysOf(LANG_DIR.resolve("en_US.yml")).size(),
                "两份语言文件的键数不一致");
    }

    // ---------------- 工具 ----------------

    private static Set<String> keysOf(Path file) throws IOException {
        LangFile parsed = LangFile.parse(file.getFileName().toString(),
                Files.readString(file, StandardCharsets.UTF_8));
        assertTrue(parsed.valid(), file + " 解析失败：" + parsed.problem());
        return new LinkedHashSet<>(parsed.keys());
    }

    /** 扫源码里语言 API 调用的字符串字面量键。 */
    private static Set<String> codeReferencedKeys() throws IOException {
        Set<String> keys = new LinkedHashSet<>();
        try (var stream = Files.walk(SRC_DIR)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher api = API_CALL.matcher(text);
                while (api.find()) {
                    addIfConcrete(keys, api.group(1));
                }
                Matcher second = API_CALL_SECOND_ARG.matcher(text);
                while (second.find()) {
                    addIfConcrete(keys, second.group(1));
                }
                Matcher helper = HELPER_CALL.matcher(text);
                while (helper.find()) {
                    addIfConcrete(keys, helper.group(1));
                }
            }
        }
        return keys;
    }

    /**
     * 只收「具体」的键。
     *
     * <p>{@code "npc.name." + type} 这种动态前缀不是键本身，跳过——动态拼出来的那些
     * 由 {@link #dynamicallyBuiltKeysExist()} 逐个点名核对。</p>
     */
    private static void addIfConcrete(Set<String> keys, String key) {
        if (key == null || key.isEmpty() || key.endsWith(".") || key.startsWith(".")) {
            return;
        }
        keys.add(key);
    }
}
