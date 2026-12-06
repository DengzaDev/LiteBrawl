package com.litebrawl.chat;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 单个语言文件（{@code lang/<code>.yml}）的只读视图。
 *
 * <p>解析失败不会抛给调用方：文件被记成 invalid，所有取值都返回 null，
 * 于是上层自然落到回退链的下一环（服务器默认语言 → 内置兜底 → 键名），
 * 玩家不会看到空白也不会看到堆栈。</p>
 */
public final class LangFile {

    private final String code;
    private final YamlConfiguration data;
    private final String problem;

    private LangFile(String code, YamlConfiguration data, String problem) {
        this.code = code;
        this.data = data;
        this.problem = problem;
    }

    /** 解析一段 YAML 文本；语法错误时返回 invalid 实例而不是抛异常。 */
    public static LangFile parse(String code, String text) {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(text == null ? "" : text);
            return new LangFile(code, config, null);
        } catch (InvalidConfigurationException | RuntimeException ex) {
            // snakeyaml 的解析异常种类很多（ScannerError / ParserException / 类型不匹配），
            // 统一在这里收口，message 里带上具体位置方便服主自己改
            return new LangFile(code, new YamlConfiguration(), ex.getMessage());
        }
    }

    /** 完全空的语言文件（文件读不出来 / 目录里没有这一门语言时用）。 */
    public static LangFile empty(String code) {
        return new LangFile(code, new YamlConfiguration(), null);
    }

    /**
     * 把同一门语言的多个文件叠成一份视图。
     *
     * <p>用途是「按模块拆分语言文件」：主文件 {@code lang/zh_CN.yml} 之外，
     * 还可以有 {@code lang/zh_CN/*.yml}（按文件名排序）覆盖它。
     * 后面的层覆盖前面的层，键按 {@code getKeys(true)} 展平后再合并，
     * 所以嵌套结构跨文件也能拼起来。</p>
     *
     * <p>任何一层语法错误都不会让整门语言失效：坏层被跳过并记进 problem，
     * 其余层照常合并。</p>
     */
    public static LangFile overlay(String code, List<LangFile> layers) {
        YamlConfiguration merged = new YamlConfiguration();
        String problem = null;
        for (LangFile layer : layers) {
            if (layer == null) {
                continue;
            }
            if (problem == null && layer.problem != null) {
                problem = layer.problem;
            }
            if (!layer.valid()) {
                continue;
            }
            for (String key : layer.data.getKeys(true)) {
                if (layer.data.isConfigurationSection(key)) {
                    continue;
                }
                Object value = layer.data.get(key);
                if (value != null) {
                    merged.set(key, value);
                }
            }
        }
        return new LangFile(code, merged, problem);
    }

    /** 规范化后的语言代码，如 {@code zh_CN}。 */
    public String code() {
        return code;
    }

    /** 语法错误描述；null 表示文件正常。 */
    public String problem() {
        return problem;
    }

    public boolean valid() {
        return problem == null;
    }

    /** 展示名（{@code meta.name}），没配就用代码本身。 */
    public String name() {
        String raw = data.getString("meta.name");
        return raw == null || raw.isBlank() ? code : raw;
    }

    /** 别名（{@code meta.aliases}），{@code /lb lang} 里可以用它们切换。 */
    public List<String> aliases() {
        List<String> raw = data.getStringList("meta.aliases");
        return raw == null ? List.of() : List.copyOf(raw);
    }

    /** 原始值；缺失、空白、非标量一律返回 null（= 当作没配）。 */
    public String raw(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        try {
            if (data.isList(key) || data.isConfigurationSection(key)) {
                return null;
            }
            String value = data.getString(key);
            return value == null || value.isBlank() ? null : value;
        } catch (RuntimeException ex) {
            // 值类型怪异（比如把 map 写成了字符串）时按未配置处理
            return null;
        }
    }

    /**
     * 取一组行：列表按列表返回，单个字符串按一行返回，缺失返回空列表。
     *
     * <p>结算面板、物品 lore 这类多行文本都是这个形状；服主把列表写成单行字符串时
     * 也要能用，不然改配置就会静默少一行。</p>
     */
    public List<String> rawLines(String key) {
        if (key == null || key.isEmpty()) {
            return List.of();
        }
        try {
            if (data.isList(key)) {
                List<String> list = data.getStringList(key);
                List<String> out = new ArrayList<>(list.size());
                for (String line : list) {
                    if (line != null && !line.isBlank()) {
                        out.add(line);
                    }
                }
                return out.isEmpty() ? List.of() : List.copyOf(out);
            }
            String single = raw(key);
            return single == null ? List.of() : List.of(single);
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    public boolean has(String key) {
        return raw(key) != null;
    }

    public Set<String> keys() {
        return data.getKeys(true);
    }

    /** 语言代码规范化：去空白、{@code -} 换 {@code _}、语言小写 + 地区大写（{@code zh_cn} → {@code zh_CN}）。 */
    public static String normalizeCode(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim().replace('-', '_');
        if (text.toLowerCase(Locale.ROOT).endsWith(".yml")) {
            text = text.substring(0, text.length() - 4);
        }
        if (text.isEmpty()) {
            return "";
        }
        String[] parts = text.split("_", 2);
        String language = parts[0].toLowerCase(Locale.ROOT);
        if (parts.length == 1) {
            return language;
        }
        return language + "_" + parts[1].toUpperCase(Locale.ROOT);
    }
}
