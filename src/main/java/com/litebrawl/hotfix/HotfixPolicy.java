package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.configuration.file.FileConfiguration;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 热更新的安全档位与各类白名单。
 *
 * <p>读一次配置就固化成一个不可变快照：档位、开关、规则键策略、动作白名单、公钥集合
 * 全部在这里定下来，后面 {@link HotfixLoader} / {@link HotfixActionRunner} / {@link HotfixVerifier}
 * 只读不写。服主改配置后要重新生成策略才生效（接线那轮由 {@code /lb reload} 负责重建）。</p>
 *
 * <p>三档的区别（设计文档 §4）：</p>
 * <ul>
 *   <li>{@code strict}：只允许声明式补丁，必须签名，禁止任何代码模块与 {@code console:} 动作；</li>
 *   <li>{@code balanced}：允许带签名的代码补丁，{@code console:} 只走 5 条命令白名单，
 *       {@code cmd-as:} 默认关；</li>
 *   <li>{@code permissive}：不要求签名，允许代码模块与任意 {@code console:} / {@code cmd-as:}（≈ 原版行为）。</li>
 * </ul>
 *
 * <p>档位是运行时配置项（{@code hotfix.level}），服主改配置即可切换，不用发新 jar。</p>
 */
public final class HotfixPolicy {

    /** 安全档位。 */
    public enum Level {
        STRICT,
        BALANCED,
        PERMISSIVE;

        /** 解析配置里的档位名；无法识别时返回 null（调用方落到 balanced 并告警）。 */
        static Level parse(String raw) {
            if (raw == null) {
                return null;
            }
            String key = raw.trim().toLowerCase(Locale.ROOT);
            for (Level level : values()) {
                if (level.name().toLowerCase(Locale.ROOT).equals(key)) {
                    return level;
                }
            }
            return null;
        }
    }

    /** 规则覆盖键的判定结果。 */
    public enum RuleVerdict {
        /** 允许。 */
        ALLOWED,
        /** 允许，但会打一条 WARNING（改了立刻影响对局）。 */
        WARN,
        /** 永远禁止：命中即拒绝整个补丁。 */
        DENY
    }

    /** 一条可信公钥：Ed25519 公钥 + 指纹。 */
    public static final class TrustedKey {
        private final PublicKey key;
        private final String fingerprint;

        TrustedKey(PublicKey key, String fingerprint) {
            this.key = key;
            this.fingerprint = fingerprint;
        }

        public PublicKey key() {
            return key;
        }

        /** 指纹：公钥原始 32 字节的 SHA-256 前 8 字节，形如 {@code ed25519:a1b2c3d4e5f60718}。 */
        public String fingerprint() {
            return fingerprint;
        }
    }

    /** {@code console:} 白名单条目的参数形态。 */
    private enum ArgKind {
        /** 任意文本（{@code say}）。 */
        ANY,
        /** 必须是给定集合里的一个值。 */
        ONE_OF,
        /** gamerule 专用形态：规则名 + true/false/数值。 */
        GAMERULE
    }

    /** 一条 {@code console:} 白名单条目。 */
    private static final class ConsoleSpec {
        private final String[] words;
        private final ArgKind kind;
        private final Set<String> values;

        ConsoleSpec(String[] words, ArgKind kind, Set<String> values) {
            this.words = words;
            this.kind = kind;
            this.values = values;
        }

        /** 白名单条目在配置里的写法（用于和 hotfix.console-commands 比对）。 */
        String configName() {
            return String.join(" ", words);
        }

        boolean wordsMatch(String[] tokens) {
            if (tokens.length < words.length) {
                return false;
            }
            for (int i = 0; i < words.length; i++) {
                if (!words[i].equalsIgnoreCase(tokens[i])) {
                    return false;
                }
            }
            return true;
        }

        boolean argsOk(List<String> args) {
            switch (kind) {
                case ANY:
                    // say 的后面全是广播文本，随便写
                    return true;
                case ONE_OF:
                    return args.size() == 1 && values.contains(args.get(0).toLowerCase(Locale.ROOT));
                case GAMERULE:
                    return args.size() == 2
                            && GAMERULE_NAMES.contains(args.get(0).toLowerCase(Locale.ROOT))
                            && isRuleValue(args.get(1));
                default:
                    return false;
            }
        }

        private static boolean isRuleValue(String raw) {
            String value = raw.trim().toLowerCase(Locale.ROOT);
            if (value.equals("true") || value.equals("false")) {
                return true;
            }
            try {
                Double.parseDouble(value);
                return true;
            } catch (NumberFormatException ex) {
                return false;
            }
        }
    }

    /** gamerule 允许改的规则名（设计文档 §3.3）。 */
    private static final Set<String> GAMERULE_NAMES = Set.of(
            "dodaylightcycle", "doweathercycle", "dofiretick", "mobgriefing", "domobspawning",
            "naturalregeneration", "keepinventory", "showdeathmessages", "doimmediaterespawn",
            "announceadvancements", "dotiledrops", "domobloot");

    /**
     * 内置的 {@code console:} 白名单全集。
     *
     * <p>设计文档要求「全部档位不超过这个集合」——所以 {@code hotfix.console-commands}
     * 只能把它改窄，不能加新命令。加进来的陌生命令会被忽略并告警。</p>
     */
    private static final List<ConsoleSpec> CONSOLE_SPECS = List.of(
            new ConsoleSpec(new String[]{"say"}, ArgKind.ANY, Set.of()),
            new ConsoleSpec(new String[]{"time", "set"}, ArgKind.ONE_OF, Set.of("day", "night", "noon", "midnight")),
            new ConsoleSpec(new String[]{"weather"}, ArgKind.ONE_OF, Set.of("clear", "rain", "thunder")),
            new ConsoleSpec(new String[]{"difficulty"}, ArgKind.ONE_OF, Set.of("peaceful", "easy", "normal", "hard")),
            new ConsoleSpec(new String[]{"gamerule"}, ArgKind.GAMERULE, Set.of()));

    /**
     * {@code cmd-as:} 允许的子命令（设计文档 §3.3）。
     *
     * <p>只认这 8 条，且<b>不允许带额外参数</b>：{@code /lb coins give <玩家> <数量> 这类改玩家资产的写法
     * 与 {@code /lb boost start ...} 这类改倍率的写法都被挡在外面。</p>
     */
    private static final List<String> PLAYER_COMMANDS = List.of(
            "lb reload", "lb status", "lb boost", "lb coins", "lb exp", "lb backup",
            "maps list", "maps select");

    private static final List<String> DEFAULT_DENY_PREFIXES =
            List.of("web.", "storage.", "hotfix.", "backup.", "proxy.");
    private static final List<String> DEFAULT_WARN_PREFIXES =
            List.of("protection.", "combat.", "world.", "bots.", "language.", "anti-farm.");

    private static final int DEFAULT_MAX_PATCH_BYTES = 16 * 1024 * 1024;
    private static final int DEFAULT_MAX_CLASS_FILES = 200;
    private static final long DEFAULT_MAX_CLASS_BYTES = 8L * 1024L * 1024L;

    /** 老版本用过的键名（1.0.x / 1.1.0 之前）。新版本不读它，只用来告警。 */
    public static final String LEGACY_AUTO_LOAD_KEY = "hotfix.auto-load";
    /** 新版本的键名。 */
    public static final String LOAD_ON_START_KEY = "hotfix.load-on-start";

    private final Level level;
    private final boolean enabled;
    private final boolean loadOnStart;
    private final boolean allowCodePatches;
    private final boolean allowPlayerCommands;
    private final List<ConsoleSpec> consoleSpecs;
    private final List<String> denyPrefixes;
    private final List<String> warnPrefixes;
    private final List<TrustedKey> trustedKeys;
    private final int maxPatchBytes;
    private final int maxClassFiles;
    private final long maxClassBytes;
    private final Path publicKeyFile;
    private final boolean legacyAutoLoadPresent;
    private final List<String> warnings;

    private HotfixPolicy(Level level,
                          boolean enabled,
                          boolean loadOnStart,
                          boolean allowCodePatches,
                          boolean allowPlayerCommands,
                          List<ConsoleSpec> consoleSpecs,
                          List<String> denyPrefixes,
                          List<String> warnPrefixes,
                          List<TrustedKey> trustedKeys,
                          int maxPatchBytes,
                          int maxClassFiles,
                          long maxClassBytes,
                          Path publicKeyFile,
                          boolean legacyAutoLoadPresent,
                          List<String> warnings) {
        this.level = level;
        this.enabled = enabled;
        this.loadOnStart = loadOnStart;
        this.allowCodePatches = allowCodePatches;
        this.allowPlayerCommands = allowPlayerCommands;
        this.consoleSpecs = List.copyOf(consoleSpecs);
        this.denyPrefixes = List.copyOf(denyPrefixes);
        this.warnPrefixes = List.copyOf(warnPrefixes);
        this.trustedKeys = List.copyOf(trustedKeys);
        this.maxPatchBytes = maxPatchBytes;
        this.maxClassFiles = maxClassFiles;
        this.maxClassBytes = maxClassBytes;
        this.publicKeyFile = publicKeyFile;
        this.legacyAutoLoadPresent = legacyAutoLoadPresent;
        this.warnings = List.copyOf(warnings);
    }

    /** 从插件读配置（生产路径）。 */
    public static HotfixPolicy from(LiteBrawlPlugin plugin) {
        return from(plugin.getConfig(), plugin.getDataFolder().toPath());
    }

    /**
     * 从配置读出一个策略快照（可直接在测试里用）。
     *
     * @param config    插件配置（内存里的那份即可）
     * @param dataFolder 插件数据目录，公钥文件从这里找
     */
    public static HotfixPolicy from(FileConfiguration config, Path dataFolder) {
        List<String> warnings = new ArrayList<>();

        // 档位：缺失或非法都落到 balanced，但非法要告警
        Level level = Level.BALANCED;
        Object rawLevel = config.get("hotfix.level");
        if (rawLevel != null) {
            Level parsed = Level.parse(String.valueOf(rawLevel));
            if (parsed == null) {
                warnings.add("hotfix.level 的值 \"" + rawLevel + "\" 无法识别，已按 balanced 处理"
                        + "（可选：strict / balanced / permissive）");
            } else {
                level = parsed;
            }
        }

        boolean enabled = config.getBoolean("hotfix.enabled", false);
        // 新键是 load-on-start：老配置里的 auto-load 一律不读（否则升级后自动加载会被意外打开）
        boolean loadOnStart = config.getBoolean(LOAD_ON_START_KEY, false);
        boolean legacyAutoLoad = config.contains(LEGACY_AUTO_LOAD_KEY);

        boolean allowCodePatches = config.getBoolean("hotfix.allow-code-patches", true);
        if (level == Level.STRICT) {
            allowCodePatches = false;
        } else if (level == Level.PERMISSIVE) {
            allowCodePatches = true;
        }

        boolean allowPlayerCommands = config.getBoolean("hotfix.allow-player-commands", false);
        if (level == Level.STRICT) {
            allowPlayerCommands = false;
        } else if (level == Level.PERMISSIVE) {
            allowPlayerCommands = true;
        }

        List<ConsoleSpec> specs = resolveConsoleSpecs(config, level, warnings);

        List<String> deny = normalizePrefixes(config.getStringList("hotfix.rule-deny-prefixes"));
        if (deny.isEmpty()) {
            deny = DEFAULT_DENY_PREFIXES;
        }
        List<String> warn = normalizePrefixes(config.getStringList("hotfix.rule-warn-prefixes"));
        if (warn.isEmpty()) {
            warn = DEFAULT_WARN_PREFIXES;
        }

        int maxPatchBytes = config.getInt("hotfix.max-patch-bytes", DEFAULT_MAX_PATCH_BYTES);
        if (maxPatchBytes <= 0) {
            maxPatchBytes = DEFAULT_MAX_PATCH_BYTES;
        }
        int maxClassFiles = config.getInt("hotfix.max-class-files", DEFAULT_MAX_CLASS_FILES);
        if (maxClassFiles <= 0) {
            maxClassFiles = DEFAULT_MAX_CLASS_FILES;
        }
        long maxClassBytes = config.getLong("hotfix.max-class-bytes", DEFAULT_MAX_CLASS_BYTES);
        if (maxClassBytes <= 0) {
            maxClassBytes = DEFAULT_MAX_CLASS_BYTES;
        }

        String keyFileName = config.getString("hotfix.public-key-file", "hotfix-keys.txt");
        Path keyFile = dataFolder == null ? null : resolveKeyFile(dataFolder, keyFileName, warnings);
        List<TrustedKey> keys = keyFile == null
                ? List.of()
                : loadTrustedKeys(keyFile, warnings);

        return new HotfixPolicy(level, enabled, loadOnStart, allowCodePatches, allowPlayerCommands,
                specs, deny, warn, keys, maxPatchBytes, maxClassFiles, maxClassBytes, keyFile,
                legacyAutoLoad, warnings);
    }

    /**
     * 解析 {@code hotfix.console-commands}：只能在内置全集里删，不能加。
     *
     * <p>strict / permissive 档直接用全集或不启用，这里返回的集合只对 balanced 有意义。</p>
     */
    private static List<ConsoleSpec> resolveConsoleSpecs(FileConfiguration config, Level level,
                                                         List<String> warnings) {
        if (level == Level.PERMISSIVE) {
            return CONSOLE_SPECS;
        }
        List<String> configured = config.getStringList("hotfix.console-commands");
        if (configured.isEmpty()) {
            return CONSOLE_SPECS;
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (String raw : configured) {
            if (raw == null) {
                continue;
            }
            wanted.add(raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "));
        }
        List<ConsoleSpec> kept = new ArrayList<>();
        for (ConsoleSpec spec : CONSOLE_SPECS) {
            if (wanted.contains(spec.configName().toLowerCase(Locale.ROOT))) {
                kept.add(spec);
            }
        }
        for (String name : wanted) {
            boolean known = CONSOLE_SPECS.stream()
                    .anyMatch(spec -> spec.configName().toLowerCase(Locale.ROOT).equals(name));
            if (!known) {
                warnings.add("hotfix.console-commands 里的 \"" + name + "\" 不在内置白名单内，已忽略"
                        + "（console 动作只能收窄，不能放宽）");
            }
        }
        return kept;
    }

    private static List<String> normalizePrefixes(List<String> raw) {
        List<String> out = new ArrayList<>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            String prefix = item.trim().toLowerCase(Locale.ROOT);
            if (!prefix.isEmpty()) {
                out.add(prefix);
            }
        }
        return out;
    }

    /**
     * 定位公钥文件。
     *
     * <p>只接受<b>数据目录下的裸文件名</b>：带路径分隔符 / 盘符 / {@code ..} 的一律拒绝。
     * 公钥文件本身不在网页面板的可编辑白名单里，路径也不该由网页能改的配置决定。</p>
     */
    private static Path resolveKeyFile(Path dataFolder, String name, List<String> warnings) {
        String fileName = name == null ? "" : name.trim();
        if (fileName.isEmpty()) {
            fileName = "hotfix-keys.txt";
        }
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains(":")
                || fileName.contains("..")) {
            warnings.add("hotfix.public-key-file 只能是数据目录下的文件名，\"" + fileName + "\" 已忽略");
            return null;
        }
        Path candidate = dataFolder.resolve(fileName).normalize();
        if (!candidate.getParent().equals(dataFolder.normalize())) {
            warnings.add("hotfix.public-key-file 指向了数据目录之外，已忽略: " + fileName);
            return null;
        }
        return candidate;
    }

    /** 读公钥文件；非法的一行只忽略这一行并告警，不影响其它公钥。 */
    private static List<TrustedKey> loadTrustedKeys(Path keyFile, List<String> warnings) {
        List<TrustedKey> keys = new ArrayList<>();
        if (!Files.isRegularFile(keyFile)) {
            return keys;
        }
        String text;
        try {
            text = Files.readString(keyFile, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            warnings.add("公钥文件读取失败（" + keyFile.getFileName() + "）：" + ex.getMessage());
            return keys;
        }
        int line = 0;
        for (String candidate : extractKeyBlobs(text)) {
            line++;
            try {
                PublicKey key = decodePublicKey(candidate);
                keys.add(new TrustedKey(key, fingerprintOf(key)));
            } catch (Exception ex) {
                warnings.add("公钥文件 " + keyFile.getFileName() + " 里的第 " + line
                        + " 条不是合法的 Ed25519 公钥，已忽略（" + ex.getClass().getSimpleName() + "）");
            }
        }
        return keys;
    }

    /**
     * 从公钥文件里切出 base64 块。
     *
     * <p>两种写法都支持：一行一个 base64（默认），或者 openssl 那种带 PEM 头尾的多行块。</p>
     */
    private static List<String> extractKeyBlobs(String text) {
        List<String> blobs = new ArrayList<>();
        if (text.contains("-----BEGIN")) {
            Matcher matcher = Pattern.compile(
                    "-----BEGIN[^-]*-----(.*?)-----END[^-]*-----", Pattern.DOTALL).matcher(text);
            while (matcher.find()) {
                String body = matcher.group(1).replaceAll("\\s", "");
                if (!body.isEmpty()) {
                    blobs.add(body);
                }
            }
            return blobs;
        }
        for (String line : text.split("\\R")) {
            String body = line.replaceAll("\\s", "");
            if (!body.isEmpty()) {
                blobs.add(body);
            }
        }
        return blobs;
    }

    /** 解一段 base64 的 X.509 SubjectPublicKeyInfo。 */
    public static PublicKey decodePublicKey(String base64) throws Exception {
        byte[] der = Base64.getDecoder().decode(base64.trim());
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
    }

    /**
     * 指纹：Ed25519 公钥原始 32 字节的 SHA-256 前 8 字节，形如 {@code ed25519:a1b2c3d4e5f60718}。
     *
     * <p>实现在 {@link HotfixVerifier}（签名工具共用同一个，保证两边打印的指纹一致）。</p>
     */
    public static String fingerprintOf(PublicKey key) {
        return HotfixVerifier.fingerprintOf(key);
    }

    // ---------------- 只读访问器 ----------------

    /** 复制一份策略并改掉 class 文件数量上限（测试与将来的接线用；策略本身不可变）。 */
    public HotfixPolicy withMaxClassFiles(int maxClassFiles) {
        return new HotfixPolicy(level, enabled, loadOnStart, allowCodePatches, allowPlayerCommands,
                consoleSpecs, denyPrefixes, warnPrefixes, trustedKeys, maxPatchBytes, maxClassFiles,
                maxClassBytes, publicKeyFile, legacyAutoLoadPresent, warnings);
    }

    /** 复制一份策略并改掉 class 文件体积上限。 */
    public HotfixPolicy withMaxClassBytes(long maxClassBytes) {
        return new HotfixPolicy(level, enabled, loadOnStart, allowCodePatches, allowPlayerCommands,
                consoleSpecs, denyPrefixes, warnPrefixes, trustedKeys, maxPatchBytes, maxClassFiles,
                maxClassBytes, publicKeyFile, legacyAutoLoadPresent, warnings);
    }

    /** 复制一份策略并改掉补丁包体积上限。 */
    public HotfixPolicy withMaxPatchBytes(int maxPatchBytes) {
        return new HotfixPolicy(level, enabled, loadOnStart, allowCodePatches, allowPlayerCommands,
                consoleSpecs, denyPrefixes, warnPrefixes, trustedKeys, maxPatchBytes, maxClassFiles,
                maxClassBytes, publicKeyFile, legacyAutoLoadPresent, warnings);
    }

    public Level level() {
        return level;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean loadOnStart() {
        return loadOnStart;
    }

    /** 是否必须验签：strict / balanced 必填，permissive 不验。 */
    public boolean requireSignature() {
        return level != Level.PERMISSIVE;
    }

    public boolean allowCodePatches() {
        return allowCodePatches;
    }

    public boolean allowPlayerCommands() {
        return allowPlayerCommands;
    }

    /** 可信公钥。 */
    public List<TrustedKey> publicKeys() {
        return trustedKeys;
    }

    /** 可信公钥指纹。 */
    public List<String> trustedKeyIds() {
        List<String> out = new ArrayList<>(trustedKeys.size());
        for (TrustedKey key : trustedKeys) {
            out.add(key.fingerprint());
        }
        return out;
    }

    public Path publicKeyFile() {
        return publicKeyFile;
    }

    public int maxPatchBytes() {
        return maxPatchBytes;
    }

    public int maxClassFiles() {
        return maxClassFiles;
    }

    public long maxClassBytes() {
        return maxClassBytes;
    }

    /** 永远禁止被补丁覆盖的键前缀。 */
    public List<String> denyPrefixes() {
        return denyPrefixes;
    }

    /** 允许但会打 WARNING 的键前缀。 */
    public List<String> warnPrefixes() {
        return warnPrefixes;
    }

    /** 读配置过程中攒下的告警（由加载器统一打进日志）。 */
    public List<String> warnings() {
        return warnings;
    }

    /** 老配置里是否还留着 {@code hotfix.auto-load}。 */
    public boolean legacyAutoLoadPresent() {
        return legacyAutoLoadPresent;
    }

    /** 老键的告警文案；没有老键时返回 null。 */
    public String legacyAutoLoadWarning() {
        if (!legacyAutoLoadPresent) {
            return null;
        }
        return "检测到旧版 " + LEGACY_AUTO_LOAD_KEY + " 键，已忽略（本版本用 " + LOAD_ON_START_KEY
                + "，默认关闭）；如需自动加载请手动改名并确认公钥已配置";
    }

    /** 当前生效的 console 白名单（展示用）。 */
    public List<String> consoleWhitelist() {
        List<String> out = new ArrayList<>();
        for (ConsoleSpec spec : consoleSpecs) {
            out.add(spec.configName());
        }
        return out;
    }

    // ---------------- 判定 ----------------

    /**
     * 规则覆盖键的判定：命中禁止前缀 → DENY（整包拒绝）；命中高影响前缀 → WARN；其余 ALLOWED。
     *
     * <p>逐个键判，不是整包判。前缀比较忽略大小写（多拒一点比漏拒安全）。</p>
     */
    public RuleVerdict classifyRuleKey(String path) {
        if (path == null || path.isBlank()) {
            return RuleVerdict.DENY;
        }
        String key = path.trim().toLowerCase(Locale.ROOT);
        for (String prefix : denyPrefixes) {
            if (key.startsWith(prefix)) {
                return RuleVerdict.DENY;
            }
        }
        for (String prefix : warnPrefixes) {
            if (key.startsWith(prefix)) {
                return RuleVerdict.WARN;
            }
        }
        return RuleVerdict.ALLOWED;
    }

    /**
     * {@code console:} 动作的命令白名单判定。
     *
     * <p>strict 一律禁止；permissive 全开（原版行为）；balanced 走内置的 5 条白名单并校验参数形态。</p>
     */
    public boolean consoleAllowed(String commandLine) {
        if (level == Level.PERMISSIVE) {
            return true;
        }
        if (level == Level.STRICT) {
            return false;
        }
        if (commandLine == null || commandLine.isBlank()) {
            return false;
        }
        String[] tokens = commandLine.trim().split("\\s+");
        for (ConsoleSpec spec : consoleSpecs) {
            if (!spec.wordsMatch(tokens)) {
                continue;
            }
            List<String> args = new ArrayList<>(Arrays.asList(tokens).subList(spec.words.length, tokens.length));
            if (spec.argsOk(args)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code cmd-as:} 动作的命令白名单判定。
     *
     * <p>strict 一律禁止；permissive 全开；balanced 需要服主显式打开开关，且命令必须命中
     * LiteBrawl 自己的白名单子命令（且不带额外参数）。</p>
     */
    public boolean playerCommandAllowed(String command) {
        if (level == Level.PERMISSIVE) {
            return true;
        }
        if (level == Level.STRICT) {
            return false;
        }
        if (!allowPlayerCommands) {
            return false;
        }
        if (command == null || command.isBlank()) {
            return false;
        }
        String normalized = command.trim();
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        String[] tokens = normalized.split("\\s+");
        if (tokens.length != 2) {
            // 白名单里的命令一律不带额外参数（挡掉 lb coins give <玩家> <数量> 这类改资产的写法）
            return false;
        }
        String candidate = (tokens[0] + " " + tokens[1]).toLowerCase(Locale.ROOT);
        return PLAYER_COMMANDS.contains(candidate);
    }

    /** {@code cmd-as:} 白名单的命令列表（展示用）。 */
    public List<String> playerCommandWhitelist() {
        return Collections.unmodifiableList(PLAYER_COMMANDS);
    }

    /**
     * 当前的策略摘要，给 {@code /lb hotfix policy} 用（让服主能一眼看清自己放开了什么）。
     */
    public List<String> describe() {
        List<String> lines = new ArrayList<>();
        lines.add("<gray>档位：</gray><white>" + level.name().toLowerCase(Locale.ROOT) + "</white>");
        lines.add("<gray>总开关 hotfix.enabled：</gray><white>" + enabled + "</white>");
        lines.add("<gray>启动自动加载 hotfix.load-on-start：</gray><white>" + loadOnStart + "</white>");
        lines.add("<gray>要求签名：</gray><white>" + requireSignature() + "</white>");
        lines.add("<gray>允许代码补丁：</gray><white>" + allowCodePatches + "</white>");
        lines.add("<gray>允许 cmd-as：</gray><white>" + allowPlayerCommands + "</white>");
        lines.add("<gray>console 白名单：</gray><white>"
                + (consoleWhitelist().isEmpty() ? "（无）" : String.join("、", consoleWhitelist())) + "</white>");
        lines.add("<gray>cmd-as 白名单：</gray><white>"
                + (allowPlayerCommands ? String.join("、", playerCommandWhitelist()) : "（未开启）") + "</white>");
        lines.add("<gray>永远禁改的键前缀：</gray><white>" + String.join("、", denyPrefixes) + "</white>");
        lines.add("<gray>高影响键前缀（会告警）：</gray><white>" + String.join("、", warnPrefixes) + "</white>");
        lines.add("<gray>体积上限：包 </gray><white>" + maxPatchBytes + "</white><gray> 字节 / class </gray>"
                + "<white>" + maxClassFiles + "</white><gray> 个 / </gray><white>" + maxClassBytes
                + "</white><gray> 字节</gray>");
        lines.add("<gray>可信公钥：</gray><white>"
                + (trustedKeyIds().isEmpty() ? "（没有 —— 本档位下所有补丁都会被拒）"
                : String.join("、", trustedKeyIds())) + "</white>");
        if (requireSignature() && trustedKeyIds().isEmpty()) {
            lines.add("<red>热更新已启用但没有配置任何公钥，热更新不可用</red>");
        }
        lines.add("<yellow>加载热更新 ≈ 给服务器装插件：能改数值、能跑白名单命令、带签名的包还能执行代码</yellow>");
        return lines;
    }
}
