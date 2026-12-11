package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第四轮自查（{@code AUDIT-SELFCHECK.md}）里五条热更新缺陷 + 一条备份提示的回归用例。
 *
 * <table>
 *   <caption>用例与缺陷的对应关系</caption>
 *   <tr><th>用例</th><th>缺陷</th><th>判据</th></tr>
 *   <tr><td>{@link #reloadReplaysLoadedOverrides}</td><td>H1</td>
 *       <td>{@code /lb reload} 换了配置对象之后，覆盖要重放回去，list/info 与内存一致</td></tr>
 *   <tr><td>{@link #unloadAfterReloadRestoresTheDiskValue}</td><td>H1 后半</td>
 *       <td>重读之后 {@code unload} 还原的是磁盘值，不是加载前的旧值</td></tr>
 *   <tr><td>{@link #shutdownNeverRebuildsTheRuntime}</td><td>H2</td>
 *       <td>停服路径 {@code reloadRuntime()} 一次都不能调（否则会重启已停止的调度器）</td></tr>
 *   <tr><td>{@link #shutdownSwallowsFailures}</td><td>H2</td>
 *       <td>撤销补丁时抛异常也不能把异常抛出去（否则会拦住 {@code storage.close()}）</td></tr>
 *   <tr><td>{@link #onDisableClosesStorageAfterHotfixTeardown}</td><td>H2</td>
 *       <td>源码级：关库在撤销热更新之后，且撤销那段自带 try/catch</td></tr>
 *   <tr><td>{@link #unloadingOnePatchKeepsTheOtherOverride}</td><td>M1</td>
 *       <td>两补丁覆盖同一个键，卸载一个不影响另一个</td></tr>
 *   <tr><td>{@link #moduleEnableFailureRollsBackSideEffects}</td><td>M2</td>
 *       <td>{@code enable()} 抛异常后必须调 {@code disable()}，监听器/任务一起撤掉</td></tr>
 *   <tr><td>{@link #patchBytesLimitUsesRealBytes}</td><td>M3</td>
 *       <td>包体积闸门按真实解压字节数算，声明尺寸撒谎也没用</td></tr>
 *   <tr><td>{@link #classBytesLimitUsesRealBytes}</td><td>M3</td>
 *       <td>class 体积闸门同理</td></tr>
 *   <tr><td>{@link #classCountLimitIsIndependent}</td><td>M3</td>
 *       <td>个数闸门独立生效</td></tr>
 * </table>
 */
class HotfixRegressionTest {

    private static final Path PLUGIN_SRC = Path.of("src", "main", "java", "com", "litebrawl",
            "LiteBrawlPlugin.java");

    // ---------------- H1：reload 之后覆盖不能丢 ----------------

    @Test
    @DisplayName("H1 /lb reload 之后：已加载补丁的覆盖被重放，list/info 与内存一致")
    void reloadReplaysLoadedOverrides(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("rotation.seconds", 60);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        HotfixTestSupport.install(host, "a.hotfix", rulesOnly("patch-a", "rotation.seconds: 300"));
        assertNull(loader.apply("a.hotfix"), "前置：补丁应该能加载");
        assertEquals(300, host.config().getInt("rotation.seconds"), "前置：覆盖已经生效");

        // 模拟 /lb reload 的第一句 reloadConfig()：getConfig() 被换成从磁盘重读的新对象
        host.swapConfig(diskConfig("rotation.seconds", 60));
        assertEquals(60, host.config().getInt("rotation.seconds"),
                "前置：换了配置对象之后覆盖确实丢了（这正是 H1 的成因）");

        int replayed = loader.reapplyAfterConfigReload();

        assertEquals(1, replayed, "应该重放 1 个键");
        assertEquals(300, host.config().getInt("rotation.seconds"),
                "H1：reload 之后补丁的覆盖必须还在，否则就是「界面说生效、实际没生效」");
        assertEquals(List.of("patch-a"), loader.loadedIds(), "补丁仍然在加载列表里");
        assertEquals(1, loader.summaries().get(0).ruleCount(), "list 报的覆盖项数");
        Object value = loader.detail("patch-a").rules().get("rotation.seconds");
        assertEquals(300, ((Number) value).intValue(),
                "info 显示的规则值必须等于内存里的真实值，实际内存: "
                        + host.config().get("rotation.seconds"));
    }

    @Test
    @DisplayName("H1 后半：重读配置之后卸载补丁，还原的是磁盘值而不是加载前的旧值")
    void unloadAfterReloadRestoresTheDiskValue(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("rotation.seconds", 60);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        HotfixTestSupport.install(host, "a.hotfix", rulesOnly("patch-a", "rotation.seconds: 300"));
        assertNull(loader.apply("a.hotfix"));

        // 管理员改磁盘配置：rotation.seconds 现在是 90，然后 /lb reload
        host.swapConfig(diskConfig("rotation.seconds", 90));
        loader.reapplyAfterConfigReload();
        assertEquals(300, host.config().getInt("rotation.seconds"), "重放后仍是补丁的值");

        assertNull(loader.unload("patch-a"));

        assertEquals(90, host.config().getInt("rotation.seconds"),
                "H1：卸载要还原成刚重读进来的磁盘值 90，不能把加载前的旧值 60 再写一遍");
    }

    @Test
    @DisplayName("H1 多补丁：reload 之后按加载顺序重放，后加载的仍然压在栈顶")
    void reloadReplaysAllPatchesInLoadOrder(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("rotation.seconds", 60);
        host.config().set("economy.start-coins", 100);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        HotfixTestSupport.install(host, "a.hotfix",
                rulesOnly("patch-a", "rotation.seconds: 300\neconomy.start-coins: 200"));
        HotfixTestSupport.install(host, "b.hotfix", rulesOnly("patch-b", "rotation.seconds: 400"));
        assertNull(loader.apply("a.hotfix"));
        assertNull(loader.apply("b.hotfix"));

        host.swapConfig(diskConfig("rotation.seconds", 60, "economy.start-coins", 100));
        int replayed = loader.reapplyAfterConfigReload();

        assertEquals(2, replayed, "两个键都要重放");
        assertEquals(400, host.config().getInt("rotation.seconds"), "后加载的 patch-b 仍在栈顶");
        assertEquals(200, host.config().getInt("economy.start-coins"), "a 独占的键也要重放");
    }

    // ---------------- H2：停服路径不得重启调度器 ----------------

    @Test
    @DisplayName("H2 停服路径：只还原配置，绝不重建运行时（那样会重启已停止的 8 个调度器）")
    void shutdownNeverRebuildsTheRuntime(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("rotation.seconds", 60);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        HotfixTestSupport.install(host, "a.hotfix", rulesOnly("patch-a", "rotation.seconds: 300"));
        assertNull(loader.apply("a.hotfix"));
        int afterApply = host.runtimeReloads;
        assertEquals(1, afterApply, "加载补丁时重建一次运行时是正常的");

        loader.shutdown();

        assertEquals(afterApply, host.runtimeReloads,
                "H2：停服路径一次都不能重建运行时——那会把 sidebar/tab/boost… 重新 start 起来");
        assertEquals(60, host.config().getInt("rotation.seconds"), "内存配置要还原");
        assertTrue(loader.loadedIds().isEmpty(), "补丁要全部撤掉");
    }

    @Test
    @DisplayName("H2 停服路径：撤销补丁时写配置抛异常也不能把异常抛出去")
    void shutdownSwallowsFailures(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("rotation.seconds", 60);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        HotfixTestSupport.install(host, "a.hotfix", rulesOnly("patch-a", "rotation.seconds: 300"));
        assertNull(loader.apply("a.hotfix"));

        host.failWrites = true;

        assertDoesNotThrow(loader::shutdown,
                "H2：这一步抛异常会一路冒到 onDisable，把 storage.close() 拦在外面");
        assertTrue(host.warnings.stream().anyMatch(line -> line.contains("停服时撤销热更新")),
                "失败要留下告警，实际: " + host.warnings);
        assertTrue(loader.loadedIds().isEmpty(), "即使写回失败，也不再声称这些补丁还在加载中");
    }

    @Test
    @DisplayName("H2 源码级：onDisable 里撤销热更新自带 try/catch，且关库在它之后")
    void onDisableClosesStorageAfterHotfixTeardown() throws IOException {
        String source = Files.readString(PLUGIN_SRC, StandardCharsets.UTF_8);
        int onDisable = source.indexOf("public void onDisable()");
        int teardown = source.indexOf("hotfixes.shutdown()");
        // 带分号：注释里也出现过 "storage.close()"，找真正的调用点
        int close = source.indexOf("storage.close();", onDisable);

        assertTrue(onDisable >= 0, "找不到 onDisable()");
        assertTrue(teardown > onDisable, "onDisable 里必须调 hotfixes.shutdown()");
        assertTrue(close > teardown,
                "storage.close() 必须在撤销热更新之后，否则前面的异常会把关库拦住");
        assertTrue(source.substring(teardown, close).contains("catch"),
                "撤销热更新那段必须自带 try/catch，异常不许冒泡到 onDisable");
        assertFalse(source.contains("unloadAll()"),
                "停服路径上不许再调会重建运行时的 unloadAll()");
    }

    // ---------------- M1：两个补丁覆盖同一个键 ----------------

    @Test
    @DisplayName("M1 两补丁覆盖同一个键：卸载一个不影响另一个的覆盖")
    void unloadingOnePatchKeepsTheOtherOverride(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("demo.number", 100);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        HotfixTestSupport.install(host, "a.hotfix", rulesOnly("patch-a", "demo.number: 200"));
        HotfixTestSupport.install(host, "b.hotfix", rulesOnly("patch-b", "demo.number: 300"));
        assertNull(loader.apply("a.hotfix"));
        assertNull(loader.apply("b.hotfix"));
        assertEquals(300, host.config().getInt("demo.number"));

        assertNull(loader.unload("patch-a"));

        assertEquals(300, host.config().getInt("demo.number"),
                "M1：卸载 patch-a 不能把 patch-b 的 300 顶掉（原来是回退成 100）");
        assertEquals(List.of("patch-b"), loader.loadedIds(),
                "patch-b 仍记录为已加载，所以内存里就必须还是它的值");
        assertEquals(300, ((Number) loader.detail("patch-b").rules().get("demo.number")).intValue());

        assertNull(loader.unload("patch-b"));
        assertEquals(100, host.config().getInt("demo.number"),
                "最后一个覆盖者卸载后，还原本来的 100");
        assertTrue(loader.summaries().isEmpty());
    }

    @Test
    @DisplayName("M1 三层叠加：按栈序逐层回退，不会一次跳到最底")
    void threeLayersUnwindOneByOne(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("demo.number", 100);
        HotfixLoader loader = new HotfixLoader(host, permissive(data));

        for (String[] patch : new String[][]{
                {"a.hotfix", "patch-a", "200"}, {"b.hotfix", "patch-b", "300"},
                {"c.hotfix", "patch-c", "400"}}) {
            HotfixTestSupport.install(host, patch[0],
                    rulesOnly(patch[1], "demo.number: " + patch[2]));
            assertNull(loader.apply(patch[0]));
        }
        assertNull(loader.unload("patch-c"));
        assertEquals(300, host.config().getInt("demo.number"));
        assertNull(loader.unload("patch-a"));
        assertEquals(300, host.config().getInt("demo.number"),
                "抽掉栈中间的 a，栈顶仍是 b 的 300");
        assertNull(loader.unload("patch-b"));
        assertEquals(100, host.config().getInt("demo.number"));
    }

    // ---------------- M2：模块 enable() 失败要撤干净 ----------------

    @Test
    @DisplayName("M2 模块 enable() 抛异常：监听器与任务必须被 disable() 一起撤掉")
    void moduleEnableFailureRollsBackSideEffects(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        host.config().set("rotation.seconds", 60);
        ThrowingModule module = new ThrowingModule();
        host.forcedModule = module;

        HotfixLoader loader = new HotfixLoader(host, permissive(data));
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: patch-mod\napi: 2\nmodule: demo.Throwing\n"
                        + "rules:\n  rotation.seconds: 300\n"));
        entries.put("demo/Throwing.class", new byte[]{1, 2, 3, 4});
        HotfixTestSupport.install(host, "mod.hotfix", entries);

        String error = loader.apply("mod.hotfix");

        assertNotNull(error, "enable() 抛异常时加载必须失败");
        assertTrue(error.contains("模块初始化失败"), "失败原因要说清楚，实际: " + error);
        assertTrue(module.disableCalled,
                "M2：失败路径上必须调 disable()，否则监听器会挂在已关闭的 ClassLoader 上");
        assertEquals(0, module.listeners, "监听器必须被撤销");
        assertEquals(0, module.tasks, "排出去的任务必须被撤销");
        assertEquals(60, host.config().getInt("rotation.seconds"), "配置覆盖要回滚");
        assertTrue(loader.loadedIds().isEmpty(), "失败的补丁不能出现在 /lb hotfix list 里");
        assertNull(loader.detail("patch-mod"), "info 也查不到它");
    }

    // ---------------- M3：上限按真实解压字节数 ----------------

    @Test
    @DisplayName("M3 包体积闸门：声明 64 字节、实际解压 4MB 的包必须被拒")
    void patchBytesLimitUsesRealBytes(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                permissive(data).withMaxPatchBytes(1024 * 1024));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: fat\napi: 2\n"));
        // 4MB 的零：deflate 之后只有几 KB，包本身远小于上限
        entries.put("filler.bin", new byte[4 * 1024 * 1024]);
        Path patch = HotfixTestSupport.install(host, "fat.hotfix", entries);
        HotfixTestSupport.forgeUncompressedSize(patch, 64);

        String error = loader.apply("fat.hotfix");

        assertNotNull(error, "M3：声明尺寸撒谎不能绕过体积闸门");
        assertTrue(error.contains("实际解压后"), "拒绝原因要说明是真实字节超限，实际: " + error);
        assertTrue(loader.loadedIds().isEmpty());
    }

    @Test
    @DisplayName("M3 class 体积闸门：声明 64 字节、实际 512KB 的 class 必须被拒")
    void classBytesLimitUsesRealBytes(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host,
                permissive(data).withMaxClassBytes(64L * 1024L));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: fat-class\napi: 2\nmodule: demo.Fat\n"));
        entries.put("demo/Fat.class", new byte[512 * 1024]);
        Path patch = HotfixTestSupport.install(host, "fat-class.hotfix", entries);
        HotfixTestSupport.forgeUncompressedSize(patch, 64);

        String error = loader.apply("fat-class.hotfix");

        assertNotNull(error, "M3：class 体积闸门也要按真实字节");
        assertTrue(error.contains("class 文件实际解压后"), "实际: " + error);
        assertTrue(loader.loadedIds().isEmpty());
    }

    @Test
    @DisplayName("M3 class 个数闸门独立生效（与体积无关）")
    void classCountLimitIsIndependent(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixLoader loader = new HotfixLoader(host, permissive(data).withMaxClassFiles(2));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: many-class\napi: 2\nmodule: demo.Many\n"));
        entries.put("demo/A.class", new byte[]{1});
        entries.put("demo/B.class", new byte[]{2});
        entries.put("demo/C.class", new byte[]{3});
        HotfixTestSupport.install(host, "many-class.hotfix", entries);

        String error = loader.apply("many-class.hotfix");

        assertNotNull(error, "M3：class 个数必须单独设闸");
        assertTrue(error.contains("class 文件有 3 个"), "实际: " + error);
    }

    // ---------------- 工具 ----------------

    private static HotfixPolicy permissive(Path data) {
        return HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false);
    }

    /** 一个只有规则、没有模块的补丁包。 */
    private static LinkedHashMap<String, byte[]> rulesOnly(String id, String rules) {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8(
                "id: " + id + "\napi: 2\ndescription: 回归用例\nrules:\n"
                        + rules.replace("\n", "\n  ").replaceFirst("^", "  ") + "\n"));
        return entries;
    }

    /** 模拟「磁盘上的 config.yml」：reloadConfig() 读出来的那一份。 */
    private static YamlConfiguration diskConfig(Object... pairs) {
        YamlConfiguration config = new YamlConfiguration();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            config.set(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return config;
    }

    /**
     * 一个 {@code enable()} 先注册监听器 / 排任务、然后抛异常的模块。
     *
     * <p>真实的模块会拿 {@code plugin.getServer().getPluginManager()}；这里只记数字，
     * 判据是「失败后 {@code disable()} 有没有被调用、副作用有没有被清掉」。</p>
     */
    static final class ThrowingModule implements HotfixModule {
        boolean disableCalled;
        int listeners;
        int tasks;

        @Override
        public void enable(LiteBrawlPlugin plugin, FileConfiguration manifest) throws Exception {
            listeners = 1;
            tasks = 1;
            throw new IllegalStateException("初始化到一半失败");
        }

        @Override
        public void disable() {
            disableCalled = true;
            listeners = 0;
            tasks = 0;
        }
    }
}
