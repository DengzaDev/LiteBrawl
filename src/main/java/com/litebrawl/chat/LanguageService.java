package com.litebrawl.chat;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 语言中枢：语言文件的加载、玩家语言的判定与持久化、旧配置的迁移。
 *
 * <p><b>语言分层</b></p>
 * <ul>
 *   <li><b>按玩家</b>：聊天提示、命令反馈、GUI 标题与物品、侧边栏、结算、观战、广播
 *       —— 每个玩家看自己选的语言，全服广播按人分别发送。</li>
 *   <li><b>按服务器默认</b>：全息排行榜与 NPC 名称 —— 它们是一份实体/牌子，
 *       按人切要拆成每玩家一份，成本不划算，所以固定用 {@code language.default}。</li>
 * </ul>
 *
 * <p><b>玩家语言从哪来</b>：手动用 {@code /lb lang <语言>} 设过就以玩家的为准（持久化在
 * 档案的 settings 列里，重启/换服都还在）；没设过且 {@code language.auto-detect} 开着，
 * 首次进服按客户端 locale 选一次并写进档案，之后不再跟随客户端变化。</p>
 */
public final class LanguageService {

    /** 玩家语言在 Profile.settings 里的键名。 */
    public static final String SETTING_KEY = "lang";

    /**
     * 语言来源标记：{@code manual} = 玩家自己用 {@code /lb lang} 设过，{@code auto} = 按客户端语言自动选的。
     *
     * <p>为什么要分开存：只有这一个标记能让「手动设过的语言不被客户端语言覆盖」成为硬保证。
     * 早期版本把手动选择和自动检测都写进 {@link #SETTING_KEY}，一旦玩家手动设的语言文件被删掉
     * （或被改名），档案里的值解析不出来，下次进服就会用自动检测的结果冲掉——玩家以为自己设过，
     * 实际被改了。现在 {@code manual} 一旦写上就只认玩家自己的选择。</p>
     */
    public static final String SETTING_MODE_KEY = "lang-mode";

    /** {@link #SETTING_MODE_KEY} 的取值：玩家手动设过。 */
    public static final String MODE_MANUAL = "manual";

    /** {@link #SETTING_MODE_KEY} 的取值：按客户端语言自动选的（可被后续自动检测更新）。 */
    public static final String MODE_AUTO = "auto";

    /** 随插件发布的内置语言；目录里缺了就补一份。 */
    private static final List<String> BUNDLED = List.of("zh_CN.yml", "en_US.yml");

    /** 内置兜底语言：jar 里的这一份永远不参与 /lb lang list，只在回退链最后一环使用。 */
    private static final String BUILTIN_RESOURCE = "lang/zh_CN.yml";

    /** 迁移标记：存在就说明旧 messages.yml / config.yml 的文案已经搬过一次。 */
    private static final String MIGRATION_MARKER = ".legacy-imported";

    /**
     * 旧 config.yml 里的展示类键 → 语言键。
     *
     * <p>这张表是「旧配置不能丢」的全部依据：升级时把这些键的**当前值**搬进服务器默认
     * 语言的 lang 文件（只搬一次，且只在服主改过、与内置默认不同时才写盘），
     * 之后 config.yml 里这几行就不再被读取，但文件本身一个字节都没动。</p>
     */
    private static final Map<String, String> LEGACY_CONFIG_KEYS = legacyConfigKeys();

    /** 旧 messages.yml 里的文案键 → 语言键。 */
    private static final Map<String, String> LEGACY_MESSAGE_KEYS = legacyMessageKeys();

    /** 供测试核对迁移表用（生产代码不用）。 */
    public static Map<String, String> legacyConfigKeysForTest() {
        return LEGACY_CONFIG_KEYS;
    }

    /** 供测试核对迁移表用（生产代码不用）。 */
    public static Map<String, String> legacyMessageKeysForTest() {
        return LEGACY_MESSAGE_KEYS;
    }

    private final LiteBrawlPlugin plugin;
    private final File folder;

    private LangCatalog catalog;
    /** 本次会话里已经确定的玩家语言（避免每句话都查档案）。 */
    private final Map<UUID, String> session = new ConcurrentHashMap<>();
    /** 数据还没载入时玩家就切换了语言：等载入完成后补写进档案。 */
    private final Map<UUID, Choice> pendingSave = new ConcurrentHashMap<>();

    /** 一次待写入的语言选择：代码 + 是否玩家手动设过。 */
    private record Choice(String code, boolean manual) {
    }

    public LanguageService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.folder = new File(plugin.getDataFolder(), "lang");
        this.catalog = new LangCatalog(this::warn);
    }

    private static Map<String, String> legacyConfigKeys() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("prefix", "prefix");
        map.put("start-item.name", "gui.lobby.start.name");
        map.put("start-item.lore", "gui.lobby.start.lore");
        map.put("team.item.name", "gui.lobby.team.name");
        map.put("team.item.lore", "gui.lobby.team.lore");
        map.put("team.gui-title", "gui.team.title");
        map.put("shop.item.name", "gui.lobby.shop.name");
        map.put("cosmetic.item.name", "gui.lobby.cosmetic.name");
        map.put("lobby.item.name", "gui.lobby.spawn.name");
        map.put("settings.item.name", "gui.lobby.settings.name");
        map.put("personal.item.name", "gui.lobby.personal.name");
        map.put("display.title-suffix", "display.title.suffix");
        map.put("display.health.format", "display.health.format");
        map.put("display.health.separator", "display.health.separator");
        map.put("level.format", "display.level.format");
        map.put("rules.death-message", "msg.death.kill");
        map.put("rules.death-message-unknown", "msg.death.default");
        map.put("shop.title", "gui.shop.title");
        map.put("chat.format", "chat.format");
        map.put("boards.title", "board.holo.title");
        map.put("boards.line", "board.holo.line");
        map.put("boards.empty-line", "board.holo.empty");
        map.put("scoreboard.title", "sidebar.title");
        map.put("scoreboard.status-playing", "sidebar.status.playing");
        map.put("scoreboard.status-idle", "sidebar.status.idle");
        map.put("scoreboard.lines", "sidebar.lines");
        map.put("scoreboard.footer", "sidebar.footer");
        map.put("bounty.announce-new", "bounty.announce.new");
        map.put("bounty.announce-claim", "bounty.announce.claim");
        map.put("rotation.announce", "rotation.announce");
        map.put("rotation.switched", "rotation.switched");
        map.put("tab.header", "tab.header");
        map.put("tab.footer", "tab.footer");
        map.put("boost.start-message", "boost.start");
        map.put("boost.end-message", "boost.end");
        return java.util.Collections.unmodifiableMap(map);
    }

    private static Map<String, String> legacyMessageKeys() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("kill.default", "msg.death.kill");
        map.put("death.default", "msg.death.default");
        map.put("streak.message", "msg.streak.legacy");
        map.put("killstreak.title", "msg.killstreak.title");
        map.put("killstreak.subtitle", "msg.killstreak.subtitle");
        for (int tier : new int[]{1, 3, 5, 10, 15, 20}) {
            map.put("killstreak.tiers." + tier, "msg.killstreak.tier." + tier);
        }
        map.put("multikill.message", "msg.multikill.message");
        for (int tier : new int[]{2, 3, 4}) {
            map.put("multikill.tiers." + tier, "msg.multikill.tier." + tier);
        }
        map.put("settlement.title", "settlement.title");
        map.put("settlement.lines", "settlement.lines");
        map.put("respawn.auto-scheduled", "respawn.auto-scheduled");
        map.put("spectate.entered-follow", "spectate.entered.follow");
        map.put("spectate.entered-free", "spectate.entered.free");
        map.put("spectate.timeout", "spectate.timeout");
        map.put("weapon.melee", "weapon.melee");
        map.put("weapon.bow", "weapon.bow");
        map.put("weapon.potion", "weapon.potion");
        map.put("weapon.other", "weapon.other");
        return java.util.Collections.unmodifiableMap(map);
    }

    // ---------------- 加载 ----------------

    /** 重读语言目录并按 config 的 language.default 定下服务器默认语言。 */
    public void load() {
        ensureFolder();
        ensureBundled();
        LangCatalog next = new LangCatalog(this::warn);
        for (String code : listCodes()) {
            next.put(readLang(code));
        }
        next.setBuiltin(readBuiltin());
        next.setDefault(plugin.settings().languageDefault());
        this.catalog = next;
        importLegacyOnce();

        if (catalog.codes().isEmpty()) {
            warn("lang 目录里没有可用的语言文件，所有文案将使用内置兜底（zh_CN）");
        } else if (catalog.codes().size() == 1) {
            warn("lang 目录里只有一门语言（" + String.join(",", catalog.codes())
                    + "），玩家将无法切换；补一份语言文件即可");
        }
        Map<String, List<String>> missing = catalog.missingKeys();
        for (Map.Entry<String, List<String>> entry : missing.entrySet()) {
            warn(entry.getKey() + " 缺少 " + entry.getValue().size() + " 个键（会回退到 "
                    + catalog.defaultCode() + "）：" + String.join(",", entry.getValue()));
        }
    }

    public LangCatalog catalog() {
        return catalog;
    }

    private void ensureFolder() {
        if (!folder.isDirectory() && !folder.mkdirs()) {
            warn("无法创建语言目录: " + folder.getAbsolutePath());
        }
    }

    private void ensureBundled() {
        for (String resource : bundledResources()) {
            String relative = resource.substring("lang/".length());
            File target = new File(folder, relative);
            if (target.isFile()) {
                continue;
            }
            try {
                plugin.saveResource(resource, false);
            } catch (RuntimeException ex) {
                warn("释放内置语言文件失败 " + relative + ": " + ex.getMessage());
            }
        }
    }

    /**
     * jar 里所有 {@code lang/**.yml}（主文件 + 各语言的模块目录）。
     *
     * <p>直接扫 jar 而不是写死清单：加一份新语言/新模块只需要往 resources 里放文件，
     * 不用回来改代码。开发环境（classes 目录、没有 jar）下退回 {@link #BUNDLED}。</p>
     */
    private List<String> bundledResources() {
        List<String> found = new ArrayList<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(plugin.pluginJar())) {
            jar.stream()
                    .map(java.util.jar.JarEntry::getName)
                    .filter(name -> name.startsWith("lang/") && name.toLowerCase(Locale.ROOT).endsWith(".yml"))
                    .sorted()
                    .forEach(found::add);
        } catch (IOException | RuntimeException ex) {
            for (String name : BUNDLED) {
                found.add("lang/" + name);
            }
        }
        if (found.isEmpty()) {
            for (String name : BUNDLED) {
                found.add("lang/" + name);
            }
        }
        return found;
    }

    /** 目录里所有 {@code *.yml} 的语言代码（文件名去掉扩展名，规范化）。 */
    public List<String> listCodes() {
        List<String> codes = new ArrayList<>();
        File[] files = folder.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (files == null) {
            return codes;
        }
        java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
        for (File file : files) {
            String name = file.getName();
            codes.add(LangFile.normalizeCode(name.substring(0, name.length() - 4)));
        }
        return codes;
    }

    private LangFile readLang(String code) {
        List<LangFile> layers = new ArrayList<>();
        layers.add(parseFile(code, new File(folder, code + ".yml")));

        // 可选模块层：lang/<code>/*.yml（按文件名排序，后面的覆盖前面的）
        File modules = new File(folder, code);
        File[] files = modules.isDirectory()
                ? modules.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"))
                : null;
        if (files != null) {
            java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
            for (File file : files) {
                String moduleCode = file.getName().substring(0, file.getName().length() - 4);
                layers.add(parseFile(moduleCode, file));
            }
        }
        return LangFile.overlay(code, layers);
    }

    private LangFile parseFile(String code, File file) {
        if (file == null || !file.isFile()) {
            // 主文件缺失：给一个空层，后面还有内置兜底，不会抛
            return LangFile.empty(code);
        }
        LangFile parsed = LangFile.parse(code, readText(file));
        if (parsed.problem() != null) {
            warn("语言文件 " + file.getName() + " 解析失败（该文件的键会回退到默认语言）: " + parsed.problem());
        }
        return parsed;
    }

    private String readText(File file) {
        try {
            return Files.readString(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return null;
        }
    }

    private LangFile readBuiltin() {
        String text = readBuiltinText();
        return text == null ? null : LangFile.parse("zh_CN", text);
    }

    /** 内置兜底语言的原始文本；读不到返回 null。 */
    private String readBuiltinText() {
        try (InputStream in = plugin.getResource(BUILTIN_RESOURCE)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            warn("读取内置兜底语言失败: " + ex.getMessage());
            return null;
        }
    }

    // ---------------- 旧配置迁移 ----------------

    /**
     * 把旧 messages.yml / config.yml 里**服主改过**的文案搬进服务器默认语言的 lang 文件。
     *
     * <p>只跑一次（标记文件），只搬「与内置默认不同」的值：没改过配置的服务器一个字节都不写，
     * 语言文件里的注释因此完好；改过的服务器会拿到一份被重写的语言文件（注释会丢），
     * 日志里会明确说明。</p>
     */
    private void importLegacyOnce() {
        File marker = new File(folder, MIGRATION_MARKER);
        if (marker.isFile()) {
            return;
        }
        String code = catalog.defaultCode();
        File target = new File(folder, code + ".yml");
        // 语言文件可能压根不在（目录是空的、释放内置文件失败、被服主删了）：
        // 这时从「内置内容」起一份新的，而不是拿 null 往下走——升级起不来是最糟的失败方式
        YamlConfiguration data = loadSafe(target);
        if (data == null) {
            data = new YamlConfiguration();
            String builtinText = readBuiltinText();
            if (builtinText != null) {
                try {
                    data.loadFromString(builtinText);
                } catch (Exception ex) {
                    warn("内置语言内容无法解析，迁移将只写入旧配置里的那几项: " + ex.getMessage());
                }
            }
        }
        LangFile builtin = readBuiltin();
        int imported = 0;

        imported += new LegacyTextImporter(LEGACY_MESSAGE_KEYS, plugin.getLogger()::info)
                .importInto(data, builtin, loadSafe(new File(plugin.getDataFolder(), "messages.yml")),
                        "messages.yml");
        imported += new LegacyTextImporter(LEGACY_CONFIG_KEYS, plugin.getLogger()::info)
                .importInto(data, builtin, loadSafe(new File(plugin.getDataFolder(), "config.yml")),
                        "config.yml");

        if (imported > 0) {
            try {
                data.save(target);
                plugin.getLogger().info("已把 " + imported + " 项旧配置文案迁移到 lang/" + code
                        + ".yml（该文件的注释会被重写，值为你原来的配置）");
            } catch (IOException ex) {
                warn("迁移旧配置文案失败（继续启动，旧值不再生效）: " + ex.getMessage());
            }
        } else {
            plugin.getLogger().info("旧配置与内置默认一致，无需迁移文案");
        }
        reportDivergedLegacy();
        warnUnusedLegacyText();
        try {
            if (!marker.exists() && !marker.createNewFile()) {
                warn("无法写入迁移标记 " + marker.getName() + "，下次启动会再检查一次（幂等，不影响使用）");
            }
        } catch (IOException ex) {
            warn("无法写入迁移标记: " + ex.getMessage());
        }
    }

    /**
     * 升级之后，config.yml 里那些展示文案键已经不再被读取。
     *
     * <p>服主若在升级后继续改它们，会「改了没反应」。这里在启动时对一遍：仍然存在于
     * config.yml、且与当前语言文件里的值不一致的键，汇总成一条提示，指明应该去改哪个文件。
     * 只提示一次（每次启动一条），不修改任何文件。</p>
     */
    private void reportDivergedLegacy() {
        YamlConfiguration legacy = loadSafe(new File(plugin.getDataFolder(), "config.yml"));
        if (legacy == null) {
            return;
        }
        List<String> diverged = new ArrayList<>();
        for (Map.Entry<String, String> entry : LEGACY_CONFIG_KEYS.entrySet()) {
            Object value = legacy.get(entry.getKey());
            if (value == null) {
                continue;
            }
            String localized = catalog.text(catalog.defaultCode(), entry.getValue());
            if (localized != null && !localized.equals(String.valueOf(value))) {
                diverged.add(entry.getKey() + " → " + entry.getValue());
            }
        }
        if (!diverged.isEmpty()) {
            plugin.getLogger().info("config.yml 里有 " + diverged.size()
                    + " 个展示文案键已不被读取（改 lang/" + catalog.defaultCode()
                    + ".yml 才生效）：" + String.join("，", diverged));
        }
    }

    /** messages.yml 里的文案键现在不再生效；有就提示一句，避免服主改了没反应。 */    private void warnUnusedLegacyText() {
        YamlConfiguration legacy = loadSafe(new File(plugin.getDataFolder(), "messages.yml"));
        if (legacy == null) {
            return;
        }
        List<String> found = new ArrayList<>();
        for (String path : LEGACY_MESSAGE_KEYS.keySet()) {
            if (legacy.get(path) != null) {
                found.add(path);
            }
        }
        if (!found.isEmpty()) {
            plugin.getLogger().info("messages.yml 里还有 " + found.size()
                    + " 个文案键（如 " + found.get(0) + "）：文案已迁到 lang/"
                    + catalog.defaultCode() + ".yml，messages.yml 现在只保留行为参数"
                    + "（开关、阈值、音效）");
        }
    }

    private YamlConfiguration loadSafe(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        String text = readText(file);
        if (text == null) {
            return null;
        }
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(text);
            return config;
        } catch (Exception ex) {
            // 旧文件语法坏掉时不能因此起不来：跳过迁移即可
            warn("读取 " + file.getName() + " 失败，跳过文案迁移: " + ex.getMessage());
            return null;
        }
    }

    // ---------------- 玩家语言 ----------------

    /** 语言代码；非玩家（控制台 / 命令方块）一律用服务器默认语言。 */
    public String code(CommandSender sender) {
        if (sender instanceof Player player) {
            return playerCode(player);
        }
        return catalog.defaultCode();
    }

    /** 玩家语言：手动选择 > 档案里存的（自动模式可随客户端语言更新）> 服务器默认。 */
    public String playerCode(Player player) {
        UUID id = player.getUniqueId();
        String cached = session.get(id);
        flushPending(player);
        if (cached != null) {
            return cached;
        }
        Profile profile = plugin.profiles().getIfLoaded(id);
        if (profile != null && profile.isHydrated()) {
            String saved = profile.setting(SETTING_KEY, null);
            if (isManual(profile)) {
                // 手动设过：只认玩家自己的选择，客户端语言怎么变都不覆盖
                String resolved = catalog.resolveToken(saved);
                String effective = resolved == null ? catalog.defaultCode() : resolved;
                session.put(id, effective);
                return effective;
            }
            String detected = plugin.settings().languageAutoDetect() ? detect(player) : catalog.defaultCode();
            if (!detected.equals(saved)) {
                profile.setSetting(SETTING_KEY, detected);
                plugin.profiles().saveAsync(profile);
            }
            session.put(id, detected);
            return detected;
        }
        return catalog.defaultCode();
    }

    /**
     * 切换玩家语言并持久化。
     *
     * <p>手动切换会打上 {@link #MODE_MANUAL} 标记：之后无论客户端语言怎么变、
     * 无论重启多少次，玩家看到的都是他自己设的这门语言。</p>
     *
     * @param token 语言代码 / 文件名 / 别名
     * @return 规范代码；输入不合法返回 null（调用方负责给可用列表）
     */
    public String set(Player player, String token) {
        String code = catalog.resolveToken(token);
        if (code == null) {
            return null;
        }
        UUID id = player.getUniqueId();
        session.put(id, code);
        Profile profile = plugin.profiles().getIfLoaded(id);
        if (profile != null && profile.isHydrated()) {
            profile.setSetting(SETTING_KEY, code);
            profile.setSetting(SETTING_MODE_KEY, MODE_MANUAL);
            plugin.profiles().saveAsync(profile);
        } else {
            // 数据还在异步载入：先记住，载入完成后补写，避免这条选择被覆盖掉
            pendingSave.put(id, new Choice(code, true));
        }
        return code;
    }

    /** 档案里是否标记为「玩家手动设过」。 */
    public boolean isManual(Profile profile) {
        return profile != null && MODE_MANUAL.equals(profile.setting(SETTING_MODE_KEY, null));
    }

    private void flushPending(Player player) {
        UUID id = player.getUniqueId();
        Choice pending = pendingSave.get(id);
        if (pending == null) {
            return;
        }
        Profile profile = plugin.profiles().getIfLoaded(id);
        if (profile != null && profile.isHydrated()) {
            profile.setSetting(SETTING_KEY, pending.code());
            profile.setSetting(SETTING_MODE_KEY, pending.manual() ? MODE_MANUAL : MODE_AUTO);
            plugin.profiles().saveAsync(profile);
            pendingSave.remove(id, pending);
        }
    }

    /**
     * 只读的语言判定：不写档案、不触发检测。
     *
     * <p>给异步路径用（聊天渲染是 AsyncChatEvent 的渲染器，那里不该落库）。
     * 没读到玩家选择就用服务器默认语言。</p>
     */
    public String readOnlyCode(Player player) {
        UUID id = player.getUniqueId();
        String cached = session.get(id);
        if (cached != null) {
            return cached;
        }
        Profile profile = plugin.profiles().getIfLoaded(id);
        if (profile != null && profile.isHydrated()) {
            String resolved = catalog.resolveToken(profile.setting(SETTING_KEY, null));
            if (resolved != null) {
                return resolved;
            }
        }
        return catalog.defaultCode();
    }

    /** 按客户端 locale 选语言；匹配不到落到服务器默认。 */
    public String detect(Player player) {
        String tag = clientTag(player);
        String matched = ClientLocale.match(catalog, tag);
        return matched == null ? catalog.defaultCode() : matched;
    }

    /**
     * 客户端语言标签。
     *
     * <p>用 Paper 的 {@code Player#locale()}（Adventure Audience 接口，1.21 上是
     * {@link java.util.Locale}）；个别端/版本上它可能不可用，再用 {@code Player#getLocale()}
     * 的 {@code zh_cn} 字符串兜一层。两者都拿不到就返回空串，等于“匹配不到 → 默认语言”。</p>
     */
    public String clientTag(Player player) {
        try {
            Locale locale = player.locale();
            if (locale != null && !locale.toString().isEmpty()) {
                return locale.toString();
            }
        } catch (Throwable ignored) {
            // 老端没有 locale()：走下面的字符串接口
        }
        try {
            String legacy = player.getLocale();
            return legacy == null ? "" : legacy;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 进服时确定语言。
     *
     * <p>档案是异步读的，所以 5 tick 后再看；还没载入就每 tick 重试到 10 秒为止。
     * 档案里已经标记为「玩家手动设过」就什么都不做——玩家换客户端语言
     * 不会把他手动设的语言冲掉。没手动设过的按客户端 locale 重新选一次，
     * 这样玩家在客户端里换了语言，下次进服就跟着变（这正是「自动切换」）。</p>
     */
    public void onJoin(Player player) {
        scheduleEnsure(player, 5L, 10);
    }

    private void scheduleEnsure(Player player, long delayTicks, int attemptsLeft) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            Profile profile = plugin.profiles().get(player);
            if (!profile.isHydrated()) {
                // 读库可能需要几百毫秒；重试 10 次（约 10 秒）仍失败就这一局先用默认语言，
                // 不无限重试——库挂了的时候这个任务不能变成每人的常驻定时器
                if (attemptsLeft > 0) {
                    scheduleEnsure(player, 20L, attemptsLeft - 1);
                }
                return;
            }
            if (isManual(profile)) {
                // 手动设过：玩家的选择优先，客户端语言再变也不动
                String resolved = catalog.resolveToken(profile.setting(SETTING_KEY, null));
                session.put(player.getUniqueId(), resolved == null ? catalog.defaultCode() : resolved);
                return;
            }
            if (!plugin.settings().languageAutoDetect()) {
                session.put(player.getUniqueId(), catalog.defaultCode());
                return;
            }
            String detected = detect(player);
            String previous = profile.setting(SETTING_KEY, null);
            session.put(player.getUniqueId(), detected);
            if (detected.equals(previous)) {
                return;
            }
            profile.setSetting(SETTING_KEY, detected);
            plugin.profiles().saveAsync(profile);
            plugin.messages().sendRaw(player, "lang.notice.auto-detected",
                    "lang", catalog.file(detected) == null ? detected : catalog.file(detected).name());
        }, delayTicks);
    }

    /** 下线清会话缓存（档案里已经有持久化的值，不需要保留）。 */
    public void forget(UUID id) {
        session.remove(id);
        pendingSave.remove(id);
    }

    /** {@code /lb lang list} 的数据：语言代码 + 展示名（附「服务器默认」标记）。 */
    public List<String> describeFor(CommandSender sender) {
        List<String> lines = new ArrayList<>();
        String lang = code(sender);
        for (String code : catalog.codes()) {
            LangFile file = catalog.file(code);
            String name = file == null ? code : file.name();
            boolean isDefault = code.equalsIgnoreCase(catalog.defaultCode());
            String line = com.litebrawl.util.Msg.replace(
                    catalog.text(lang, "cmd.lang.list-line"), "code", code, "name", name);
            if (isDefault) {
                line = line + " " + catalog.text(lang, "cmd.lang.list-default");
            }
            lines.add(line);
        }
        if (lines.isEmpty()) {
            lines.add(catalog.defaultCode());
        }
        return lines;
    }

    /** “服务器默认”这几个字的本地化版本（列表里用）。 */
    public String defaultLabel() {
        return catalog.text(catalog.defaultCode(), "lang.server-default");
    }

    /** 当前语言代码 + 展示名，供 /lb lang 的“当前”一行使用。 */
    public String describeCurrent(CommandSender sender) {
        String current = code(sender);
        LangFile file = catalog.file(current);
        return current + (file == null ? "" : " (" + file.name() + ")");
    }

    public String defaultCode() {
        return catalog.defaultCode();
    }

    private void warn(String message) {
        plugin.getLogger().warning("[i18n] " + message);
    }
}
