package com.litebrawl.backup;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * L6：MySQL 模式下「完整备份」不含数据库，提示必须如实说明。
 *
 * <p>原来的文案只有 {@code dbIncluded ? " + 数据库" : ""}，MySQL 服主看到
 * 「已备份到 backups/xxx.zip（6 个配置文件…）」会以为玩家数据也备了。这里把提示语的
 * 四种分支都钉住：装了要说装了，没装要说清楚为什么没装。</p>
 */
class BackupNoteTest {

    @Test
    @DisplayName("L6 数据库真的进包了：文案里写「+ 数据库」")
    void includedDatabaseIsAnnounced() {
        String note = BackupService.databaseNoteText(true, true, true, "SQLITE 模式");
        assertTrue(note.contains("数据库"), "实际: " + note);
        assertFalse(note.contains("未包含"), "装进去了就不该说不含，实际: " + note);
    }

    @Test
    @DisplayName("L6 MySQL 模式：文案必须点名「未包含」并给 mysqldump 的出路")
    void mysqlModeSaysTheDatabaseIsMissing() {
        String note = BackupService.databaseNoteText(false, true, false, "MYSQL 模式");
        assertTrue(note.contains("数据库未包含"), "MySQL 备份不含数据库，必须说明，实际: " + note);
        assertTrue(note.contains("mysqldump"), "要给出替代做法，实际: " + note);
        assertTrue(note.contains("MYSQL"), "要点名当前后端，实际: " + note);
    }

    @Test
    @DisplayName("L6 配置关掉了数据库备份：文案点名开关")
    void disabledByConfigNamesTheKey() {
        String note = BackupService.databaseNoteText(false, false, true, "SQLITE 模式");
        assertTrue(note.contains("backup.include-database"), "实际: " + note);
    }

    @Test
    @DisplayName("L6 SQLite 导出失败：不谎称含数据库，指向日志")
    void failedExportIsNotReportedAsIncluded() {
        String note = BackupService.databaseNoteText(false, true, true, "SQLITE 模式");
        assertTrue(note.contains("数据库未包含"), "实际: " + note);
        assertTrue(note.contains("导出失败"), "实际: " + note);
    }
}
