package com.litebrawl.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Merges newly bundled YAML keys into an existing user configuration. */
public final class ConfigMerger {

    public record Result(int added, Path backup) {
    }

    private ConfigMerger() {
    }

    /**
     * Adds only missing leaf keys. Existing values and existing file comments are preserved.
     *
     * @param file     user configuration on disk
     * @param defaults bundled resource stream
     * @param current  configuration loaded from {@code file}
     */
    public static Result mergeMissing(File file, InputStream defaults, FileConfiguration current)
            throws IOException {
        if (file == null || defaults == null || current == null) {
            return new Result(0, null);
        }
        YamlConfiguration bundled;
        try (Reader reader = new InputStreamReader(defaults, StandardCharsets.UTF_8)) {
            bundled = YamlConfiguration.loadConfiguration(reader);
        }

        List<String> missing = bundled.getKeys(true).stream()
                .filter(path -> !bundled.isConfigurationSection(path))
                .filter(path -> !current.contains(path, true))
                .filter(path -> !blockedByNonSection(current, path))
                .toList();

        current.setDefaults(bundled);
        current.options().copyDefaults(true);
        if (missing.isEmpty()) {
            return new Result(0, null);
        }

        Path path = file.toPath().toAbsolutePath();
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path backup = path.resolveSibling(path.getFileName() + ".bak");
        Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
        writeAtomic(path, current.saveToString());
        return new Result(missing.size(), backup);
    }

    private static boolean blockedByNonSection(FileConfiguration current, String path) {
        int dot = path.indexOf('.');
        while (dot >= 0) {
            String parent = path.substring(0, dot);
            if (current.contains(parent, true) && !current.isConfigurationSection(parent)) {
                return true;
            }
            dot = path.indexOf('.', dot + 1);
        }
        return false;
    }

    private static void writeAtomic(Path target, String body) throws IOException {
        Path parent = target.getParent();
        Path temp = Files.createTempFile(parent, target.getFileName().toString() + ".", ".tmp");
        try {
            Files.writeString(temp, body, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
