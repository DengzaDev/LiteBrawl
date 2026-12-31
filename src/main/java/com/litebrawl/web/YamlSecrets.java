package com.litebrawl.web;

import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 只替换 YAML 中敏感标量的源码区间，保留其余格式、注释和换行。 */
final class YamlSecrets {
    static final String MASK = "***";

    private YamlSecrets() {
    }

    static boolean isSecretKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains("password") || k.endsWith("token") || k.contains("secret");
    }

    static String mask(String yaml) {
        return rewrite(yaml, null);
    }

    static void validate(String source) {
        collect(source, false);
    }

    static String restore(String body, String original) {
        return rewrite(body, collect(original, false));
    }

    private record Value(int start, int end, String raw, String decoded) {
    }

    private static String rewrite(String source, Map<List<Object>, Value> originals) {
        boolean restoring = originals != null;
        StringBuilder result = new StringBuilder(source.length());
        int cursor = 0;
        for (var entry : collect(source, restoring).entrySet()) {
            Value value = entry.getValue();
            if (restoring && !MASK.equals(value.raw) && !MASK.equals(value.decoded)) {
                continue;
            }
            result.append(source, cursor, value.start);
            if (restoring) {
                Value old = originals.get(entry.getKey());
                if (old == null) {
                    throw new IllegalArgumentException("找不到掩码对应的原始配置项");
                }
                // 多行值的缩进可能因网页编辑而改变，转义为等价的单行字符串。
                result.append(old.raw.contains("\n") || old.raw.contains("\r")
                        ? WebConfigServer.q(old.decoded) : old.raw);
            } else {
                if (value.start > 0 && source.charAt(value.start - 1) == ':') {
                    result.append(' ');
                }
                result.append(MASK);
            }
            cursor = value.end;
        }
        return result.append(source, cursor, source.length()).toString();
    }

    private static Map<List<Object>, Value> collect(String source, boolean submitted) {
        // 编辑器的裸 *** 不是合法 YAML。仅在解析副本中临时换成等长标量，原文用于回写。
        String parseable = submitted ? source.replaceAll("(:\\s*)\\*{3}(?=[\\s,}\\]]|$)", "$1___") : source;
        Node root = new Yaml().compose(new StringReader(parseable));
        Map<List<Object>, Value> values = new LinkedHashMap<>();
        if (root != null) {
            collect(root, new ArrayList<>(), values, new SourceOffsets(source));
        }
        return values;
    }

    private static void collect(Node node, List<Object> path, Map<List<Object>, Value> values,
                                SourceOffsets offsets) {
        if (node.getAnchor() != null) {
            throw new IllegalArgumentException("网页编辑器不支持 YAML 锚点");
        }
        if (node instanceof MappingNode mapping) {
            Set<String> keys = new HashSet<>();
            for (var pair : mapping.getValue()) {
                if (!(pair.getKeyNode() instanceof ScalarNode key) || key.getAnchor() != null
                        || !keys.add(key.getValue())) {
                    throw new IllegalArgumentException("配置键必须为唯一标量");
                }
                path.add(key.getValue());
                Node child = pair.getValueNode();
                if (isSecretKey(key.getValue())) {
                    if (!(child instanceof ScalarNode scalar) || child.getAnchor() != null) {
                        throw new IllegalArgumentException("敏感配置项必须为独立标量");
                    }
                    values.put(List.copyOf(path), offsets.read(scalar));
                } else {
                    collect(child, path, values, offsets);
                }
                path.removeLast();
            }
        } else if (node instanceof SequenceNode sequence) {
            int index = 0;
            for (Node child : sequence.getValue()) {
                path.add(index++);
                collect(child, path, values, offsets);
                path.removeLast();
            }
        }
    }

    /** SnakeYAML 的位置按 Unicode 码点计数，Java 字符串按 UTF-16 计数。 */
    private static final class SourceOffsets {
        private final String source;
        private int codePoint;
        private int offset;

        SourceOffsets(String source) {
            this.source = source;
        }

        private int advance(int index) {
            offset = source.offsetByCodePoints(offset, index - codePoint);
            codePoint = index;
            return offset;
        }

        Value read(ScalarNode node) {
            int start = advance(node.getStartMark().getIndex());
            int end = advance(node.getEndMark().getIndex());
            // 块标量的结束标记包含末尾换行，保留换行以免下一项被拼到掩码后面。
            while (end > start && (source.charAt(end - 1) == '\n' || source.charAt(end - 1) == '\r')) {
                end--;
            }
            return new Value(start, end, source.substring(start, end), node.getValue());
        }
    }
}
