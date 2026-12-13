package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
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
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 热更新加载器（v2）。
 *
 * <p>一个 .hotfix 就是 zip（jar 也行），至少包含 hotfix.yml：</p>
 *
 * <pre>
 * id: balance-tweak
 * api: 2
 * description: 运行时微调
 * enabled: true
 * requires: "1.3"            # 主版本号匹配才加载
 * load-after: [other-id]     # 依赖的其他热更新
 * rules:                     # 覆盖 config.yml 的键，立即生效
 *   bounty.base: "+10"       # 前缀 + / - 表示在现有数值上增减
 *   kit.arrow-regen-seconds: 3
 *   some.key: remove         # 删掉这个键
 * actions:                   # 加载后执行一次
 *   - "broadcast:<gold>平衡热更新已生效</gold>"
 *   - "console:say hotfix applied"
 * module: com.example.MyPatch   # 可选：新类名模块
 * </pre>
 *
 * <p>能力边界（JVM 决定的）：能热改配置/执行动作/热加载<b>新类名</b>的模块；
 * 不能替换已经加载过的类。</p>
 */
public final class HotfixLoader {

    /** 当前支持的最高格式版本。 */
    public static final int API_VERSION = 2;

    /** 解压上限：class 文件数量与总字节数，防 zip 炸弹把磁盘写满。 */
    private static final int MAX_CLASS_FILES = 2000;
    private static final long MAX_CLASS_BYTES = 32L * 1024L * 1024L;
    private static final long MAX_PACKAGE_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;

    private final LiteBrawlPlugin plugin;
    private final File folder;
    private final Map<String, Loaded> loaded = new LinkedHashMap<>();

    private static final class Loaded {
        private final String id;
        private final String description;
        private final HotfixModule module;
        private final URLClassLoader loader;
        private final Map<String, Object> rules;
        private final Map<String, Object> previous;
        private final String moduleName;
        private final String source;
        private final long loadedAt;

        private Loaded(String id, String description, HotfixModule module, URLClassLoader loader,
                       Map<String, Object> rules, Map<String, Object> previous,
                       String moduleName, String source) {
            this.id = id;
            this.description = description;
            this.module = module;
            this.loader = loader;
            this.rules = rules;
            this.previous = previous;
            this.moduleName = moduleName;
            this.source = source;
            this.loadedAt = System.currentTimeMillis();
        }
    }

    public HotfixLoader(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "HotFix");
    }

    public File folder() {
        return folder;
    }

    public void ensureFolder() {
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().warning("无法创建 HotFix 目录: " + folder.getAbsolutePath());
        }
    }

    public void autoLoad() {
        ensureFolder();
        if (!plugin.settings().hotfixAutoLoad()) {
            return;
        }
        File[] files = folder.listFiles((dir, name) -> name.toLowerCase().endsWith(".hotfix"));
        if (files == null || files.length == 0) {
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
                plugin.getLogger().warning("自动加载热更新失败 " + name + ": " + error);
            }
        }
    }

    /**
     * 应用一个热更新文件（不带扩展名也可以）。
     *
     * @return null 表示成功，否则是失败原因
     */
    public String apply(String fileName) {
        ensureFolder();
        File file = resolve(fileName);
        if (file == null) {
            return "找不到文件: " + fileName + "（应放在 " + folder.getAbsolutePath() + "）";
        }
        if (file.length() > MAX_PACKAGE_BYTES) {
            return "热更新包超过大小上限（64 MB）";
        }

        String id = null;
        // 放在 try 外：异常时要用它回滚已应用的配置
        Map<String, Object> previous = new LinkedHashMap<>();
        HotfixModule module = null;
        URLClassLoader loader = null;
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry manifestEntry = zip.getEntry("hotfix.yml");
            if (manifestEntry == null) {
                return "不是有效的 .hotfix：缺少 hotfix.yml";
            }
            String manifestText;
            try (InputStream in = zip.getInputStream(manifestEntry)) {
                manifestText = new String(readLimited(in, MAX_MANIFEST_BYTES, "hotfix.yml"),
                        StandardCharsets.UTF_8);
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
            if (!requires.isBlank() && !matchesVersion(requires, pluginVersion())) {
                return "这个热更新要求插件版本 " + requires + "，当前是 " + pluginVersion();
            }

            id = manifest.getString("id", stripExtension(file.getName()));
            if (id == null || id.isBlank() || id.length() > 64
                    || id.chars().anyMatch(Character::isISOControl)) {
                return "热更新 id 为空、过长或包含控制字符";
            }
            if (loaded.containsKey(id)) {
                return "热更新 " + id + " 已经加载过了，先 /lb hotfix unload " + id;
            }
            for (String dependency : manifest.getStringList("load-after")) {
                if (!loaded.containsKey(dependency)) {
                    return "缺少依赖热更新: " + dependency + "（先加载它）";
                }
            }

            // 0) 先解析规则，检查同键冲突；此阶段不修改运行时，也没有已加载的模块。
            Map<String, Object> rules = new LinkedHashMap<>();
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
                    previous.putIfAbsent(path, plugin.getConfig().get(path));
                    if (listOp == 0) {
                        rules.put(path, resolveRuleValue(path, value));
                    } else {
                        rules.put(path, mergeList(rules, path, value, listOp == 1));
                    }
                }
            }
            for (String path : rules.keySet()) {
                String owner = ruleOwner(path);
                if (owner != null) {
                    return "配置键 " + path + " 已被热更新 " + owner + " 覆盖，不能重复加载";
                }
            }

            // 1) 准备模块（解压 + 类校验 + 实例化），仍不改配置。
            String moduleName = manifest.getString("module");
            if (moduleName != null && !moduleName.isBlank()) {
                File cacheDir = new File(folder, ".cache/" + sanitize(id));
                int extracted = extractClasses(zip, cacheDir);
                if (extracted == 0) {
                    return "manifest 声明了 module，但压缩包里没有任何 .class 文件";
                }
                loader = new URLClassLoader(new URL[]{cacheDir.toURI().toURL()},
                        plugin.getClass().getClassLoader());
                // initialize=false：先只加载不初始化，避免模块的静态初始化块在校验前就跑起来
                Class<?> raw = Class.forName(moduleName, false, loader);
                if (!HotfixModule.class.isAssignableFrom(raw)) {
                    closeLoader(loader);
                    loader = null;
                    return moduleName + " 没有实现 " + HotfixModule.class.getName();
                }
                module = (HotfixModule) raw.getDeclaredConstructor().newInstance();
            }

            // 2) 应用规则。
            if (!rules.isEmpty()) {
                plugin.applyRuntimeOverrides(rules);
            }

            // 3) 动作（加载后执行一次）
            java.util.List<String> actions = manifest.getStringList("actions");
            if (actions.size() > 200) {
                throw new IllegalArgumentException("热更新动作数量超过上限 200");
            }
            for (String action : actions) {
                runAction(action);
            }

            // 4) 启用模块。这一步可能当场抛异常（模块自己的初始化代码），
            //    此时配置已经改了，必须回滚，否则会留下"配置生效但模块没起来"的半成品状态。
            if (module != null) {
                try {
                    module.enable(plugin, manifest);
                } catch (Exception ex) {
                    plugin.getLogger().warning("热更新 " + id + " 的模块初始化失败，回滚配置: " + ex);
                    disableModule(module);
                    rollbackConfig(previous);
                    closeLoader(loader);
                    loader = null;
                    module = null;
                    return "模块初始化失败，已回滚配置: " + ex.getMessage();
                }
            }

            String description = manifest.getString("description", "");
            loaded.put(id, new Loaded(id, description, module, loader, rules, previous,
                    moduleName == null ? "" : moduleName, file.getName()));

            // 自动关闭：auto-disable-after 秒后自己 unload 并还原配置，适合"临时活动加成"
            int autoDisable = manifest.getInt("auto-disable-after", 0);
            if (autoDisable > 0) {
                final String autoId = id;
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (loaded.containsKey(autoId)) {
                        plugin.getLogger().info("热更新 " + autoId + " 到时自动关闭");
                        unload(autoId);
                    }
                }, autoDisable * 20L);
            }

            plugin.getLogger().info("热更新已应用: " + id
                    + (rules.isEmpty() ? "" : "（覆盖 " + rules.size() + " 项配置）")
                    + (module == null ? "" : "（模块 " + moduleName + "）")
                    + (autoDisable > 0 ? "（" + autoDisable + " 秒后自动关闭）" : ""));
            return null;
        } catch (Exception ex) {
            plugin.getLogger().warning("应用热更新 " + id + " 失败: " + ex);
            if (id != null) {
                loaded.remove(id);
            }
            disableModule(module);
            closeLoader(loader);
            // 中途失败：把已经改掉的配置还原，别留半成品
            rollbackConfig(previous);
            return ex.getClass().getSimpleName() + ": " + ex.getMessage();
        }
    }

    private String ruleOwner(String path) {
        for (Loaded entry : loaded.values()) {
            if (entry.rules.containsKey(path)) {
                return entry.id;
            }
        }
        return null;
    }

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

    /** 把 previous 里记录的原始值写回内存配置（null 表示这个键原本不存在，会被删掉）。 */
    private void rollbackConfig(Map<String, Object> previous) {
        if (previous == null || previous.isEmpty()) {
            return;
        }
        try {
            plugin.applyRuntimeOverrides(previous);
            plugin.getLogger().info("已回滚 " + previous.size() + " 项被热更新改动过的配置");
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("回滚配置失败: " + ex.getMessage());
        }
    }

    /** 磁盘配置重载后，把仍然标记为已加载的补丁重新写回内存。 */
    public void reapplyLoadedRules() {
        for (Loaded entry : loaded.values()) {
            for (Map.Entry<String, Object> rule : entry.rules.entrySet()) {
                plugin.getConfig().set(rule.getKey(), rule.getValue());
            }
        }
    }

    /** 卸载并还原被覆盖的配置。 */
    public String unload(String id) {
        return unload(id, true);
    }

    private String unload(String id, boolean applyRuntime) {
        Loaded entry = loaded.remove(id);
        if (entry == null) {
            return "没有加载过热更新: " + id;
        }
        disableModule(entry.module);
        closeLoader(entry.loader);
        if (!entry.previous.isEmpty()) {
            for (Map.Entry<String, Object> restore : entry.previous.entrySet()) {
                plugin.getConfig().set(restore.getKey(), restore.getValue());
            }
            if (applyRuntime) {
                try {
                    plugin.reloadRuntime();
                } catch (RuntimeException ex) {
                    plugin.getLogger().warning("热更新卸载后重载运行时报错: " + ex.getMessage());
                    return "模块已卸载，但运行时重载失败: " + ex.getMessage();
                }
            }
        }
        return null;
    }

    private void disableModule(HotfixModule module) {
        if (module == null) {
            return;
        }
        try {
            module.disable();
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("热更新模块 disable() 失败: " + ex.getMessage());
        }
    }

    private void closeLoader(URLClassLoader loader) {
        if (loader == null) {
            return;
        }
        try {
            loader.close();
        } catch (IOException ex) {
            plugin.getLogger().warning("关闭热更新 ClassLoader 失败: " + ex.getMessage());
        }
    }

    /** 重新加载目录下所有已加载的热更新（改了文件不用一个个 reload）。 */
    public int reloadAll() {
        java.util.List<String> ids = new java.util.ArrayList<>(loaded.keySet());
        int count = 0;
        for (String id : ids) {
            if (reload(id) == null) {
                count++;
            }
        }
        return count;
    }

    /** 显示某个热更新的详情。 */
    public java.util.List<String> info(String id) {
        Loaded entry = loaded.get(id);
        if (entry == null) {
            return java.util.List.of("没有加载过热更新: " + id);
        }
        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("<white>" + entry.id + "</white> <dark_gray>(" + entry.source + ")</dark_gray>");
        if (entry.description != null && !entry.description.isBlank()) {
            lines.add("<gray>" + entry.description + "</gray>");
        }
        lines.add("<gray>加载于 <white>" + java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
                .format(java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(entry.loadedAt), java.time.ZoneId.systemDefault()))
                + "</white></gray>");
        lines.add("<gray>模块：" + (entry.moduleName == null || entry.moduleName.isBlank()
                ? "<dark_gray>无</dark_gray>" : "<white>" + entry.moduleName + "</white>") + "</gray>");
        if (entry.rules.isEmpty()) {
            lines.add("<gray>覆盖配置：<dark_gray>无</dark_gray></gray>");
        } else {
            lines.add("<gray>覆盖配置：</gray>");
            for (var rule : entry.rules.entrySet()) {
                lines.add("<dark_gray> · </dark_gray><white>" + rule.getKey() + "</white> <gray>= "
                        + String.valueOf(rule.getValue()) + "</gray>");
            }
        }
        return lines;
    }

    /**
     * 只校验文件结构，不加载。
     *
     * @return 检查结果（每条一行）；结构错误会放在第一行
     */
    public java.util.List<String> check(String fileName) {
        File file = resolve(fileName);
        if (file == null) {
            return java.util.List.of("<red>找不到文件: " + fileName + "</red>");
        }
        if (file.length() > MAX_PACKAGE_BYTES) {
            return java.util.List.of("<red>热更新包超过大小上限（64 MB）</red>");
        }
        java.util.List<String> lines = new java.util.ArrayList<>();
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry entry = zip.getEntry("hotfix.yml");
            if (entry == null) {
                return java.util.List.of("<red>缺少根目录下的 hotfix.yml</red>");
            }
            String text;
            try (InputStream in = zip.getInputStream(entry)) {
                text = new String(readLimited(in, MAX_MANIFEST_BYTES, "hotfix.yml"),
                        StandardCharsets.UTF_8);
            }
            FileConfiguration manifest = YamlConfiguration.loadConfiguration(new StringReader(text));
            int api = manifest.getInt("api", 1);
            boolean apiOk = api >= 1 && api <= API_VERSION;
            lines.add((apiOk ? "<green>✔ api = " + api + "</green>" : "<red>✘ api = " + api + "</red>"));
            lines.add("<gray>id = <white>" + manifest.getString("id", "(未填，将用文件名)") + "</white></gray>");
            String requires = manifest.getString("requires", "");
            lines.add("<gray>requires = "
                    + (requires.isBlank() ? "<dark_gray>不限</dark_gray>"
                    : (matchesVersion(requires, pluginVersion()) ? "<green>" : "<red>") + requires + "</gray>")
                    + " <dark_gray>(当前 " + pluginVersion() + ")</dark_gray></gray>");
            ConfigurationSection rules = manifest.getConfigurationSection("rules");
            // 只数叶子键：rules 里的 "bounty.base" 会被 YAML 解析成 bounty -> base 的嵌套结构，
            // 直接用 getKeys(true).size() 会把中间节点也算进去，显示成 5 而实际只覆盖 3 项
            int ruleCount = 0;
            if (rules != null) {
                for (String key : rules.getKeys(true)) {
                    if (!(rules.get(key) instanceof ConfigurationSection)) {
                        ruleCount++;
                    }
                }
            }
            lines.add("<gray>rules = <white>" + ruleCount + "</white> 项</gray>");
            lines.add("<gray>actions = <white>" + manifest.getStringList("actions").size() + "</white> 条</gray>");
            String module = manifest.getString("module");
            if (module != null && !module.isBlank()) {
                int classes = 0;
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    if (entries.nextElement().getName().endsWith(".class")) {
                        classes++;
                    }
                }
                lines.add("<gray>module = <white>" + module + "</white> <dark_gray>(" + classes
                        + " 个 class)</dark_gray></gray>");
                if (classes == 0) {
                    lines.add("<red>声明了 module 但包里没有 .class</red>");
                }
            }
        } catch (Exception ex) {
            return java.util.List.of("<red>读取失败: " + ex.getMessage() + "</red>");
        }
        return lines;
    }

    /** 把某个热更新当前覆盖的配置导出成一个新的 .hotfix，方便固化下来。 */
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
        for (var rule : entry.rules.entrySet()) {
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

    private static String formatYamlValue(Object value) {
        if (value == null) {
            return "remove";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return '"' + String.valueOf(value).replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /** 卸载后重新加载同一个文件（改完 .hotfix 不用重启）。 */
    public String reload(String id) {
        Loaded entry = loaded.get(id);
        if (entry == null) {
            return apply(id);
        }
        String error = unload(id);
        if (error != null) {
            return error;
        }
        return apply(id);
    }

    public List<String> describe() {
        List<String> lines = new ArrayList<>();
        for (Loaded entry : loaded.values()) {
            StringBuilder sb = new StringBuilder(entry.id);
            if (entry.description != null && !entry.description.isBlank()) {
                sb.append(" — ").append(entry.description);
            }
            sb.append(" <dark_gray>(规则 ").append(entry.rules.size()).append(" 项");
            if (entry.module != null) {
                sb.append("，含模块");
            }
            sb.append(")</dark_gray>");
            lines.add(sb.toString());
        }
        return lines;
    }

    public List<String> loadedIds() {
        return new ArrayList<>(loaded.keySet());
    }

    public void unloadAll() {
        for (String id : new ArrayList<>(loaded.keySet())) {
            unload(id, true);
        }
    }

    /** 服务器关闭时只回滚内存配置并关闭模块，不重建任何运行时组件。 */
    public void unloadAllQuietly() {
        for (String id : new ArrayList<>(loaded.keySet())) {
            unload(id, false);
        }
    }

    // ---------------- 规则与动作 ----------------

    /**
     * 支持三种写法：
     * <pre>
     * key: 10         覆盖
     * key: "+10"      在当前值上加 10
     * key: "-5"       在当前值上减 5
     * key: remove     删除这个键
     * </pre>
     */
    /**
     * 列表规则：键名以 {@code +} 结尾表示追加、以 {@code -} 结尾表示移除。
     *
     * <pre>
     * rules:
     *   spawn.lethal-blocks+: [ SLIME_BLOCK ]         # 临时多加一个即死方块
     *   spawn.lethal-blocks-: [ BAMBOO_MOSAIC_SLAB ]  # 临时去掉一个
     * </pre>
     *
     * <p><b>必须基于「本次已累积的结果」而不是配置文件原值</b>：同一路径可能既有 + 又有 -，
     * 各自从原值出发的话，后处理的那条会把先处理的那条整个覆盖掉。</p>
     *
     * <p>返回合并后的完整列表（而不是增量），这样上层「覆盖配置」不需要懂列表语义，
     * 卸载时也能靠 previous 里记下的原列表整份还原。</p>
     */
    private List<String> mergeList(Map<String, Object> rules, String path, Object value, boolean add) {
        List<String> current = new ArrayList<>();
        Object pending = rules.get(path);
        List<?> base = pending instanceof List<?> list ? list : plugin.getConfig().getList(path);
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

    private Object resolveRuleValue(String key, Object value) {
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.equalsIgnoreCase("remove")) {
                return null;
            }
            if (trimmed.length() > 1 && (trimmed.startsWith("+") || trimmed.startsWith("-"))) {
                String number = trimmed.substring(1);
                if (isNumber(number)) {
                    double current = plugin.getConfig().getDouble(key, 0.0D);
                    double delta = Double.parseDouble(number);
                    double result = trimmed.startsWith("+") ? current + delta : current - delta;
                    return isIntegral(result) ? (Object) (long) result : (Object) result;
                }
            }
        }
        return value;
    }

    private void runAction(String action) {
        if (action == null || action.isBlank()) {
            return;
        }
        String trimmed = action.trim();
        if (trimmed.startsWith("console:")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), trimmed.substring("console:".length()).trim());
            return;
        }
        if (trimmed.startsWith("broadcast:")) {
            var component = Msg.mini(trimmed.substring("broadcast:".length()).trim());
            Bukkit.getConsoleSender().sendMessage(component);
            for (var player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(component);
            }
            return;
        }
        if (trimmed.startsWith("title:")) {
            // title:<主标题>|<副标题>
            String[] parts = trimmed.substring("title:".length()).split("\\|", 2);
            var main = Msg.mini(parts[0].trim());
            var sub = parts.length > 1 ? Msg.mini(parts[1].trim()) : net.kyori.adventure.text.Component.empty();
            for (var player : Bukkit.getOnlinePlayers()) {
                player.showTitle(net.kyori.adventure.title.Title.title(main, sub));
            }
            return;
        }
        if (trimmed.startsWith("sound:")) {
            String raw = trimmed.substring("sound:".length()).trim();
            try {
                org.bukkit.Sound sound = org.bukkit.Sound.valueOf(raw.toUpperCase(java.util.Locale.ROOT));
                for (var player : Bukkit.getOnlinePlayers()) {
                    player.playSound(player.getLocation(), sound, 1.0F, 1.0F);
                }
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("无效的音效名: " + raw);
            }
            return;
        }
        if (trimmed.startsWith("msg:")) {
            // msg:<玩家名|all>:<文本> —— 私聊，或 all 广播（不带前缀）
            String rest = trimmed.substring("msg:".length()).trim();
            int split = rest.indexOf(':');
            if (split <= 0) {
                plugin.getLogger().warning("msg 动作格式应为 msg:<玩家|all>:<文本>");
                return;
            }
            String target = rest.substring(0, split).trim();
            var component = Msg.mini(rest.substring(split + 1).trim());
            if (target.equalsIgnoreCase("all")) {
                for (var player : Bukkit.getOnlinePlayers()) {
                    player.sendMessage(component);
                }
            } else {
                var player = Bukkit.getPlayerExact(target);
                if (player == null) {
                    plugin.getLogger().warning("msg 的目标不在线: " + target);
                    return;
                }
                player.sendMessage(component);
            }
            return;
        }
        if (trimmed.startsWith("actionbar:")) {
            var component = Msg.mini(trimmed.substring("actionbar:".length()).trim());
            for (var player : Bukkit.getOnlinePlayers()) {
                player.sendActionBar(component);
            }
            return;
        }
        if (trimmed.startsWith("cmd-as:")) {
            // cmd-as:<玩家名>:<命令> —— 以玩家身份执行（受权限与条件限制）
            String rest = trimmed.substring("cmd-as:".length()).trim();
            int split = rest.indexOf(':');
            if (split <= 0) {
                plugin.getLogger().warning("cmd-as 动作格式应为 cmd-as:<玩家>:<命令>");
                return;
            }
            String target = rest.substring(0, split).trim();
            String command = rest.substring(split + 1).trim();
            if (command.startsWith("/")) {
                command = command.substring(1);
            }
            var player = Bukkit.getPlayerExact(target);
            if (player == null) {
                plugin.getLogger().warning("cmd-as 的目标不在线: " + target);
                return;
            }
            Bukkit.dispatchCommand(player, command);
            return;
        }
        if (trimmed.startsWith("delay:")) {
            // delay:<秒>:<另一个动作> —— 延迟执行，便于做出"开场白 + 3 秒后开战"这类节奏
            String rest = trimmed.substring("delay:".length()).trim();
            int split = rest.indexOf(':');
            if (split <= 0) {
                plugin.getLogger().warning("delay 动作格式应为 delay:<秒>:<动作>");
                return;
            }
            int seconds;
            try {
                seconds = Math.max(0, Integer.parseInt(rest.substring(0, split).trim()));
            } catch (NumberFormatException ex) {
                plugin.getLogger().warning("delay 的秒数不是数字: " + rest);
                return;
            }
            String inner = rest.substring(split + 1).trim();
            Bukkit.getScheduler().runTaskLater(plugin, () -> runAction(inner), seconds * 20L);
            return;
        }
        plugin.getLogger().warning("未知的热更新动作: " + trimmed);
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

    private String pluginVersion() {
        return plugin.getPluginMeta().getVersion();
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

    // ---------------- 内部 ----------------

    private File resolve(String fileName) {
        Path found = resolveInFolder(folder.toPath(), fileName);
        return found == null ? null : found.toFile();
    }

    /**
     * 在 HotFix/ 目录里解析文件名。
     *
     * <p>原来这里只做 {@code new File(folder, fileName).isFile()}，
     * {@code /lb hotfix ../../../../tmp/x.zip} 就能加载目录外的任意压缩包。</p>
     *
     * @return 命中的文件路径；不合法或不存在返回 null
     */
    static Path resolveInFolder(Path folder, String fileName) {
        if (folder == null || fileName == null || fileName.isBlank()) {
            return null;
        }
        // 目录外的东西一律不考虑：分隔符、.. 、盘符都不允许出现在文件名里
        if (fileName.contains("/") || fileName.contains("\\")
                || fileName.contains("..") || fileName.contains(":")) {
            return null;
        }
        for (String candidate : new String[]{fileName, fileName + ".hotfix"}) {
            if (!candidate.toLowerCase(java.util.Locale.ROOT).endsWith(".hotfix")) {
                continue;
            }
            Path path = folder.resolve(candidate);
            if (!path.normalize().startsWith(folder.normalize())) {
                continue;
            }
            try {
                if (Files.isRegularFile(path) && Files.isSameFile(path.getParent(), folder)) {
                    return path;
                }
            } catch (IOException ex) {
                // 目录不存在等情况，视为未命中
                continue;
            }
        }
        return null;
    }

    private int extractClasses(ZipFile zip, File cacheDir) throws IOException {
        Path root = cacheDir.toPath().normalize();
        Path cacheRoot = folder.toPath().resolve(".cache").normalize();
        if (!root.startsWith(cacheRoot)) {
            throw new IOException("非法的热更新缓存目录");
        }
        deleteTree(root);
        Files.createDirectories(root);
        int count = 0;
        long total = 0L;
        try {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || entry.isDirectory()) {
                    continue;
                }
                if (count >= MAX_CLASS_FILES) {
                    throw new IOException("热更新 class 文件数量超过上限 " + MAX_CLASS_FILES);
                }
                if (entry.getSize() > MAX_CLASS_BYTES) {
                    throw new IOException("热更新单个 class 超过大小上限");
                }
                String relative = name.startsWith("classes/")
                        ? name.substring("classes/".length()) : name;
                // ZIP Slip 防护：条目名可能包含 ../，规范化后必须仍在缓存目录内
                Path target = resolveSafe(root, relative);
                if (target == null) {
                    throw new IOException("拒绝解压可疑路径（可能越界）: " + name);
                }
                Path parent = target.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (InputStream in = zip.getInputStream(entry);
                     java.io.OutputStream out = Files.newOutputStream(target)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        if (read == 0) {
                            continue;
                        }
                        total += read;
                        if (total > MAX_CLASS_BYTES) {
                            throw new IOException("热更新解压总大小超过上限");
                        }
                        out.write(buffer, 0, read);
                    }
                }
                count++;
            }
            return count;
        } catch (IOException | RuntimeException ex) {
            deleteTree(root);
            throw ex;
        }
    }

    static byte[] readLimited(InputStream input, int max, String label) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.min(max, 8192));
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read == 0) {
                continue;
            }
            if (out.size() + read > max) {
                throw new IOException(label + " 超过大小上限");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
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
}
