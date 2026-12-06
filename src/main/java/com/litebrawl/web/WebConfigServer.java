package com.litebrawl.web;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.board.BoardType;
import com.litebrawl.data.Period;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.Msg;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 内置网页管理后台。
 *
 * <p>路由：</p>
 * <ul>
 *   <li>{@code GET /} 管理页面</li>
 *   <li>{@code GET /api/state} 运行状态（JSON）</li>
 *   <li>{@code GET /api/config-flat} 配置的扁平键值（JSON，只含标量）</li>
 *   <li>{@code POST /api/set} 表单提交（x-www-form-urlencoded，key=配置路径）</li>
 *   <li>{@code GET/POST /api/config} 原始 YAML 读写（高级）</li>
 *   <li>{@code POST /api/action?name=xxx} 动作：reload / backup / map_next / boost_stop / scan</li>
 * </ul>
 *
 * <p>所有 {@code /api/*} 都要 token；默认只绑定 127.0.0.1。</p>
 */
public final class WebConfigServer {

    private final LiteBrawlPlugin plugin;
    private HttpServer server;
    /** 请求线程池：stop() 里要关掉，否则 reload 会一轮一轮累积 daemon 线程（V6）。 */
    private java.util.concurrent.ExecutorService executor;
    /** token 为空时的告警限频：最近一次打日志的时间。 */
    private volatile long lastEmptyTokenWarn;
    private static final long EMPTY_TOKEN_WARN_INTERVAL_MS = 60_000L;

    public WebConfigServer(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!plugin.settings().webEnabled()) {
            return;
        }
        String bind = plugin.settings().webBind();
        int port = plugin.settings().webPort();
        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        } catch (IOException ex) {
            plugin.getLogger().warning("网页管理启动失败（端口 " + port + "）: " + ex.getMessage());
            return;
        }
        server.createContext("/", this::handleIndex);
        server.createContext("/api/state", this::handleState);
        server.createContext("/api/config-flat", this::handleConfigFlat);
        server.createContext("/api/set", this::handleSet);
        server.createContext("/api/config", this::handleConfig);
        server.createContext("/api/save", this::handleSave);
        server.createContext("/api/reload", this::handleReload);
        server.createContext("/api/action", this::handleAction);
        server.createContext("/api/files", this::handleFiles);
        server.createContext("/api/file", this::handleFile);
        server.createContext("/api/db/top", this::handleDbTop);
        server.createContext("/api/link", this::handleLink);
        server.createContext("/api/me", this::handleMe);
        server.createContext("/api/me/equip", this::handleEquip);
        server.createContext("/api/me/unequip", this::handleUnequip);
        server.createContext("/me", this::handleIndex);
        server.createContext("/api/status", this::handleStatus);
        // setExecutor(null) 会让所有请求排在同一个调度线程上串行处理，
        // 一个慢速连接就能让整个后台无响应；改成固定大小线程池。
        executor = java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
            Thread thread = new Thread(r, "LiteBrawl-Web");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.start();
        plugin.getLogger().info("网页管理已启动: " + baseUrl() + " （token 见 config.yml 的 web.token）");
        // 绑定码 5 分钟、玩家令牌 12 小时，过期后只要没人再访问就永远留在内存里；
        // 每分钟扫一次，避免长服上这两个表只增不减。
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::purgeExpired, 20L * 60, 20L * 60);
    }

    /** 允许网页编辑的配置文件白名单。 */
    private static final List<String> EDITABLE_FILES = List.of(
            "config.yml", "messages.yml", "maps.yml", "boards.yml",
            "boost.yml", "npcs.yml", "快速上手.txt");

    /** 玩家绑定用的临时码：code -> uuid */
    private final Map<String, UUID> linkCodes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> linkExpiry = new java.util.concurrent.ConcurrentHashMap<>();
    /** 绑定码猜错记录：IP -> {窗口起点毫秒, 已试次数} */
    private final Map<String, long[]> linkAttempts = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> linkFailures = new java.util.concurrent.ConcurrentHashMap<>();
    /** 玩家令牌：token -> uuid */
    private final Map<String, UUID> playerTokens = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> playerTokenExpiry = new java.util.concurrent.ConcurrentHashMap<>();

    /** 绑定码：密码学随机生成，5 分钟有效，每 IP 5 分钟最多试 10 次。 */
    private static final java.security.SecureRandom LINK_RANDOM = new java.security.SecureRandom();
    private static final long LINK_TTL_MS = 5 * 60 * 1000L;
    private static final long LINK_WINDOW_MS = 5 * 60 * 1000L;
    private static final int LINK_MAX_TRIES = 10;

    /**
     * 清理过期的绑定码与玩家令牌。
     *
     * <p>这两个表平时只在「被使用」时才删条目，没人用的过期项会一直留着，
     * 长服就是缓慢的内存增长，所以由定时任务每分钟扫一遍。</p>
     */
    public void purgeExpired() {
        long now = System.currentTimeMillis();
        int before = linkCodes.size() + playerTokens.size();
        linkExpiry.entrySet().removeIf(entry -> entry.getValue() < now);
        linkCodes.keySet().removeIf(code -> !linkExpiry.containsKey(code));
        playerTokenExpiry.entrySet().removeIf(entry -> entry.getValue() < now);
        playerTokens.keySet().removeIf(token -> !playerTokenExpiry.containsKey(token));
        int removed = before - (linkCodes.size() + playerTokens.size());
        if (removed > 0) {
            plugin.getLogger().info("清理了 " + removed + " 条过期的网页绑定码/令牌");
        }
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        // 线程池里的 4 个 daemon 线程不关就一直在；reload 时 start/stop 配对才会不累积
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    /** 不含 token 的地址，用于日志打印。 */
    public String baseUrl() {
        return "http://" + plugin.settings().webBind() + ":" + plugin.settings().webPort();
    }

    /** 带 token 的地址，只在自动打开浏览器时用（会进浏览器历史）。 */
    public String url() {
        return baseUrl() + "/?token=" + plugin.settings().webToken();
    }

    // ---------------- 页面 ----------------

    private void handleIndex(HttpExchange exchange) throws IOException {
        try (InputStream in = plugin.getResource("web/index.html")) {
            if (in == null) {
                send(exchange, 500, "text/plain; charset=utf-8", "缺少 web/index.html");
                return;
            }
            send(exchange, 200, "text/html; charset=utf-8",
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    // ---------------- 状态 ----------------

    private void handleState(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        String json = callSync(this::buildStateJson);
        send(exchange, 200, "application/json; charset=utf-8",
                json == null ? "{\"error\":\"state timeout\"}" : json);
    }

    private String buildStateJson() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"version\":").append(q(plugin.getPluginMeta().getVersion()));
        sb.append(",\"storage\":").append(q(plugin.storage().describe()));
        sb.append(",\"online\":").append(Bukkit.getOnlinePlayers().size());
        sb.append(",\"playing\":").append(Bukkit.getOnlinePlayers().stream()
                .filter(plugin.game()::isPlaying).count());
        sb.append(",\"bots\":").append(plugin.bots().count());
        sb.append(",\"tps\":").append(String.format(Locale.ROOT, "%.1f", Bukkit.getTPS()[0]));
        sb.append(",\"activeMap\":").append(q(plugin.maps().activeId() == null ? "" : plugin.maps().activeId()));

        sb.append(",\"maps\":[");
        boolean first = true;
        for (LiteMap map : plugin.maps().all()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{')
                    .append("\"id\":").append(q(map.id())).append(',')
                    .append("\"name\":").append(q(map.displayName())).append(',')
                    .append("\"world\":").append(q(map.worldName())).append(',')
                    .append("\"hasSpawn\":").append(map.hasSpawn()).append(',')
                    .append("\"points\":").append(map.spawnPoints().size()).append(',')
                    .append("\"active\":").append(map.id().equals(plugin.maps().activeId()))
                    .append('}');
        }
        sb.append(']');

        sb.append(",\"boosts\":[");
        first = true;
        for (var entry : plugin.boost().activeBoosts().entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{')
                    .append("\"type\":").append(q(entry.getKey().label())).append(',')
                    .append("\"multiplier\":").append(entry.getValue().multiplier()).append(',')
                    .append("\"remaining\":").append(entry.getValue().remainingSeconds())
                    .append('}');
        }
        sb.append(']');

        // 热更新：hotfixes 保持原来的逗号拼接字符串形态（既有监控脚本在读它），
        // 细节另开 hotfixDetail 数组
        if (plugin.hotfixes() == null) {
            sb.append(",\"hotfixes\":\"\",\"hotfixDetail\":[]");
        } else {
            sb.append(",\"hotfixes\":").append(q(String.join(",", plugin.hotfixes().loadedIds())));
            sb.append(",\"hotfixDetail\":[");
            first = true;
            for (String id : plugin.hotfixes().loadedIds()) {
                com.litebrawl.hotfix.HotfixLoader.PatchInfo info = plugin.hotfixes().detail(id);
                if (info == null) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append('{')
                        .append("\"id\":").append(q(info.id())).append(',')
                        .append("\"description\":").append(q(info.description())).append(',')
                        .append("\"source\":").append(q(info.source())).append(',')
                        .append("\"rules\":").append(info.rules().size()).append(',')
                        .append("\"module\":").append(!info.moduleName().isBlank()).append(',')
                        .append("\"signature\":").append(q(info.fingerprint())).append(',')
                        .append("\"loadedAt\":").append(info.loadedAt())
                        .append('}');
            }
            sb.append(']');
        }

        sb.append(",\"rotation\":{")
                .append("\"mode\":").append(q(plugin.settings().rotationMode())).append(',')
                .append("\"remaining\":").append(plugin.rotation().remainingSeconds()).append(',')
                .append("\"votes\":").append(plugin.votes().totalVotes())
                .append('}');
        sb.append('}');
        return sb.toString();
    }

    // ---------------- 配置读写 ----------------

    /** 敏感配置项在网页上一律显示成这个；页面把这个值提交回来表示「不要改」。 */
    private static final String SECRET_MASK = "***";

    /** 不该明文回显的键：数据库密码、网页 token、代理密钥等。 */
    private static boolean isSecretKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        // 注意要匹配短名：config.yml 里写的是缩进的 token，而不是 web.token
        return k.contains("password") || k.endsWith("token") || k.contains("secret");
    }

    private void handleConfigFlat(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        String json = callSync(() -> {
            var config = plugin.getConfig();
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (String key : config.getKeys(true)) {
                if (config.isConfigurationSection(key)) {
                    continue;
                }
                Object value = config.get(key);
                if (value == null || value instanceof ConfigurationSection) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(q(key)).append(':');
                if (isSecretKey(key)) {
                    // 密码 / token 只回显掩码，避免截图、录屏、共享屏幕时泄露
                    sb.append(q(SECRET_MASK));
                } else if (value instanceof Number || value instanceof Boolean) {
                    sb.append(value);
                } else if (value instanceof List<?> list) {
                    sb.append('[');
                    for (int i = 0; i < list.size(); i++) {
                        if (i > 0) {
                            sb.append(',');
                        }
                        sb.append(q(String.valueOf(list.get(i))));
                    }
                    sb.append(']');
                } else {
                    sb.append(q(String.valueOf(value)));
                }
            }
            return sb.append('}').toString();
        });
        send(exchange, 200, "application/json; charset=utf-8", json == null ? "{}" : json);
    }

    /** 请求体上限：配置/表单都不该超过 1 MB，超了直接 413，避免被超大请求撑爆内存。 */
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    /** 读请求体总时限 10 秒，超时按失败处理（慢速连接不能一直占线程）。 */
    private static final long BODY_TIMEOUT_NANOS = 10L * 1000L * 1000L * 1000L;

    /**
     * 读取请求体（UTF-8）。
     *
     * <p>按 {@code Content-Length} 精确读满：原来用 {@code available() > 0} 判断流结束，
     * 而它只是「当前可读字节数」，网络停顿 1 秒就会被当成 EOF，把半份 YAML 当成完整正文
     * 写进 config.yml（V4）。现在长度不符一律拒绝，绝不半份落盘。</p>
     *
     * <p><b>没有 {@code Content-Length} 的请求体一律拒绝</b>（N14）：带
     * {@code Transfer-Encoding: chunked} 且不发终止块的连接会永远卡在这里
     * （原来的超时只在两次 read 之间检查，读阻塞时根本轮不到），
     * 4 个 HTTP 线程全被卡住就等于整个面板失联。浏览器 fetch 与表单提交
     * 一定带长度，所以直接拒收没有副作用，顺带关掉了请求走私的那半边。</p>
     *
     * @return 正文；读取失败（超时 / 长度不符 / 超过上限 / 没有声明长度）返回 null，由调用方回 400
     */
    private String readBody(HttpExchange exchange) throws IOException {
        long declared = contentLength(exchange);
        if (!acceptableBodyLength(declared)) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = readExactly(exchange.getRequestBody(), declared, MAX_BODY_BYTES,
                    System.nanoTime() + BODY_TIMEOUT_NANOS);
        } catch (IOException ex) {
            return null;
        }
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 请求体长度是否可以接受（N14）。
     *
     * <p>必须声明 {@code Content-Length}（{@code declared >= 0}）且不超过上限。
     * 没有长度 = chunked（或 HTTP/1.0 的结束式正文），这种正文读不到头就卡死，
     * 4 个 HTTP 线程能被 4 条连接占满，所以一律拒收。</p>
     *
     * @param declared {@link #contentLength(HttpExchange)} 的结果：-1 没声明、-2 非法
     */
    static boolean acceptableBodyLength(long declared) {
        return declared >= 0 && declared <= MAX_BODY_BYTES;
    }

    /** @return 声明的长度；没有这个头返回 -1；值非法返回 -2 */
    private static long contentLength(HttpExchange exchange) {
        String raw = exchange.getRequestHeaders().getFirst("Content-Length");
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value < 0 ? -2 : value;
        } catch (NumberFormatException ex) {
            return -2;
        }
    }

    /**
     * 从流里读正文：声明了长度就必须读满，读不满返回 null（半份正文不交给调用方）。
     *
     * @param declared  {@code Content-Length}；-1 表示没有声明（读到 EOF 为止）
     * @param maxBytes  上限
     * @param deadlineNanos 软超时（{@link System#nanoTime()} 基准），&lt;= 0 表示不限
     */
    static byte[] readExactly(InputStream in, long declared, int maxBytes, long deadlineNanos)
            throws IOException {
        if (declared > maxBytes || declared < -1) {
            return null;
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
                declared > 0 ? (int) Math.min(declared, 8192L) : 8192);
        byte[] buffer = new byte[8192];
        int total = 0;
        while (declared < 0 || total < declared) {
            if (deadlineNanos > 0 && System.nanoTime() > deadlineNanos) {
                return null;
            }
            int want = declared < 0 ? buffer.length : (int) Math.min(buffer.length, declared - total);
            int read = in.read(buffer, 0, want);
            if (read == -1) {
                break;
            }
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        // 声明了长度却读不满（连接中断/被截断）→ 拒绝，不能把半份正文当真
        if (declared >= 0 && total != declared) {
            return null;
        }
        return total == 0 ? new byte[0] : out.toByteArray();
    }

    /** 表单提交：path=value&path2=value2，类型按原配置值推断。 */
    private void handleSet(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        // 与 /api/action、/api/reload、/api/file POST 一致：POST + 拒绝跨站来源（V3）
        if (!requirePost(exchange)) {
            return;
        }
        String body = readBody(exchange);
        if (body == null) {
            send(exchange, 400, "text/plain; charset=utf-8", "请求体不完整、长度不符或超过 1 MB，已拒绝");
            return;
        }
        Map<String, String> values = parseForm(body);
        String result = callSync(() -> {
            int applied = 0;
            int skipped = 0;
            var config = plugin.getConfig();
            for (var entry : values.entrySet()) {
                String path = entry.getKey();
                String raw = entry.getValue();
                if (SECRET_MASK.equals(raw)) {
                    // 页面没改这一项，保持数据库密码 / token 原值，不能被掩码覆盖
                    skipped++;
                    continue;
                }
                Object current = config.get(path);
                try {
                    if (current instanceof Boolean) {
                        config.set(path, Boolean.parseBoolean(raw) || "on".equalsIgnoreCase(raw));
                    } else if (current instanceof Integer) {
                        config.set(path, Integer.parseInt(raw.trim()));
                    } else if (current instanceof Long) {
                        config.set(path, Long.parseLong(raw.trim()));
                    } else if (current instanceof Double) {
                        config.set(path, Double.parseDouble(raw.trim()));
                    } else if (current instanceof List<?>) {
                        List<String> list = new ArrayList<>();
                        for (String item : raw.split("\n")) {
                            if (!item.isBlank()) {
                                list.add(item.trim());
                            }
                        }
                        config.set(path, list);
                    } else {
                        config.set(path, raw);
                    }
                    applied++;
                } catch (NumberFormatException ex) {
                    plugin.getLogger().warning("网页提交的 " + path + " 不是数字: " + raw);
                }
            }
            plugin.saveConfig();
            plugin.reload();
            return applied + " 项已保存"
                    + (skipped > 0 ? "（" + skipped + " 项敏感字段保持不变）" : "");
        });
        send(exchange, 200, "text/plain; charset=utf-8", result == null ? "超时" : result);
    }

    /**
     * 保存前把「仍是掩码」的敏感行还原成磁盘上的原值（R1）。
     *
     * <p>{@link #handleSave} 原来只校验 YAML 就 {@code writeAtomically}，
     * 漏了这一步：管理员在网页上改任意一行保存，{@code web.token} 就变成字面量
     * {@code ***}（3 个字符），MySQL 密码同样变成 {@code ***}，
     * 下次冷重启插件连不上库直接自禁。这里在 YAML 校验之前补上还原。</p>
     *
     * <p>用户确实改了值（不是 {@code ***}）时不会被覆盖 —— 那是用户的新口令。</p>
     *
     * @param body  页面提交上来的正文
     * @param file  磁盘上现在的文件（读不出来就不还原，宁可用用户提交的内容）
     */
    static String prepareSaveBody(String body, File file) {
        return restoreMaskedSecrets(body, readFileQuietly(file));
    }

    /**
     * 把 YAML 文本里的敏感值替换成掩码。
     *
     * <p>网页编辑器要看到完整结构才能编辑，但数据库密码和 web.token 不该明文回显：
     * 截图、录屏、共享屏幕都会外泄。</p>
     *
     * <p>只替换「值」这一段：缩进、键名、以及行内注释都原样保留，否则保存一次
     * config.yml 里那一行的中文注释就永久消失了（V5）。</p>
     */
    static String maskSecrets(String yaml) {
        return rewriteSecretValues(yaml, null);
    }

    /**
     * 保存时把仍是掩码的敏感行还原成磁盘上的原值。
     *
     * <p>读取走 {@link #maskSecrets(String)}，所以编辑器里的密码显示为 {@code ***}；
     * 用户没改它就直接保存时，必须把真值写回去，否则密码会被掩码覆盖掉。</p>
     *
     * <p>匹配键是 **YAML 路径**（父级 key + 自己的 key），不是裸键名：
     * 将来出现两个 {@code password}（多数据源）时，不会把 A 段的密码写进 B 段。</p>
     */
    static String restoreMaskedSecrets(String body, String original) {
        if (body == null || !body.contains(SECRET_MASK) || original == null) {
            return body;
        }
        Map<String, String> real = new java.util.HashMap<>();
        for (ParsedLine parsed : parseYaml(original)) {
            if (parsed.yaml != null && isSecretKey(parsed.path)) {
                real.put(parsed.path, parsed.yaml.value);
            }
        }
        if (real.isEmpty()) {
            return body;
        }
        return rewriteSecretValues(body, real);
    }

    /**
     * 按行改写敏感值。
     *
     * @param restore 为 null 时把值换成掩码；否则查表还原（查不到就保持原样）
     */
    private static String rewriteSecretValues(String yaml, Map<String, String> restore) {
        StringBuilder out = new StringBuilder();
        for (ParsedLine parsed : parseYaml(yaml)) {
            String line = parsed.raw;
            if (parsed.yaml == null) {
                out.append(line);
            } else {
                boolean secret = isSecretKey(parsed.path);
                boolean masked = SECRET_MASK.equals(parsed.yaml.value);
                if (secret && (restore == null || (masked && restore.containsKey(parsed.path)))) {
                    String value = restore == null ? SECRET_MASK : restore.get(parsed.path);
                    out.append(line, 0, parsed.yaml.valueStart)
                            .append(value)
                            .append(line, parsed.yaml.commentStart, line.length());
                } else {
                    out.append(line);
                }
            }
            out.append('\n');
        }
        // split(-1) 会让末尾多出一个换行，去掉
        if (out.length() > 0) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    /** 一行原文 + 解析结果（注释行/列表项为 null）+ 它的 YAML 路径。 */
    private static final class ParsedLine {
        private final String raw;
        private final YamlLine yaml;
        private final String path;

        private ParsedLine(String raw, YamlLine yaml, String path) {
            this.raw = raw;
            this.yaml = yaml;
            this.path = path;
        }
    }

    /** 逐行解析并拼出每行的 YAML 路径（父级 key 用 '.' 连接）。 */
    private static List<ParsedLine> parseYaml(String yaml) {
        List<ParsedLine> result = new ArrayList<>();
        java.util.Deque<Integer> indents = new java.util.ArrayDeque<>();
        java.util.Deque<String> parents = new java.util.ArrayDeque<>();
        for (String line : yaml.split("\n", -1)) {
            YamlLine parsed = parseYamlLine(line);
            if (parsed == null) {
                result.add(new ParsedLine(line, null, null));
                continue;
            }
            // 同缩进或更深的旧父级都要弹出
            while (!indents.isEmpty() && indents.peek() >= parsed.indent) {
                indents.pop();
                parents.pop();
            }
            String path = parents.isEmpty() ? parsed.key
                    : String.join(".", parents) + "." + parsed.key;
            result.add(new ParsedLine(line, parsed, path));
            // 值是空的说明这是个块（下面还有子键），压栈作为后续键的父路径
            if (parsed.value.isEmpty()) {
                indents.push(parsed.indent);
                parents.push(parsed.key);
            }
        }
        return result;
    }

    /** 单个可编辑文件读入内存的上限（2 MB）：配置/文案文件都远小于这个量。 */
    private static final long MAX_READ_FILE_BYTES = 2L * 1024 * 1024;

    /** 读磁盘上的原文；读不到或超过上限返回 null（此时不做还原，宁可用用户提交的内容）。 */
    private static String readFileQuietly(File file) {
        return readCapped(file, MAX_READ_FILE_BYTES);
    }

    /**
     * 有上限地读整个文件。
     *
     * @return 文件内容；文件不存在 / 读失败 / 超过 {@code maxBytes} 返回 null
     */
    static String readCapped(File file, long maxBytes) {
        if (file == null) {
            return null;
        }
        try {
            if (file.length() > maxBytes) {
                return null;
            }
            return Files.readString(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * 原子落盘：写同目录的 {@code <名字>.tmp}，fsync 之后再 {@code ATOMIC_MOVE} 替换目标。
     *
     * <p>原来是 {@code Files.writeString(target)}（默认 CREATE + TRUNCATE）：写到一半断电/磁盘满，
     * {@code config.yml} 就是半份 YAML —— 通常仍能被解析，于是被当成有效配置加载，
     * 重启后地图/商店/外观集体回落默认值（N9）。</p>
     *
     * <p>失败时**保留**临时文件（里面是这次要写的完整内容，可人工抢救），
     * 由调用方回 500 并且**不** reload。</p>
     *
     * @throws IOException 写临时文件或替换失败；目标文件保持原样
     */
    static void writeAtomically(File file, String body) throws IOException {
        com.litebrawl.util.AtomicFiles.writeAtomically(file, body);
    }

    /** 临时文件路径（日志里要告诉管理员半成品在哪）。 */
    static File tempSibling(File file) {
        return com.litebrawl.util.AtomicFiles.tempSibling(file);
    }

    /** 一行 YAML 的解析结果：缩进、键、值、值的起点、行内注释的起点。 */
    private static final class YamlLine {
        private final int indent;
        private final String key;
        private final String value;
        /** 值在原始行里的起始位置（跳过了冒号后的空白） */
        private final int valueStart;
        /** 行内注释的起点；没有注释时等于行尾 */
        private final int commentStart;

        private YamlLine(int indent, String key, String value, int valueStart, int commentStart) {
            this.indent = indent;
            this.key = key;
            this.value = value;
            this.valueStart = valueStart;
            this.commentStart = commentStart;
        }
    }

    /**
     * 解析一行 {@code key: value  # 注释}。
     *
     * <p>注释行的键、列表项（{@code - xxx}）、以及没有冒号的行都返回 null，保持原样。</p>
     */
    private static YamlLine parseYamlLine(String line) {
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String before = line.substring(0, colon);
        int indent = before.length() - before.stripLeading().length();
        String key = before.trim();
        if (key.isEmpty() || key.startsWith("#") || key.startsWith("-")) {
            return null;
        }
        String rest = line.substring(colon + 1);
        int hash = commentStart(rest);
        // 值段的结束位置（行内注释之前）
        int valueEnd = hash < 0 ? line.length() : colon + 1 + hash;
        String value = line.substring(colon + 1, valueEnd).trim();
        // 值前面跳过空白：重写时用「前缀 + 新值 + 注释」拼回去
        int valueStart = colon + 1;
        while (valueStart < valueEnd && Character.isWhitespace(line.charAt(valueStart))) {
            valueStart++;
        }
        // 注释连它前面的空白一起保留，否则 `token: ***# 注释` 会粘在一起
        int commentStart = valueEnd;
        while (commentStart > colon + 1 && Character.isWhitespace(line.charAt(commentStart - 1))) {
            commentStart--;
        }
        return new YamlLine(indent, key, value, valueStart, commentStart);
    }

    /** 找到行内注释的起点（只认不在引号里、前面是空白的 #）。 */
    private static int commentStart(String text) {
        boolean single = false;
        boolean dbl = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && !dbl) {
                single = !single;
            } else if (c == '"' && !single) {
                dbl = !dbl;
            } else if (c == '#' && !single && !dbl
                    && (i == 0 || Character.isWhitespace(text.charAt(i - 1)))) {
                return i;
            }
        }
        return -1;
    }

    private void handleConfig(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        File file = new File(plugin.getDataFolder(), "config.yml");
        if (!file.exists()) {
            send(exchange, 404, "text/plain; charset=utf-8", "config.yml 不存在");
            return;
        }
        String raw = readCapped(file, MAX_READ_FILE_BYTES);
        if (raw == null) {
            send(exchange, 413, "text/plain; charset=utf-8", "文件不存在、读不出来或超过 2 MB，请用 SSH 查看");
            return;
        }
        send(exchange, 200, "text/plain; charset=utf-8", maskSecrets(raw));
    }

    private void handleSave(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        // 写文件的两个入口（/api/set、/api/save）都要走同一套 POST + 跨站校验（V3）
        if (!requirePost(exchange)) {
            return;
        }
        String body = readBody(exchange);
        if (body == null) {
            send(exchange, 400, "text/plain; charset=utf-8", "请求体不完整、长度不符或超过 1 MB，已拒绝");
            return;
        }
        File file = new File(plugin.getDataFolder(), "config.yml");
        // R1：页面上的敏感值是掩码（***），直接落盘会把真实口令写成 ***。
        // 与 /api/file 的保存路径保持一致：先把仍是掩码的行还原成磁盘上的原值再校验再写。
        body = prepareSaveBody(body, file);
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(body);
        } catch (RuntimeException | InvalidConfigurationException ex) {
            send(exchange, 400, "text/plain; charset=utf-8", "YAML 解析失败: " + ex.getMessage());
            return;
        }
        try {
            writeAtomically(file, body);
        } catch (IOException ex) {
            // 失败时目标文件还是旧内容：绝不 reload，否则等于用旧配置重载还告诉用户"已保存"
            plugin.getLogger().warning("保存 config.yml 失败，未重载（临时文件 " + tempSibling(file).getName()
                    + " 已保留）: " + ex.getMessage());
            send(exchange, 500, "text/plain; charset=utf-8",
                    "写入失败，config.yml 未改动、未重载（临时文件 " + tempSibling(file).getName() + " 保留）");
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                plugin.reload();
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("网页保存后重载失败: " + ex.getMessage());
            }
        });
        send(exchange, 200, "text/plain; charset=utf-8", "已保存并重载");
    }

    private void handleReload(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        if (!requirePost(exchange)) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.reload());
        send(exchange, 200, "text/plain; charset=utf-8", "已重载");
    }

    // ---------------- 动作 ----------------

    private void handleAction(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        if (!requirePost(exchange)) {
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String name = query.getOrDefault("name", "");
        String result = callSync(() -> switch (name) {
            case "backup" -> {
                // 完整备份（配置 + 数据库）是 IO 活，丢后台跑，别卡主线程
                plugin.getServer().getScheduler().runTaskAsynchronously(plugin,
                        () -> plugin.backups().create("网页"));
                yield "已在后台开始备份（结果看控制台日志，或用 /lb backup list 查看）";
            }
            case "map_next" -> {
                plugin.rotation().rotate();
                yield "已切到下一张地图";
            }
            case "boost_stop" -> {
                plugin.boost().stop(java.util.EnumSet.allOf(com.litebrawl.boost.BoostService.BoostType.class));
                yield "已关闭所有加成";
            }
            case "scan" -> {
                plugin.maps().scanActive(new com.litebrawl.map.EmeraldScanner.Callback() {
                    @Override
                    public void done(LiteMap scanned, List<int[]> points) {
                        // N8：写回**正在扫描的那张图**（由扫描器给出）。
                        // 原来用的是「回调时刻的当前图」：扫描期间切图/自动轮换会把
                        // A 的坐标写进 B，玩家被传到 B 世界里不存在的坐标卡墙掉虚空。
                        scanned.setSpawnPoints(points);
                        plugin.maps().save();
                        plugin.getLogger().info("网页触发扫描完成: " + points.size() + " 个出生点");
                    }

                    @Override
                    public void failed(String reason) {
                        plugin.getLogger().warning("网页触发扫描失败: " + reason);
                    }
                });
                yield "已开始扫描出生方块（看控制台进度）";
            }
            case "boards" -> {
                StringBuilder sb = new StringBuilder();
                for (BoardType type : plugin.boards().placed()) {
                    sb.append(type.id()).append(' ');
                }
                yield sb.length() == 0 ? "还没有放置全息榜" : ("已放置: " + sb);
            }
            case "periods" -> {
                StringBuilder sb = new StringBuilder();
                for (Period period : Period.values()) {
                    sb.append(period.name()).append('=').append(period.key()).append("  ");
                }
                yield sb.toString();
            }
            default -> "未知动作: " + name;
        });
        String text = result == null ? "超时" : result;
        // 未知动作按 4xx 返回，避免调用方把「没这个动作」当成成功
        int code = text.startsWith("未知动作") ? 400 : 200;
        send(exchange, code, "text/plain; charset=utf-8", text);
    }

    private void handleStatus(HttpExchange exchange) throws IOException {
        handleState(exchange);
    }

    // ---------------- 多文件管理 ----------------

    private void handleFiles(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        File dir = plugin.getDataFolder();
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String name : EDITABLE_FILES) {
            File file = new File(dir, name);
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{').append("\"name\":").append(q(name))
                    .append(",\"exists\":").append(file.exists())
                    .append(",\"size\":").append(file.exists() ? file.length() : 0)
                    .append(",\"modified\":").append(file.exists() ? file.lastModified() : 0)
                    .append('}');
        }
        send(exchange, 200, "application/json; charset=utf-8", sb.append(']').toString());
    }

    private void handleFile(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        String name = parseQuery(exchange.getRequestURI().getRawQuery()).getOrDefault("name", "");
        if (!EDITABLE_FILES.contains(name)) {
            send(exchange, 400, "text/plain; charset=utf-8", "不在可编辑白名单: " + name);
            return;
        }
        File file = new File(plugin.getDataFolder(), name);

        if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            if (!requirePost(exchange)) {
                return;
            }
            String body = readBody(exchange);
            if (body == null) {
                send(exchange, 400, "text/plain; charset=utf-8", "请求体不完整、长度不符或超过 1 MB，已拒绝");
                return;
            }
            // 读取时敏感值是掩码，这里把原值还原，否则保存一次就把真实密码/token 写成 ***
            body = restoreMaskedSecrets(body, readFileQuietly(file));
            if (name.endsWith(".yml")) {
                try {
                    YamlConfiguration yaml = new YamlConfiguration();
                    yaml.loadFromString(body);
                } catch (RuntimeException | org.bukkit.configuration.InvalidConfigurationException ex) {
                    send(exchange, 400, "text/plain; charset=utf-8", "YAML 解析失败: " + ex.getMessage());
                    return;
                }
            }
            try {
                writeAtomically(file, body);
            } catch (IOException ex) {
                plugin.getLogger().warning("保存 " + name + " 失败，未重载（临时文件 "
                        + tempSibling(file).getName() + " 已保留）: " + ex.getMessage());
                send(exchange, 500, "text/plain; charset=utf-8",
                        "写入失败，" + name + " 未改动、未重载（临时文件 "
                                + tempSibling(file).getName() + " 保留）");
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                plugin.reload();
                if (name.equals("maps.yml")) {
                    plugin.maps().load();
                } else if (name.equals("boards.yml")) {
                    plugin.boards().reload();
                } else if (name.equals("npcs.yml")) {
                    plugin.npcs().load();
                } else if (name.equals("boost.yml")) {
                    plugin.boost().restart();
                }
            });
            send(exchange, 200, "text/plain; charset=utf-8", "已保存 " + name);
            return;
        }

        if (!file.exists()) {
            send(exchange, 404, "text/plain; charset=utf-8", "文件不存在: " + name);
            return;
        }
        String raw = readCapped(file, MAX_READ_FILE_BYTES);
        if (raw == null) {
            // 原来这里把整份文件读进内存再无上限返回，一个被写坏的大文件就能撑爆堆
            send(exchange, 413, "text/plain; charset=utf-8",
                    "文件读不出来或超过 2 MB：" + name + "，请用 SSH 查看");
            return;
        }
        send(exchange, 200, "text/plain; charset=utf-8", maskSecrets(raw));
    }

    // ---------------- 数据库阅读 ----------------

    private void handleDbTop(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String column = query.getOrDefault("column", "kills").toLowerCase(Locale.ROOT);
        int limit;
        try {
            limit = Math.max(1, Math.min(100, Integer.parseInt(query.getOrDefault("limit", "20"))));
        } catch (NumberFormatException ex) {
            limit = 20;
        }
        final int finalLimit = limit;
        // 直接在 HTTP 线程查：SqlStorage 的方法本身 synchronized，线程安全。
        // 原来用 callSync 丢回主线程，等于让后台请求把 TPS 拖住（D2）。
        StringBuilder sb = new StringBuilder("{\"column\":").append(q(column))
                .append(",\"rows\":[");
        boolean first = true;
        for (var profile : plugin.storage().top(column, finalLimit)) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{')
                    .append("\"name\":").append(q(profile.getName())).append(',')
                    .append("\"coins\":").append(profile.getCoins()).append(',')
                    .append("\"experience\":").append(profile.getExperience()).append(',')
                    .append("\"level\":").append(plugin.profiles().levelOf(profile.getExperience())).append(',')
                    .append("\"kills\":").append(profile.getKills()).append(',')
                    .append("\"deaths\":").append(profile.getDeaths()).append(',')
                    .append("\"assists\":").append(profile.getAssists())
                    .append('}');
        }
        send(exchange, 200, "application/json; charset=utf-8", sb.append("]}").toString());
    }

    // ---------------- 玩家面板 ----------------

    /** 给玩家生成 6 位绑定码（5 分钟有效）。 */
    public String issueLinkCode(org.bukkit.entity.Player player) {
        return issueLinkCode(player.getUniqueId());
    }

    /** 给指定 UUID 生成绑定码：管理员可以替离线玩家发码。 */
    public String issueLinkCode(java.util.UUID uuid) {
        String code;
        // 用密码学随机（ThreadLocalRandom 可被预测），并重试到不与现有码冲突，
        // 否则两人同时 /link 撞码时，后者的码会指向前者的 UUID。
        do {
            code = String.format(Locale.ROOT, "%06d", LINK_RANDOM.nextInt(1_000_000));
        } while (linkCodes.containsKey(code));
        // 先写过期时间，再写值：清扫任务是「删没有 expiry 的孤儿 code」，
        // 顺序反过来的话，清扫插在两次 put 之间会把刚发出去的码删掉。
        linkExpiry.put(code, System.currentTimeMillis() + LINK_TTL_MS);
        linkCodes.put(code, uuid);
        // 给这个玩家留一次容错额度，避免刚生成就被自己误输一次卡住
        linkFailures.remove(code);
        return code;
    }

    private void handleLink(HttpExchange exchange) throws IOException {
        if (!hostAllowed(exchange) || !requirePost(exchange)) {
            return;
        }
        String remote = exchange.getRemoteAddress() == null ? "unknown"
                : exchange.getRemoteAddress().getAddress().getHostAddress();
        // N10：反代后面所有请求的 remoteAddress 都是反代自己（127.0.0.1），
        // 拿它当限速键 = 一个人打满就把全服玩家一起 429。可信反代时改用
        // X-Forwarded-For 的最后一跳（离插件最近的那个反代看到的真实客户端地址）。
        String rateKey = rateLimitKey(remote, trustedProxy(exchange),
                exchange.getRequestHeaders().getFirst("X-Forwarded-For"));
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String code = query.getOrDefault("code", "").trim();

        // 按 IP 限速：5 分钟窗口内最多试 LINK_MAX_TRIES 次
        long now = System.currentTimeMillis();
        long[] slot = linkAttempts.get(rateKey);
        if (slot == null || now - slot[0] > LINK_WINDOW_MS) {
            slot = new long[]{now, 0};
            linkAttempts.put(rateKey, slot);
        }
        if (slot[1] >= LINK_MAX_TRIES) {
            send(exchange, 429, "text/plain; charset=utf-8",
                    "尝试次数过多，请 5 分钟后再试");
            return;
        }
        slot[1]++;

        UUID uuid = linkCodes.remove(code);
        Long expiry = linkExpiry.remove(code);
        if (uuid == null || expiry == null || expiry < now) {
            send(exchange, 401, "text/plain; charset=utf-8", "绑定码无效或已过期，回游戏里再打一次 /link");
            return;
        }
        // 猜中一次就清空这个 IP 的失败计数
        linkAttempts.remove(rateKey);
        String token = UUID.randomUUID().toString().replace("-", "");
        // 同样先写过期时间再写值，避免被清扫当成孤儿令牌删掉
        playerTokenExpiry.put(token, System.currentTimeMillis() + 12 * 60 * 60 * 1000L);
        playerTokens.put(token, uuid);
        var offline = Bukkit.getOfflinePlayer(uuid);
        send(exchange, 200, "application/json; charset=utf-8",
                "{\"token\":" + q(token) + ",\"name\":" + q(offline.getName() == null ? "?" : offline.getName()) + "}");
    }

    private UUID resolvePlayer(HttpExchange exchange) {
        // 只认请求头：查询参数会被写进访问日志和 Referer，等于把令牌外泄
        String token = exchange.getRequestHeaders().getFirst("X-Player-Token");
        if (token == null || token.isBlank()) {
            return null;
        }
        Long expiry = playerTokenExpiry.get(token);
        if (expiry == null || expiry < System.currentTimeMillis()) {
            playerTokens.remove(token);
            playerTokenExpiry.remove(token);
            return null;
        }
        return playerTokens.get(token);
    }

    private void handleMe(HttpExchange exchange) throws IOException {
        UUID uuid = resolvePlayer(exchange);
        if (uuid == null) {
            send(exchange, 401, "text/plain; charset=utf-8", "未绑定，先在游戏里打 /link");
            return;
        }
        // 数据查询留在 HTTP 线程（SqlStorage 已 synchronized），不占主线程（D2）
        com.litebrawl.data.Profile profile = profileOf(uuid);
        if (profile == null) {
            send(exchange, 200, "application/json; charset=utf-8", "{\"error\":\"没有数据\"}");
            return;
        }
        Player online = Bukkit.getPlayer(uuid);
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"name\":").append(q(profile.getName()))
                .append(",\"online\":").append(online != null)
                .append(",\"coins\":").append(profile.getCoins())
                .append(",\"experience\":").append(profile.getExperience())
                .append(",\"level\":").append(plugin.profiles().levelOf(profile.getExperience()))
                .append(",\"kills\":").append(profile.getKills())
                .append(",\"deaths\":").append(profile.getDeaths())
                .append(",\"assists\":").append(profile.getAssists());
        sb.append(",\"owned\":[");
        boolean first = true;
        for (String id : profile.ownedCosmetics()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            var cosmetic = plugin.cosmetics().get(id);
            if (cosmetic == null) {
                sb.append('{').append("\"id\":").append(q(id))
                        .append(",\"name\":").append(q(plain(id)))
                        .append(",\"type\":").append(q("?")).append('}');
            } else {
                sb.append('{').append("\"id\":").append(q(cosmetic.id()))
                        .append(",\"name\":").append(q(plain(cosmetic.name())))
                        .append(",\"type\":").append(q(cosmetic.type().name())).append('}');
            }
        }
        sb.append(']');
        sb.append(",\"equipped\":{");
        first = true;
        for (var type : com.litebrawl.cosmetic.CosmeticType.values()) {
            String id = profile.equippedCosmetic(type.name());
            if (id == null) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(q(type.name())).append(':').append(q(id));
        }
        sb.append('}');
        send(exchange, 200, "application/json; charset=utf-8", sb.append('}').toString());
    }

    private void handleEquip(HttpExchange exchange) throws IOException {
        if (!hostAllowed(exchange) || !requirePost(exchange)) {
            return;
        }
        UUID uuid = resolvePlayer(exchange);
        if (uuid == null) {
            unauthorizedPlayer(exchange);
            return;
        }
        String id = parseQuery(exchange.getRequestURI().getRawQuery()).getOrDefault("id", "");
        // 只动玩家数据（纯内存 + JDBC），不需要回主线程；原来 callSync 会让主线程等库（D2）
        var cosmetic = plugin.cosmetics().get(id);
        if (cosmetic == null) {
            send(exchange, 200, "text/plain; charset=utf-8", "外观不存在: " + id);
            return;
        }
        com.litebrawl.data.Profile profile = profileOf(uuid);
        if (profile == null || !profile.ownsCosmetic(cosmetic.id())) {
            send(exchange, 200, "text/plain; charset=utf-8", "你还没有购买这个外观");
            return;
        }
        profile.equipCosmetic(cosmetic.type().name(), cosmetic.id());
        if (!saveProfile(uuid, profile)) {
            send(exchange, 503, "text/plain; charset=utf-8", "玩家数据未载入，已拒绝保存，请稍后重试");
            return;
        }
        send(exchange, 200, "text/plain; charset=utf-8", "已装备 " + cosmetic.id());
    }

    private void handleUnequip(HttpExchange exchange) throws IOException {
        if (!hostAllowed(exchange) || !requirePost(exchange)) {
            return;
        }
        UUID uuid = resolvePlayer(exchange);
        if (uuid == null) {
            unauthorizedPlayer(exchange);
            return;
        }
        String typeName = parseQuery(exchange.getRequestURI().getRawQuery()).getOrDefault("type", "");
        var type = com.litebrawl.cosmetic.CosmeticType.byName(typeName);
        if (type == null) {
            send(exchange, 200, "text/plain; charset=utf-8", "未知类型: " + typeName);
            return;
        }
        com.litebrawl.data.Profile profile = profileOf(uuid);
        if (profile == null) {
            send(exchange, 200, "text/plain; charset=utf-8", "没有数据");
            return;
        }
        profile.equipCosmetic(type.name(), null);
        if (!saveProfile(uuid, profile)) {
            send(exchange, 503, "text/plain; charset=utf-8", "玩家数据未载入，已拒绝保存，请稍后重试");
            return;
        }
        send(exchange, 200, "text/plain; charset=utf-8", "已卸下 " + type.label());
    }

    private void unauthorizedPlayer(HttpExchange exchange) throws IOException {
        send(exchange, 401, "text/plain; charset=utf-8", "未绑定，先在游戏里打 /link");
    }

    /**
     * 取玩家数据：内存里已载入的优先，否则直接查库。
     *
     * <p>调用方是 HTTP 线程，所以这里读库没问题（{@code SqlStorage} 本身 synchronized）；
     * 关键是不能回主线程读（D2）。</p>
     */
    private com.litebrawl.data.Profile profileOf(UUID uuid) {
        com.litebrawl.data.Profile cached = plugin.profiles().getIfLoaded(uuid);
        // 缓存里可能是刚进服、还没从库里载入完的占位对象（余额全是 0），这种情况以库为准
        if (cached != null && cached.isHydrated()) {
            return cached;
        }
        var result = plugin.storage().find(uuid);
        if (result instanceof com.litebrawl.data.FindResult.Found found) {
            return found.profile();
        }
        if (result instanceof com.litebrawl.data.FindResult.Failed failed) {
            // 读库失败 ≠ 没有这个玩家：不能返回一个"全 0 的档案"让上层去保存（N1）
            plugin.getLogger().warning("网页读取玩家数据失败 (" + uuid + "): " + failed.reason());
            return null;
        }
        return null;
    }

    /**
     * 网页侧保存玩家档案。
     *
     * <p>在线玩家改的是内存里那份（{@code saveAsync} 会走 {@link com.litebrawl.data.ProfileService#save}
     * 的 hydrated 守卫）；离线玩家原来直接调 {@code storage().save(profile)}，**完全绕过**
     * 那道守卫——只要上面任何一个地方给出过占位档案，网页保存就会把真实余额写成 0（N1 旁路）。</p>
     *
     * @return true 表示请求已进入保存流程；false 表示档案未载入、已拒绝
     */
    private boolean saveProfile(UUID uuid, com.litebrawl.data.Profile profile) {
        if (!saveableProfile(profile)) {
            plugin.getLogger().warning("拒绝网页保存未载入完成的玩家档案: " + uuid);
            return false;
        }
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            plugin.profiles().saveAsync(profile);
        } else {
            plugin.storage().save(profile);
        }
        return true;
    }

    /** 只有真的从库里读到过的档案才允许写（与 ProfileService / SqlStorage 的守卫同一条判据）。 */
    static boolean saveableProfile(com.litebrawl.data.Profile profile) {
        return profile != null && profile.isHydrated();
    }

    // ---------------- 工具 ----------------

    /**
     * 回主线程执行并等结果。
     *
     * <p>只给「必须碰 Bukkit 对象」的动作（切图、开扫描、reload 配置）用；
     * 纯数据库查询已经在 HTTP 线程直接做，不要再包进来（D2）。</p>
     */
    private String callSync(java.util.function.Supplier<String> supplier) {
        try {
            Future<String> future = Bukkit.getScheduler().callSyncMethod(plugin, supplier::get);
            return future.get(5, TimeUnit.SECONDS);
        } catch (Exception ex) {
            plugin.getLogger().warning("网页请求在主线程执行失败: " + ex.getMessage());
            return null;
        }
    }

    private boolean authorized(HttpExchange exchange) {
        String token = plugin.settings().webToken();
        // 关键：token 为空时必须拒绝。原来这里 return true，
        // 而 config.yml 模板默认就是 token: ""，等于后台对任何人敞开。
        if (token == null || token.isBlank()) {
            // 每个请求都打日志会被刷满磁盘（V6），一分钟最多一次
            long now = System.currentTimeMillis();
            if (now - lastEmptyTokenWarn > EMPTY_TOKEN_WARN_INTERVAL_MS) {
                lastEmptyTokenWarn = now;
                plugin.getLogger().warning("web.token 为空，网页管理接口全部拒绝；"
                        + "请在 config.yml 填一个随机值后 reload");
            }
            return false;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String provided = exchange.getRequestHeaders().getFirst("X-Token");
        if (provided == null || provided.isBlank()) {
            provided = query.get("token");
        }
        // 定长比较，避免按字符提前返回带来的计时差异
        return constantTimeEquals(token, provided);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        return java.security.MessageDigest.isEqual(x, y);
    }

    /**
     * 只允许本机 / 显式白名单 / bind 所在网卡的 Host，防止 DNS rebinding。
     *
     * <p>bind 127.0.0.1 只保证「连接来自本机」，而 DNS rebinding 能让外部网页
     * 用攻击者域名解析到 127.0.0.1 再请求本机服务，此时 Host 头是外部域名。</p>
     *
     * <p>原来把 bind 的字面值当白名单：「按文档改成 0.0.0.0 做远程管理」时，
     * 浏览器发出的 Host 是 {@code <服务器IP>:8787}，永远不等于 {@code 0.0.0.0}，
     * 于是每个请求都 403（V2）。现在按「绑定的网卡」判断，并用
     * {@code web.allowed-hosts} 覆盖域名 / NAT 后的地址。</p>
     */
    private boolean hostAllowed(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = stripHostPort(host.toLowerCase(Locale.ROOT));
        if (h.equals("localhost") || h.equals("127.0.0.1") || h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        for (String allowed : plugin.settings().webAllowedHosts()) {
            if (allowed != null && !allowed.isBlank()
                    && h.equals(stripHostPort(allowed.trim().toLowerCase(Locale.ROOT)))) {
                return true;
            }
        }
        String bind = plugin.settings().webBind();
        if (bind == null || bind.isBlank()) {
            bind = "127.0.0.1";
        }
        bind = bind.toLowerCase(Locale.ROOT);
        // 绑定全部网卡时，Host 是本机任意一块网卡的地址都算合法（局域网 IP 直连）
        if (bind.equals("0.0.0.0") || bind.equals("::") || bind.equals("0:0:0:0:0:0:0:0")) {
            return isLocalInterfaceAddress(h);
        }
        return h.equals(bind);
    }

    /** 去掉 Host 里的端口；IPv6 形如 [::1]:8787 要整体处理。 */
    private static String stripHostPort(String host) {
        String value = host;
        int colon = value.lastIndexOf(':');
        if (colon > 0 && value.indexOf(']') < colon) {
            value = value.substring(0, colon);
        }
        return value.replace("[", "").replace("]", "");
    }

    /**
     * Host 是否是本机某块网卡上的地址。
     *
     * <p>只认字面量 IP：绝不能对域名做 DNS 解析后信任结果，否则攻击者把
     * {@code evil.example.com} 解析到 127.0.0.1 就能绕过 DNS rebinding 防护。
     * 用域名访问请显式写进 {@code web.allowed-hosts}。</p>
     */
    private static boolean isLocalInterfaceAddress(String host) {
        if (!isLiteralIp(host)) {
            return false;
        }
        try {
            for (java.net.InetAddress address : java.net.InetAddress.getAllByName(host)) {
                if (address.isLoopbackAddress() || address.isAnyLocalAddress()) {
                    return true;
                }
                if (java.net.NetworkInterface.getByInetAddress(address) != null) {
                    return true;
                }
            }
        } catch (java.net.UnknownHostException | java.net.SocketException ex) {
            return false;
        }
        return false;
    }

    /** 是否是字面量 IP（IPv4 点分 / 含冒号的 IPv6），不是域名。 */
    static boolean isLiteralIp(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        if (host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return true;
        }
        return host.indexOf(':') >= 0 && host.matches("[0-9a-fA-F:.]+");
    }

    /** 所有 /api/* 的统一入口：Host 校验 + 鉴权。 */
    private boolean guard(HttpExchange exchange) throws IOException {
        if (!hostAllowed(exchange)) {
            send(exchange, 403, "text/plain; charset=utf-8", "Host 不受信任");
            return false;
        }
        if (!authorized(exchange)) {
            unauthorized(exchange);
            return false;
        }
        return true;
    }

    /**
     * 状态变更必须用 POST，且拒绝跨站来源。
     *
     * <p>没有这两道校验时，任意网页只要一个 {@code <img src="http://127.0.0.1:8787/api/action?name=map_next">}
     * 就能切图、停加成、触发备份。</p>
     *
     * <p><b>Origin 改成"与本次请求同源"</b>（N6）：原来只认
     * {@code http://127.0.0.1|localhost|[::1]|0.0.0.0}，于是按 V2 的说明配好
     * {@code bind: 0.0.0.0} + {@code web.allowed-hosts} 之后，GET 能打开面板、所有写操作却一律 403。
     * 现在因为 {@code Host} 已经在 {@link #guard(HttpExchange)} 里过了 {@code hostAllowed}，
     * Origin 只要与「本次请求的协议 + Host」一致即可；{@code web.allowed-hosts} 里显式列出的
     * 主机（含端口）作为兜底，覆盖反向代理换端口/换协议的情况。</p>
     */
    private boolean requirePost(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "text/plain; charset=utf-8", "只接受 POST");
            return false;
        }
        String site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (site != null && !site.equalsIgnoreCase("same-origin")
                && !site.equalsIgnoreCase("none") && !site.equalsIgnoreCase("direct")) {
            send(exchange, 403, "text/plain; charset=utf-8", "拒绝跨站请求");
            return false;
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.isBlank()) {
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (!originAllowed(origin, host, requestScheme(exchange),
                    plugin.settings().webAllowedHosts())) {
                plugin.getLogger().warning("拒绝跨源写操作: Origin=" + origin + " Host=" + host
                        + "（远程访问请把实际访问用的域名/端口写进 web.allowed-hosts）");
                send(exchange, 403, "text/plain; charset=utf-8", "Origin 与本次请求不同源");
                return false;
            }
        }
        return true;
    }

    /**
     * Origin 是否与本次请求同源。
     *
     * <p>判据（任一成立即放行）：</p>
     * <ol>
     *   <li>Origin 的 scheme 等于本次请求 scheme，且 host 与端口都与 {@code Host} 头相同；</li>
     *   <li>Origin 的 {@code host:port} 出现在 {@code web.allowed-hosts} 里（精确到端口）；</li>
     *   <li>{@code allowed-hosts} 写的是不带端口的主机名，且 Origin 的主机名相同（端口不参与比较）。</li>
     * </ol>
     *
     * <p>{@code Origin: null}（沙箱 iframe / file://）一律拒绝：它不是同源，也不该带凭据来写配置。
     * 主机名与端口都用严格解析（{@link #parseHostPort} 与 {@link java.net.URI#getHost()}），
     * 所以 {@code panel.example.com:8787.evil.com} 这种畸形 authority 会直接判负，
     * 不会被"去掉端口后主机名相同"这条兜底规则放过。</p>
     */
    static boolean originAllowed(String origin, String hostHeader, String requestScheme,
                                 List<String> allowedHosts) {
        if (origin == null || origin.isBlank()) {
            // 非浏览器客户端（curl、脚本）不带 Origin；CSRF 场景下浏览器一定会带
            return true;
        }
        String raw = origin.trim();
        if (raw.equalsIgnoreCase("null")) {
            return false;
        }
        java.net.URI uri;
        try {
            uri = java.net.URI.create(raw);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return false;
        }
        String path = uri.getRawPath();
        // Origin 头不允许带路径、不允许带 userinfo；带了的不是浏览器发的
        if (uri.getRawUserInfo() != null || (path != null && !path.isEmpty() && !"/".equals(path))) {
            return false;
        }
        String originHost = normalizeHost(uri.getHost());
        if (originHost == null) {
            // 主机名/端口非法（例如 "panel.example.com:8787.evil.com"）在这里就是 null
            return false;
        }
        int originPort = uri.getPort();

        HostPort host = parseHostPort(hostHeader);
        if (host == null) {
            return false;
        }
        if (scheme.equalsIgnoreCase(requestScheme) && host.host.equals(originHost) && host.port == originPort) {
            return true;
        }
        if (allowedHosts != null) {
            for (String allowed : allowedHosts) {
                HostPort entry = parseHostPort(allowed);
                if (entry == null || !entry.host.equals(originHost)) {
                    continue;
                }
                if (entry.port < 0 || entry.port == originPort) {
                    return true;
                }
            }
        }
        return false;
    }

    /** host 与端口；{@code port < 0} 表示没写端口。 */
    record HostPort(String host, int port) {
    }

    /**
     * 统一主机名写法：小写、去掉 IPv6 的方括号。
     *
     * <p>{@code URI.getHost()} 对 {@code http://[::1]:8787} 返回的是带方括号的 {@code [::1]}，
     * 而 Host 头解析（{@link #parseHostPort}）给出的是 {@code ::1}，不归一化就永远比不上。</p>
     */
    static String normalizeHost(String host) {
        if (host == null) {
            return null;
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        if (value.length() > 1 && value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        return value.isEmpty() ? null : value;
    }

    /**
     * 严格解析 {@code host[:port]}（IPv6 走 {@code [::1]:8787} 形式）。
     *
     * <p>只接受"一个主机名 + 一个数字端口"：多余冒号、路径、userinfo、非数字端口一律返回 null。
     * 宽松解析会让 {@code a.com:8787.evil.com} 被当成"主机 a.com"，从而骗过
     * allowed-hosts 的兜底比较。</p>
     *
     * @return 解析结果；非法返回 null
     */
    static HostPort parseHostPort(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.isEmpty() || v.indexOf('/') >= 0 || v.indexOf('@') >= 0
                || v.indexOf(' ') >= 0 || v.indexOf('\\') >= 0) {
            return null;
        }
        String host;
        String portText = "";
        if (v.startsWith("[")) {
            int close = v.indexOf(']');
            if (close < 0) {
                return null;
            }
            host = v.substring(1, close);
            String rest = v.substring(close + 1);
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) {
                    return null;
                }
                portText = rest.substring(1);
            }
        } else {
            int colon = v.lastIndexOf(':');
            if (colon >= 0) {
                if (v.indexOf(':') != colon) {
                    // 多个冒号又不是 [..] 形式：不是合法的 host:port
                    return null;
                }
                host = v.substring(0, colon);
                portText = v.substring(colon + 1);
            } else {
                host = v;
            }
        }
        if (host.isEmpty()) {
            return null;
        }
        int port = -1;
        if (!portText.isEmpty()) {
            if (!portText.matches("\\d{1,5}")) {
                return null;
            }
            port = Integer.parseInt(portText);
            if (port > 65535) {
                return null;
            }
        }
        return new HostPort(normalizeHost(host), port);
    }

    /**
     * 本次请求对外暴露的协议。
     *
     * <p>只有在 {@code web.trusted-proxies} 里登记过的来源（反代自己）发来的
     * {@code X-Forwarded-Proto} 才被采信 —— 这个头是可以伪造的，无条件信任等于把
     * "同源校验"降级成"随便写"。默认列表为空 = 永不采信，此时一律按 http 判断。</p>
     */
    private String requestScheme(HttpExchange exchange) {
        if (!trustedProxy(exchange)) {
            return "http";
        }
        String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-Proto");
        if (forwarded == null || forwarded.isBlank()) {
            return "http";
        }
        // 反代链可能给出 "https,http"，只认第一跳（离客户端最近的那个）
        String first = forwarded.split(",")[0].trim().toLowerCase(Locale.ROOT);
        return ("https".equals(first) || "http".equals(first)) ? first : "http";
    }

    /** 请求来源是否在可信反代白名单里（按字面 IP 比较）。 */
    private boolean trustedProxy(HttpExchange exchange) {
        if (exchange.getRemoteAddress() == null || exchange.getRemoteAddress().getAddress() == null) {
            return false;
        }
        String remote = exchange.getRemoteAddress().getAddress().getHostAddress();
        for (String trusted : plugin.settings().webTrustedProxies()) {
            if (trusted != null && !trusted.isBlank() && remote.equalsIgnoreCase(trusted.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 限速用的客户端标识（N10）。
     *
     * <p>不在可信反代后面时就是连接来源地址。反代后面时取
     * {@code X-Forwarded-For} 的**最后一跳**：反代（nginx 之类）会在这个头里
     * 追加它自己看到的对端地址，所以最后一跳才是真实客户端；
     * 客户端自己伪造的头（放在前面）因此也污染不了限速桶。</p>
     *
     * <p>多级反代时最后一跳是「上一级反代」的地址，此时限速会退化成按反代计，
     * 这时宁可按反代限速，也不能让一个人把所有玩家的桶一起打满。</p>
     */
    static String rateLimitKey(String remoteAddress, boolean trustedProxy, String forwardedFor) {
        if (!trustedProxy || forwardedFor == null || forwardedFor.isBlank()) {
            return remoteAddress;
        }
        String[] hops = forwardedFor.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (!hop.isEmpty()) {
                return hop;
            }
        }
        return remoteAddress;
    }

    private void unauthorized(HttpExchange exchange) throws IOException {
        send(exchange, 401, "text/plain; charset=utf-8", "token 无效");
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> map = new HashMap<>();
        if (body == null || body.isBlank()) {
            return map;
        }
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                map.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
            }
        }
        return map;
    }

    private static Map<String, String> parseQuery(String raw) {
        return parseForm(raw);
    }

    private static String decode(String value) {
        try {
            return java.net.URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            return value;
        }
    }

    /** 去掉 MiniMessage 标签，网页端只显示纯文本（配置里的外观名带颜色标签）。 */
    private static String plain(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("<[^<>]{1,80}>", "");
    }

    private static String q(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** 给页面提示用：格式化一个颜色值（保留给后续扩展）。 */
    static String hint(String text) {
        return Msg.plain(Msg.mini(text));
    }
}
