package com.litebrawl.web;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.board.BoardType;
import com.litebrawl.data.Period;
import com.litebrawl.data.Storage;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.Msg;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    private ExecutorService serverExecutor;
    private ExecutorService bodyReaders;
    private PlatformScheduler.Handle purgeTask;
    private final java.util.concurrent.atomic.AtomicLong lastTokenWarning =
            new java.util.concurrent.atomic.AtomicLong();

    public WebConfigServer(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!plugin.settings().webEnabled()) {
            return;
        }
        String bind = plugin.settings().webBind();
        int port = plugin.settings().webPort();
        boolean ssl = plugin.settings().webSslEnabled();
        try {
            server = ssl ? createHttpsServer(bind, port)
                    : HttpServer.create(new InetSocketAddress(bind, port), 0);
        } catch (Exception ex) {
            plugin.getLogger().warning("网页管理启动失败（" + (ssl ? "HTTPS" : "HTTP")
                    + " 端口 " + port + "）: " + ex.getMessage());
            if (ssl) {
                plugin.getLogger().warning("HTTPS 没能起来，本次不会回退成 HTTP；"
                        + "检查 web.ssl.keystore / password，或先把 web.ssl.enabled 关掉");
            }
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
        server.createContext("/api/moderation", this::handleModeration);
        // setExecutor(null) 会让所有请求排在同一个调度线程上串行处理，
        // 一个慢速连接就能让整个后台无响应；改成固定大小线程池。
        serverExecutor = Executors.newFixedThreadPool(4, r -> {
            Thread thread = new Thread(r, "LiteBrawl-Web");
            thread.setDaemon(true);
            return thread;
        });
        bodyReaders = Executors.newFixedThreadPool(2, r -> {
            Thread thread = new Thread(r, "LiteBrawl-Web-Body");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(serverExecutor);
        try {
            server.start();
        } catch (RuntimeException ex) {
            stop();
            plugin.getLogger().warning("网页管理启动失败: " + ex.getMessage());
            return;
        }
        plugin.getLogger().info("网页管理已启动: " + baseUrl() + " （token 见 config.yml 的 web.token）");
        // 绑定码 5 分钟、玩家令牌 12 小时，过期后只要没人再访问就永远留在内存里；
        // 每分钟扫一次，避免长服上这两个表只增不减。
        purgeTask = PlatformScheduler.runTimer(plugin, 20L * 60, 20L * 60, this::purgeExpired);
    }

    /** 允许网页编辑的配置文件白名单。 */
    private static final List<String> EDITABLE_FILES = List.of(
            "config.yml", "features.yml", "shop.yml", "cosmetics-shop.yml",
            "cosmetics.yml", "messages.yml", "maps.yml", "boards.yml",
            "boost.yml", "npcs.yml", "快速上手.txt");

    /** 玩家绑定用的临时码：code -> uuid */
    private final Map<String, UUID> linkCodes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> linkExpiry = new java.util.concurrent.ConcurrentHashMap<>();
    /** 绑定码猜错记录：IP -> {窗口起点毫秒, 已试次数} */
    private final Map<String, long[]> linkAttempts = new java.util.concurrent.ConcurrentHashMap<>();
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
        linkAttempts.entrySet().removeIf(entry -> now - entry.getValue()[0] > LINK_WINDOW_MS);
        playerTokenExpiry.entrySet().removeIf(entry -> entry.getValue() < now);
        playerTokens.keySet().removeIf(token -> !playerTokenExpiry.containsKey(token));
        int removed = before - (linkCodes.size() + playerTokens.size());
        if (removed > 0) {
            plugin.getLogger().info("清理了 " + removed + " 条过期的网页绑定码/令牌");
        }
    }

    /** 重启网页服务：改了端口/证书后调用，避免为了换证书重启整个服务器。 */
    public void restart() {
        stop();
        start();
    }

    public void stop() {
        if (purgeTask != null) {
            purgeTask.cancel();
            purgeTask = null;
        }
        if (server != null) {
            try {
                server.stop(0);
            } catch (RuntimeException ignored) {
                // 启动失败时 HttpServer 可能尚未进入 started 状态
            }
            server = null;
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            serverExecutor = null;
        }
        if (bodyReaders != null) {
            bodyReaders.shutdownNow();
            bodyReaders = null;
        }
    }

    /**
     * 按配置创建 HTTPS 服务端。
     *
     * <p>证书用 JDK 自带的 KeyStore 读取：{@code .p12} 按 PKCS12、{@code .jks} 按 JKS。
     * 失败时直接抛出，由调用方决定是否拒绝启动——不静默回退成 HTTP，
     * 否则管理员以为开了 HTTPS，实际还在明文传输 token。</p>
     */
    private com.sun.net.httpserver.HttpsServer createHttpsServer(String bind, int port) throws Exception {
        String keystoreName = plugin.settings().webSslKeystore();
        String password = plugin.settings().webSslPassword();
        File file = new File(plugin.getDataFolder(), keystoreName);
        if (!file.isFile()) {
            throw new IOException("找不到证书文件: " + file.getAbsolutePath());
        }
        if (password == null || password.isEmpty()) {
            throw new IOException("web.ssl.password 不能为空");
        }
        String type = keystoreName.toLowerCase(Locale.ROOT).endsWith(".jks") ? "JKS" : "PKCS12";
        java.security.KeyStore keyStore = java.security.KeyStore.getInstance(type);
        try (InputStream in = Files.newInputStream(file.toPath())) {
            keyStore.load(in, password.toCharArray());
        }
        javax.net.ssl.KeyManagerFactory kmf = javax.net.ssl.KeyManagerFactory
                .getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password.toCharArray());
        javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);

        com.sun.net.httpserver.HttpsServer https =
                com.sun.net.httpserver.HttpsServer.create(new InetSocketAddress(bind, port), 0);
        https.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(context) {
            @Override
            public void configure(com.sun.net.httpserver.HttpsParameters params) {
                javax.net.ssl.SSLEngine engine = getSSLContext().createSSLEngine();
                params.setNeedClientAuth(false);
                params.setCipherSuites(engine.getEnabledCipherSuites());
                params.setProtocols(engine.getEnabledProtocols());
                params.setSSLParameters(getSSLContext().getDefaultSSLParameters());
            }
        });
        plugin.getLogger().info("HTTPS 已启用（证书: " + keystoreName + "，类型 " + type + "）");
        return https;
    }

    /** 不含 token 的地址，用于日志打印。 */
    public String baseUrl() {
        String scheme = plugin.settings().webSslEnabled() ? "https" : "http";
        return scheme + "://" + plugin.settings().webBind() + ":" + plugin.settings().webPort();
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
        sb.append(",\"shopItems\":").append(plugin.shop().items().size());
        sb.append(",\"cosmeticItems\":").append(plugin.cosmeticShop().itemCount());
        sb.append(",\"extensions\":").append(plugin.extensions().count());
        sb.append(",\"tps\":").append(String.format(Locale.ROOT, "%.1f", Bukkit.getTPS()[0]));
        sb.append(",\"activeMap\":").append(q(plugin.maps().activeId() == null ? "" : plugin.maps().activeId()));
        // 页面底部备案号；空串表示不显示
        sb.append(",\"icp\":").append(q(plugin.settings().webIcp()));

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

        sb.append(",\"hotfixes\":").append(q(String.join(",", plugin.hotfixes().loadedIds())));
        sb.append(",\"rooms\":").append(plugin.privateRooms().rooms().size());
        sb.append(",\"duelQueue\":").append(plugin.duels().queueSize());
        sb.append(",\"players\":[");
        first = true;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{')
                    .append("\"name\":").append(q(player.getName())).append(',')
                    .append("\"playing\":").append(plugin.game().isPlaying(player))
                    .append('}');
        }
        sb.append(']');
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
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            var configs = List.of(plugin.getConfig(), plugin.features().config(),
                    plugin.shop().config(), plugin.cosmeticShop().config(),
                    plugin.cosmetics().config());
            for (var config : configs) {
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
            }
            return sb.append('}').toString();
        });
        send(exchange, 200, "application/json; charset=utf-8", json == null ? "{}" : json);
    }

    /** 请求体上限：配置/表单都不该超过 1 MB，超了直接 413，避免被超大请求撑爆内存。 */
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    /** 读请求体总时限 10 秒，超时按失败处理（慢速连接不能一直占线程）。 */
    private static final long BODY_TIMEOUT_NANOS = 10L * 1000L * 1000L * 1000L;

    /** 读取请求体（UTF-8）；失败时本方法已经写好响应并返回 null。 */
    private String readBody(HttpExchange exchange) throws IOException {
        String rawLength = exchange.getRequestHeaders().getFirst("Content-Length");
        long declared = -1L;
        if (rawLength != null && !rawLength.isBlank()) {
            try {
                declared = Long.parseLong(rawLength.trim());
            } catch (NumberFormatException ex) {
                send(exchange, 400, "text/plain; charset=utf-8", "Content-Length 无效");
                return null;
            }
            if (declared < 0 || declared > MAX_BODY_BYTES) {
                send(exchange, 413, "text/plain; charset=utf-8", "请求体过大（上限 1 MB）");
                return null;
            }
        }

        ExecutorService readers = bodyReaders;
        if (readers == null || readers.isShutdown()) {
            send(exchange, 503, "text/plain; charset=utf-8", "网页服务正在停止");
            return null;
        }
        InputStream input = exchange.getRequestBody();
        long expected = declared;
        Future<byte[]> future = readers.submit(() -> readBodyBytes(input, expected));
        try {
            byte[] bytes = future.get(BODY_TIMEOUT_NANOS, TimeUnit.NANOSECONDS);
            if (declared >= 0 && bytes.length != declared) {
                send(exchange, 400, "text/plain; charset=utf-8", "请求体不完整，已拒绝保存");
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (java.util.concurrent.TimeoutException ex) {
            future.cancel(true);
            send(exchange, 408, "text/plain; charset=utf-8", "读取请求体超时");
            exchange.close();
            return null;
        } catch (java.util.concurrent.ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof BodyTooLargeException) {
                send(exchange, 413, "text/plain; charset=utf-8", "请求体过大（上限 1 MB）");
            } else {
                plugin.getLogger().warning("读取网页请求体失败: "
                        + (cause == null ? ex.getMessage() : cause.getMessage()));
                send(exchange, 400, "text/plain; charset=utf-8", "读取请求体失败");
            }
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            send(exchange, 503, "text/plain; charset=utf-8", "网页请求被中断");
            return null;
        }
    }

    static byte[] readBodyBytes(InputStream input, long declared) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
                declared > 0 ? (int) Math.min(declared, 64 * 1024L) : 8192);
        byte[] buffer = new byte[8192];
        while (declared < 0 || out.size() < declared) {
            int remaining = declared < 0 ? buffer.length
                    : (int) Math.min(buffer.length, declared - out.size());
            int read = input.read(buffer, 0, Math.max(1, remaining));
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            if (out.size() > MAX_BODY_BYTES) {
                throw new BodyTooLargeException();
            }
        }
        return out.toByteArray();
    }

    static final class BodyTooLargeException extends IOException {
        private BodyTooLargeException() {
            super("request body too large");
        }
    }

    /** 表单提交：path=value&path2=value2，类型按原配置值推断。 */
    private void handleSet(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        if (!requirePost(exchange)) {
            return;
        }
        String body = readBody(exchange);
        if (body == null) {
            return;
        }
        Map<String, String> values = parseForm(body);
        String result = callSync(() -> {
            int applied = 0;
            int skipped = 0;
            for (var entry : values.entrySet()) {
                String path = entry.getKey();
                String raw = entry.getValue();
                if (SECRET_MASK.equals(raw)) {
                    // 页面没改这一项，保持数据库密码 / token 原值，不能被掩码覆盖
                    skipped++;
                    continue;
                }
                var target = path.startsWith("features.") ? plugin.features().config()
                        : path.startsWith("shop.") ? plugin.shop().config()
                        : path.startsWith("cosmetics-shop.") ? plugin.cosmeticShop().config()
                        : path.startsWith("cosmetics.") ? plugin.cosmetics().config()
                        : plugin.getConfig();
                Object current = target.get(path);
                try {
                    if (current instanceof Boolean) {
                        target.set(path, Boolean.parseBoolean(raw) || "on".equalsIgnoreCase(raw));
                    } else if (current instanceof Integer) {
                        target.set(path, Integer.parseInt(raw.trim()));
                    } else if (current instanceof Long) {
                        target.set(path, Long.parseLong(raw.trim()));
                    } else if (current instanceof Double) {
                        target.set(path, Double.parseDouble(raw.trim()));
                    } else if (current instanceof List<?>) {
                        List<String> list = new ArrayList<>();
                        for (String item : raw.split("\n")) {
                            if (!item.isBlank()) {
                                list.add(item.trim());
                            }
                        }
                        target.set(path, list);
                    } else {
                        target.set(path, raw);
                    }
                    applied++;
                } catch (NumberFormatException ex) {
                    plugin.getLogger().warning("网页提交的 " + path + " 不是数字: " + raw);
                }
            }
            plugin.saveConfig();
            plugin.features().save();
            plugin.shop().save();
            plugin.cosmeticShop().save();
            plugin.cosmetics().save();
            plugin.reload();
            return applied + " 项已保存"
                    + (skipped > 0 ? "（" + skipped + " 项敏感字段保持不变）" : "");
        });
        send(exchange, 200, "text/plain; charset=utf-8", result == null ? "超时" : result);
    }

    /**
     * 把 YAML 文本里的敏感值替换成掩码。
     *
     * <p>网页编辑器要看到完整结构才能编辑，但数据库密码和 web.token 不该明文回显：
     * 截图、录屏、共享屏幕都会外泄。行首键名命中敏感词的整行值会被替换成 {@code ***}。</p>
     */
    static String maskSecrets(String yaml) {
        StringBuilder out = new StringBuilder();
        for (String line : yaml.split("\n", -1)) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String key = line.substring(0, colon).trim();
                // 只处理最内层的键名（不带缩进层级判断，key 本身已足够）
                if (isSecretKey(key)) {
                    String indent = line.substring(0, line.length() - line.stripLeading().length());
                    String suffix = yamlComment(line.substring(colon + 1));
                    out.append(indent).append(key).append(": ").append(SECRET_MASK).append(suffix);
                } else {
                    out.append(line);
                }
            } else {
                out.append(line);
            }
            out.append('\n');
        }
        // split(-1) 会让末尾多出一个换行，去掉
        if (out.length() > 0) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    /**
     * 保存时把仍是掩码的敏感行还原成磁盘上的原值。
     *
     * <p>读取走 {@link #maskSecrets(String)}，所以编辑器里的密码显示为 {@code ***}；
     * 用户没改它就直接保存时，必须把真值写回去，否则密码会被掩码覆盖掉。</p>
     */
    static String restoreMaskedSecrets(String body, File existing) {
        if (body == null || !body.contains(SECRET_MASK)) {
            return body;
        }
        String original;
        try {
            original = Files.readString(existing.toPath(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return body;
        }
        Map<String, String> real = new java.util.HashMap<>();
        for (String line : original.split("\n", -1)) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String key = line.substring(0, colon).trim();
                if (isSecretKey(key)) {
                    String rawValue = line.substring(colon + 1);
                    int comment = yamlCommentIndex(rawValue);
                    String value = (comment >= 0 ? rawValue.substring(0, comment) : rawValue).trim();
                    real.put(key, value);
                }
            }
        }
        StringBuilder out = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String key = line.substring(0, colon).trim();
                String rawValue = line.substring(colon + 1);
                int comment = yamlCommentIndex(rawValue);
                String value = (comment >= 0 ? rawValue.substring(0, comment) : rawValue).trim();
                String suffix = comment >= 0 ? rawValue.substring(comment) : "";
                if (isSecretKey(key) && SECRET_MASK.equals(value) && real.containsKey(key)) {
                    String indent = line.substring(0, line.length() - line.stripLeading().length());
                    out.append(indent).append(key).append(": ").append(real.get(key)).append(suffix);
                } else {
                    out.append(line);
                }
            } else {
                out.append(line);
            }
            out.append('\n');
        }
        if (out.length() > 0) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static String yamlComment(String rawValue) {
        int index = yamlCommentIndex(rawValue);
        return index < 0 ? "" : rawValue.substring(index);
    }

    /** 找到引号外的行内注释起点，尽量不把密码里的 # 当成 YAML 注释。 */
    private static int yamlCommentIndex(String text) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c == '\'' || c == '"') && (i == 0 || text.charAt(i - 1) != '\\')) {
                if (quote == 0) {
                    quote = c;
                } else if (quote == c) {
                    quote = 0;
                }
            } else if (c == '#' && quote == 0 && (i == 0 || Character.isWhitespace(text.charAt(i - 1)))) {
                int start = i;
                while (start > 0 && Character.isWhitespace(text.charAt(start - 1))) {
                    start--;
                }
                return start;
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
        send(exchange, 200, "text/plain; charset=utf-8",
                maskSecrets(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
    }

    private void handleSave(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        if (!requirePost(exchange)) {
            return;
        }
        String body = readBody(exchange);
        if (body == null) {
            return;
        }
        File file = new File(plugin.getDataFolder(), "config.yml");
        body = restoreMaskedSecrets(body, file);
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(body);
        } catch (RuntimeException | org.bukkit.configuration.InvalidConfigurationException ex) {
            send(exchange, 400, "text/plain; charset=utf-8", "YAML 解析失败: " + ex.getMessage());
            return;
        }
        writeAtomically(file, body);
        PlatformScheduler.run(plugin, () -> {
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
        PlatformScheduler.run(plugin, () -> plugin.reload());
        send(exchange, 200, "text/plain; charset=utf-8", "已重载");
    }

    // ---------------- 动作 ----------------

    /** 封禁 / 禁言 / 踢人 / 审计日志查询。 */
    private void handleModeration(HttpExchange exchange) throws IOException {
        if (!guard(exchange)) {
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String action = query.getOrDefault("action", "log").toLowerCase(Locale.ROOT);
        String target = query.getOrDefault("player", "").trim();
        String reason = query.getOrDefault("reason", "").trim();
        if (action.equals("log")) {
            String json = "{\"entries\":" + plugin.moderation().auditLogJson(50) + "}";
            send(exchange, 200, "application/json; charset=utf-8", json);
            return;
        }
        if (!requirePost(exchange)) {
            return;
        }
        String result = callSync(() -> switch (action) {
            case "ban" -> plugin.moderation().ban(target, reason);
            case "unban" -> plugin.moderation().unban(target);
            case "mute" -> plugin.moderation().mute(target, reason);
            case "unmute" -> plugin.moderation().unmute(target);
            case "kick" -> plugin.moderation().kick(target, reason);
            default -> "未知管理操作: " + action;
        });
        send(exchange, 200, "text/plain; charset=utf-8", result == null ? "超时" : result);
    }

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
                PlatformScheduler.runAsync(plugin, () -> plugin.backups().create("网页"));
                yield "已在后台开始备份（结果看控制台日志，或用 /lb backup list 查看）";
            }
            case "backups" -> {
                List<String> backups = plugin.backups().list();
                yield backups.isEmpty() ? "还没有备份" : String.join(" | ", backups);
            }
            case "extensions" -> {
                List<String> extensions = plugin.extensions().describe();
                yield extensions.isEmpty() ? "还没有已加载扩展" : String.join(" | ", extensions);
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
                    public void done(List<int[]> points) {
                        LiteMap map = plugin.maps().active().orElse(null);
                        if (map != null) {
                            map.setSpawnPoints(points);
                            plugin.maps().save();
                        }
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
            case "rooms" -> {
                var all = plugin.privateRooms().rooms();
                if (all.isEmpty()) {
                    yield "当前没有活跃房间";
                }
                StringBuilder sb = new StringBuilder("活跃房间 " + all.size() + " 个：");
                for (var room : all) {
                    sb.append("<newline>").append(room.id())
                            .append(" 房主=").append(room.ownerName())
                            .append(" 成员=").append(room.members().size())
                            .append(" 码=").append(room.joinCode())
                            .append(room.duelRoom() ? " [约战]" : "");
                }
                yield sb.toString();
            }
            case "duel_queue" -> {
                yield "约战排队中：" + plugin.duels().queueSize() + " 人";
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
                return;
            }
            // 读取时敏感值是掩码，这里把原值还原，否则保存一次就把真实密码/token 写成 ***
            body = restoreMaskedSecrets(body, file);
            if (name.endsWith(".yml")) {
                try {
                    YamlConfiguration yaml = new YamlConfiguration();
                    yaml.loadFromString(body);
                } catch (RuntimeException | org.bukkit.configuration.InvalidConfigurationException ex) {
                    send(exchange, 400, "text/plain; charset=utf-8", "YAML 解析失败: " + ex.getMessage());
                    return;
                }
            }
            writeAtomically(file, body);
            PlatformScheduler.run(plugin, () -> {
                plugin.reload();
                if (name.equals("maps.yml")) {
                    plugin.maps().load();
                } else if (name.equals("boards.yml")) {
                    plugin.boards().reload();
                } else if (name.equals("npcs.yml")) {
                    plugin.npcs().load();
                } else if (name.equals("boost.yml")) {
                    plugin.boost().restart();
                } else if (name.equals("features.yml")) {
                    plugin.features().load();
                }
            });
            send(exchange, 200, "text/plain; charset=utf-8", "已保存 " + name);
            return;
        }

        if (!file.exists()) {
            send(exchange, 404, "text/plain; charset=utf-8", "文件不存在: " + name);
            return;
        }
        send(exchange, 200, "text/plain; charset=utf-8",
                maskSecrets(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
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
        String json;
        try {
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
            json = sb.append("]}").toString();
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("网页读取数据库排行榜失败: " + ex.getMessage());
            json = "{\"rows\":[]}";
        }
        send(exchange, 200, "application/json; charset=utf-8", json);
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
        return code;
    }

    private void handleLink(HttpExchange exchange) throws IOException {
        if (!hostAllowed(exchange) || !requirePost(exchange)) {
            return;
        }
        String remote = exchange.getRemoteAddress() == null ? "unknown"
                : exchange.getRemoteAddress().getAddress().getHostAddress();
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String code = query.getOrDefault("code", "").trim();

        // 按 IP 限速：5 分钟窗口内最多试 LINK_MAX_TRIES 次
        long now = System.currentTimeMillis();
        long[] slot = linkAttempts.get(remote);
        if (slot == null || now - slot[0] > LINK_WINDOW_MS) {
            slot = new long[]{now, 0};
            linkAttempts.put(remote, slot);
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
        linkAttempts.remove(remote);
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
        send(exchange, 200, "application/json; charset=utf-8", buildPlayerJson(uuid));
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
        send(exchange, 200, "text/plain; charset=utf-8", equipCosmetic(uuid, id));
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
        send(exchange, 200, "text/plain; charset=utf-8", unequipCosmetic(uuid, typeName));
    }

    private String equipCosmetic(UUID uuid, String id) {
        var cosmetic = plugin.cosmetics().get(id);
        if (cosmetic == null) {
            return "外观不存在: " + id;
        }
        com.litebrawl.data.Profile profile = profileOf(uuid);
        if (profile == null) {
            return "玩家数据读取失败，请稍后重试";
        }
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && !plugin.profiles().isAvailable(uuid)) {
            return "玩家数据尚未成功加载，已拒绝修改";
        }
        if (!profile.ownsCosmetic(cosmetic.id())) {
            return "你还没有购买这个外观";
        }
        profile.equipCosmetic(cosmetic.type().name(), cosmetic.id());
        saveProfile(uuid, profile);
        return "已装备 " + cosmetic.id();
    }

    private String unequipCosmetic(UUID uuid, String typeName) {
        var type = com.litebrawl.cosmetic.CosmeticType.byName(typeName);
        if (type == null) {
            return "未知类型: " + typeName;
        }
        com.litebrawl.data.Profile profile = profileOf(uuid);
        if (profile == null) {
            return "没有数据";
        }
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && !plugin.profiles().isAvailable(uuid)) {
            return "玩家数据尚未成功加载，已拒绝修改";
        }
        profile.equipCosmetic(type.name(), null);
        saveProfile(uuid, profile);
        return "已卸下 " + type.label();
    }

    private String buildPlayerJson(UUID uuid) {
        com.litebrawl.data.Profile profile = profileOf(uuid);
        if (profile == null) {
            return "{\"error\":\"没有数据\"}";
        }
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && !plugin.profiles().isAvailable(uuid)) {
            return "{\"error\":\"玩家数据正在加载或读取失败\"}";
        }
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"name\":").append(q(profile.getName()))
                .append(",\"online\":").append(online != null)
                .append(",\"coins\":").append(profile.getCoins())
                .append(",\"experience\":").append(profile.getExperience())
                .append(",\"level\":").append(plugin.profiles().levelOf(profile.getExperience()))
                .append(",\"kills\":").append(profile.getKills())
                .append(",\"deaths\":").append(profile.getDeaths())
                .append(",\"assists\":").append(profile.getAssists());
        // 成长数据：赛季 ELO / 段位 / 每日签到 / 任务进度
        var season = plugin.progression().season(online);
        sb.append(",\"season\":{")
                .append("\"id\":").append(q(season.season())).append(',')
                .append("\"elo\":").append(season.elo()).append(',')
                .append("\"wins\":").append(season.wins()).append(',')
                .append("\"losses\":").append(season.losses()).append(',')
                .append("\"rank\":").append(q(plain(season.rank().name())))
                .append("}");
        sb.append(",\"dailyAvailable\":").append(plugin.progression().dailyAvailable(online));
        sb.append(",\"quests\":[");
        boolean qFirst = true;
        for (var scope : com.litebrawl.progress.ProgressionService.Scope.values()) {
            for (var view : plugin.progression().quests(online, scope)) {
                if (!qFirst) {
                    sb.append(',');
                }
                qFirst = false;
                sb.append('{')
                        .append("\"id\":").append(q(view.def().id())).append(',')
                        .append("\"name\":").append(q(plain(view.def().name()))).append(',')
                        .append("\"scope\":").append(q(scope.name())).append(',')
                        .append("\"progress\":").append(view.progress()).append(',')
                        .append("\"target\":").append(view.def().target()).append(',')
                        .append("\"claimed\":").append(view.claimed())
                        .append('}');
            }
        }
        sb.append(']');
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
        return sb.append('}').append('}').toString();
    }

    private void unauthorizedPlayer(HttpExchange exchange) throws IOException {
        send(exchange, 401, "text/plain; charset=utf-8", "未绑定，先在游戏里打 /link");
    }

    private com.litebrawl.data.Profile profileOf(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            return plugin.profiles().get(online);
        }
        Storage.FindResult result = plugin.storage().find(uuid);
        return result.status() == Storage.FindStatus.FOUND ? result.profile() : null;
    }

    private void saveProfile(UUID uuid, com.litebrawl.data.Profile profile) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            plugin.profiles().saveAsync(profile);
        } else {
            plugin.storage().save(profile);
        }
    }

    // ---------------- 工具 ----------------

    private String callSync(java.util.function.Supplier<String> supplier) {
        try {
            Future<String> future = PlatformScheduler.callSync(plugin, supplier::get);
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
            long now = System.currentTimeMillis();
            long previous = lastTokenWarning.get();
            if (now - previous > 60_000L && lastTokenWarning.compareAndSet(previous, now)) {
                plugin.getLogger().warning("web.token 为空，网页管理接口全部拒绝；"
                        + "请在 config.yml 填一个随机值后 reload");
            }
            return false;
        }
        String provided = exchange.getRequestHeaders().getFirst("X-Token");
        if (provided == null || provided.isBlank()) {
            // 首页地址会带 ?token=...，前端读出来后转成 X-Token 头；
            // 这里允许一次性从查询参数读，否则按控制台打印的地址打开会全部 401
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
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
     * 只允许本机 Host，防止 DNS rebinding。
     *
     * <p>bind 127.0.0.1 只保证「连接来自本机」，而 DNS rebinding 能让外部网页
     * 用攻击者域名解析到 127.0.0.1 再请求本机服务，此时 Host 头是外部域名。</p>
     */
    private boolean hostAllowed(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(']') < colon) {
            h = h.substring(0, colon);
        }
        h = h.replace("[", "").replace("]", "");
        // 配置的域名白名单：用域名访问（尤其 HTTPS）时 Host 是域名，必须放行
        for (String allowed : plugin.settings().webAllowedHosts()) {
            if (allowed.equals(h)) {
                return true;
            }
        }
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("::1")
                || h.equals("0.0.0.0") || h.equals(plugin.settings().webBind().toLowerCase(Locale.ROOT));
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
            if (!sameOrigin(origin, host)) {
                send(exchange, 403, "text/plain; charset=utf-8", "Origin 不受信任");
                return false;
            }
        }
        return true;
    }

    /**
     * 浏览器表单只允许从当前页面自己的 Host 发起。
     *
     * <p>不能只信任 localhost：反向代理、公网 IP 和域名访问时，Origin 会是对外地址。
     * 同时也不能无条件放行 allowed-hosts，否则某个白名单域名可以向另一个白名单域名发 POST。</p>
     */
    static boolean sameOrigin(String origin, String hostHeader) {
        try {
            URI uri = new URI(origin);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) {
                return false;
            }
            Authority originAuthority = authority(uri.getRawAuthority(), scheme);
            Authority hostAuthority = authority(hostHeader, scheme);
            return originAuthority != null && hostAuthority != null
                    && originAuthority.host.equals(hostAuthority.host)
                    && originAuthority.port == hostAuthority.port;
        } catch (java.net.URISyntaxException ex) {
            return false;
        }
    }

    private static Authority authority(String raw, String scheme) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        int at = value.lastIndexOf('@');
        if (at >= 0) {
            value = value.substring(at + 1);
        }
        String host;
        int port = -1;
        if (value.startsWith("[")) {
            int close = value.indexOf(']');
            if (close < 0) {
                return null;
            }
            host = value.substring(1, close);
            if (close + 1 < value.length()) {
                if (value.charAt(close + 1) != ':') {
                    return null;
                }
                port = parsePort(value.substring(close + 2));
            }
        } else {
            int firstColon = value.indexOf(':');
            int lastColon = value.lastIndexOf(':');
            if (firstColon >= 0 && firstColon == lastColon) {
                host = value.substring(0, firstColon);
                port = parsePort(value.substring(firstColon + 1));
            } else {
                host = value;
            }
        }
        if (host.isBlank() || port == -2) {
            return null;
        }
        if (port < 0) {
            port = scheme.equals("https") ? 443 : 80;
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return new Authority(host, port);
    }

    private static int parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw);
            return port >= 1 && port <= 65535 ? port : -2;
        } catch (NumberFormatException ex) {
            return -2;
        }
    }

    private record Authority(String host, int port) {
    }

    private void unauthorized(HttpExchange exchange) throws IOException {
        send(exchange, 401, "text/plain; charset=utf-8", "token 无效");
    }

    /** 先完整写入同目录临时文件，再原子替换，避免进程中断留下半份 YAML。 */
    static void writeAtomically(File target, String body) throws IOException {
        java.nio.file.Path path = target.toPath().toAbsolutePath();
        java.nio.file.Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        java.nio.file.Path temp = Files.createTempFile(parent, target.getName() + ".", ".tmp");
        try {
            Files.writeString(temp, body, StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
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
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; script-src 'self' 'unsafe-inline'; "
                        + "style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; "
                        + "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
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
