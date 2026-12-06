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
                         + "pending_items,quiver_bonus FROM " + TABLE + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next(), "老数据行必须还在");
                assertEquals("老玩家", rs.getString("name"));
                assertEquals(500, rs.getLong("coins"), "硬币不能被迁移清掉");
                assertEquals(120, rs.getLong("experience"));
                assertEquals("title_slayer", rs.getString("cosmetics"));
                assertEquals("sidebar=true", rs.getString("settings"));
                assertEquals("", rs.getString("pending_items"), "新列默认应为空");
                assertEquals(0, rs.getInt("quiver_bonus"), "新列默认应为 0");
            }
        }
    }

    @Test
    @DisplayName("迁移后用生产写入语句更新：12 个参数对得上，新列能写进去")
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
                ps.setInt(i, 2);
                assertEquals(1, ps.executeUpdate());
            }

            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT coins,pending_items,quiver_bonus FROM "
                         + TABLE + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next());
                assertEquals(900, rs.getLong("coins"));
                assertEquals("apple|APPLE|3|-|0|0", rs.getString("pending_items"));
                assertEquals(2, rs.getInt("quiver_bonus"));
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
                ps.setInt(i, 0);
                assertEquals(1, ps.executeUpdate());
            }
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) AS n FROM " + TABLE)) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt("n"), "同一个 uuid 只能有一行");
            }
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT coins,pending_items,quiver_bonus FROM "
                         + TABLE + " WHERE uuid = '" + uuid + "'")) {
                assertTrue(rs.next());
                assertEquals(800, rs.getLong("coins"), "UPSERT 必须覆盖成新值");
                assertEquals("", rs.getString("pending_items"), "发完货后队列要能被清空");
                assertEquals(0, rs.getInt("quiver_bonus"));
            }
        }
    }

    @Test
    @DisplayName("列清单与写入占位符一一对应（12 列 = 12 个 ?）")
    void columnCountMatchesPlaceholders() {
        String sql = SqlStorage.insertSql(TABLE, false);
        int start = sql.indexOf("VALUES (") + "VALUES (".length();
        // 从占位符列表起点往后找闭合括号，别被后面的 ON CONFLICT(uuid) 干扰
        String values = sql.substring(start, sql.indexOf(')', start));
        assertEquals(12, values.split("\\?", -1).length - 1,
                "COLUMNS 加了列但占位符没跟上会直接写库失败");
    }
}
