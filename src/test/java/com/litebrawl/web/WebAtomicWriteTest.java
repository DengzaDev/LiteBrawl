package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N9：配置文件写入必须是「临时文件 + 原子替换」，读文件要有大小上限。
 *
 * <p>原状是 {@code Files.writeString(target)}（CREATE + TRUNCATE）：写到一半断电/磁盘满，
 * {@code config.yml} 就是半份 YAML —— 通常仍能被解析，于是被当成有效配置加载，
 * 重启后地图/商店/外观集体回落默认值。</p>
 */
class WebAtomicWriteTest {

    @Test
    @DisplayName("原子写：内容替换成功，且不留下 .tmp")
    void writesAndReplaces(@TempDir Path dir) throws Exception {
        File target = dir.resolve("config.yml").toFile();
        Files.writeString(target.toPath(), "old: value\n", StandardCharsets.UTF_8);

        WebConfigServer.writeAtomically(target, "new: value\n");

        assertEquals("new: value\n", Files.readString(target.toPath(), StandardCharsets.UTF_8));
        assertFalse(WebConfigServer.tempSibling(target).exists(), "成功后临时文件必须被移走");
    }

    @Test
    @DisplayName("原子写：新文件也能创建（首次保存）")
    void createsWhenMissing(@TempDir Path dir) throws Exception {
        File target = dir.resolve("boards.yml").toFile();
        assertFalse(target.exists());

        WebConfigServer.writeAtomically(target, "boards: []\n");

        assertTrue(target.exists());
        assertEquals("boards: []\n", Files.readString(target.toPath(), StandardCharsets.UTF_8));
        assertFalse(WebConfigServer.tempSibling(target).exists());
    }

    @Test
    @DisplayName("原子写失败：目标文件保持原样，临时文件保留（里面是完整的新内容）")
    void failureKeepsTargetAndTemp(@TempDir Path dir) throws Exception {
        // 让目标不可替换：目标是一个非空目录，move 一定失败
        Path target = dir.resolve("config.yml");
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
        File targetFile = target.toFile();

        assertThrows(IOException.class, () -> WebConfigServer.writeAtomically(targetFile, "half: yaml\n"),
                "写不进去必须抛出去，让调用方回 500 且不 reload");

        assertTrue(Files.isDirectory(target), "目标不能被破坏");
        assertEquals("keep", Files.readString(target.resolve("keep.txt"), StandardCharsets.UTF_8));
        File tmp = WebConfigServer.tempSibling(targetFile);
        assertTrue(tmp.exists(), "临时文件要留着，里面是这次要写的完整内容");
        assertEquals("half: yaml\n", Files.readString(tmp.toPath(), StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("读文件：超过上限返回 null（调用方回 413，而不是把大文件读进内存）")
    void readCappedRejectsOversized(@TempDir Path dir) throws Exception {
        File file = dir.resolve("huge.yml").toFile();
        Files.writeString(file.toPath(), "0123456789", StandardCharsets.UTF_8);

        assertEquals("0123456789", WebConfigServer.readCapped(file, 10L));
        assertNull(WebConfigServer.readCapped(file, 9L), "超过上限必须拒绝");
        assertNull(WebConfigServer.readCapped(new File(dir.toFile(), "missing.yml"), 100L), "读不到返回 null");
        assertNull(WebConfigServer.readCapped(null, 100L));
    }

    @Test
    @DisplayName("默认上限是 2 MB：一份正常配置远小于它")
    void defaultCapIsSane(@TempDir Path dir) throws Exception {
        File file = dir.resolve("config.yml").toFile();
        String body = "web:\n  bind: 127.0.0.1\n";
        Files.writeString(file.toPath(), body, StandardCharsets.UTF_8);
        // readFileQuietly 走默认上限（私有方法，这里用同样上限的 readCapped 校验语义）
        assertEquals(body, WebConfigServer.readCapped(file, 2L * 1024 * 1024));
    }
}
