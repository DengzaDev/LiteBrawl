package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 热更新加载器：扫描 / 加载 / 卸载 / 事务回滚 / 统计。
 *
 * <p>沿用原版的打包形态与 manifest 语义（{@code .hotfix} zip + 根目录 {@code hotfix.yml}，
 * {@code api} 保持 2 不升版），但把「代码能力」与「声明式能力」分成两级权限，
 * 并补上原版缺的闸门：来源路径限制、签名校验、动作面白名单、规则键策略。</p>
 *
 * <p>能力边界：</p>
 * <ul>
 *   <li>L1 声明式补丁：只改内存里的 config + 发通知类动作，三个档位都允许；</li>
 *   <li>L2 代码补丁：包里带 {@code .class}，strict 档禁止，balanced 档要求签名，permissive 档放行。</li>
 * </ul>
 *
 * <p>事务顺序沿用原版：<b>先备模块 → 再动配置 → 失败则回滚配置 + 关 ClassLoader</b>。
 * 动作放在模块启用成功之后执行，避免「模块没起来但广播已经说生效了」。</p>
 */
public final class HotfixLoader {

    /** 当前支持的最高格式版本。沿用 v2，不升版（升了等于作废所有历史补丁）。 */
    public static final int API_VERSION = 2;

    /** 补丁目录名，固定不可配置。 */
    public static final String FOLDER_NAME = "HotFix";

    /**
     * 宿主：把插件相关的部分抽出来。
     *
     * <p>生产环境用 {@link BukkitHost}（包住真实的插件）；单元测试塞一个假实现，
     * 于是加载器的判据可以在不起服的情况下跑。</p>
     */
    public interface Host {
        /** 插件数据目录。 */
        Path dataFolder();

        /** 内存里的配置（热更新只改它，不落库）。 */
        FileConfiguration config();

        /** 把一批覆盖写进内存配置。 */
        void applyOverrides(Map<String, Object> overrides);

        /** 重建运行时组件（卸载补丁还原配置后要调）。 */
        void reloadRuntime();

        void log(String message);

        void warn(String message);

        /** 真实插件实例；单元测试里为 null。 */
        LiteBrawlPlugin plugin();

        /** 插件版本号（{@code requires} 匹配用）。 */
        String pluginVersion();
    }

    /** 真实插件的宿主实现。 */
    private static final class BukkitHost implements Host {
        private final LiteBrawlPlugin plugin;

        BukkitHost(LiteBrawlPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public Path dataFolder() {
            return plugin.getDataFolder().toPath();
        }

        @Override
        public FileConfiguration config() {
            return plugin.getConfig();
        }

        @Override
        public void applyOverrides(Map<String, Object> overrides) {
            // 走插件自己的实现：写进内存 config 之后立刻重建运行时（原版语义）
            plugin.applyRuntimeOverrides(overrides);
        }

        @Override
        public void reloadRuntime() {
            plugin.reloadRuntime();
        }

        @Override
        public void log(String message) {
            plugin.getLogger().info("[热更新] " + message);
        }

        @Override
        public void warn(String message) {
            plugin.getLogger().warning("[热更新] " + message);
        }

        @Override
        public LiteBrawlPlugin plugin() {
            return plugin;
        }

        @Override
        public String pluginVersion() {
            return plugin.getPluginMeta().getVersion();
        }
    }

    /** 一个已加载补丁的摘要（只给数据，文本由命令层按语言文件渲染）。 */
    public record PatchSummary(String id,
                                String description,
                                int ruleCount,
                                boolean hasModule,
                                String source) {
    }

    /** 一个已加载补丁的详情（只给数据，文本由命令层按语言文件渲染）。 */
    public record PatchInfo(String id,
                            String source,
                            String description,
                            String moduleName,
                            String fingerprint,
                            Map<String, Object> rules,
                            List<String> warnedKeys,
                            long loadedAt) {
    }

    /** 只校验不加载的结果（只给数据，文本由命令层按语言文件渲染）。 */
    public record CheckResult(Failure failure,
                               String failureDetail,
                               boolean apiOk,
                               int api,
                               String id,
                               String requires,
                               boolean requiresOk,
                               boolean signatureChecked,
                               boolean signatureOk,
                               String signatureDetail,
                               int classCount,
                               long classBytes,
                               boolean codePatchAllowed,
                               int ruleCount,
                               List<String> deniedKeys,
                               List<String> warnedKeys,
                               int actionCount,
                               String actionError) {
    }

    /** 校验阶段的致命失败原因。 */
    public enum Failure {
        /** 一切正常。 */
        NONE,
        /** 补丁目录里找不到这个文件。 */
        MISSING_FILE,
        /** 包里没有根目录的 hotfix.yml。 */
        MISSING_MANIFEST,
        /** 文件读不出来。 */
        UNREADABLE
    }

    /** 一个已加载的补丁。 */
    private static final class Loaded {
        private final String id;
        private final String description;
        private final HotfixModule module;
        private final URLClassLoader loader;
        private final Map<String, Object> rules;
        private final Map<String, Object> previous;
        private final String moduleName;
        private final String source;
        private final String fingerprint;
        private final List<String> warnedKeys;
        private final long loadedAt;

        Loaded(String id, String description, HotfixModule module, URLClassLoader loader,
               Map<String, Object> rules, Map<String, Object> previous, String moduleName,
               String source, String fingerprint, List<String> warnedKeys) {
            this.id = id;
            this.description = description;
            this.module = module;
            this.loader = loader;
            this.rules = rules;
            this.previous = previous;
            this.moduleName = moduleName;
            this.source = source;
            this.fingerprint = fingerprint;
            this.warnedKeys = List.copyOf(warnedKeys);
            this.loadedAt = System.currentTimeMillis();
        }
    }

    /** 拒绝一个补丁包。 */
    private static final class PatchRejected extends Exception {
        PatchRejected(String message) {
            super(message);
        }
    }

    /** 包结构检查的结果。 */
    private static final class PackageInfo {
        private int classCount;
        private long classBytes;
        private boolean hasClass;
    }

    private final Host host;
    private volatile HotfixPolicy policy;
    private volatile HotfixVerifier verifier;
    private volatile HotfixActionRunner runner;
    private final File folder;
    private final Map<String, Loaded> loaded =
            java.util.Collections.synchronizedMap(new LinkedHashMap<>());

    /** 生产构造：包住真实的插件。 */
    public HotfixLoader(LiteBrawlPlugin plugin, HotfixPolicy policy) {
        this(new BukkitHost(plugin), policy);
    }

    /** 用自定义宿主构造（单元测试走这条）。 */
    public HotfixLoader(Host host, HotfixPolicy policy) {
        this.host = host;
        this.folder = new File(host.dataFolder().toFile(), FOLDER_NAME);
        applyPolicy(policy);
    }

    /**
     * 换一份策略快照。
     *
     * <p>档位是运行时配置项：服主改完 config.yml 执行 {@code /lb reload} 就要立刻生效，
     * 不用发新 jar。所以策略不能是final，得能在 reload 时换掉。</p>
     *
     * <p>已经加载的补丁不会被卸载（它们的配置覆盖仍在内存里），但之后新加载的补丁
     * 与新执行的动作都会按新策略判定。</p>
     */
    public void setPolicy(HotfixPolicy policy) {
        applyPolicy(policy);
    }

    private void applyPolicy(HotfixPolicy policy) {
        this.policy = policy;
        this.verifier = new HotfixVerifier(policy);
        this.runner = new HotfixActionRunner(policy, host.plugin());
        for (String warning : policy.warnings()) {
            host.warn(warning);
        }
        String legacy = policy.legacyAutoLoadWarning();
        if (legacy != null) {
            host.warn(legacy);
        }
    }

    /** 补丁目录（固定 {@code <数据目录>/HotFix/}）。 */
    public File folder() {
        return folder;
    }

    /** 策略快照。 */
    public HotfixPolicy policy() {
        return policy;
    }

    public void ensureFolder() {
        if (!folder.exists() && !folder.mkdirs()) {
            host.warn("无法创建 " + FOLDER_NAME + " 目录: " + folder.getAbsolutePath());
        }
    }

    /**
     * 启动时自动加载。
     *
     * <p>{@code hotfix.enabled} 或 {@code hotfix.load-on-start} 任一为 false 都不加载。</p>
     */
    public void autoLoad() {
        if (!policy.enabled()) {
            host.log("热更新未启用（hotfix.enabled = false），不扫描 " + FOLDER_NAME + " 目录");
            return;
        }
        ensureFolder();
        if (!policy.loadOnStart()) {
            host.log("hotfix.load-on-start 未开启，启动时不自动加载补丁（用 /lb hotfix load <文件> 手动加载）");
            return;
        }
        File[] files = folder.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".hotfix"));
        if (files == null || files.length == 0) {
            host.log(FOLDER_NAME + " 目录里没有补丁");
            return;
        }
        List<String> sorted = new ArrayList<>();
        for (File file : files) {
            sorted.add(file.getName());
        }
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        for (String name : sorted) {
            String error = apply(name);
            if (error != null) {
                host.warn("自动加载热更新失败 " + name + ": " + error);
            }
        }
    }

    /**
     * 加载一个补丁文件（不带扩展名也可以）。
     *
     * @return null 表示成功，否则是失败原因
     */
    public String apply(String fileName) {
        if (!policy.enabled()) {
            return "热更新未启用（hotfix.enabled = false）";
        }
        ensureFolder();
        File file = resolve(fileName);
        if (file == null) {
            return "找不到文件: " + fileName + "（应放在 " + folder.getAbsolutePath() + "）";
        }
        String permissionError = checkFilePermissions(file.toPath());
        if (permissionError != null) {
            return "拒绝加载 " + file.getName() + "：" + permissionError;
        }

        String id = null;
        // 放在 try 外：异常时要用它回滚已应用的配置
        Map<String, Object> previous = new LinkedHashMap<>();
        HotfixModule module = null;
        URLClassLoader loader = null;
        try (ZipFile zip = new ZipFile(file)) {
            long fileSize = Files.size(file.toPath());
            if (fileSize > policy.maxPatchBytes()) {
                return "补丁包体积 " + fileSize + " 字节，超过上限 " + policy.maxPatchBytes() + " 字节";
            }

            ZipEntry manifestEntry = zip.getEntry("hotfix.yml");
            if (manifestEntry == null) {
                return "不是有效的 .hotfix：缺少 hotfix.yml";
            }
            String manifestText;
            try (InputStream in = zip.getInputStream(manifestEntry)) {
                manifestText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            FileConfiguration manifest = YamlConfiguration.loadConfiguration(new StringReader(manifestText));

            int api = manifest.getInt("api", 1);
            if (api > API_VERSION || api < 1) {
                return "hotfix.yml 的 api 是 " + api + "，当前插件支持 1.." + API_VERSION;
            }
            if (!manifest.getBoolean("enabled", true)) {
                return "这个热更新被标记为 enabled: false，已跳过";
            }

            String requires = manifest.getString("requires", "");
            if (!requires.isBlank() && !matchesVersion(requires, host.pluginVersion())) {
                return "这个热更新要求插件版本 " + requires + "，当前是 " + host.pluginVersion();
            }

            id = manifest.getString("id", stripExtension(file.getName()));
            if (loaded.containsKey(id)) {
                return "热更新 " + id + " 已经加载过了，先 /lb hotfix unload " + id;
            }
            for (String dependency : manifest.getStringList("load-after")) {
                if (!loaded.containsKey(dependency)) {
                    return "缺少依赖热更新: " + dependency + "（先加载它）";
                }
            }

            // 验签（strict / balanced 必填；permissive 跳过）
            HotfixVerifier.Result verification = verifier.verify(file.toPath());
            if (!verification.ok()) {
                return "拒绝加载 " + file.getName() + "：" + verification.error();
            }
            String fingerprint = verification.fingerprint();

            // 包结构检查
            PackageInfo info;
            String moduleName = manifest.getString("module");
            boolean hasModule = moduleName != null && !moduleName.isBlank();
            try {
                info = inspectPackage(zip);
                if (info.hasClass && !policy.allowCodePatches()) {
                    throw new PatchRejected("本档位（" + policy.level()
                            + "）不允许代码补丁：包内含有 .class 文件");
                }
                checkKind(manifest, info, hasModule);
            } catch (PatchRejected rejected) {
                return "拒绝加载 " + file.getName() + "：" + rejected.getMessage();
            }

            // 规则键策略：命中禁止前缀 → 整包拒绝；命中高影响前缀 → 放行但告警
            Map<String, Object> rules = new LinkedHashMap<>();
            List<String> warnedKeys = new ArrayList<>();
            ConfigurationSection ruleSection = manifest.getConfigurationSection("rules");
            if (ruleSection != null) {
                for (String key : ruleSection.getKeys(true)) {
                    Object value = ruleSection.get(key);
                    if (value instanceof ConfigurationSection) {
                        continue;
                    }
                    String path = key;
                    int listOp = 0; // 0 = 直接写值，1 = 追加到列表，2 = 从列表移除
                    if (path.endsWith("+")) {
                        listOp = 1;
                        path = path.substring(0, path.length() - 1).trim();
                    } else if (path.endsWith("-")) {
                        listOp = 2;
                        path = path.substring(0, path.length() - 1).trim();
                    }
                    HotfixPolicy.RuleVerdict verdict = policy.classifyRuleKey(path);
                    if (verdict == HotfixPolicy.RuleVerdict.DENY) {
                        return "拒绝加载 " + id + "：规则键 " + path + " 命中永远禁止的前缀";
                    }
                    if (verdict == HotfixPolicy.RuleVerdict.WARN) {
                        warnedKeys.add(path);
                        host.warn("热更新 " + id + " 覆盖了高影响的配置键 " + path);
                    }
                    previous.putIfAbsent(path, host.config().get(path));
                    if (listOp == 0) {
                        rules.put(path, resolveRuleValue(path, value));
                    } else {
                        rules.put(path, mergeList(rules, path, value, listOp == 1));
                    }
                }
            }

            // 动作面白名单：任何一条不合法 → 整包拒绝
            String actionError = runner.validate(manifest.getStringList("actions"));
            if (actionError != null) {
                return "拒绝加载 " + id + "：" + actionError;
            }

            // 0) 先把模块准备好（解压 + 类校验 + 实例化）。
            //    放在动配置之前，这样「模块根本加载不了」不会留下改过的配置。
            if (hasModule) {
                File cacheDir = new File(folder, ".cache/" + sanitize(id));
                int extracted = extractClasses(zip, cacheDir);
                if (extracted == 0) {
                    return "manifest 声明了 module，但压缩包里没有任何 .class 文件";
                }
                ClassLoader parent = parentClassLoader();
                // 只能加载「从未加载过的新类名」：同名类已经被父加载器装过就换不了
                if (parent.getResource(moduleName.replace('.', '/') + ".class") != null) {
                    return "模块类名 " + moduleName + " 已经被加载过，热更新只能加载新类名";
                }
                loader = new URLClassLoader(new URL[]{cacheDir.toURI().toURL()}, parent);
                // initialize=false：先只加载不初始化，避免模块的静态初始化块在校验前就跑起来
                Class<?> raw = Class.forName(moduleName, false, loader);
                if (!HotfixModule.class.isAssignableFrom(raw)) {
                    closeLoader(loader);
                    loader = null;
                    return moduleName + " 没有实现 " + HotfixModule.class.getName();
                }
                module = (HotfixModule) raw.getDeclaredConstructor().newInstance();
            }

            // 1) 规则：覆盖内存里的 config
            if (!rules.isEmpty()) {
                host.applyOverrides(rules);
            }

            // 2) 启用模块。这一步可能当场抛异常（模块自己的初始化代码），
            //    此时配置已经改了，必须回滚，否则会留下「配置生效但模块没起来」的半成品状态。
            if (module != null) {
                try {
                    module.enable(host.plugin(), manifest);
                } catch (Exception ex) {
                    host.warn("热更新 " + id + " 的模块初始化失败，回滚配置: " + ex);
                    rollbackConfig(previous);
                    closeLoader(loader);
                    loader = null;
                    return "模块初始化失败，已回滚配置: " + ex.getMessage();
                }
            }

            // 3) 动作（全部成功之后才发，避免「广播说生效了其实没生效」）
            for (String action : manifest.getStringList("actions")) {
                runner.run(action);
            }

            String description = manifest.getString("description", "");
            loaded.put(id, new Loaded(id, description, module, loader, rules, previous,
                    hasModule ? moduleName : "", file.getName(), fingerprint, warnedKeys));

            // 自动关闭：auto-disable-after 秒后自己 unload 并还原配置，适合「临时活动加成」
            int autoDisable = manifest.getInt("auto-disable-after", 0);
            if (autoDisable > 0) {
                scheduleAutoDisable(id, autoDisable);
            }

            host.log("热更新已应用: " + id
                    + (rules.isEmpty() ? "" : "（覆盖 " + rules.size() + " 项配置）")
                    + (module == null ? "" : "（模块 " + moduleName + "）")
                    + (fingerprint.isEmpty() ? "" : "（签名 " + fingerprint + "）")
                    + (autoDisable > 0 ? "（" + autoDisable + " 秒后自动关闭）" : ""));
            return null;
        } catch (Exception ex) {
            host.warn("应用热更新 " + id + " 失败: " + ex);
            if (id != null) {
                loaded.remove(id);
            }
            // 中途失败：把已经改掉的配置还原，别留半成品
            rollbackConfig(previous);
            closeLoader(loader);
            return ex.getClass().getSimpleName() + ": " + ex.getMessage();
        }
    }

    /** 卸载并还原被覆盖的配置。 */
    public String unload(String id) {
        Loaded entry = loaded.remove(id);
        if (entry == null) {
            return "没有加载过热更新: " + id;
        }
        try {
            if (entry.module != null) {
                entry.module.disable();
            }
        } catch (RuntimeException ex) {
            host.warn("热更新 " + id + " 的模块卸载失败: " + ex);
        }
        closeLoader(entry.loader);
        if (!entry.previous.isEmpty()) {
            // 写回原值并重建运行时（applyOverrides 内部已经带上了 reloadRuntime）
            host.applyOverrides(entry.previous);
            host.log("已还原 " + entry.previous.size() + " 项被热更新改动过的配置");
        }
        return null;
    }

    /** 卸载后重新加载同一个文件（改完 .hotfix 不用重启）。 */
    public String reload(String id) {
        Loaded entry = loaded.get(id);
        if (entry == null) {
            return apply(id);
        }
        String source = entry.source;
        String error = unload(id);
        if (error != null) {
            return error;
        }
        return apply(source);
    }

    /** 重新加载全部已加载的补丁。 */
    public int reloadAll() {
        List<String> ids = loadedIds();
        int count = 0;
        for (String id : ids) {
            if (reload(id) == null) {
                count++;
            }
        }
        return count;
    }

    /**
     * 已加载补丁的摘要（只给数据）。
     *
     * <p>文本由命令层按语言文件渲染——插件里的管理类文案要走 i18n，
     * 核心类不该自己拼中文。</p>
     */
    public List<PatchSummary> summaries() {
        List<PatchSummary> out = new ArrayList<>();
        synchronized (loaded) {
            for (Loaded entry : loaded.values()) {
                out.add(new PatchSummary(entry.id,
                        entry.description == null ? "" : entry.description,
                        entry.rules.size(),
                        entry.module != null,
                        entry.source));
            }
        }
        return out;
    }

    /** 某个已加载补丁的详情（只给数据）；没加载过返回 null。 */
    public PatchInfo detail(String id) {
        Loaded entry = loaded.get(id);
        if (entry == null) {
            return null;
        }
        return new PatchInfo(entry.id,
                entry.source,
                entry.description == null ? "" : entry.description,
                entry.moduleName,
                entry.fingerprint,
                Map.copyOf(entry.rules),
                entry.warnedKeys,
                entry.loadedAt);
    }

    /**
     * 只校验文件结构，不加载（只给数据）。
     *
     * <p>总开关关着时直接回 {@code Failure.MISSING_FILE}：不碰目录，也不给补丁内容。</p>
     */
    public CheckResult check(String fileName) {
        if (!policy.enabled()) {
            return new CheckResult(Failure.MISSING_FILE, "hotfix.enabled = false",
                    false, 0, "", "", true, false, false, "", 0, 0L, false,
                    0, List.of(), List.of(), 0, null);
        }
        File file = resolve(fileName);
        if (file == null) {
            return new CheckResult(Failure.MISSING_FILE, fileName,
                    false, 0, "", "", true, false, false, "", 0, 0L, false,
                    0, List.of(), List.of(), 0, null);
        }
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry entry = zip.getEntry("hotfix.yml");
            if (entry == null) {
                return new CheckResult(Failure.MISSING_MANIFEST, fileName,
                        false, 0, "", "", true, false, false, "", 0, 0L, false,
                        0, List.of(), List.of(), 0, null);
            }
            String text;
            try (InputStream in = zip.getInputStream(entry)) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            FileConfiguration manifest = YamlConfiguration.loadConfiguration(new StringReader(text));
            int api = manifest.getInt("api", 1);
            boolean apiOk = api >= 1 && api <= API_VERSION;
            String id = manifest.getString("id", "");
            String requires = manifest.getString("requires", "");
            boolean requiresOk = requires.isBlank() || matchesVersion(requires, host.pluginVersion());

            HotfixVerifier.Result verification = verifier.verify(file.toPath());
            boolean signatureOk = verification.ok();
            boolean signatureChecked = verification.checked();
            String signatureDetail = signatureOk
                    ? (signatureChecked ? verification.fingerprint() : verification.error())
                    : verification.error();

            int classCount = 0;
            long classBytes = 0L;
            boolean codeAllowed = true;
            try {
                PackageInfo info = inspectPackage(zip);
                classCount = info.classCount;
                classBytes = info.classBytes;
                codeAllowed = !(info.hasClass && !policy.allowCodePatches());
            } catch (PatchRejected rejected) {
                return new CheckResult(Failure.UNREADABLE, rejected.getMessage(),
                        apiOk, api, id, requires, requiresOk, signatureChecked, signatureOk,
                        signatureDetail, classCount, classBytes, codeAllowed,
                        0, List.of(), List.of(), 0, null);
            }

            ConfigurationSection rules = manifest.getConfigurationSection("rules");
            int ruleCount = 0;
            List<String> denied = new ArrayList<>();
            List<String> warned = new ArrayList<>();
            if (rules != null) {
                for (String key : rules.getKeys(true)) {
                    if (rules.get(key) instanceof ConfigurationSection) {
                        continue;
                    }
                    ruleCount++;
                    String path = key.endsWith("+") || key.endsWith("-")
                            ? key.substring(0, key.length() - 1).trim() : key;
                    HotfixPolicy.RuleVerdict verdict = policy.classifyRuleKey(path);
                    if (verdict == HotfixPolicy.RuleVerdict.DENY) {
                        denied.add(path);
                    } else if (verdict == HotfixPolicy.RuleVerdict.WARN) {
                        warned.add(path);
                    }
                }
            }

            List<String> actions = manifest.getStringList("actions");
            String actionError = runner.validate(actions);

            return new CheckResult(Failure.NONE, "",
                    apiOk, api, id, requires, requiresOk, signatureChecked, signatureOk,
                    signatureDetail, classCount, classBytes, codeAllowed,
                    ruleCount, List.copyOf(denied), List.copyOf(warned),
                    actions.size(), actionError);
        } catch (Exception ex) {
            return new CheckResult(Failure.UNREADABLE, ex.getMessage(),
                    false, 0, "", "", true, false, false, "", 0, 0L, false,
                    0, List.of(), List.of(), 0, null);
        }
    }

    /** 把某个热更新当前覆盖的配置导出成一个新的 .hotfix。 */
    public String export(String id) {
        Loaded entry = loaded.get(id);
        if (entry == null) {
            return "没有加载过热更新: " + id;
        }
        if (entry.rules.isEmpty()) {
            return "这个热更新没有任何配置覆盖，没什么可导出的";
        }
        File outDir = new File(folder, "exports");
        if (!outDir.exists() && !outDir.mkdirs()) {
            return "无法创建导出目录: " + outDir.getAbsolutePath();
        }
        // id 来自 hotfix.yml，恶意写法（../../x）能写到目录外，这里先净化
        File target = new File(outDir, sanitize(id) + "-export.hotfix");
        try {
            Path root = outDir.toPath().toRealPath();
            if (!target.toPath().normalize().startsWith(root)) {
                return "导出的 id 不合法: " + id;
            }
        } catch (IOException ex) {
            return "导出目录不可用: " + ex.getMessage();
        }
        StringBuilder yaml = new StringBuilder();
        yaml.append("id: ").append(sanitize(id)).append("-export\n");
        yaml.append("api: ").append(API_VERSION).append('\n');
        yaml.append("description: 由 /lb hotfix export 导出\n");
        yaml.append("rules:\n");
        for (Map.Entry<String, Object> rule : entry.rules.entrySet()) {
            yaml.append("  ").append(rule.getKey()).append(": ")
                    .append(formatYamlValue(rule.getValue())).append('\n');
        }
        try (var zipOut = new java.util.zip.ZipOutputStream(Files.newOutputStream(target.toPath()))) {
            zipOut.putNextEntry(new ZipEntry("hotfix.yml"));
            zipOut.write(yaml.toString().getBytes(StandardCharsets.UTF_8));
            zipOut.closeEntry();
        } catch (IOException ex) {
            return "导出失败: " + ex.getMessage();
        }
        return null;
    }

    /** 已加载补丁的 id 列表。 */
    public List<String> loadedIds() {
        synchronized (loaded) {
            return new ArrayList<>(loaded.keySet());
        }
    }

    /** 卸载全部补丁（停服时调用）。 */
    public void unloadAll() {
        for (String id : loadedIds()) {
            unload(id);
        }
    }

    // ---------------- 包结构检查 ----------------

    /**
     * 文件权限检查（设计文档 §3.1）。
     *
     * <p>POSIX 下要求补丁文件的属主是运行用户，且 group / other <b>不可写</b>——
     * 否则别的本机用户能改这个包，等于绕过签名（签名验的是内容，但内容能被换）。</p>
     *
     * <p>Windows 跳过（ACL 语义不同），改由「目录必须在数据目录内 + 拒绝链接」兜底。</p>
     *
     * @return null 表示通过；否则是拒绝原因
     */
    private String checkFilePermissions(Path file) {
        try {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> permissions =
                    Files.getPosixFilePermissions(file);
            if (permissions.contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)) {
                return "补丁文件对同组 / 其它用户可写（" + permissions + "），请改成只有属主可写";
            }
            java.nio.file.attribute.UserPrincipal owner = Files.getOwner(file);
            String current = System.getProperty("user.name");
            if (owner != null && current != null && !owner.getName().equals(current)) {
                return "补丁文件的属主是 " + owner.getName() + "，与运行用户 " + current
                        + " 不一致（请把文件交给运行用户的服务器进程）";
            }
        } catch (UnsupportedOperationException ex) {
            // Windows：没有 POSIX 权限位，跳过
        } catch (IOException ex) {
            return "读不到补丁文件的权限信息: " + ex.getMessage();
        }
        return null;
    }

    /**
     * 检查包结构：重名条目、越界路径、class 数量与体积上限。
     *
     * @throws PatchRejected 命中任一条即拒绝整包
     */
    private PackageInfo inspectPackage(ZipFile zip) throws PatchRejected, IOException {
        PackageInfo info = new PackageInfo();
        java.util.Set<String> seen = new java.util.HashSet<>();
        long totalBytes = 0L;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) {
                continue;
            }
            if (name == null || name.isEmpty()) {
                throw new PatchRejected("压缩包里有一个空名字的条目");
            }
            if (!seen.add(name)) {
                throw new PatchRejected("压缩包里有重名条目（zip 走私）: " + name);
            }
            if (isAbsoluteEntryName(name)) {
                throw new PatchRejected("压缩包条目是绝对路径，拒绝解压: " + name);
            }
            if (hasDotDotSegment(name)) {
                throw new PatchRejected("压缩包条目里有 .. 路径穿越，拒绝解压: " + name);
            }
            long size = entry.getSize();
            if (size > 0) {
                totalBytes += size;
            }
            if (name.endsWith(".class")) {
                info.hasClass = true;
                info.classCount++;
                info.classBytes += size < 0 ? 0L : size;
            }
        }
        // 防 zip 炸弹：包本身不大，但解压后可以非常大
        if (totalBytes > policy.maxPatchBytes()) {
            throw new PatchRejected("压缩包解压后共 " + totalBytes + " 字节，超过上限 "
                    + policy.maxPatchBytes() + " 字节");
        }
        if (info.classCount > policy.maxClassFiles()) {
            throw new PatchRejected("包里的 class 文件有 " + info.classCount + " 个，超过上限 "
                    + policy.maxClassFiles() + " 个");
        }
        if (info.classBytes > policy.maxClassBytes()) {
            throw new PatchRejected("包里的 class 文件共 " + info.classBytes + " 字节，超过上限 "
                    + policy.maxClassBytes() + " 字节");
        }
        return info;
    }

    /** 条目名是不是绝对路径（含 Windows 盘符与 UNC）。 */
    static boolean isAbsoluteEntryName(String name) {
        if (name.startsWith("/") || name.startsWith("\\")) {
            return true;
        }
        return name.length() >= 2 && name.charAt(1) == ':'
                && Character.isLetter(name.charAt(0));
    }

    /** 条目名里有没有 {@code ..} 路径段。 */
    static boolean hasDotDotSegment(String name) {
        for (String part : name.split("[/\\\\]")) {
            if ("..".equals(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code kind} 的一致性检查。
     *
     * <p>没写 {@code kind} 时按包里有没有 {@code .class} 推断；显式写 {@code kind: rules}
     * 却带 {@code .class} 的按违规处理（整包拒绝），避免用声明骗过检查。</p>
     */
    private void checkKind(FileConfiguration manifest, PackageInfo info, boolean hasModule)
            throws PatchRejected {
        String rawKind = manifest.getString("kind");
        boolean declared = rawKind != null && !rawKind.isBlank();
        String kind = declared ? rawKind.trim().toLowerCase(Locale.ROOT) : null;
        if (declared && !kind.equals("rules") && !kind.equals("code")) {
            throw new PatchRejected("hotfix.yml 的 kind 无法识别: " + rawKind + "（可选 rules / code）");
        }
        if (declared && kind.equals("rules")) {
            if (info.hasClass) {
                throw new PatchRejected("hotfix.yml 声明 kind: rules，但压缩包里含有 .class 文件");
            }
            if (hasModule) {
                throw new PatchRejected("hotfix.yml 声明 kind: rules，却同时声明了 module");
            }
            return;
        }
        if (declared && kind.equals("code")) {
            if (!info.hasClass) {
                throw new PatchRejected("hotfix.yml 声明 kind: code，但压缩包里没有任何 .class 文件");
            }
            return;
        }
        // 没写 kind：按包里有没有 .class 推断
        if (hasModule && !info.hasClass) {
            throw new PatchRejected("manifest 声明了 module，但压缩包里没有任何 .class 文件");
        }
        if (!hasModule && info.hasClass) {
            throw new PatchRejected("压缩包里含有 .class 文件，但 hotfix.yml 没有声明 module");
        }
    }

    // ---------------- 解压与类加载 ----------------

    /**
     * 把 zip 条目名解析成缓存目录下的安全路径。
     *
     * @return 合法路径；越界（{@code ../} 穿越、绝对路径）返回 null
     */
    static Path resolveSafe(Path root, String relative) {
        if (root == null || relative == null || relative.isBlank()) {
            return null;
        }
        Path normalizedRoot = root.normalize();
        Path target = normalizedRoot.resolve(relative).normalize();
        return target.startsWith(normalizedRoot) ? target : null;
    }

    /** 解压包里的 .class 条目（其余条目一律忽略，但照样参与摘要计算）。 */
    private int extractClasses(ZipFile zip, File cacheDir) throws IOException {
        Path root = cacheDir.toPath().normalize();
        clearDirectory(root);
        Files.createDirectories(root);
        int count = 0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (!name.endsWith(".class") || entry.isDirectory()) {
                continue;
            }
            String relative = name.startsWith("classes/") ? name.substring("classes/".length()) : name;
            Path target = resolveSafe(root, relative);
            if (target == null) {
                throw new IOException("拒绝解压可疑路径（可能越界）: " + name);
            }
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (InputStream in = zip.getInputStream(entry)) {
                Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            count++;
        }
        return count;
    }

    /** 清空缓存目录（只删这个目录里的东西，不碰目录本身与它的父目录）。 */
    private void clearDirectory(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        Path normalized = root.normalize();
        try (java.util.stream.Stream<Path> walk = Files.walk(normalized)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                if (path.equals(normalized)) {
                    continue;
                }
                if (!path.normalize().startsWith(normalized)) {
                    continue;
                }
                Files.deleteIfExists(path);
            }
        }
    }

    private ClassLoader parentClassLoader() {
        LiteBrawlPlugin plugin = host.plugin();
        if (plugin != null) {
            return plugin.getClass().getClassLoader();
        }
        return HotfixLoader.class.getClassLoader();
    }

    private void closeLoader(URLClassLoader loader) {
        if (loader == null) {
            return;
        }
        try {
            loader.close();
        } catch (IOException ex) {
            host.warn("关闭热更新 ClassLoader 失败: " + ex.getMessage());
        }
    }

    private void scheduleAutoDisable(String id, int seconds) {
        LiteBrawlPlugin plugin = host.plugin();
        if (plugin == null) {
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (loaded.containsKey(id)) {
                host.log("热更新 " + id + " 到时自动关闭");
                unload(id);
            }
        }, seconds * 20L);
    }

    // ---------------- 规则语义 ----------------

    /**
     * 规则值的三种写法：
     * <pre>
     * key: 10         覆盖
     * key: "+10"      在当前值上加 10
     * key: "-5"       在当前值上减 5
     * key: remove     删除这个键
     * </pre>
     */
    private Object resolveRuleValue(String key, Object value) {
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.equalsIgnoreCase("remove")) {
                return null;
            }
            if (trimmed.length() > 1 && (trimmed.startsWith("+") || trimmed.startsWith("-"))) {
                String number = trimmed.substring(1);
                if (isNumber(number)) {
                    double current = host.config().getDouble(key, 0.0D);
                    double delta = Double.parseDouble(number);
                    double result = trimmed.startsWith("+") ? current + delta : current - delta;
                    return isIntegral(result) ? (Object) (long) result : (Object) result;
                }
            }
        }
        return value;
    }

    /**
     * 列表规则：键名以 {@code +} 结尾表示追加、以 {@code -} 结尾表示移除。
     *
     * <p>必须基于「本次已累积的结果」而不是配置文件原值：同一路径可能既有 + 又有 -，
     * 各自从原值出发的话，后处理的那条会把先处理的那条整个覆盖掉。</p>
     */
    private List<String> mergeList(Map<String, Object> rules, String path, Object value, boolean add) {
        List<String> current = new ArrayList<>();
        Object pending = rules.get(path);
        List<?> base = pending instanceof List<?> list ? list : host.config().getList(path);
        if (base != null) {
            for (Object item : base) {
                current.add(String.valueOf(item));
            }
        }
        List<String> delta = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                delta.add(String.valueOf(item));
            }
        } else if (value != null) {
            delta.add(String.valueOf(value));
        }
        if (add) {
            current.addAll(delta);
        } else {
            current.removeAll(delta);
        }
        return current;
    }

    /** 把 previous 里记录的原始值写回内存配置（null 表示这个键原本不存在，会被删掉）。 */
    private void rollbackConfig(Map<String, Object> previous) {
        if (previous == null || previous.isEmpty()) {
            return;
        }
        try {
            host.applyOverrides(previous);
            host.log("已回滚 " + previous.size() + " 项被热更新改动过的配置");
        } catch (RuntimeException ex) {
            host.warn("回滚配置失败: " + ex.getMessage());
        }
    }

    // ---------------- 路径解析 ----------------

    private File resolve(String fileName) {
        Path found = resolveInFolder(folder.toPath(), fileName);
        return found == null ? null : found.toFile();
    }

    /**
     * 在补丁目录里解析文件名。
     *
     * <p>来源限制（设计文档 §3.1）：目录外的东西一律不考虑——分隔符、{@code ..}、盘符都不允许；
     * 只认目录<b>直属</b>的 {@code *.hotfix} 普通文件；符号链接本身直接拒；
     * 真实路径必须还在目录里（Windows 的 junction 靠这条兜住）。</p>
     *
     * @return 命中的文件路径；不合法或不存在返回 null
     */
    static Path resolveInFolder(Path folder, String fileName) {
        if (folder == null || fileName == null || fileName.isBlank()) {
            return null;
        }
        if (fileName.contains("/") || fileName.contains("\\")
                || fileName.contains("..") || fileName.contains(":")) {
            return null;
        }
        for (String candidate : new String[]{fileName, fileName + ".hotfix"}) {
            if (!candidate.endsWith(".hotfix")) {
                continue;
            }
            Path path = folder.resolve(candidate);
            try {
                if (!Files.isRegularFile(path)) {
                    continue;
                }
                // 必须是目录直属的文件
                Path parent = path.getParent();
                if (parent == null || !Files.isSameFile(parent, folder)) {
                    continue;
                }
                // 符号链接本身直接拒（symlink / junction 指向目录外一律无效）
                if (Files.isSymbolicLink(path)) {
                    continue;
                }
                // 真实路径必须还在目录里
                Path realFolder = folder.toRealPath();
                Path realFile = path.toRealPath();
                if (!realFile.startsWith(realFolder)) {
                    continue;
                }
                return path;
            } catch (IOException ex) {
                // 目录不存在等情况，视为未命中
                continue;
            }
        }
        return null;
    }

    // ---------------- 小工具 ----------------

    private static String formatYamlValue(Object value) {
        if (value == null) {
            return "remove";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return '"' + String.valueOf(value).replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static boolean isNumber(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        try {
            Double.parseDouble(text);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean isIntegral(double value) {
        return value == Math.floor(value) && !Double.isInfinite(value);
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * 净化 id：只保留字母数字、下划线和连字符。
     *
     * <p>注意不能保留 {@code .}，否则 {@code ../../x} 会变成 {@code .._.._x}，
     * 仍带路径语义。用于拼文件名和 YAML 内容。</p>
     */
    private static String sanitize(String id) {
        if (id == null || id.isBlank()) {
            return "unnamed";
        }
        return id.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    /** 只看主版本号：1.3 与 1.3.0 视为匹配。 */
    private static boolean matchesVersion(String required, String current) {
        String[] want = required.split("\\.");
        String[] have = current.split("\\.");
        int compare = Math.min(Math.min(want.length, have.length), 2);
        for (int i = 0; i < compare; i++) {
            if (!want[i].trim().equals(have[i].trim())) {
                return false;
            }
        }
        return compare > 0;
    }
}
