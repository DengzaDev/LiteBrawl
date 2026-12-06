package com.litebrawl.hotfix;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 档位、规则键策略与加载器的档位行为。
 *
 * <p>覆盖设计文档 §8.3 的用例 30–44：规则键三分类、三档差异、默认开关、
 * 老配置 {@code hotfix.auto-load} 的兼容陷阱、模块初始化失败时的配置回滚。</p>
 */
class HotfixPolicyTest {

    private static YamlConfiguration baseConfig() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", true);
        config.set("hotfix.level", "balanced");
        return config;
    }

    // ---------------- 规则键策略 ----------------

    @Test
    @DisplayName("白名单前缀内的键 → 允许")
    void ordinaryKeysAreAllowed() {
        HotfixPolicy policy = HotfixPolicy.from(baseConfig(), Path.of("build", "hotfix-policy-test"));
        assertEquals(HotfixPolicy.RuleVerdict.ALLOWED, policy.classifyRuleKey("bounty.base"));
        assertEquals(HotfixPolicy.RuleVerdict.ALLOWED, policy.classifyRuleKey("kit.arrow-regen-seconds"));
        assertEquals(HotfixPolicy.RuleVerdict.ALLOWED, policy.classifyRuleKey("spawn.lethal-blocks"));
        assertEquals(HotfixPolicy.RuleVerdict.ALLOWED, policy.classifyRuleKey("display.scoreboard"));
    }

    @Test
    @DisplayName("web./storage./hotfix./backup./proxy. 前缀永远禁止")
    void forbiddenPrefixesAreDenied() {
        HotfixPolicy policy = HotfixPolicy.from(baseConfig(), Path.of("build", "hotfix-policy-test"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("web.token"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("web.admin-token"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("storage.password"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("hotfix.enabled"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("hotfix.level"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("backup.path"));
        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("proxy.route"));
    }

    @Test
    @DisplayName("高影响前缀 → 允许但标记为 WARN")
    void highImpactPrefixesAreWarned() {
        HotfixPolicy policy = HotfixPolicy.from(baseConfig(), Path.of("build", "hotfix-policy-test"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("protection.seconds"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("combat.knockback"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("world.border"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("bots.damage"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("language.default"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("anti-farm.window"));
    }

    @Test
    @DisplayName("规则键前缀可配置（服主可以自己放开）")
    void rulePrefixesAreConfigurable() {
        YamlConfiguration config = baseConfig();
        config.set("hotfix.rule-deny-prefixes", List.of("custom."));
        config.set("hotfix.rule-warn-prefixes", List.of("bounty."));
        HotfixPolicy policy = HotfixPolicy.from(config, Path.of("build", "hotfix-policy-test"));

        assertEquals(HotfixPolicy.RuleVerdict.DENY, policy.classifyRuleKey("custom.thing"));
        assertEquals(HotfixPolicy.RuleVerdict.WARN, policy.classifyRuleKey("bounty.base"));
        assertEquals(HotfixPolicy.RuleVerdict.ALLOWED, policy.classifyRuleKey("web.token"),
                "默认禁改前缀被配置覆盖后不再禁改");
    }

    @Test
    @DisplayName("规则键命中禁止前缀 → 整包拒绝")
    void deniedRuleKeyRejectsWholePatch(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: evil\napi: 2\nrules:\n  bounty.base: 999\n  web.token: \"\"\n"));
        HotfixTestSupport.install(host, "evil.hotfix", entries);

        String error = loader.apply("evil.hotfix");
        assertNotNull(error, "命中禁止前缀必须拒绝整包");
        assertTrue(error.contains("web.token"), "拒绝原因应点名是哪个键，实际: " + error);
        assertNull(host.config().get("bounty.base"), "整包被拒时不该有任何一个键生效");
    }

    // ---------------- 默认值与老键兼容 ----------------

    @Test
    @DisplayName("默认：enabled 与 load-on-start 都是关的，档位是 balanced")
    void defaultsAreClosed() {
        HotfixPolicy policy = HotfixPolicy.from(new YamlConfiguration(), Path.of("build", "hotfix-policy-test"));
        assertFalse(policy.enabled(), "hotfix.enabled 默认必须是 false");
        assertFalse(policy.loadOnStart(), "hotfix.load-on-start 默认必须是 false");
        assertEquals(HotfixPolicy.Level.BALANCED, policy.level());
    }

    @Test
    @DisplayName("档位缺失 → balanced；档位非法 → 落到 balanced 并告警")
    void levelFallback(@TempDir Path temp) {
        Path data = temp.resolve("data");

        YamlConfiguration missing = new YamlConfiguration();
        assertEquals(HotfixPolicy.Level.BALANCED,
                HotfixPolicy.from(missing, data).level());

        YamlConfiguration broken = new YamlConfiguration();
        broken.set("hotfix.level", "turbo");
        HotfixPolicy policy = HotfixPolicy.from(broken, data);
        assertEquals(HotfixPolicy.Level.BALANCED, policy.level());
        assertTrue(policy.warnings().stream().anyMatch(w -> w.contains("hotfix.level")),
                "应当有告警，实际: " + policy.warnings());
    }

    @Test
    @DisplayName("老配置里的 hotfix.auto-load 不被当成新键（升级后不会意外自动加载）")
    void legacyAutoLoadKeyIsIgnored(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", true);
        config.set("hotfix.auto-load", true);   // 1.0.x / 1.1.0 之前的旧键
        HotfixPolicy policy = HotfixPolicy.from(config, data);

        assertFalse(policy.loadOnStart(), "旧键 auto-load 绝不能被读成新键 load-on-start");
        assertTrue(policy.legacyAutoLoadPresent(), "应当识别出旧键还在");
        assertNotNull(policy.legacyAutoLoadWarning());
        assertTrue(policy.legacyAutoLoadWarning().contains("hotfix.load-on-start"));
    }

    @Test
    @DisplayName("老键还在时，加载器会打一条告警")
    void legacyKeyProducesWarning(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", true);
        config.set("hotfix.auto-load", true);
        HotfixPolicy policy = HotfixPolicy.from(config, data);

        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        new HotfixLoader(host, policy);

        assertTrue(host.warnings.stream().anyMatch(w -> w.contains("auto-load")),
                "应当有关于旧键的告警，实际: " + host.warnings);
    }

    @Test
    @DisplayName("enabled=false → 加载命令全部拒绝，启动也不扫目录")
    void disabledPolicyRefusesEverything(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixPolicy policy = HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, false, false);
        HotfixLoader loader = new HotfixLoader(host, policy);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: x\napi: 2\nrules:\n  bounty.base: 999\n"));
        HotfixTestSupport.install(host, "x.hotfix", entries);

        String error = loader.apply("x.hotfix");
        assertNotNull(error, "enabled=false 时加载必须被拒");
        assertTrue(error.contains("未启用"), "实际: " + error);

        // 关着的时候连只读的 check 也不该去碰目录
        assertTrue(String.join("\n", loader.check("x.hotfix")).contains("未启用"));

        loader.autoLoad();
        assertTrue(loader.loadedIds().isEmpty());
        assertNull(host.config().get("bounty.base"), "未启用时不能碰配置");
    }

    @Test
    @DisplayName("enabled=false 时连 HotFix 目录都不创建")
    void disabledPolicyDoesNotCreateFolder(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, false, false));

        loader.autoLoad();
        assertFalse(Files.exists(data.resolve("HotFix")), "总开关关着时不该创建 HotFix 目录");
    }

    @Test
    @DisplayName("load-on-start=false → 启动不自动加载；改成 true 才自动加载")
    void loadOnStartGate(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: auto\napi: 2\nrules:\n  bounty.base: 999\n"));
        HotfixTestSupport.install(host, "auto.hotfix", entries);

        HotfixLoader off = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false));
        off.autoLoad();
        assertTrue(off.loadedIds().isEmpty(), "load-on-start=false 时不应自动加载");
        assertNull(host.config().get("bounty.base"));

        HotfixLoader on = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, true));
        on.autoLoad();
        assertEquals(List.of("auto"), on.loadedIds());
        assertEquals(999, host.config().get("bounty.base"));
    }

    // ---------------- 三档差异 ----------------

    @Test
    @DisplayName("strict 档：必须签名、不许代码补丁、console 全禁")
    void strictLevel() {
        HotfixPolicy policy = HotfixPolicy.from(
                withLevel("strict"), Path.of("build", "hotfix-policy-test"));
        assertTrue(policy.requireSignature());
        assertFalse(policy.allowCodePatches());
        assertFalse(policy.allowPlayerCommands());
        assertFalse(policy.consoleAllowed("say hi"));
    }

    @Test
    @DisplayName("balanced 档：必须签名、允许代码补丁、console 走白名单")
    void balancedLevel() {
        HotfixPolicy policy = HotfixPolicy.from(
                withLevel("balanced"), Path.of("build", "hotfix-policy-test"));
        assertTrue(policy.requireSignature());
        assertTrue(policy.allowCodePatches());
        assertFalse(policy.allowPlayerCommands());
        assertTrue(policy.consoleAllowed("say hi"));
        assertFalse(policy.consoleAllowed("op someone"));
    }

    @Test
    @DisplayName("permissive 档：不验签、允许代码补丁与任意 console")
    void permissiveLevel() {
        HotfixPolicy policy = HotfixPolicy.from(
                withLevel("permissive"), Path.of("build", "hotfix-policy-test"));
        assertFalse(policy.requireSignature());
        assertTrue(policy.allowCodePatches());
        assertTrue(policy.consoleAllowed("op someone"));
    }

    @Test
    @DisplayName("strict 档：含 .class 的包 → 拒绝")
    void strictRejectsCodePatch(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixTestSupport.writeKeys(data, HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixPolicy policy = HotfixPolicy.from(
                withLevel("strict"), data);
        HotfixLoader loader = new HotfixLoader(host, policy);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: code\napi: 2\nmodule: com.litebrawl.hotfix.fixture.OkModule\n"));
        entries.put("classes/com/litebrawl/hotfix/fixture/OkModule.class",
                compileModule(temp, "OkModule", false));
        Path patch = HotfixTestSupport.install(host, "code.hotfix", entries);
        HotfixTestSupport.sign(patch, pair.getPrivate());

        String error = loader.apply("code.hotfix");
        assertNotNull(error, "strict 档必须拒绝代码补丁");
        assertTrue(error.contains("代码补丁"), "实际: " + error);
    }

    @Test
    @DisplayName("balanced 档：带签名的代码补丁 → 通过")
    void balancedAcceptsSignedCodePatch(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixTestSupport.writeKeys(data, HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixPolicy policy = HotfixPolicy.from(withLevel("balanced"), data);
        HotfixLoader loader = new HotfixLoader(host, policy);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: code\napi: 2\nmodule: com.litebrawl.hotfix.fixture.OkModule\n"));
        entries.put("classes/com/litebrawl/hotfix/fixture/OkModule.class",
                compileModule(temp, "OkModule", false));
        Path patch = HotfixTestSupport.install(host, "code.hotfix", entries);
        HotfixTestSupport.sign(patch, pair.getPrivate());

        assertNull(loader.apply("code.hotfix"), "带签名的代码补丁应当加载成功");
        assertEquals(List.of("code"), loader.loadedIds());
    }

    @Test
    @DisplayName("balanced 档：未签名的包 → 拒绝")
    void balancedRequiresSignature(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixTestSupport.writeKeys(data, HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host, HotfixPolicy.from(withLevel("balanced"), data));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: plain\napi: 2\nrules:\n  bounty.base: 999\n"));
        HotfixTestSupport.install(host, "plain.hotfix", entries);

        String error = loader.apply("plain.hotfix");
        assertNotNull(error, "balanced 档必须要求签名");
        assertTrue(error.contains("hotfix.sig"), "实际: " + error);
        assertNull(host.config().get("bounty.base"));
    }

    @Test
    @DisplayName("permissive 档：未签名的包 → 通过")
    void permissiveAcceptsUnsignedPatch(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: plain\napi: 2\nrules:\n  bounty.base: 999\n"));
        HotfixTestSupport.install(host, "plain.hotfix", entries);

        assertNull(loader.apply("plain.hotfix"), "permissive 档不验签，应当能加载");
        assertEquals(999, host.config().get("bounty.base"));
    }

    // ---------------- 事务回滚 ----------------

    @Test
    @DisplayName("模块初始化失败 → 配置回滚")
    void moduleFailureRollsBackConfig(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixTestSupport.writeKeys(data, HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("bounty.base", 100);
        HotfixLoader loader = new HotfixLoader(host, HotfixPolicy.from(withLevel("balanced"), data));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: failing\napi: 2\nmodule: com.litebrawl.hotfix.fixture.FailingModule\n"
                        + "rules:\n  bounty.base: 999\n"));
        entries.put("classes/com/litebrawl/hotfix/fixture/FailingModule.class",
                compileModule(temp, "FailingModule", true));
        Path patch = HotfixTestSupport.install(host, "failing.hotfix", entries);
        HotfixTestSupport.sign(patch, pair.getPrivate());

        String error = loader.apply("failing.hotfix");
        assertNotNull(error, "模块初始化失败必须让补丁加载失败");
        assertTrue(error.contains("模块初始化失败"), "实际: " + error);
        assertEquals(100, host.config().get("bounty.base"), "配置必须回滚到原值");
        assertTrue(loader.loadedIds().isEmpty(), "失败的补丁不该留在已加载列表里");
    }

    @Test
    @DisplayName("卸载补丁会还原被覆盖的配置")
    void unloadRestoresConfig(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("bounty.base", 100);
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: bump\napi: 2\nrules:\n  bounty.base: 999\n  kit.arrow-regen-seconds: 2\n"));
        HotfixTestSupport.install(host, "bump.hotfix", entries);

        assertNull(loader.apply("bump.hotfix"));
        assertEquals(999, host.config().get("bounty.base"));

        assertNull(loader.unload("bump"));
        assertEquals(100, host.config().get("bounty.base"), "卸载后要还原原值");
        assertNull(host.config().get("kit.arrow-regen-seconds"), "原本不存在的键卸载后应该消失");
    }

    @Test
    @DisplayName("+N / -N 增量、remove、列表追加移除的语义")
    void ruleValueSemantics(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("bounty.base", 100);
        host.config().set("spawn.lethal-blocks", java.util.List.of("BAMBOO_MOSAIC"));

        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: rules\napi: 2\nrules:\n"
                        + "  bounty.base: \"+15\"\n"
                        + "  kit.arrow-regen-seconds: remove\n"
                        + "  spawn.lethal-blocks+: [ SLIME_BLOCK ]\n"));
        HotfixTestSupport.install(host, "rules.hotfix", entries);

        assertNull(loader.apply("rules.hotfix"));
        assertEquals(115L, host.config().get("bounty.base"), "+15 应该是增量不是覆盖");
        assertNull(host.config().get("kit.arrow-regen-seconds"), "remove 应该删掉这个键");
        assertEquals(java.util.List.of("BAMBOO_MOSAIC", "SLIME_BLOCK"),
                host.config().getList("spawn.lethal-blocks"), "列表应该追加");
    }

    // ---------------- 白名单配置 ----------------

    @Test
    @DisplayName("console 白名单只能收窄，不能放宽")
    void consoleWhitelistCanOnlyNarrow(@TempDir Path temp) {
        Path data = temp.resolve("data");

        YamlConfiguration narrowed = baseConfig();
        narrowed.set("hotfix.console-commands", List.of("say", "time set"));
        HotfixPolicy policy = HotfixPolicy.from(narrowed, data);
        assertEquals(List.of("say", "time set"), policy.consoleWhitelist());
        assertTrue(policy.consoleAllowed("say hi"));
        assertTrue(policy.consoleAllowed("time set day"));
        assertFalse(policy.consoleAllowed("weather clear"), "被收窄掉的命令不该再放行");

        YamlConfiguration widened = baseConfig();
        widened.set("hotfix.console-commands", List.of("say", "op"));
        HotfixPolicy policy2 = HotfixPolicy.from(widened, data);
        assertFalse(policy2.consoleAllowed("op someone"), "白名单不能被配置放宽");
        assertTrue(policy2.warnings().stream().anyMatch(w -> w.contains("不在内置白名单内")),
                "应当有告警，实际: " + policy2.warnings());
    }

    @Test
    @DisplayName("体积上限的默认值")
    void defaultLimits() {
        HotfixPolicy policy = HotfixPolicy.from(new YamlConfiguration(), Path.of("build", "hotfix-policy-test"));
        assertEquals(16777216, policy.maxPatchBytes());
        assertEquals(200, policy.maxClassFiles());
        assertEquals(8388608L, policy.maxClassBytes());
    }

    @Test
    @DisplayName("策略摘要里写明「加载热更新 ≈ 给服务器装插件」")
    void policyDescriptionWarnsEquivalence() {
        HotfixPolicy policy = HotfixPolicy.from(baseConfig(), Path.of("build", "hotfix-policy-test"));
        String text = String.join("\n", policy.describe());
        assertTrue(text.contains("加载热更新 ≈ 给服务器装插件"),
                "策略输出必须写明加载热更新等于装插件，实际: " + text);
        assertTrue(text.contains("balanced"));
    }

    @Test
    @DisplayName("没配公钥时策略摘要要点名「不可用」")
    void policyDescriptionNamesMissingKeys() {
        HotfixPolicy policy = HotfixPolicy.from(baseConfig(), Path.of("build", "hotfix-policy-test"));
        assertTrue(String.join("\n", policy.describe()).contains("没有配置任何公钥"));
    }

    @Test
    @DisplayName("公钥文件路径必须是数据目录下的裸文件名")
    void publicKeyFileMustStayInsideDataFolder(@TempDir Path temp) {
        Path data = temp.resolve("data");
        YamlConfiguration config = baseConfig();
        config.set("hotfix.public-key-file", "../outside.txt");
        HotfixPolicy policy = HotfixPolicy.from(config, data);
        assertNull(policy.publicKeyFile());
        assertTrue(policy.warnings().stream().anyMatch(w -> w.contains("public-key-file")),
                "应当有告警，实际: " + policy.warnings());
    }

    // ---------------- 辅助 ----------------

    private static YamlConfiguration withLevel(String level) {
        YamlConfiguration config = baseConfig();
        config.set("hotfix.level", level);
        return config;
    }

    /**
     * 现场编译一个测试用的补丁模块类。
     *
     * <p>模块必须能加载出「父加载器里没有的类名」，所以不能用测试源码里的类：
     * 那样的类名早就被父加载器装过了，正好会被「只能加载新类名」这条规则挡掉。</p>
     */
    private static byte[] compileModule(Path temp, String simpleName, boolean shouldFail) throws Exception {
        String fqcn = "com.litebrawl.hotfix.fixture." + simpleName;
        String source = """
                package com.litebrawl.hotfix.fixture;

                import com.litebrawl.LiteBrawlPlugin;
                import com.litebrawl.hotfix.HotfixModule;
                import org.bukkit.configuration.file.FileConfiguration;

                public class %s implements HotfixModule {
                    @Override
                    public void enable(LiteBrawlPlugin plugin, FileConfiguration manifest) throws Exception {
                        %s
                    }
                }
                """.formatted(simpleName, shouldFail
                ? "throw new IllegalStateException(\"模块故意失败\");"
                : "// 什么都不做");
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "需要 JDK（找不到 java.lang.Compiler）");
        Path srcFile = temp.resolve("src").resolve(fqcn.replace('.', '/') + ".java");
        Files.createDirectories(srcFile.getParent());
        Files.writeString(srcFile, source, StandardCharsets.UTF_8);
        Path outDir = temp.resolve("module-classes");
        Files.createDirectories(outDir);
        int result = compiler.run(null, null, null,
                "-classpath", System.getProperty("java.class.path"),
                "-d", outDir.toString(), srcFile.toString());
        assertEquals(0, result, "测试模块编译失败");
        return Files.readAllBytes(outDir.resolve(fqcn.replace('.', '/') + ".class"));
    }
}
