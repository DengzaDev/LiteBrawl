package com.litebrawl.extension;

import com.litebrawl.LiteBrawlPlugin;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;

/**
 * 本地扩展加载器。
 *
 * <p>扩展 JAR 固定放在 {@code <数据目录>/extensions/}，不会联网下载，也不会从网页上传。
 * 加载前校验路径、大小、清单、API 版本、主类和接口类型；任何失败都只拒绝当前扩展。</p>
 */
public final class ExtensionManager {

    public static final String MANIFEST_ENTRY = "litebrawl-extension.yml";
    private static final long MAX_JAR_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_EXPANDED_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_CLASS_ENTRIES = 4000;
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final Pattern COMMAND_NAME = Pattern.compile("[a-z0-9_-]{1,32}");

    private final LiteBrawlPlugin plugin;
    private final File folder;
    private final Map<String, LoadedExtension> loaded = new LinkedHashMap<>();
    private final Map<String, CommandBridge> commandBridges = new LinkedHashMap<>();
    private final Set<String> registeredCommands = new java.util.LinkedHashSet<>();
    private volatile io.papermc.paper.command.brigadier.Commands commandRegistrar;

    private static final class LoadedExtension {
        private final ExtensionManifest manifest;
        private final File source;
        private final String sha256;
        private final URLClassLoader loader;
        private final LiteBrawlExtension instance;
        private final ExtensionContext context;
        private final List<Listener> listeners = new ArrayList<>();

        private LoadedExtension(ExtensionManifest manifest, File source, String sha256,
                                URLClassLoader loader, LiteBrawlExtension instance,
                                ExtensionContext context) {
            this.manifest = manifest;
            this.source = source;
            this.sha256 = sha256;
            this.loader = loader;
            this.instance = instance;
            this.context = context;
        }
    }

    public ExtensionManager(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "extensions");
    }

    public File folder() {
        return folder;
    }

    public synchronized void start() {
        if (!plugin.features().extensionsEnabled()) {
            return;
        }
        ensureFolder();
        try {
            plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
                commandRegistrar = event.registrar();
                registeredCommands.clear();
                for (Map.Entry<String, CommandBridge> entry : commandBridges.entrySet()) {
                    tryRegister(entry.getKey(), entry.getValue());
                }
            });
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("扩展命令托管初始化失败: " + ex.getMessage());
        }
        if (plugin.features().extensionsLoadOnStart()) {
            int count = loadAllFromDisk();
            if (count > 0) {
                plugin.getLogger().info("已启用 " + count + " 个 LiteBrawl 扩展");
            }
        }
    }

    public synchronized int loadAllFromDisk() {
        if (!plugin.features().extensionsEnabled()) {
            return 0;
        }
        ensureFolder();
        File[] files = folder.listFiles(file -> file.isFile()
                && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (files == null || files.length == 0) {
            return 0;
        }
        List<File> sorted = new ArrayList<>(List.of(files));
        sorted.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        int applied = 0;
        for (File file : sorted) {
            String error = load(file.getName());
            if (error == null) {
                applied++;
            } else {
                plugin.getLogger().warning("加载扩展失败 " + file.getName() + ": " + error);
            }
        }
        return applied;
    }

    public synchronized String load(String fileName) {
        if (!plugin.features().extensionsEnabled()) {
            return "扩展系统未启用（features.yml 的 extensions.enabled）";
        }
        File file = resolveJar(fileName);
        if (file == null) {
            return "找不到扩展文件: " + fileName + "（应放在 " + folder.getAbsolutePath() + "）";
        }
        try {
            if (Files.isSymbolicLink(file.toPath())) {
                return "拒绝加载符号链接";
            }
            if (file.length() > MAX_JAR_BYTES) {
                return "扩展 JAR 超过 64 MB 上限";
            }
            ExtensionManifest manifest;
            try (JarFile jar = new JarFile(file)) {
                long expanded = 0L;
                int classes = 0;
                java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    java.util.jar.JarEntry item = entries.nextElement();
                    if (item.isDirectory()) {
                        continue;
                    }
                    if (item.getSize() < 0L || expanded + item.getSize() > MAX_EXPANDED_BYTES) {
                        return "扩展 JAR 解压后超过 256 MB 上限";
                    }
                    expanded += item.getSize();
                    if (item.getName().endsWith(".class") && ++classes > MAX_CLASS_ENTRIES) {
                        return "扩展 class 文件数量超过 4000 上限";
                    }
                }
                ZipEntry entry = jar.getJarEntry(MANIFEST_ENTRY);
                if (entry == null) {
                    return "缺少 " + MANIFEST_ENTRY;
                }
                String text;
                try (InputStream input = jar.getInputStream(entry)) {
                    text = new String(readLimited(input, MAX_MANIFEST_BYTES), StandardCharsets.UTF_8);
                }
                manifest = ExtensionManifest.parse(text);
            }
            if (loaded.containsKey(manifest.id())) {
                return "扩展 " + manifest.id() + " 已加载，请先卸载";
            }
            String digest = sha256(file.toPath());
            URLClassLoader loader = new URLClassLoader(
                    new URL[]{file.toURI().toURL()}, plugin.getClass().getClassLoader());
            LiteBrawlExtension extension = instantiate(manifest, loader);
            File data = new File(folder, manifest.id());
            ExtensionContext context = new ExtensionContext(plugin, this, manifest.id(), data);
            LoadedExtension state = new LoadedExtension(manifest, file, digest, loader, extension, context);
            loaded.put(manifest.id(), state);
            try {
                extension.onEnable(context);
            } catch (Throwable ex) {
                loaded.remove(manifest.id());
                cleanup(state);
                plugin.getLogger().warning("扩展 " + manifest.id() + " 初始化失败: " + ex);
                return "初始化失败: " + ex.getMessage();
            }
            plugin.getLogger().info("扩展已启用: " + manifest.id() + " v" + manifest.version()
                    + "（" + file.getName() + "，sha256=" + digest.substring(0, 12) + "）");
            return null;
        } catch (Throwable ex) {
            plugin.getLogger().warning("加载扩展 " + file.getName() + " 失败: " + ex);
            return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        }
    }

    private LiteBrawlExtension instantiate(ExtensionManifest manifest, URLClassLoader loader)
            throws Exception {
        // initialize=false：先校验类归属、接口和构造器，再允许静态块执行。
        Class<?> raw = Class.forName(manifest.main(), false, loader);
        if (raw.getClassLoader() != loader) {
            throw new IllegalArgumentException("main 类必须来自扩展 JAR 本身: " + manifest.main());
        }
        if (!LiteBrawlExtension.class.isAssignableFrom(raw)) {
            throw new IllegalArgumentException("main 未实现 " + LiteBrawlExtension.class.getName());
        }
        Constructor<?> constructor = raw.getDeclaredConstructor();
        if (!java.lang.reflect.Modifier.isPublic(raw.getModifiers())
                || !java.lang.reflect.Modifier.isPublic(constructor.getModifiers())) {
            throw new IllegalArgumentException("扩展主类和无参构造器必须是 public");
        }
        return (LiteBrawlExtension) constructor.newInstance();
    }

    public synchronized String unload(String id) {
        LoadedExtension state = loaded.remove(id);
        if (state == null) {
            return "找不到已加载扩展: " + id;
        }
        cleanup(state);
        plugin.getLogger().info("扩展已卸载: " + id);
        return null;
    }

    public synchronized String reload(String id) {
        LoadedExtension state = loaded.get(id);
        if (state == null) {
            return "找不到已加载扩展: " + id;
        }
        String fileName = state.source.getName();
        String error = unload(id);
        if (error != null) {
            return error;
        }
        return load(fileName);
    }

    public synchronized void stop() {
        for (String id : new ArrayList<>(loaded.keySet())) {
            unload(id);
        }
        commandBridges.clear();
        registeredCommands.clear();
    }

    private void cleanup(LoadedExtension state) {
        try {
            state.instance.onDisable();
        } catch (Throwable ex) {
            plugin.getLogger().warning("扩展 " + state.manifest.id() + " 停用异常: " + ex);
        }
        for (Listener listener : state.listeners) {
            try {
                HandlerList.unregisterAll(listener);
            } catch (RuntimeException ignored) {
                // 已注册失败的监听器不影响其他清理步骤
            }
        }
        state.listeners.clear();
        for (CommandBridge bridge : commandBridges.values()) {
            bridge.deactivate(state.manifest.id());
        }
        try {
            state.loader.close();
        } catch (IOException ex) {
            plugin.getLogger().warning("关闭扩展 ClassLoader 失败 " + state.manifest.id()
                    + ": " + ex.getMessage());
        }
    }

    synchronized void registerListener(String id, Listener listener) {
        LoadedExtension state = loaded.get(id);
        if (state == null) {
            throw new IllegalStateException("扩展尚未成功载入: " + id);
        }
        plugin.getServer().getPluginManager().registerEvents(listener, plugin);
        state.listeners.add(listener);
    }

    synchronized String registerCommand(String id, String name, String description, String usage,
                                        List<String> aliases, CommandExecutor executor,
                                        TabCompleter tabCompleter) {
        return registerCommand(id, name, description, usage, aliases, null, executor, tabCompleter);
    }

    synchronized String registerCommand(String id, String name, String description, String usage,
                                        List<String> aliases, String permission,
                                        CommandExecutor executor, TabCompleter tabCompleter) {
        if (!loaded.containsKey(id)) {
            return "扩展尚未成功载入: " + id;
        }
        String normalized = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        if (!COMMAND_NAME.matcher(normalized).matches()) {
            return "命令名只能包含 a-z、0-9、_、-，长度 1-32: " + name;
        }
        if (executor == null) {
            return "CommandExecutor 不能为空";
        }
        List<String> safeAliases = aliases == null ? List.of() : aliases.stream()
                .map(alias -> alias == null ? "" : alias.trim().toLowerCase(Locale.ROOT))
                .filter(alias -> COMMAND_NAME.matcher(alias).matches())
                .distinct()
                .limit(8)
                .toList();
        CommandBridge bridge = commandBridges.get(normalized);
        if (bridge != null && bridge.ownerId != null && !bridge.ownerId.equals(id)) {
            return "命令 /" + normalized + " 已被扩展 " + bridge.ownerId + " 占用";
        }
        if (bridge == null) {
            bridge = new CommandBridge(normalized, description, usage, safeAliases);
            commandBridges.put(normalized, bridge);
        }
        String normalizedPermission = permission == null || permission.isBlank()
                ? null : permission.trim();
        bridge.bind(id, executor, tabCompleter, normalizedPermission);
        if (commandRegistrar != null) {
            tryRegister(normalized, bridge);
        }
        return null;
    }

    private void tryRegister(String name, CommandBridge bridge) {
        if (commandRegistrar == null || registeredCommands.contains(name) || bridge.ownerId == null) {
            return;
        }
        try {
            Set<String> registered = commandRegistrar.register(
                    name, bridge.description == null ? "" : bridge.description,
                    bridge.aliases, bridge);
            if (registered.isEmpty()) {
                plugin.getLogger().warning("扩展命令 /" + name + " 未能注册（名称或别名已被占用）");
                return;
            }
            registeredCommands.add(name);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("注册扩展命令 /" + name + " 失败: " + ex.getMessage());
        }
    }

    public synchronized List<String> describe() {
        List<String> lines = new ArrayList<>();
        for (LoadedExtension state : loaded.values()) {
            lines.add(state.manifest.id() + " v" + state.manifest.version()
                    + " · " + state.manifest.name() + " · " + state.source.getName()
                    + " · " + state.sha256.substring(0, 12));
        }
        return lines;
    }

    public synchronized List<String> info(String id) {
        LoadedExtension state = loaded.get(id);
        if (state == null) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        lines.add("<white>" + state.manifest.name() + "</white> <gray>v" + state.manifest.version() + "</gray>");
        lines.add("<gray>ID: <white>" + state.manifest.id() + "</white></gray>");
        lines.add("<gray>Main: <white>" + state.manifest.main() + "</white></gray>");
        lines.add("<gray>来源: <white>" + state.source.getName() + "</white></gray>");
        lines.add("<gray>SHA-256: <white>" + state.sha256 + "</white></gray>");
        lines.add("<gray>数据目录: <white>" + state.context.dataFolder().getAbsolutePath() + "</white></gray>");
        if (!state.manifest.description().isBlank()) {
            lines.add("<gray>说明: <white>" + state.manifest.description() + "</white></gray>");
        }
        return lines;
    }

    public synchronized int count() {
        return loaded.size();
    }

    public synchronized List<String> ids() {
        return List.copyOf(loaded.keySet());
    }

    public synchronized List<String> jarNames() {
        ensureFolder();
        File[] files = folder.listFiles(file -> file.isFile()
                && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (files == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (File file : files) {
            names.add(file.getName());
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private void ensureFolder() {
        if (!folder.exists() && !folder.mkdirs()) {
            throw new IllegalStateException("无法创建扩展目录: " + folder.getAbsolutePath());
        }
    }

    private File resolveJar(String name) {
        if (!isSafeJarName(name)) {
            return null;
        }
        String fileName = name.toLowerCase(Locale.ROOT).endsWith(".jar") ? name : name + ".jar";
        try {
            Path root = folder.toPath().toAbsolutePath().normalize();
            Path target = root.resolve(fileName).normalize();
            if (!target.getParent().equals(root)
                    || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(target)) {
                return null;
            }
            return target.toFile();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static boolean isSafeJarName(String name) {
        return name != null && !name.isBlank() && !name.contains("/") && !name.contains("\\")
                && !name.contains("..") && !name.contains(":")
                && !name.chars().anyMatch(Character::isISOControl);
    }

    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read == 0) {
                continue;
            }
            if (out.size() + read > limit) {
                throw new IOException("清单超过大小上限");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        StringBuilder out = new StringBuilder(64);
        for (byte value : digest.digest()) {
            out.append(String.format("%02x", value));
        }
        return out.toString();
    }

    private static final class BridgeCommand extends Command {
        private BridgeCommand(String name) {
            super(name);
        }

        @Override
        public boolean execute(CommandSender sender, String commandLabel, String[] args) {
            return false;
        }
    }

    private final class CommandBridge implements BasicCommand {
        private final String name;
        private final String description;
        private final String usage;
        private final List<String> aliases;
        private final Command bukkitCommand;
        private String ownerId;
        private CommandExecutor executor;
        private TabCompleter tabCompleter;
        private String permission;

        private CommandBridge(String name, String description, String usage, List<String> aliases) {
            this.name = name;
            this.description = description == null ? "" : description;
            this.usage = usage == null || usage.isBlank() ? "/" + name : usage;
            this.aliases = List.copyOf(aliases);
            this.bukkitCommand = new BridgeCommand(name);
        }

        private void bind(String ownerId, CommandExecutor executor, TabCompleter tabCompleter,
                          String permission) {
            this.ownerId = ownerId;
            this.executor = executor;
            this.tabCompleter = tabCompleter;
            this.permission = permission;
            this.bukkitCommand.setUsage(usage);
            this.bukkitCommand.setDescription(description);
        }

        private void deactivate(String ownerId) {
            if (this.ownerId != null && this.ownerId.equals(ownerId)) {
                this.ownerId = null;
                this.executor = null;
                this.tabCompleter = null;
                this.permission = null;
            }
        }

        @Override
        public void execute(CommandSourceStack source, String[] args) {
            CommandExecutor current = executor;
            if (current == null) {
                source.getSender().sendMessage(com.litebrawl.util.Msg.mini(
                        "<red>该扩展命令当前未启用。</red>"));
                return;
            }
            current.onCommand(source.getSender(), bukkitCommand, name, args);
        }

        @Override
        public String permission() {
            return permission;
        }

        @Override
        public Collection<String> suggest(CommandSourceStack source, String[] args) {
            TabCompleter current = tabCompleter;
            if (current == null) {
                return List.of();
            }
            List<String> suggestions = current.onTabComplete(
                    source.getSender(), bukkitCommand, name, args);
            return suggestions == null ? List.of() : suggestions;
        }
    }
}
