package com.litebrawl.chat;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 旧配置文案 → 语言文件的搬迁器。
 *
 * <p>升级路径：服主的 {@code config.yml} / {@code messages.yml} 里存着「展示类」文案，
 * 插件改版后这些文案搬到了 {@code lang/<代码>.yml}。搬迁必须满足三条：</p>
 * <ol>
 *   <li><b>不丢</b>：服主改过的值一定要搬过去，不能因为搬文案的改动把自定义文案丢了。</li>
 *   <li><b>不多搬</b>：值和内置默认一样的（说明服主没动过）不搬——搬了会把语言文件里
 *       精心写的注释冲掉。</li>
 *   <li><b>不炸</b>：旧文件语法坏了、语言文件不存在、映射表里有对不上的键，都只是「这次不搬」，
 *       不能让服务器起不来。</li>
 * </ol>
 *
 * <p>这个类刻意不碰 Bukkit 运行时（只吃 {@link YamlConfiguration}），所以能在单元测试里直接跑。</p>
 */
public final class LegacyTextImporter {

    /** 旧配置键 → 语言键。 */
    private final Map<String, String> mapping;
    /** 每搬一条记一行日志（给服主看「你的旧文案去哪了」）。 */
    private final Consumer<String> logger;

    public LegacyTextImporter(Map<String, String> mapping, Consumer<String> logger) {
        this.mapping = mapping == null ? Map.of() : new LinkedHashMap<>(mapping);
        this.logger = logger == null ? message -> {
        } : logger;
    }

    /**
     * 把 {@code legacy} 里服主改过的值搬进 {@code target}。
     *
     * @param target    目标语言配置（可以为空——空表示从零开始）
     * @param builtin   内置兜底语言，用来判断「服主到底改过没有」
     * @param legacy    旧配置文件；为 null 表示文件不存在或语法坏了，直接跳过
     * @param sourceName 来源文件名，只用于日志
     * @return 实际搬过去的条数
     */
    public int importInto(YamlConfiguration target, LangFile builtin, YamlConfiguration legacy,
                           String sourceName) {
        if (target == null || legacy == null) {
            return 0;
        }
        int imported = 0;
        for (Map.Entry<String, String> entry : mapping.entrySet()) {
            Object value = legacy.get(entry.getKey());
            if (value == null) {
                continue;
            }
            String targetKey = entry.getValue();
            Object current = target.get(targetKey);
            if (current != null && current.equals(value)) {
                // 目标里已经是这个值了（例如上次搬过），不重复搬
                continue;
            }
            // 与内置默认相同 = 服主没动过这一项，不需要搬（也让语言文件保持原样的注释）
            if (builtin != null && sameAsBuiltin(builtin, targetKey, value)) {
                continue;
            }
            target.set(targetKey, value);
            imported++;
            logger.accept("  迁移 " + sourceName + " 的 " + entry.getKey()
                    + " → 语言文件的 " + targetKey);
        }
        return imported;
    }

    /** 旧值是否与内置默认一致（字符串按单行、列表逐行比较）。 */
    public static boolean sameAsBuiltin(LangFile builtin, String key, Object legacyValue) {
        if (builtin == null || legacyValue == null) {
            return false;
        }
        List<String> builtinLines = builtin.rawLines(key);
        if (builtinLines.isEmpty()) {
            return false;
        }
        List<String> legacyLines;
        if (legacyValue instanceof List<?> list) {
            legacyLines = new ArrayList<>(list.size());
            for (Object line : list) {
                legacyLines.add(String.valueOf(line));
            }
        } else {
            legacyLines = List.of(String.valueOf(legacyValue));
        }
        return builtinLines.equals(legacyLines);
    }

    /** 本次搬迁负责的键数（诊断用）。 */
    public int size() {
        return mapping.size();
    }
}
