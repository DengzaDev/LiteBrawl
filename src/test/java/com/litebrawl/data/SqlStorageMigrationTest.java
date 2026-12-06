package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 老库平滑升级：对着真 SQLite 执行生产用的建表/补列/写入语句。
 *
 * <p>SQL 全部取自 {@link SqlStorage}（不是测试里另抄一份），所以能真的守住
 * 「列顺序、占位符个数、ADD COLUMN 默认值」这三处最容易写错的地方。</p>
 */
class SqlStorageMigrationTest {

    private static final String TABLE = "litebrawl_profiles";

    /** 1.0.4 及更早的库结构：没有 pending_items / quiver_bonus。 */
    private static void createLegacyTable(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("CREATE TABLE " + TABLE + " ("
                    + "uuid VARCHAR(36) NOT NULL PRIMARY KEY,"
                    + "name VARCHAR(32) NOT NULL,"
                    + "coins BIGINT NOT NULL DEFAULT 0,"
                    + "experience BIGINT NOT NULL DEFAULT 0,"
                    + "kills INT NOT NULL DEFAULT 0,"
                    + "deaths INT NOT NULL DEFAULT 0,"
                    + "assists INT NOT NULL DEFAULT 0,"
                    + "cosmetics VARCHAR(512) NOT NULL DEFAULT '',"
                    + "settings VARCHAR(512) NOT NULL DEFAULT '',"
                    + "updated_at BIGINT NOT NULL DEFAULT 0)");
        }
    }

    private static void migrate(Connection connection) throws SQLException {
        for (String sql : SqlStorage.schemaStatements(TABLE)) {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(sql);
            } catch (SQLException ignored) {
                // 列已存在（这正是迁移语句的正确行为）
            }
        }
    }

    @Test
    @DisplayName("老库升到新结构：老数据完好，新列取默认值，且能重复执行")
    void legacyDatabaseUpgradesInPlace() throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createLegacyTable(connection);
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO " + TABLE + " (uuid,name,coins,experience,kills,deaths,assists,"
                            + "cosmetics,settings,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, uuid.toString());
                ps.setString(2, "老玩家");
                ps.setLong(3, 500);
                ps.setLong(4, 120);
                ps.setInt(5, 7);
                ps.setInt(6, 3);
                ps.setInt(7, 1);
                ps.setString(8, "title_slayer");
                ps.setString(9, "sidebar=true");
                ps.setLong(10, 1700000000000L);
                ps.executeUpdate();
            }

            migrate(connection);
            // 重复执行不能报错，也不能改到数据（每次启动都会跑一遍）
            migrate(connection);

            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT name,coins,experience,cosmetics,settings,"
                         + "pending_items,quiver_bonus,delivered_batch FROM " + TABLE
                         + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next(), "老数据行必须还在");
                assertEquals("老玩家", rs.getString("name"));
                assertEquals(500, rs.getLong("coins"), "硬币不能被迁移清掉");
                assertEquals(120, rs.getLong("experience"));
                assertEquals("title_slayer", rs.getString("cosmetics"));
                assertEquals("sidebar=true", rs.getString("settings"));
                assertEquals("", rs.getString("pending_items"), "新列默认应为空");
                assertEquals(0, rs.getInt("quiver_bonus"), "新列默认应为 0");
                assertEquals(0, rs.getLong("delivered_batch"), "发放批次号默认应为 0（还没发过）");
            }
        }
    }

    @Test
    @DisplayName("迁移后用生产写入语句更新：13 个参数对得上，新列能写进去")
    void productionInsertSqlWritesNewColumns() throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createLegacyTable(connection);
            migrate(connection);

            String sql = SqlStorage.insertSql(TABLE, false);
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                int i = 1;
                ps.setString(i++, uuid.toString());
                ps.setString(i++, "新玩家");
                ps.setLong(i++, 900);
                ps.setLong(i++, 50);
                ps.setInt(i++, 2);
                ps.setInt(i++, 1);
                ps.setInt(i++, 0);
                ps.setLong(i++, System.currentTimeMillis());
                ps.setString(i++, "title_tycoon");
                ps.setString(i++, "tab=false");
                ps.setString(i++, "apple|APPLE|3|-|0|0");
                ps.setInt(i++, 2);
                ps.setLong(i, 7L);
                assertEquals(1, ps.executeUpdate());
            }

            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT coins,pending_items,quiver_bonus,delivered_batch FROM "
                         + TABLE + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next());
                assertEquals(900, rs.getLong("coins"));
                assertEquals("apple|APPLE|3|-|0|0", rs.getString("pending_items"));
                assertEquals(2, rs.getInt("quiver_bonus"));
                assertEquals(7L, rs.getLong("delivered_batch"), "发放批次号必须能写进去");
            }

            // 再写一次（同一个 uuid）走的是 UPSERT 分支，不能插出第二行
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                int i = 1;
                ps.setString(i++, uuid.toString());
                ps.setString(i++, "新玩家");
                ps.setLong(i++, 800);
                ps.setLong(i++, 50);
                ps.setInt(i++, 2);
                ps.setInt(i++, 1);
                ps.setInt(i++, 0);
                ps.setLong(i++, System.currentTimeMillis());
                ps.setString(i++, "");
                ps.setString(i++, "");
                ps.setString(i++, "");
                ps.setInt(i++, 0);
                ps.setLong(i, 9L);
                assertEquals(1, ps.executeUpdate());
            }
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) AS n FROM " + TABLE)) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt("n"), "同一个 uuid 只能有一行");
            }
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT coins,pending_items,quiver_bonus,delivered_batch FROM "
                         + TABLE + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next());
                assertEquals(800, rs.getLong("coins"), "UPSERT 必须覆盖成新值");
                assertEquals("", rs.getString("pending_items"), "发完货后队列要能被清空");
                assertEquals(0, rs.getInt("quiver_bonus"));
                assertEquals(9L, rs.getLong("delivered_batch"), "UPSERT 必须覆盖成新批次号");
            }
        }
    }

    @Test
    @DisplayName("列清单与写入占位符一一对应（13 列 = 13 个 ?）")
    void columnCountMatchesPlaceholders() {
        String sql = SqlStorage.insertSql(TABLE, false);
        int start = sql.indexOf("VALUES (") + "VALUES (".length();
        // 从占位符列表起点往后找闭合括号，别被后面的 ON CONFLICT(uuid) 干扰
        String values = sql.substring(start, sql.indexOf(')', start));
        assertEquals(13, values.split("\\?", -1).length - 1,
                "COLUMNS 加了列但占位符没跟上会直接写库失败");
    }

    @Test
    @DisplayName("R3：发放批次号列存在，老库补列后默认 0")
    void deliveredBatchColumnExists() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createLegacyTable(connection);
            migrate(connection);
            migrate(connection);

            String type = null;
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA table_info(" + TABLE + ")")) {
                while (rs.next()) {
                    if ("delivered_batch".equalsIgnoreCase(rs.getString("name"))) {
                        type = rs.getString("type");
                    }
                }
            }
            assertEquals("BIGINT", type == null ? null : type.toUpperCase(java.util.Locale.ROOT),
                    "发放批次号列必须存在（老库靠 ADD COLUMN 补上）");
        }
    }

    @Test
    @DisplayName("N2：pending_items 迁移后是 TEXT（SQLite 不强制长度，至少别再声明 4096）")
    void pendingItemsColumnBecomesText() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createLegacyTable(connection);
            migrate(connection);
            // 重复迁移不能把类型改回去
            migrate(connection);

            String type = null;
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA table_info(" + TABLE + ")")) {
                while (rs.next()) {
                    if ("pending_items".equalsIgnoreCase(rs.getString("name"))) {
                        type = rs.getString("type");
                    }
                }
            }
            assertEquals("TEXT", type == null ? null : type.toUpperCase(java.util.Locale.ROOT),
                    "待发放列必须放宽成 TEXT（MySQL 严格模式下 VARCHAR(4096) 超长会让整行保存失败）");
        }
    }

    @Test
    @DisplayName("N2：MySQL 方言才发 MODIFY COLUMN，列可空且不带 DEFAULT（TEXT 不能有默认值）")
    void mysqlDialectWidensWithModify() {
        java.util.List<String> sqlite = SqlStorage.schemaStatements(TABLE, false);
        java.util.List<String> mysql = SqlStorage.schemaStatements(TABLE, true);

        assertTrue(sqlite.stream().noneMatch(s -> s.contains("MODIFY COLUMN")),
                "SQLite 没有 MODIFY COLUMN 语法，加进去会每次启动刷一条报错");
        assertTrue(mysql.stream().anyMatch(s ->
                        s.startsWith("ALTER TABLE " + TABLE + " MODIFY COLUMN pending_items TEXT NULL")),
                "老 MySQL 库要能原地把 VARCHAR(4096) 放宽成 TEXT");
        assertTrue(mysql.stream().noneMatch(s -> s.contains("VARCHAR(4096)")),
                "MySQL 侧不能再出现 VARCHAR(4096)");
        assertTrue(mysql.stream().noneMatch(s -> s.contains("TEXT NOT NULL")),
                "TEXT 保持可空：降级写（只写数值列）时省略该列，严格模式才不会被 1364 挡住");
        assertTrue(mysql.stream().noneMatch(s -> s.contains("TEXT NULL DEFAULT")),
                "MySQL 的 TEXT 不能带 DEFAULT，否则建表/改表直接语法错误");
        // 迁移语句必须能重复执行：MODIFY 到同一个定义是幂等的，ADD COLUMN 的失败由调用方吞掉
        assertEquals(mysql.size(), SqlStorage.schemaStatements(TABLE, true).size());
    }

    @Test
    @DisplayName("N2：降级保存语句只写数值列（8 个占位符，不碰 pending_items）")
    void numericFallbackSqlIsIndependentOfTextColumns() {
        String sql = SqlStorage.numericInsertSql(TABLE, false);
        assertFalse(sql.contains("pending_items"), "降级写不能再去碰那个坏字段");
        assertFalse(sql.contains("cosmetics"));
        assertFalse(sql.contains("settings"));
        int start = sql.indexOf("VALUES (") + "VALUES (".length();
        String values = sql.substring(start, sql.indexOf(')', start));
        assertEquals(8, values.split("\\?", -1).length - 1,
                "uuid,name,coins,experience,kills,deaths,assists,updated_at");

        // MySQL 分支同样只写数值列
        String my = SqlStorage.numericInsertSql(TABLE, true);
        assertTrue(my.contains("ON DUPLICATE KEY UPDATE"));
        assertFalse(my.contains("pending_items"));
    }

    @Test
    @DisplayName("N2：降级写能把数值落进老库（真的执行一遍）")
    void numericFallbackWritesNumbers() throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createLegacyTable(connection);
            migrate(connection);

            Profile profile = new Profile(uuid, "玩家");
            profile.setCoins(321);
            profile.setExperience(99);
            profile.setKills(4);
            profile.markHydrated();
            Profile.Snapshot snapshot = profile.snapshot();

            try (PreparedStatement ps = connection.prepareStatement(
                    SqlStorage.numericInsertSql(TABLE, false))) {
                int i = 1;
                ps.setString(i++, snapshot.uuid.toString());
                ps.setString(i++, snapshot.name);
                ps.setLong(i++, snapshot.coins);
                ps.setLong(i++, snapshot.experience);
                ps.setInt(i++, snapshot.kills);
                ps.setInt(i++, snapshot.deaths);
                ps.setInt(i++, snapshot.assists);
                ps.setLong(i, System.currentTimeMillis());
                assertEquals(1, ps.executeUpdate());
            }

            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT coins,experience,kills,pending_items FROM "
                         + TABLE + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next());
                assertEquals(321, rs.getLong("coins"));
                assertEquals(99, rs.getLong("experience"));
                assertEquals(4, rs.getInt("kills"));
                assertEquals("", rs.getString("pending_items"), "新行没写文本列，取默认空串");
            }
        }
    }
}
