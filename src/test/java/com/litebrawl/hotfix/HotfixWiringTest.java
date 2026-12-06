package com.litebrawl.hotfix;

import com.litebrawl.Settings;
import com.litebrawl.chat.LangFile;
import com.litebrawl.command.RootCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 热更新的「接线」体检：配置怎么进、开关怎么生效、命令走哪个权限。
 *
 * <p>第一轮测的是核心类本身（路径、策略、动作、验签、摘要）；这一轮测的是它们
 * <b>接进插件之后</b>的行为，盯住三件最容易翻车的事：</p>
 * <ol>
 *   <li>默认必须是<b>关</b>的（{@code hotfix.enabled} 与 {@code hotfix.load-on-start} 都关）；</li>
 *   <li>老键 {@code hotfix.auto-load} 必须<b>被忽略</b>，否则老服主升级后自动加载会被意外打开；</li>
 *   <li>{@code /lb hotfix} 走<b>独立</b>的权限节点 {@code litebrawl.hotfix}。</li>
 * </ol>
 */
class HotfixWiringTest {

    private static final Path LANG_DIR = Path.of("src", "main", "resources", "lang");
    private static final Path ROOT_COMMAND = Path.of("src", "main", "java", "com", "litebrawl",
            "command", "RootCommand.java");

    /** 出货的示例补丁（发版时由 workflow 打成 .hotfix 附件）。 */
    private static final Path SAMPLE_PATCH = Path.of("tools", "hotfix-src", "hotfix.yml");

    // ---------------- 配置快照（Settings） ----------------

    @Test
    @DisplayName("热更新配置默认全关（总开关 + 启动自动加载）")
    void settingsSnapshotIsClosedByDefault() {
        Settings.HotfixSnapshot snapshot = Settings.readHotfixSnapshot(new YamlConfiguration());

        assertFalse(snapshot.enabled(), "hotfix.enabled 默认必须是 false");
        assertFalse(snapshot.loadOnStart(), "hotfix.load-on-start 默认必须是 false");
        assertEquals("balanced", snapshot.level(), "默认档位必须是 balanced");
        assertFalse(snapshot.legacyAutoLoadKey(), "新配置里不该有老键");
    }

    @Test
    @DisplayName("新键 hotfix.load-on-start 能被读到")
    void settingsSnapshotReadsTheNewKeys() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", true);
        config.set("hotfix.load-on-start", true);
        config.set("hotfix.level", "strict");

        Settings.HotfixSnapshot snapshot = Settings.readHotfixSnapshot(config);

        assertTrue(snapshot.enabled());
        assertTrue(snapshot.loadOnStart());
        assertEquals("strict", snapshot.level());
        assertFalse(snapshot.legacyAutoLoadKey());
    }

    @Test
    @DisplayName("老键 hotfix.auto-load 只被记下来，绝不被读")
    void legacyAutoLoadKeyIsFlaggedButNeverRead() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.auto-load", true);

        Settings.HotfixSnapshot snapshot = Settings.readHotfixSnapshot(config);

        assertFalse(snapshot.loadOnStart(),
                "老键 auto-load=true 不能把启动自动加载打开（升级后被意外打开是最严重的兼容坑）");
        assertTrue(snapshot.legacyAutoLoadKey(), "老键应该被记下来，用来告警");
    }

    @Test
    @DisplayName("老键与新键同时存在时，听新键的")
    void legacyAutoLoadKeyDoesNotOverrideTheNewKey() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.auto-load", true);
        config.set("hotfix.load-on-start", false);

        Settings.HotfixSnapshot snapshot = Settings.readHotfixSnapshot(config);

        assertFalse(snapshot.loadOnStart(), "新键是唯一的开关来源");
        assertTrue(snapshot.legacyAutoLoadKey(), "老键仍然要被记下来告警");
    }

    @Test
    @DisplayName("老键存在时策略会给出告警文案，并点名新键")
    void policyIgnoresLegacyAutoLoadKeyAndWarns(@TempDir Path temp) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.auto-load", true);

        HotfixPolicy policy = HotfixPolicy.from(config, temp);

        assertFalse(policy.loadOnStart(), "策略层也必须忽略老键");
        assertTrue(policy.legacyAutoLoadPresent());
        String warning = policy.legacyAutoLoadWarning();
        assertNotNull(warning, "有老键时必须给告警文案");
        assertTrue(warning.contains(HotfixPolicy.LOAD_ON_START_KEY),
                "告警文案要点名新键，实际: " + warning);
        assertTrue(warning.contains(HotfixPolicy.LEGACY_AUTO_LOAD_KEY),
                "告警文案要点名老键，实际: " + warning);
    }

    // ---------------- 加载器接线 ----------------

    @Test
    @DisplayName("总开关关着时：不建目录、不扫目录、不加载")
    void disabledHotfixDoesNotTouchTheFolder(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixPolicy.from(baseConfig(false, false), data));

        loader.autoLoad();

        assertFalse(Files.exists(data.resolve("HotFix")),
                "总开关关着时不该创建 HotFix/ 目录");
        assertTrue(host.logs.stream().anyMatch(line -> line.contains("不扫描")),
                "日志里要写明没有扫描目录，实际: " + host.logs);
        assertTrue(loader.loadedIds().isEmpty());
    }

    @Test
    @DisplayName("总开关关着时：目录里已有的补丁也不会被加载")
    void disabledHotfixDoesNotLoadExistingPatches(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixPolicy.from(baseConfig(false, true), data));

        HotfixTestSupport.install(host, "demo.hotfix", manifest("demo"));
        loader.autoLoad();

        assertTrue(loader.loadedIds().isEmpty(), "总开关关着时补丁一律不加载");
    }

    @Test
    @DisplayName("总开关关着时：手动 /lb hotfix load 也被拒")
    void disabledHotfixRejectsManualLoad(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixPolicy.from(baseConfig(false, true), data));

        HotfixTestSupport.install(host, "demo.hotfix", manifest("demo"));

        String error = loader.apply("demo.hotfix");
        assertNotNull(error, "总开关关着时手动加载必须被拒绝");
        assertTrue(error.contains("未启用"), "拒绝原因要说明未启用，实际: " + error);
        assertTrue(loader.loadedIds().isEmpty());
    }

    @Test
    @DisplayName("启动自动加载默认关着：目录里有补丁也不加载")
    void loadOnStartOffKeepsPatchesUnloaded(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixPolicy.from(baseConfig(true, false), data));

        HotfixTestSupport.install(host, "demo.hotfix", manifest("demo"));
        loader.autoLoad();

        assertTrue(loader.loadedIds().isEmpty(), "load-on-start 关着就不该自动加载");
        assertTrue(host.logs.stream().anyMatch(line -> line.contains("load-on-start")),
                "日志里要写明没有自动加载，实际: " + host.logs);
    }

    @Test
    @DisplayName("两个开关都开：启动时自动加载补丁并覆盖配置")
    void loadOnStartOnLoadsPatches(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixTestSupport.writeKeys(data, HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        HotfixLoader loader = new HotfixLoader(host,
                HotfixPolicy.from(baseConfig(true, true), data));

        Path patch = HotfixTestSupport.install(host, "demo.hotfix", manifest("demo"));
        HotfixTestSupport.sign(patch, pair.getPrivate());

        loader.autoLoad();

        assertEquals(List.of("demo"), loader.loadedIds(), "启动时应自动加载目录里的补丁");
        assertEquals(300, host.config().getInt("rotation.seconds"),
                "补丁里的规则覆盖应该落到内存配置上");
    }

    // ---------------- 命令权限 ----------------

    @Test
    @DisplayName("/lb hotfix 走独立权限节点 litebrawl.hotfix")
    void hotfixSubcommandUsesItsOwnPermissionNode() {
        assertEquals("litebrawl.hotfix", RootCommand.requiredPermission("hotfix"));
        assertEquals("litebrawl.hotfix", RootCommand.requiredPermission("HOTFIX"));
        assertEquals("litebrawl.hotfix", RootCommand.requiredPermission(" hotfix "));
    }

    @Test
    @DisplayName("其它管理子命令仍然走 litebrawl.admin")
    void otherAdminSubcommandsUseTheAdminPermissionNode() {
        for (String sub : List.of("reload", "coins", "exp", "npc", "boost", "status", "bot",
                "backup", "build", "help")) {
            assertEquals("litebrawl.admin", RootCommand.requiredPermission(sub),
                    "子命令 " + sub + " 的权限节点不对");
        }
        assertEquals("litebrawl.admin", RootCommand.requiredPermission(null));
        assertEquals("litebrawl.admin", RootCommand.requiredPermission(""));
    }

    @Test
    @DisplayName("plugin.yml 里声明了 litebrawl.hotfix 权限节点（默认 op）")
    void pluginYmlDeclaresTheHotfixPermission() throws IOException {
        YamlConfiguration plugin = shippedPluginYml();

        assertTrue(plugin.contains("permissions.litebrawl.hotfix"),
                "plugin.yml 必须声明 litebrawl.hotfix 权限节点");
        assertEquals("op", plugin.getString("permissions.litebrawl.hotfix.default"),
                "litebrawl.hotfix 默认应该是 op");
        assertEquals("op", plugin.getString("permissions.litebrawl.admin.default"));
    }

    @Test
    @DisplayName("plugin.yml 的版本号与 pom 一致")
    void pluginYmlVersionMatchesPom() throws IOException {
        YamlConfiguration plugin = shippedPluginYml();
        String version = plugin.getString("version", "");
        assertFalse(version.contains("${"),
                "版本号没有被 Maven 过滤，实际: " + version);
        assertEquals(pomVersion(), version, "plugin.yml 的版本号与 pom.xml 对不上");
    }

    @Test
    @DisplayName("出货的示例补丁（tools/hotfix-src/hotfix.yml）能被加载器接受")
    void shippedSamplePatchIsLoadable(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixTestSupport.writeKeys(data, HotfixTestSupport.publicKeyBase64(pair.getPublic()));
        HotfixLoader loader = new HotfixLoader(host,
                HotfixPolicy.from(baseConfig(true, true), data));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", Files.readAllBytes(SAMPLE_PATCH));
        Path patch = HotfixTestSupport.install(host, "example.hotfix", entries);
        HotfixTestSupport.sign(patch, pair.getPrivate());

        assertNull(loader.apply("example.hotfix"),
                "出货示例补丁必须能加载成功（示例与加载器对不上是最容易发生的漂移）");
        assertEquals(List.of("example-balance"), loader.loadedIds());
    }

// ---------------- 出厂配置 ----------------
    @Test
    @DisplayName("出厂 config.yml 里热更新是关着的")
    void shippedConfigKeepsHotfixClosedByDefault() throws IOException {
        YamlConfiguration config = shippedConfigYml();

        assertFalse(config.getBoolean("hotfix.enabled", true),
                "出厂 config.yml 的 hotfix.enabled 必须是 false");
        assertFalse(config.getBoolean("hotfix.load-on-start", true),
                "出厂 config.yml 的 hotfix.load-on-start 必须是 false");
        assertEquals("balanced", config.getString("hotfix.level"));
        assertFalse(config.contains("hotfix.auto-load"),
                "出厂配置里不该再出现老键 hotfix.auto-load");
    }

    // ---------------- 语言文件 ----------------

    @Test
    @DisplayName("/lb hotfix 用到的语言键两份语言文件都有")
    void everyHotfixLanguageKeyExistsInBothLanguageFiles() throws IOException {
        Set<String> used = hotfixKeysUsedInCode();
        assertTrue(used.size() >= 60,
                "扫到的 cmd.hotfix.* 键太少（" + used.size() + "），扫描规则本身可能坏了");

        Set<String> zh = langKeys("zh_CN.yml");
        Set<String> en = langKeys("en_US.yml");

        Set<String> missing = new LinkedHashSet<>();
        for (String key : used) {
            if (!zh.contains(key) || !en.contains(key)) {
                missing.add(key);
            }
        }
        assertTrue(missing.isEmpty(), "cmd.hotfix.* 的语言键在语言文件里缺失：" + missing);
    }

    // ---------------- 工具 ----------------

    /** 热更新开关的配置（其余键走默认值）。 */
    private static YamlConfiguration baseConfig(boolean enabled, boolean loadOnStart) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", enabled);
        config.set("hotfix.load-on-start", loadOnStart);
        config.set("hotfix.level", "balanced");
        return config;
    }

    /** 一个声明式补丁包的内容（规则键 rotation.seconds 不在任何禁止/告警前缀里）。 */
    private static LinkedHashMap<String, byte[]> manifest(String id) {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: " + id + "\napi: 2\ndescription: 测试补丁\nrules:\n  rotation.seconds: 300\n"));
        return entries;
    }

    private static YamlConfiguration shippedPluginYml() throws IOException {
        try (InputStream in = HotfixWiringTest.class.getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in, "classpath 里找不到 plugin.yml");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static YamlConfiguration shippedConfigYml() throws IOException {
        try (InputStream in = HotfixWiringTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in, "classpath 里找不到 config.yml");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    /** pom.xml 里的项目版本号（<artifactId>LiteBrawl</artifactId> 后面那个）。 */
    private static String pomVersion() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile(
                "<artifactId>LiteBrawl</artifactId>\\s*<version>([^<]+)</version>").matcher(pom);
        assertTrue(matcher.find(), "pom.xml 里找不到 LiteBrawl 的版本号");
        return matcher.group(1).trim();
    }

    private static Set<String> langKeys(String fileName) throws IOException {
        LangFile parsed = LangFile.parse(fileName,
                Files.readString(LANG_DIR.resolve(fileName), StandardCharsets.UTF_8));
        assertTrue(parsed.valid(), fileName + " 解析失败：" + parsed.problem());
        return new LinkedHashSet<>(parsed.keys());
    }

    /** RootCommand 里用到的 cmd.hotfix.* 键。 */
    private static Set<String> hotfixKeysUsedInCode() throws IOException {
        Pattern pattern = Pattern.compile("\"(cmd\\.hotfix\\.[a-z0-9.\\-]+)\"");
        Matcher matcher = pattern.matcher(Files.readString(ROOT_COMMAND, StandardCharsets.UTF_8));
        Set<String> keys = new LinkedHashSet<>();
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        return keys;
    }
}
