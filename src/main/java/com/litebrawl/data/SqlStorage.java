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

    private static final String COLUMNS =
            "uuid,name,coins,experience,kills,deaths,assists,updated_at,cosmetics,settings,"
                    + "quiver_bonus,pending_items,private_room_unlocked";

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
        String ddl = playerTableSql(table);
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(ddl);
        }
        // 老版本数据库补列（已经存在会抛错，忽略即可）
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table
                    + " ADD COLUMN cosmetics VARCHAR(512) NOT NULL DEFAULT ''");
        } catch (SQLException ignored) {
            // 列已存在
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table
                    + " ADD COLUMN settings VARCHAR(512) NOT NULL DEFAULT ''");
        } catch (SQLException ignored) {
            // 列已存在
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table
                    + " ADD COLUMN quiver_bonus INT NOT NULL DEFAULT 0");
        } catch (SQLException ignored) {
            // 列已存在
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table
                    + " ADD COLUMN pending_items TEXT");
        } catch (SQLException ignored) {
            // 列已存在
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table
                    + " ADD COLUMN private_room_unlocked INT NOT NULL DEFAULT 0");
        } catch (SQLException ignored) {
            // 列已存在
        }
        widenCosmeticsColumn();
        widenSettingsColumn();
        verifyPlayerColumns();
    }

    static String playerTableSql(String table) {
        return "CREATE TABLE IF NOT EXISTS " + table + " ("
                + "uuid VARCHAR(36) NOT NULL PRIMARY KEY,"
                + "name VARCHAR(32) NOT NULL,"
                + "coins BIGINT NOT NULL DEFAULT 0,"
                + "experience BIGINT NOT NULL DEFAULT 0,"
                + "kills INT NOT NULL DEFAULT 0,"
                + "deaths INT NOT NULL DEFAULT 0,"
                + "assists INT NOT NULL DEFAULT 0,"
                // 已拥有外观会持续增加，固定长度会在购齐后触发 Data truncation。
                + "cosmetics TEXT NOT NULL,"
                // 扩展会向 settings 写入布局和自动购买方案，固定长度会截断。
                + "settings TEXT NOT NULL,"
                + "quiver_bonus INT NOT NULL DEFAULT 0,"
                + "pending_items TEXT,"
                + "private_room_unlocked INT NOT NULL DEFAULT 0,"
                + "updated_at BIGINT NOT NULL DEFAULT 0)";
    }

    /**
     * 旧版 MySQL 表的 cosmetics 列是 VARCHAR(512)。玩家拥有足够多的外观后，
     * 整串会超过 512 字符，导致之后每次保存都失败。这里在启动阶段原地扩成 TEXT。
     */
    private void widenCosmeticsColumn() throws SQLException {
        if (!mysql) {
            // SQLite 的 VARCHAR 不强制截断；只升级新表的列类型即可。
            return;
        }
        String dataType = null;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT DATA_TYPE FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = ? AND COLUMN_NAME = 'cosmetics'")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    dataType = rs.getString(1);
                }
            }
        }
        if (dataType == null) {
            throw new SQLException("无法确认 cosmetics 列类型: " + table);
        }
        if (!requiresCosmeticsTextMigration(dataType)) {
            return;
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table + " MODIFY COLUMN cosmetics TEXT NOT NULL");
        }
        plugin.getLogger().info("已将 " + table + ".cosmetics 从 " + dataType + " 升级为 TEXT");
    }

    static boolean requiresCosmeticsTextMigration(String dataType) {
        if (dataType == null) {
            return true;
        }
        String normalized = dataType.toLowerCase(Locale.ROOT);
        return !"text".equals(normalized)
                && !"mediumtext".equals(normalized)
                && !"longtext".equals(normalized);
    }

    /** 旧版 MySQL 的 settings 只能是短串；扩展布局和购买队列需要升级为 TEXT。 */
    private void widenSettingsColumn() throws SQLException {
        if (!mysql) {
            return;
        }
        String dataType = null;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT DATA_TYPE FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = ? AND COLUMN_NAME = 'settings'")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    dataType = rs.getString(1);
                }
            }
        }
        if (dataType == null) {
            throw new SQLException("无法确认 settings 列类型: " + table);
        }
        if (!requiresSettingsTextMigration(dataType)) {
            return;
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table + " MODIFY COLUMN settings TEXT NOT NULL");
        }
        plugin.getLogger().info("已将 " + table + ".settings 从 " + dataType + " 升级为 TEXT");
    }

    static boolean requiresSettingsTextMigration(String dataType) {
        if (dataType == null) {
            return true;
        }
        String normalized = dataType.toLowerCase(Locale.ROOT);
        return !"text".equals(normalized)
                && !"mediumtext".equals(normalized)
                && !"longtext".equals(normalized);
    }

    /** 迁移失败时必须在启动阶段报错，不能等玩家进服读档才发现缺列。 */
    private void verifyPlayerColumns() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet ignored = st.executeQuery(
                     "SELECT cosmetics,settings,quiver_bonus,pending_items,private_room_unlocked FROM "
                             + table
                             + " WHERE 1 = 0")) {
            // 查询本身成功就说明这些列都存在
        }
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
    public synchronized List<Profile> all() {
        String sql = "SELECT uuid,name,coins,experience,kills,deaths,assists,cosmetics,settings,"
                + "quiver_bonus,pending_items,private_room_unlocked FROM " + table;
        List<Profile> result = new ArrayList<>();
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Profile profile = new Profile(
                            UUID.fromString(rs.getString("uuid")), rs.getString("name"));
                    profile.setCoins(rs.getLong("coins"));
                    profile.setExperience(rs.getLong("experience"));
                    profile.setKills(rs.getInt("kills"));
                    profile.setDeaths(rs.getInt("deaths"));
                    profile.setAssists(rs.getInt("assists"));
                    profile.loadCosmetics(rs.getString("cosmetics"));
                    profile.loadSettings(rs.getString("settings"));
                    profile.loadPurchaseState(rs.getInt("quiver_bonus"),
                            rs.getString("pending_items"),
                            rs.getInt("private_room_unlocked") != 0);
                    profile.setDirty(false);
                    result.add(profile);
                }
            }
        } catch (SQLException | IllegalArgumentException e) {
            plugin.getLogger().warning("读取全部玩家数据失败: " + e.getMessage());
        }
        return result;
    }

    @Override
    public synchronized FindResult find(UUID uuid) {
        String sql = "SELECT name,coins,experience,kills,deaths,assists,cosmetics,settings,"
                + "quiver_bonus,pending_items,private_room_unlocked FROM " + table + " WHERE uuid = ?";
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return FindResult.notFound();
                    }
                    Profile profile = new Profile(uuid, rs.getString("name"));
                    profile.setCoins(rs.getLong("coins"));
                    profile.setExperience(rs.getLong("experience"));
                    profile.setKills(rs.getInt("kills"));
                    profile.setDeaths(rs.getInt("deaths"));
                    profile.setAssists(rs.getInt("assists"));
                    profile.loadCosmetics(rs.getString("cosmetics"));
                    profile.loadSettings(rs.getString("settings"));
                    profile.loadPurchaseState(rs.getInt("quiver_bonus"), rs.getString("pending_items"),
                            rs.getInt("private_room_unlocked") != 0);
                    profile.setDirty(false);
                    return FindResult.found(profile);
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("读取玩家数据失败 (" + uuid + "): " + e.getMessage());
            return FindResult.failed(e.getMessage());
        }
    }

    @Override
    public synchronized void save(Profile profile) {
        String sql = insertSql(table, mysql);
        // 先取一致快照：保存线程不再触碰可变的 Profile 本体，
        // 避免保存途中主线程改钱/换外观读到撕裂的数据或抛 ConcurrentModificationException
        Profile.Snapshot snap = profile.snapshot();
        try {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                int i = 1;
                ps.setString(i++, snap.uuid.toString());
                ps.setString(i++, snap.name);
                ps.setLong(i++, snap.coins);
                ps.setLong(i++, snap.experience);
                ps.setInt(i++, snap.kills);
                ps.setInt(i++, snap.deaths);
                ps.setInt(i++, snap.assists);
                // 顺序必须和 COLUMNS 完全一致：assists -> updated_at -> cosmetics -> settings
                ps.setLong(i++, System.currentTimeMillis());
                ps.setString(i++, snap.cosmetics);
                ps.setString(i++, snap.settings);
                ps.setInt(i++, snap.quiverBonus);
                ps.setString(i++, snap.pendingItems);
                ps.setInt(i, snap.privateRoomUnlocked ? 1 : 0);
                ps.executeUpdate();
                // 只在快照之后没人改过时才清脏标记，否则那次修改会丢
                profile.markSaved(snap.revision);
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("保存玩家数据失败 (" + snap.uuid + "): " + e.getMessage());
        }
    }

    static String insertSql(String table, boolean mysql) {
        String values = "(" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";
        return mysql
                ? "INSERT INTO " + table + " " + values
                + " ON DUPLICATE KEY UPDATE name=VALUES(name),coins=VALUES(coins),"
                + "experience=VALUES(experience),kills=VALUES(kills),deaths=VALUES(deaths),"
                + "assists=VALUES(assists),cosmetics=VALUES(cosmetics),settings=VALUES(settings),"
                + "quiver_bonus=VALUES(quiver_bonus),pending_items=VALUES(pending_items),"
                + "private_room_unlocked=VALUES(private_room_unlocked),updated_at=VALUES(updated_at)"
                : "INSERT INTO " + table + " " + values
                + " ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,coins=excluded.coins,"
                + "experience=excluded.experience,kills=excluded.kills,deaths=excluded.deaths,"
                + "assists=excluded.assists,cosmetics=excluded.cosmetics,settings=excluded.settings,"
                + "quiver_bonus=excluded.quiver_bonus,pending_items=excluded.pending_items,"
                + "private_room_unlocked=excluded.private_room_unlocked,"
                + "updated_at=excluded.updated_at";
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
