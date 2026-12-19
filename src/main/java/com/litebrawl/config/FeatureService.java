package com.litebrawl.config;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** Optional gameplay switches kept separate from the main configuration. */
public final class FeatureService {

    private final LiteBrawlPlugin plugin;
    private final File file;
    private YamlConfiguration config;

    public FeatureService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "features.yml");
        load();
    }

    public void load() {
        if (!file.exists()) {
            plugin.saveResource("features.yml", false);
        }
        config = YamlConfiguration.loadConfiguration(file);
        try (InputStream defaults = plugin.getResource("features.yml")) {
            ConfigMerger.Result result = ConfigMerger.mergeMissing(file, defaults, config);
            if (result.added() > 0) {
                plugin.getLogger().info("features.yml 已自动合并 " + result.added() + " 个新增开关");
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("自动合并 features.yml 失败: " + ex.getMessage());
        }
    }

    public FileConfiguration config() {
        return config;
    }

    public boolean permanentQuiver() {
        return config.getBoolean("features.permanent-quiver", false);
    }

    public boolean weaponRename() {
        return config.getBoolean("features.weapon-rename", true);
    }

    public boolean projectileTrails() {
        return config.getBoolean("features.projectile-trails", true);
    }

    public boolean extensionsEnabled() {
        return config.getBoolean("features.extensions-enabled", true);
    }

    public boolean extensionsLoadOnStart() {
        return config.getBoolean("features.extensions-load-on-start", true);
    }

    public boolean save() {
        try {
            config.save(file);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().warning("保存 features.yml 失败: " + ex.getMessage());
            return false;
        }
    }
}
