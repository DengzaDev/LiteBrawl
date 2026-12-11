package com.litebrawl.data;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.Settings;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;

/**
 * 单连接的 JDBC 实现，同时支持 SQLite 与 MySQL。
 *
 * <p>小玩法服务器并发极低，用一条连接 + synchronized 串行化足够，
 * 好处是不用额外引入连接池依赖。</p>
 */
public final class SqlStorage implements Storage {

    private static final String COLUMNS = "uuid,name,coins,experience,kills,deaths,assists,updated_at,"
            + "cosmetics,settings,pending_items,quiver_bonus,delivered_batch";

    private final LiteBrawlPlugin plugin;
    private final Settings settings;

    private Connection connection;
    private boolean mysql;
    private String table;
    private String periodTable;

    public SqlStorage(LiteBrawlPlugin plugin, Settings settings) {
        this.plugin = plugin;
        this.settings = settings;
    }

    @Override
    public synchronized void init() throws Exception {
        this.mysql = "MYSQL".equals(settings.storageType());
        this.table = settings.mysqlTable();
        this.periodTable = settings.mysqlTable() + "_period";
        this.connection = open();
        createTable();
        createPeriodTable();
        repairColumnShift();
        plugin.getLogger().info("存储已连接: " + describe());
    }

    private Connection open() throws Exception {
        if (mysql) {
            Class.forName("com.mysql.cj.jdbc.Driver");
            String url = "jdbc:mysql://" + settings.mysqlHost() + ":" + settings.mysqlPort()
                    + "/" + settings.mysqlDatabase()
                    + "?useSSL=" + settings.mysqlUseSsl()
                    + "&allowPublicKeyRetrieval=true"
                    + "&createDatabaseIfNotExist=true"
                    + "&characterEncoding=utf8"
                    + "&serverTimezone=UTC";
            Properties props = new Properties();
            props.setProperty("user", settings.mysqlUser());
            props.setProperty("password", settings.mysqlPassword());
            return DriverManager.getConnection(url, props);
        }

        Class.forName("org.sqlite.JDBC");
        File folder = plugin.getDataFolder();
        if (!folder.exists() && !folder.mkdirs()) {
            throw new IOException("无法创建插件数据目录: " + folder.getAbsolutePath());
        }
        File db = new File(folder, "litebrawl.db");
        return DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
    }

    private void createTable() throws SQLException {
        for (String sql : schemaStatements(table, mysql)) {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(sql);
            } catch (SQLException ignored) {
                // ADD COLUMN 的列已经存在；CREATE TABLE IF NOT EXISTS 不会走到这里
            }
        }
    }

    /**
     * 建表 + 补列的全部 SQL（按顺序执行），SQLite 方言。
     *
     * <p>抽成静态方法是为了能对着真 SQLite 做迁移测试：老库（1.0.4 及更早）只有前 10 列，
     * 补列后必须能直接读写新列，且不动已有数据。</p>
     */
    static java.util.List<String> schemaStatements(String table) {
        return schemaStatements(table, false);
    }

    /**
     * 建表 + 补列的全部 SQL，按方言生成。
     *
     * <p><b>pending_items 的列类型分方言（N2）</b>：</p>
     * <ul>
     *   <li>MySQL：{@code VARCHAR(4096)} 在默认严格模式（{@code STRICT_TRANS_TABLES}）下
     *       超长会让**整行** INSERT/UPDATE 失败（硬币、经验、击杀一起不落库），
     *       改成 {@code TEXT}；MySQL 的 TEXT 不能带 DEFAULT，所以这里不写默认值。
     *       老库的列是 {@code VARCHAR(4096) NOT NULL DEFAULT ''}，用
     *       {@code MODIFY COLUMN} 原地放宽——该语句幂等（重复执行结果相同），
     *       不需要重建表，也不需要清库。</li>
     *   <li>SQLite：本来就不强制长度，{@code TEXT} 只是为了语义一致，老库不用动。</li>
     * </ul>
     *
     * <p>每条语句都单独执行、单独吞掉 {@code SQLException}（列已存在 / 类型已对），
     * 所以整份列表可以每次启动重复跑。</p>
     */
    static java.util.List<String> schemaStatements(String table, boolean mysql) {
        // MySQL 的 TEXT 不能带非 NULL 默认值；而且这里刻意用 NULL 而不是 NOT NULL：
        // 降级保存语句（numericInsertSql）只写数值列，如果 pending_items 是 NOT NULL 且无默认值，
        // 严格模式下那条 INSERT 会直接报 1364（Field 'pending_items' doesn't have a default value），
        // 降级路径就失去了意义。完整保存永远会显式写这一列，所以可空不影响一致性。
        String pendingType = mysql ? "TEXT NULL" : "TEXT NOT NULL DEFAULT ''";
        java.util.List<String> statements = new java.util.ArrayList<>(java.util.List.of(
                "CREATE TABLE IF NOT EXISTS " + table + " ("
                        + "uuid VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "name VARCHAR(32) NOT NULL,"
                        + "coins BIGINT NOT NULL DEFAULT 0,"
                        + "experience BIGINT NOT NULL DEFAULT 0,"
                        + "kills INT NOT NULL DEFAULT 0,"
                        + "deaths INT NOT NULL DEFAULT 0,"
                        + "assists INT NOT NULL DEFAULT 0,"
                        + "cosmetics VARCHAR(512) NOT NULL DEFAULT '',"
                        + "settings VARCHAR(512) NOT NULL DEFAULT '',"
                        + "pending_items " + pendingType + ","
                        + "quiver_bonus INT NOT NULL DEFAULT 0,"
                        + "delivered_batch BIGINT NOT NULL DEFAULT 0,"
                        + "updated_at BIGINT NOT NULL DEFAULT 0)",
                // 老版本数据库补列
                "ALTER TABLE " + table + " ADD COLUMN cosmetics VARCHAR(512) NOT NULL DEFAULT ''",
                "ALTER TABLE " + table + " ADD COLUMN settings VARCHAR(512) NOT NULL DEFAULT ''",
                // 已付费内容落盘（D1）。老库补列后默认值就是「没买过 / 没有待发放」，
                // 玩家已有的硬币、外观、设置不受影响，不需要清库。
                "ALTER TABLE " + table + " ADD COLUMN pending_items " + pendingType,
                "ALTER TABLE " + table + " ADD COLUMN quiver_bonus INT NOT NULL DEFAULT 0",
                // 发放批次号（R3）：重启后靠它比对，重复批次直接丢弃。
                // 老库补列后默认 0，表示「还没发过任何一批」。
                "ALTER TABLE " + table + " ADD COLUMN delivered_batch BIGINT NOT NULL DEFAULT 0"));
        if (mysql) {
            // 已经跑过旧版本建表的库：pending_items 还是 VARCHAR(4096)，原地放宽成 TEXT。
            // 新库则是「TEXT 改成 TEXT」，结果相同 —— 这条语句可以每次启动重复执行。
            statements.add("ALTER TABLE " + table + " MODIFY COLUMN pending_items TEXT NULL");
        }
        return java.util.List.copyOf(statements);
    }

    /** 保存语句（SQLite 用 UPSERT 模拟 MySQL 的 ON DUPLICATE KEY）。 */
    static String insertSql(String table, boolean mysql) {
        String values = "(" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";
        return mysql
                ? "INSERT INTO " + table + " " + values
                + " ON DUPLICATE KEY UPDATE name=VALUES(name),coins=VALUES(coins),"
                + "experience=VALUES(experience),kills=VALUES(kills),deaths=VALUES(deaths),"
                + "assists=VALUES(assists),cosmetics=VALUES(cosmetics),settings=VALUES(settings),"
                + "pending_items=VALUES(pending_items),quiver_bonus=VALUES(quiver_bonus),"
                + "delivered_batch=VALUES(delivered_batch),updated_at=VALUES(updated_at)"
                : "INSERT INTO " + table + " " + values
                + " ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,coins=excluded.coins,"
                + "experience=excluded.experience,kills=excluded.kills,deaths=excluded.deaths,"
                + "assists=excluded.assists,cosmetics=excluded.cosmetics,settings=excluded.settings,"
                + "pending_items=excluded.pending_items,quiver_bonus=excluded.quiver_bonus,"
                + "delivered_batch=excluded.delivered_batch,updated_at=excluded.updated_at";
    }

    /**
     * 修 1.9.2 及更早版本写错列顺序留下的脏数据。
     *
     * <p>那时候参数顺序是 updated_at/cosmetics/settings 错位的，
     * 导致 cosmetics 值写进了 updated_at、settings 值写进了 cosmetics、时间戳写进了 settings。
     * SQLite 里这三个值正好是一次轮换，可以一条 SQL 原地还原（右侧全部取旧值）。</p>
     */
    private void repairColumnShift() {
        if (mysql) {
            // MySQL 的 BIGINT 列会直接拒绝字符串，写不进去，不需要修
            return;
        }
        String sql = "UPDATE " + table + " SET"
                + " cosmetics = updated_at,"
                + " settings = cosmetics,"
                + " updated_at = settings"
                + " WHERE typeof(updated_at) = 'text'";
        try (Statement st = connection.createStatement()) {
            int fixed = st.executeUpdate(sql);
            if (fixed > 0) {
                plugin.getLogger().info("修复了 " + fixed + " 条错位的历史数据（外观/设置列）");
            }
        } catch (SQLException ex) {
            plugin.getLogger().warning("修复错位数据失败: " + ex.getMessage());
        }
    }

    private void createPeriodTable() throws SQLException {
        String ddl = "CREATE TABLE IF NOT EXISTS " + periodTable + " ("
                + "uuid VARCHAR(36) NOT NULL,"
                + "name VARCHAR(32) NOT NULL,"
                + "period_key VARCHAR(24) NOT NULL,"
                + "kills INT NOT NULL DEFAULT 0,"
                + "deaths INT NOT NULL DEFAULT 0,"
                + "PRIMARY KEY (uuid, period_key))";
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(ddl);
        }
    }

    /**
     * 删除结束时间早于「今天 - keepDays」的历史周期数据。
     *
     * <p>周期键形如 {@code d:2026-11-01} / {@code w:2026-W44} / {@code m:2026-11} / {@code y:2026}，
     * 统一换算成该周期的**结束日期**再比较，所以一条规则就能覆盖四种粒度。</p>
     *
     * <p>用结束日期而不是起始日期：年榜起始是 1 月 1 日，按起始算会在年中就把
     * **当前这一年的年榜**判成过期删掉；按结束算，正在累积的那一期一定还没结束，不会被删。</p>
     *
     * @return 实际删除的行数；keepDays &lt;= 0 时直接返回 0（表示不清理）
     */
    public synchronized int purgeOldPeriods(int keepDays) {
        if (keepDays <= 0) {
            return 0;
        }
        LocalDate cutoff = LocalDate.now().minusDays(keepDays);
        List<String> expired = new ArrayList<>();
        try {
            ensureOpen();
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT DISTINCT period_key FROM " + periodTable)) {
                while (rs.next()) {
                    String key = rs.getString(1);
                    LocalDate end = periodEnd(key);
                    // 解析不出来的键一律保留，宁可留着也不要误删
                    if (end != null && end.isBefore(cutoff)) {
                        expired.add(key);
                    }
                }
            }
            if (expired.isEmpty()) {
                return 0;
            }
            int removed = 0;
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM " + periodTable + " WHERE period_key = ?")) {
                for (String key : expired) {
                    ps.setString(1, key);
                    removed += ps.executeUpdate();
                }
            }
            return removed;
        } catch (SQLException e) {
            plugin.getLogger().warning("清理周期榜数据失败: " + e.getMessage());
            return 0;
        }
    }

    /** 把周期键换算成该周期的结束日期；无法识别返回 null。 */
    static LocalDate periodEnd(String key) {
        if (key == null || key.length() < 3) {
            return null;
        }
        try {
            String prefix = key.substring(0, 2);
            String body = key.substring(2);
            switch (prefix) {
                case "d:":
                    return LocalDate.parse(body, DateTimeFormatter.ISO_LOCAL_DATE);
                case "w:": {
                    int idx = body.indexOf("-W");
                    if (idx <= 0) {
                        return null;
                    }
                    int year = Integer.parseInt(body.substring(0, idx));
                    int week = Integer.parseInt(body.substring(idx + 2));
                    WeekFields wf = WeekFields.ISO;
                    // 1 月 4 日必定落在第 1 周，用它当锚点定位到该周周一，加 6 天到周日
                    return LocalDate.of(year, 1, 4)
                            .with(wf.weekOfWeekBasedYear(), week)
                            .with(wf.dayOfWeek(), 1)
                            .plusDays(6);
                }
                case "m:":
                    return YearMonth.parse(body).atEndOfMonth();
                case "y:":
                    return LocalDate.of(Integer.parseInt(body), 12, 31);
                default:
                    return null;
            }
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 备份：SQLite 用 {@code VACUUM INTO} 导出一份一致的副本（运行中也安全）；
     * MySQL 无法在进程内安全导出，返回 false 由调用方说明。
     */
    @Override
    public synchronized boolean backupTo(File target) {
        if (mysql || target == null) {
            return false;
        }
        if (target.exists() && !target.delete()) {
            return false;
        }
        try {
            ensureOpen();
            // VACUUM INTO 的目标必须不存在；路径里的单引号需要转义
            String path = target.getAbsolutePath().replace("'", "''");
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("VACUUM INTO '" + path + "'");
            }
            return target.exists();
        } catch (SQLException e) {
            plugin.getLogger().warning("导出数据库快照失败: " + e.getMessage());
            return false;
        }
    }

    /** 进程内导出：只有 SQLite 的 {@code VACUUM INTO} 能做到一致副本。 */
    @Override
    public boolean supportsInProcessExport() {
        return !mysql;
    }

    private void ensureOpen() throws SQLException {
        if (connection == null || connection.isClosed()) {
            try {
                connection = open();
            } catch (Exception e) {
                throw new SQLException("重新连接数据库失败", e);
            }
        }
    }

    @Override
    public synchronized FindResult find(UUID uuid) {
        try {
            ensureOpen();
        } catch (SQLException e) {
            // 连不上库 ≠ 没有这个玩家：必须让调用方看到 failed，否则会把占位档案标成"已载入"
            return FindResult.failed("无法连接数据库: " + e.getMessage(), e);
        }
        return findIn(connection, table, uuid);
    }

    /**
     * 真正的查询与行映射。
     *
     * <p>抽成静态方法有两个目的：一是让单元测试能对着真 SQLite 覆盖
     * 「有行 / 无行 / 表坏掉」三种结果（不需要 Bukkit），二是把
     * {@code SQLException} 的归宿固定成 {@link FindResult#failed}——
     * 原来这里是 {@code catch → Optional.empty()}，正好等于"查无此人"（N1）。</p>
     */
    static FindResult findIn(Connection connection, String table, UUID uuid) {
        String sql = "SELECT name,coins,experience,kills,deaths,assists,cosmetics,settings,"
                + "pending_items,quiver_bonus,delivered_batch FROM " + table + " WHERE uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return FindResult.missing();
                }
                Profile profile = new Profile(uuid, rs.getString("name"));
                // 先标记为已载入：下面的 setter 就不会把「载入期间的改动」记成增量（N4）
                profile.markHydrated();
                profile.setCoins(rs.getLong("coins"));
                profile.setExperience(rs.getLong("experience"));
                profile.setKills(rs.getInt("kills"));
                profile.setDeaths(rs.getInt("deaths"));
                profile.setAssists(rs.getInt("assists"));
                profile.loadCosmetics(rs.getString("cosmetics"));
                profile.loadSettings(rs.getString("settings"));
                profile.loadPendingItems(rs.getString("pending_items"));
                profile.setQuiverBonus(rs.getInt("quiver_bonus"));
                profile.setDeliveredBatch(rs.getLong("delivered_batch"));
                profile.markHydrated();
                return FindResult.found(profile);
            }
        } catch (SQLException e) {
            return FindResult.failed("读取玩家数据失败: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized boolean save(Profile profile) {
        if (profile == null) {
            return false;
        }
        // 存档层的最后一道闸：未载入的占位档案写进去就是把真实余额清零。
        // 调用方（ProfileService / 网页）本来就有守卫，这里再判一次，避免以后新增调用点绕过（N1 旁路）。
        if (!profile.isHydrated()) {
            plugin.getLogger().warning("拒绝保存未载入完成的玩家档案: " + profile.getUuid()
                    + "（读库失败或仍在载入）");
            return false;
        }
        // 先取一致快照：保存线程不再触碰可变的 Profile 本体，
        // 避免保存途中主线程改钱/换外观读到撕裂的数据或抛 ConcurrentModificationException
        Profile.Snapshot snap = profile.snapshot();
        if (snap.droppedPendingItems > 0) {
            plugin.getLogger().warning("待发放道具超出单列容量，已丢弃最末 "
                    + snap.droppedPendingItems + " 件 (" + snap.uuid + ")"
                    + "；请提醒玩家先进战场消耗待发放道具");
        }
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(insertSql(table, mysql))) {
                bindFull(ps, snap);
                ps.executeUpdate();
                // 只在快照之后没人改过时才清脏标记，否则那次修改会丢
                profile.markSaved(snap.revision);
                return true;
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("保存玩家数据失败 (" + snap.uuid + "): " + e.getMessage());
            return saveNumbersOnly(snap, e);
        }
    }

    /** 整行写入的参数绑定；顺序必须和 {@link #COLUMNS} 完全一致。 */
    private static void bindFull(PreparedStatement ps, Profile.Snapshot snap) throws SQLException {
        int i = 1;
        ps.setString(i++, snap.uuid.toString());
        ps.setString(i++, snap.name);
        ps.setLong(i++, snap.coins);
        ps.setLong(i++, snap.experience);
        ps.setInt(i++, snap.kills);
        ps.setInt(i++, snap.deaths);
        ps.setInt(i++, snap.assists);
        // 顺序必须和 COLUMNS 完全一致：assists -> updated_at -> cosmetics -> settings -> 新列
        ps.setLong(i++, System.currentTimeMillis());
        ps.setString(i++, snap.cosmetics);
        ps.setString(i++, snap.settings);
        ps.setString(i++, snap.pendingItems);
        ps.setInt(i++, snap.quiverBonus);
        ps.setLong(i, snap.deliveredBatch);
    }

    /**
     * 降级保存：整行写不进去时，至少把硬币/经验/击杀这些**数值列**写进去。
     *
     * <p>N2 的原状是「一个坏字段拖死整行」：pending_items 超长 → 整条 UPDATE 失败 →
     * 该玩家此后每一次自动存档都不落库，等于收益永久冻结。这里把文本列摘出去再写一遍，
     * 代价是文本列（外观/设置/待发放）这轮不落库，所以**不清 dirty**，
     * 下一轮自动存档会再试一次完整的整行写。</p>
     *
     * @return 数值列是否写成功（false 表示库彻底不可用）
     */
    private boolean saveNumbersOnly(Profile.Snapshot snap, SQLException cause) {
        try {
            try (PreparedStatement ps = connection.prepareStatement(numericInsertSql(table, mysql))) {
                int i = 1;
                ps.setString(i++, snap.uuid.toString());
                ps.setString(i++, snap.name);
                ps.setLong(i++, snap.coins);
                ps.setLong(i++, snap.experience);
                ps.setInt(i++, snap.kills);
                ps.setInt(i++, snap.deaths);
                ps.setInt(i++, snap.assists);
                ps.setLong(i, System.currentTimeMillis());
                ps.executeUpdate();
            }
            plugin.getLogger().warning("已降级保存玩家数值列 (" + snap.uuid
                    + ")，外观/设置/待发放这轮未落库，稍后重试: " + cause.getMessage());
            return true;
        } catch (SQLException degraded) {
            plugin.getLogger().warning("降级保存数值列也失败 (" + snap.uuid + "): " + degraded.getMessage());
            return false;
        }
    }

    /**
     * 只写数值列的 UPSERT（降级路径用；不含 cosmetics/settings/pending_items）。
     * 抽成静态方法是为了让测试能断言「占位符数量对得上、且没有引用坏字段」。
     */
    static String numericInsertSql(String table, boolean mysql) {
        String columns = "uuid,name,coins,experience,kills,deaths,assists,updated_at";
        String values = "(" + columns + ") VALUES (?,?,?,?,?,?,?,?)";
        return mysql
                ? "INSERT INTO " + table + " " + values
                + " ON DUPLICATE KEY UPDATE name=VALUES(name),coins=VALUES(coins),"
                + "experience=VALUES(experience),kills=VALUES(kills),deaths=VALUES(deaths),"
                + "assists=VALUES(assists),updated_at=VALUES(updated_at)"
                : "INSERT INTO " + table + " " + values
                + " ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,coins=excluded.coins,"
                + "experience=excluded.experience,kills=excluded.kills,deaths=excluded.deaths,"
                + "assists=excluded.assists,updated_at=excluded.updated_at";
    }

    @Override
    public synchronized List<Profile> top(String column, int limit) {
        String order = switch (column == null ? "" : column.toLowerCase(Locale.ROOT)) {
            case "coins" -> "coins";
            case "experience", "level" -> "experience";
            case "deaths" -> "deaths";
            case "assists" -> "assists";
            default -> "kills";
        };
        String sql = "SELECT name,coins,experience,kills,deaths,assists FROM " + table
                + " ORDER BY " + order + " DESC, name ASC LIMIT ?";
        List<Profile> result = new ArrayList<>();
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    int index = 0;
                    while (rs.next()) {
                        Profile profile = new Profile(new UUID(0L, ++index), rs.getString("name"));
                        profile.setCoins(rs.getLong("coins"));
                        profile.setExperience(rs.getLong("experience"));
                        profile.setKills(rs.getInt("kills"));
                        profile.setDeaths(rs.getInt("deaths"));
                        profile.setAssists(rs.getInt("assists"));
                        profile.setDirty(false);
                        result.add(profile);
                    }
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("读取排行榜失败: " + e.getMessage());
        }
        return result;
    }

    @Override
    public synchronized void close() throws Exception {
        if (connection != null && !connection.isClosed()) {
            connection.close();
        }
        connection = null;
    }

    @Override
    public synchronized void recordStat(UUID uuid, String name, String periodKey, String column, int delta) {
        if (periodKey == null || delta == 0) {
            return;
        }
        String col = "deaths".equalsIgnoreCase(column) ? "deaths" : "kills";
        String sql = mysql
                ? "INSERT INTO " + periodTable + " (uuid,name,period_key,kills,deaths) VALUES (?,?,?,?,?)"
                + " ON DUPLICATE KEY UPDATE name=VALUES(name), "
                + col + "=" + col + "+VALUES(" + col + ")"
                : "INSERT INTO " + periodTable + " (uuid,name,period_key,kills,deaths) VALUES (?,?,?,?,?)"
                + " ON CONFLICT(uuid,period_key) DO UPDATE SET name=excluded.name, "
                + col + "=" + col + "+excluded." + col;
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, uuid.toString());
                ps.setString(2, name);
                ps.setString(3, periodKey);
                ps.setInt(4, col.equals("kills") ? delta : 0);
                ps.setInt(5, col.equals("deaths") ? delta : 0);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("写入周期统计失败: " + e.getMessage());
        }
    }

    @Override
    public synchronized List<Profile> topPeriod(String periodKey, String column, int limit) {
        String order = "deaths".equalsIgnoreCase(column) ? "deaths" : "kills";
        String sql = "SELECT name, " + order + " AS value FROM " + periodTable
                + " WHERE period_key = ? ORDER BY value DESC, name ASC LIMIT ?";
        List<Profile> result = new ArrayList<>();
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, periodKey);
                ps.setInt(2, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    int index = 0;
                    while (rs.next()) {
                        Profile profile = new Profile(new UUID(0L, ++index), rs.getString("name"));
                        int value = rs.getInt("value");
                        if (order.equals("kills")) {
                            profile.setKills(value);
                        } else {
                            profile.setDeaths(value);
                        }
                        profile.setDirty(false);
                        result.add(profile);
                    }
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("读取周期榜失败: " + e.getMessage());
        }
        return result;
    }

    @Override
    public String describe() {
        if (mysql) {
            return "MySQL " + settings.mysqlHost() + ":" + settings.mysqlPort()
                    + "/" + settings.mysqlDatabase() + " (表 " + table + ")";
        }
        return "SQLite " + new File(plugin.getDataFolder(), "litebrawl.db").getAbsolutePath();
    }
}
