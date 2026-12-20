package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlStorageSchemaTest {

    @Test
    @DisplayName("新表 cosmetics 使用 TEXT，避免外观增加后触发截断")
    void newTableUsesTextForCosmetics() {
        String ddl = SqlStorage.playerTableSql("litebrawl_profiles");

        assertTrue(ddl.contains("cosmetics TEXT NOT NULL"));
        assertTrue(ddl.contains("settings TEXT NOT NULL"));
        assertTrue(ddl.contains("private_room_unlocked INT NOT NULL DEFAULT 0"));
        assertFalse(ddl.contains("cosmetics VARCHAR(512)"));
        assertFalse(ddl.contains("settings VARCHAR(512)"));
    }

    @Test
    @DisplayName("完整保存语句包含私人房间永久解锁列且占位符数量一致")
    void insertContainsPrivateRoomUnlockColumn() {
        String sql = SqlStorage.insertSql("litebrawl_profiles", true);
        int start = sql.indexOf("VALUES (") + "VALUES (".length();
        String values = sql.substring(start, sql.indexOf(')', start));
        assertEquals(13, values.split("\\?", -1).length - 1);
        assertTrue(sql.contains("private_room_unlocked=VALUES(private_room_unlocked)"));
    }

    @Test
    @DisplayName("仅固定长度或过小的字符类型需要迁移为 TEXT")
    void detectsCosmeticColumnMigration() {
        assertTrue(SqlStorage.requiresCosmeticsTextMigration("varchar"));
        assertTrue(SqlStorage.requiresCosmeticsTextMigration("VARCHAR"));
        assertTrue(SqlStorage.requiresCosmeticsTextMigration("tinytext"));
        assertTrue(SqlStorage.requiresCosmeticsTextMigration(null));
        assertFalse(SqlStorage.requiresCosmeticsTextMigration("text"));
        assertFalse(SqlStorage.requiresCosmeticsTextMigration("MEDIUMTEXT"));
        assertFalse(SqlStorage.requiresCosmeticsTextMigration("longtext"));
        assertTrue(SqlStorage.requiresSettingsTextMigration("varchar"));
        assertTrue(SqlStorage.requiresSettingsTextMigration(null));
        assertFalse(SqlStorage.requiresSettingsTextMigration("text"));
    }

    @Test
    @DisplayName("生成的表结构可以完整保存超过旧 512 字符上限的外观串")
    void schemaRoundTripsLongCosmeticsValue() throws Exception {
        Path database = Files.createTempFile("litebrawl-schema-", ".db");
        try {
            String cosmetics = IntStream.range(0, 60)
                    .mapToObj(i -> String.format("cosmetic_%02d", i))
                    .collect(Collectors.joining(","));
            assertTrue(cosmetics.length() > 512);
            String settings = "lbfullbag.buy.items=golden_apple,healing;"
                    + IntStream.range(0, 60)
                    .mapToObj(i -> "lbfullbag.extra_" + i + "=value")
                    .collect(Collectors.joining(";"));
            assertTrue(settings.length() > 512);

            try (Connection connection = DriverManager.getConnection(
                    "jdbc:sqlite:" + database.toAbsolutePath());
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate(SqlStorage.playerTableSql("litebrawl_profiles"));
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO litebrawl_profiles (uuid,name,cosmetics,settings) "
                                + "VALUES (?,?,?,?)")) {
                    insert.setString(1, "00000000-0000-0000-0000-000000000001");
                    insert.setString(2, "player");
                    insert.setString(3, cosmetics);
                    insert.setString(4, settings);
                    insert.executeUpdate();
                }
                try (ResultSet row = statement.executeQuery(
                        "SELECT cosmetics,settings FROM litebrawl_profiles "
                                + "WHERE uuid = '00000000-0000-0000-0000-000000000001'")) {
                    assertTrue(row.next());
                    assertEquals(cosmetics, row.getString("cosmetics"));
                    assertEquals(settings, row.getString("settings"));
                }
            }
        } finally {
            Files.deleteIfExists(database);
        }
    }
}
