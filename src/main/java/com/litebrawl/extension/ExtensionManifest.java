package com.litebrawl.extension;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.StringReader;
import java.util.List;
import java.util.regex.Pattern;

/** 扩展 JAR 内 {@code litebrawl-extension.yml} 的严格描述。 */
public record ExtensionManifest(
        String id,
        String name,
        String version,
        String main,
        String description,
        int api,
        List<String> authors) {

    public static final int API_VERSION = 1;

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{1,47}");
    private static final Pattern JAVA_CLASS = Pattern.compile(
            "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");

    public static ExtensionManifest parse(String yamlText) {
        if (yamlText == null || yamlText.isBlank()) {
            throw new IllegalArgumentException("litebrawl-extension.yml 为空");
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(yamlText));
        String id = trimToEmpty(yaml.getString("id"));
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "id 必须是小写字母开头，只含 a-z、0-9、_、-，长度 2-48: " + id);
        }
        int api = yaml.getInt("api", API_VERSION);
        if (api != API_VERSION) {
            throw new IllegalArgumentException("不支持的扩展 API 版本: " + api + "（当前 " + API_VERSION + "）");
        }
        String name = trimToEmpty(yaml.getString("name", id));
        if (name.isEmpty() || name.length() > 64) {
            throw new IllegalArgumentException("name 长度必须在 1-64 之间");
        }
        String version = trimToEmpty(yaml.getString("version", "1.0.0"));
        if (version.isEmpty() || version.length() > 32) {
            throw new IllegalArgumentException("version 长度必须在 1-32 之间");
        }
        String main = trimToEmpty(yaml.getString("main"));
        if (!JAVA_CLASS.matcher(main).matches()) {
            throw new IllegalArgumentException("main 必须是有效的 Java 完整类名: " + main);
        }
        String description = trimToEmpty(yaml.getString("description", ""));
        if (description.length() > 256) {
            throw new IllegalArgumentException("description 不能超过 256 个字符");
        }
        List<String> authors = yaml.getStringList("authors").stream()
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .limit(16)
                .toList();
        return new ExtensionManifest(id, name, version, main, description, api, authors);
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
