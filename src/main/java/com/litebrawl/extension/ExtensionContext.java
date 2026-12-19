package com.litebrawl.extension;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.Listener;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.logging.Logger;

/** 提供给扩展的受控入口。 */
public final class ExtensionContext {

    private final LiteBrawlPlugin plugin;
    private final ExtensionManager manager;
    private final String id;
    private final File dataFolder;
    private YamlConfiguration config;

    ExtensionContext(LiteBrawlPlugin plugin, ExtensionManager manager, String id, File dataFolder) {
        this.plugin = plugin;
        this.manager = manager;
        this.id = id;
        this.dataFolder = dataFolder;
    }

    public String extensionId() {
        return id;
    }

    public LiteBrawlPlugin plugin() {
        return plugin;
    }

    public File dataFolder() {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            throw new IllegalStateException("无法创建扩展数据目录: " + dataFolder.getAbsolutePath());
        }
        return dataFolder;
    }

    public Logger logger() {
        return plugin.getLogger();
    }

    /** 扩展自己的 config.yml；不存在时自动创建空配置。 */
    public FileConfiguration config() {
        if (config == null) {
            File file = new File(dataFolder(), "config.yml");
            config = file.exists() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        }
        return config;
    }

    public boolean saveConfig() {
        try {
            config().save(new File(dataFolder(), "config.yml"));
            return true;
        } catch (IOException ex) {
            logger().warning("扩展 " + id + " 保存配置失败: " + ex.getMessage());
            return false;
        }
    }

    /** 注册 Bukkit 监听器，扩展卸载时自动解除。 */
    public void registerListener(Listener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener 不能为空");
        }
        manager.registerListener(id, listener);
    }

    /**
     * 注册一个顶层命令。命令由 Paper 命令系统托管；扩展卸载后命令会变为不可用，
     * 真正从命令树移除需要重启服务器。
     */
    public void registerCommand(String name, String description, String usage,
                                List<String> aliases, CommandExecutor executor,
                                TabCompleter tabCompleter) {
        registerCommand(name, description, usage, aliases, null, executor, tabCompleter);
    }

    /** 注册带权限节点的顶层命令；permission 为 null 表示所有玩家可用。 */
    public void registerCommand(String name, String description, String usage,
                                List<String> aliases, String permission,
                                CommandExecutor executor, TabCompleter tabCompleter) {
        String error = manager.registerCommand(
                id, name, description, usage, aliases, permission, executor, tabCompleter);
        if (error != null) {
            throw new IllegalArgumentException(error);
        }
    }

    public void runSync(Runnable task) {
        plugin.getServer().getScheduler().runTask(plugin, task);
    }

    public void runSyncLater(long delayTicks, Runnable task) {
        plugin.getServer().getScheduler().runTaskLater(plugin, task, Math.max(0L, delayTicks));
    }

    public void runAsync(Runnable task) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
    }
}
