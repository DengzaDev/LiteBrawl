package com.litebrawl.chat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 已加载的全部语言 + 回退链。
 *
 * <p>回退顺序固定为：<b>玩家语言 → 服务器默认语言 → 插件内置语言（jar 里的 zh_CN）
 * → 键名</b>。任何一环缺失都静默进入下一环，不抛异常、不出空白——服主把某个键删掉
 * 只是那一句退回默认语言，而不是让整条消息消失。</p>
 */
public final class LangCatalog {

    /** 一次取值的来源，便于日志与单元测试断言回退链。 */
    public enum Source {
        /** 玩家自己的语言文件。 */
        PLAYER,
        /** 服务器默认语言文件。 */
        DEFAULT,
        /** 插件内置的兜底语言（jar 内 zh_CN.yml）。 */
        BUILTIN,
        /** 全都没有，返回键名本身。 */
        KEY
    }

    /** 回退链的解析结果。 */
    public record Hit(String text, Source source) {
    }

    private final Map<String, LangFile> files = new LinkedHashMap<>();
    private LangFile builtin;
    private String defaultCode = "zh_CN";
    private final Consumer<String> warnings;

    public LangCatalog(Consumer<String> warnings) {
        this.warnings = warnings == null ? ignored -> {
        } : warnings;
    }

    /** 注册（或替换）一门语言；code 会被规范化。 */
    public void put(LangFile file) {
        if (file == null) {
            return;
        }
        String code = LangFile.normalizeCode(file.code());
        if (code.isEmpty()) {
            return;
        }
        files.put(code.toLowerCase(Locale.ROOT), file);
    }

    public void putAll(Collection<LangFile> loaded) {
        for (LangFile file : loaded) {
            put(file);
        }
    }

    /** 内置兜底语言（jar 内的 zh_CN），不参与 {@code /lb lang list}，只用于最后一级回退。 */
    public void setBuiltin(LangFile builtin) {
        this.builtin = builtin;
    }

    /**
     * 设定服务器默认语言。
     *
     * <p>配置里写了一个不存在的语言时：如果目录里一门语言都没有，就原样记下（后续全靠
     * 内置兜底）；否则退回第一门可用语言并告警——不这么做的话，玩家会看到满屏键名。</p>
     */
    public void setDefault(String code) {
        String wanted = LangFile.normalizeCode(code);
        if (!wanted.isEmpty() && file(wanted) != null) {
            defaultCode = file(wanted).code();
            return;
        }
        if (!wanted.isEmpty() && files.isEmpty()) {
            defaultCode = wanted;
            return;
        }
        if (!files.isEmpty()) {
            String fallback = codes().iterator().next();
            warnings.accept("language.default 配置为 '" + code + "'，但没有对应的语言文件，已退回 '" + fallback + "'");
            defaultCode = fallback;
            return;
        }
        defaultCode = wanted.isEmpty() ? "zh_CN" : wanted;
        warnings.accept("没有加载到任何语言文件，language.default='" + defaultCode + "' 只会使用内置兜底文本");
    }

    public String defaultCode() {
        return defaultCode;
    }

    /** 可用语言（按注册顺序，通常是文件名排序）。内置兜底不算在这里。 */
    public Set<String> codes() {
        Set<String> out = new LinkedHashSet<>();
        for (LangFile file : files.values()) {
            out.add(file.code());
        }
        return out;
    }

    /** 按代码取语言文件（大小写、{@code -}/_ 都无所谓）。 */
    public LangFile file(String code) {
        String key = LangFile.normalizeCode(code).toLowerCase(Locale.ROOT);
        return key.isEmpty() ? null : files.get(key);
    }

    /**
     * 把用户输入解析成规范语言代码。
     *
     * <p>接受四种写法：语言代码（{@code zh_CN}）、文件名（{@code zh_cn.yml}）、
     * 语言别名（语言文件 {@code meta.aliases} 里配的，如 {@code cn} / {@code 中文}）、
     * 语言前缀（{@code zh} —— 仅当只有一门 zh_* 时才认，否则有歧义，返回 null）。</p>
     *
     * @return 规范代码；输入为空或不匹配返回 null
     */
    public String resolveToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = LangFile.normalizeCode(raw);
        LangFile exact = file(normalized);
        if (exact != null) {
            return exact.code();
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        for (LangFile candidate : files.values()) {
            if (candidate.name().toLowerCase(Locale.ROOT).equals(lower)) {
                return candidate.code();
            }
            for (String alias : candidate.aliases()) {
                if (alias != null && alias.trim().toLowerCase(Locale.ROOT).equals(lower)) {
                    return candidate.code();
                }
            }
        }
        // 只给了语言部分（zh / en）：唯一匹配才认，避免 zh_TW / zh_CN 并存时选错
        String language = normalized.split("_", 2)[0];
        if (!language.isEmpty() && !normalized.contains("_")) {
            String found = null;
            for (LangFile candidate : files.values()) {
                if (candidate.code().toLowerCase(Locale.ROOT).startsWith(language + "_")) {
                    if (found != null) {
                        return null;
                    }
                    found = candidate.code();
                }
            }
            return found;
        }
        return null;
    }

    /** 完整回退链解析。 */
    public Hit resolve(String code, String key) {
        if (key == null || key.isBlank()) {
            return new Hit("", Source.KEY);
        }
        String value = value(code, key);
        if (value != null) {
            return new Hit(value, Source.PLAYER);
        }
        if (!LangFile.normalizeCode(code).equalsIgnoreCase(LangFile.normalizeCode(defaultCode))) {
            value = value(defaultCode, key);
            if (value != null) {
                return new Hit(value, Source.DEFAULT);
            }
        } else {
            // 玩家语言 == 默认语言时 PLAYER 与 DEFAULT 是同一环，不必重复查
            value = value(defaultCode, key);
            if (value != null) {
                return new Hit(value, Source.PLAYER);
            }
        }
        if (builtin != null) {
            value = builtin.raw(key);
            if (value != null) {
                return new Hit(value, Source.BUILTIN);
            }
        }
        return new Hit(key, Source.KEY);
    }

    /** 取文本（已走完回退链）；全缺失时返回键名。 */
    public String text(String code, String key) {
        return resolve(code, key).text();
    }

    /**
     * 取多行文本；同样走回退链。
     *
     * <p>列表、单行字符串都接受。整条链都没有这个键时返回「键名」单行，
     * 这样服主/玩家一眼能看出缺哪个键，而不是看到空面板。</p>
     */
    public List<String> lines(String code, String key) {
        List<String> lines = values(code, key);
        if (!lines.isEmpty()) {
            return lines;
        }
        if (!LangFile.normalizeCode(code).equalsIgnoreCase(LangFile.normalizeCode(defaultCode))) {
            lines = values(defaultCode, key);
            if (!lines.isEmpty()) {
                return lines;
            }
        }
        if (builtin != null) {
            lines = builtin.rawLines(key);
            if (!lines.isEmpty()) {
                return lines;
            }
        }
        return List.of(resolve(code, key).text());
    }

    /** 这门语言文件里是否显式配了这个键（不追回退链，用于迁移与诊断）。 */
    public boolean hasOwn(String code, String key) {
        LangFile file = file(code);
        return file != null && file.has(key);
    }

    /** 所有语言里出现过的键（用于报告与诊断）。 */
    public Set<String> allKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (LangFile file : files.values()) {
            keys.addAll(file.keys());
        }
        return keys;
    }

    /** 诊断：哪些语言缺了哪些键。 */
    public Map<String, List<String>> missingKeys() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        Set<String> reference = new LinkedHashSet<>();
        LangFile primary = file(defaultCode);
        if (primary != null) {
            reference.addAll(primary.keys());
        }
        for (String code : codes()) {
            LangFile file = file(code);
            if (file == null) {
                continue;
            }
            List<String> missing = new ArrayList<>();
            for (String key : reference) {
                if (!file.has(key)) {
                    missing.add(key);
                }
            }
            if (!missing.isEmpty()) {
                out.put(file.code(), List.copyOf(missing));
            }
        }
        return out;
    }

    private String value(String code, String key) {
        LangFile file = file(code);
        return file == null ? null : file.raw(key);
    }

    private List<String> values(String code, String key) {
        LangFile file = file(code);
        return file == null ? List.of() : file.rawLines(key);
    }
}
