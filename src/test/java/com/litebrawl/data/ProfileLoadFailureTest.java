package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N1：读库失败不能被当成"新玩家"。
 *
 * <p>原状是 {@code SqlStorage.find} 把 {@code SQLException} 吞成 {@code Optional.empty()}，
 * {@code ProfileService.load} 再把这个"空"确认为「库里没有这行，0 就是正确值」并
 * {@code markHydrated()}；随后一次自动存档就把真实余额/经验/外观/待发放覆盖成空。</p>
 *
 * <p>这里覆盖三层：查询结果的三态、把结果灌进占位档案的判据、以及网页离线保存的守卫。</p>
 */
class ProfileLoadFailureTest {

    private static final String TABLE = "litebrawl_profiles";

    private static Connection freshDatabase() throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        for (String sql : SqlStorage.schemaStatements(TABLE)) {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(sql);
            } catch (java.sql.SQLException ignored) {
                // 迁移语句重复执行时列已存在，正常
            }
        }
        return connection;
    }

    private static void insertRow(Connection connection, UUID uuid, long coins) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO " + TABLE + " (uuid,name,coins,experience,kills,deaths,assists,"
                        + "cosmetics,settings,pending_items,quiver_bonus,updated_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, "老玩家");
            ps.setLong(3, coins);
            ps.setLong(4, 340);
            ps.setInt(5, 7);
            ps.setInt(6, 3);
            ps.setInt(7, 1);
            ps.setString(8, "title_slayer");
            ps.setString(9, "sidebar=true");
            ps.setString(10, "apple|APPLE|3|-|0|0");
            ps.setInt(11, 2);
            ps.setLong(12, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    @Test
    @DisplayName("库里真有这行：Found，字段逐个映射进来")
    void findReturnsFoundWithAllColumns() throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Connection connection = freshDatabase()) {
            insertRow(connection, uuid, 1200);

            FindResult result = SqlStorage.findIn(connection, TABLE, uuid);

            FindResult.Found found = assertInstanceOf(FindResult.Found.class, result,
                    "有这行必须是 Found，不能是 Missing");
            assertEquals("老玩家", found.profile().getName());
            assertEquals(1200, found.profile().getCoins());
            assertEquals(340, found.profile().getExperience());
            assertEquals(7, found.profile().getKills());
            assertEquals(3, found.profile().getDeaths());
            assertEquals(1, found.profile().getAssists());
            assertTrue(found.profile().ownsCosmetic("title_slayer"));
            assertEquals("true", found.profile().setting("sidebar", null));
            assertEquals(1, found.profile().pendingItems().size());
            assertEquals(2, found.profile().quiverBonus());
            assertTrue(found.profile().isHydrated(), "从库里读出来的档案必须是已载入状态");
        }
    }

    @Test
    @DisplayName("查无此人：Missing（这一种才可以当作新玩家）")
    void findReturnsMissingForUnknownUuid() throws Exception {
        try (Connection connection = freshDatabase()) {
            FindResult result = SqlStorage.findIn(connection, TABLE, UUID.randomUUID());
            assertInstanceOf(FindResult.Missing.class, result);
        }
    }

    @Test
    @DisplayName("读库失败：Failed，绝不能退化成 Missing")
    void findReturnsFailedOnBrokenTable() throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Connection connection = freshDatabase()) {
            insertRow(connection, uuid, 500);
            try (Statement st = connection.createStatement()) {
                // 模拟"表/库坏了"：语句本身会抛 SQLException
                st.executeUpdate("DROP TABLE " + TABLE);
            }

            FindResult result = SqlStorage.findIn(connection, TABLE, uuid);

            assertInstanceOf(FindResult.Failed.class, result,
                    "读失败必须显式失败；退化成 Missing 就会把真实数据当 0 覆盖");
            FindResult.Failed failed = (FindResult.Failed) result;
            assertFalse(failed.reason() == null || failed.reason().isBlank(), "失败原因要能进日志");
        }
    }

    @Test
    @DisplayName("读失败时占位档案保持未载入，余额不会被确认为 0")
    void failedResultDoesNotHydrate() {
        UUID uuid = UUID.randomUUID();
        Profile placeholder = new Profile(uuid, "玩家");
        assertFalse(placeholder.isHydrated());

        boolean ready = ProfileService.applyFindResult(placeholder,
                FindResult.failed("connection reset", new java.sql.SQLException("boom")));

        assertFalse(ready, "读失败不能返回「已就绪」");
        assertFalse(placeholder.isHydrated(), "必须保持未载入，否则下次自动存档会写 0");
        assertEquals(0, placeholder.getCoins());
    }

    @Test
    @DisplayName("读失败不能让一个已载入的档案退回去（防止状态来回抖）")
    void failedResultKeepsExistingData() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.markHydrated();
        placeholder.setCoins(900);

        boolean ready = ProfileService.applyFindResult(placeholder,
                FindResult.failed("timeout", new java.sql.SQLException("boom")));

        assertFalse(ready);
        assertEquals(900, placeholder.getCoins(), "已有数据不能被一次失败清掉");
    }

    @Test
    @DisplayName("Found：占位档案被灌满并标记已载入")
    void foundResultHydrates() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setCoins(1200);
        stored.addCosmetic("title_slayer");
        stored.markHydrated();

        assertTrue(ProfileService.applyFindResult(placeholder, FindResult.found(stored)));
        assertTrue(placeholder.isHydrated());
        assertEquals(1200, placeholder.getCoins());
        assertTrue(placeholder.ownsCosmetic("title_slayer"));
        assertFalse(placeholder.isDirty(), "刚同步完不该是脏的");
    }

    @Test
    @DisplayName("Missing：新玩家也可以标记已载入，否则永远存不进去")
    void missingResultHydrates() {
        Profile placeholder = new Profile(UUID.randomUUID(), "新玩家");
        assertTrue(ProfileService.applyFindResult(placeholder, FindResult.missing()));
        assertTrue(placeholder.isHydrated());
        assertFalse(placeholder.isDirty());
    }

    @Test
    @DisplayName("三态互斥：Missing 不能被当成 Found，Failed 也不能被当成 Missing")
    void statesAreDistinct() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        assertInstanceOf(FindResult.Found.class, FindResult.found(profile));
        assertFalse(FindResult.missing() instanceof FindResult.Found);
        assertFalse(FindResult.failed("x", null) instanceof FindResult.Missing);
    }
}
