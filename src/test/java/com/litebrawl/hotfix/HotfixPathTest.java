package com.litebrawl.hotfix;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 热更新解压路径校验（ZIP Slip）。 */
class HotfixPathTest {

    private final Path root = Paths.get("build", "hotfix-cache").toAbsolutePath().normalize();

    @Test
    @DisplayName("热更新文本条目必须受实际字节上限约束")
    void limitedReadRejectsOversizedEntry() {
        byte[] bytes = new byte[2048];
        assertThrows(java.io.IOException.class, () -> HotfixLoader.readLimited(
                new ByteArrayInputStream(bytes), 1024, "hotfix.yml"));
    }

    @Test
    @DisplayName("正常条目解析到缓存目录内")
    void normalEntryIsAllowed() {
        Path target = HotfixLoader.resolveSafe(root, "com/litebrawl/patch/MyPatch.class");
        assertNotNull(target);
        assertEquals(root.resolve("com/litebrawl/patch/MyPatch.class"), target);
    }

    @Test
    @DisplayName("相对路径穿越被拒绝")
    void traversalIsRejected() {
        assertNull(HotfixLoader.resolveSafe(root, "../evil.class"));
        assertNull(HotfixLoader.resolveSafe(root, "../../evil.class"));
        assertNull(HotfixLoader.resolveSafe(root, "a/b/../../../evil.class"));
        assertNull(HotfixLoader.resolveSafe(root, "classes/../../evil.class"));
    }

    @Test
    @DisplayName("空值与空串直接拒绝")
    void blankIsRejected() {
        assertNull(HotfixLoader.resolveSafe(root, null));
        assertNull(HotfixLoader.resolveSafe(root, ""));
        assertNull(HotfixLoader.resolveSafe(root, "   "));
    }

    @Test
    @DisplayName("带 .. 但仍在目录内（父目录 + 回自身）是允许的")
    void innerDotDotIsAllowed() {
        Path target = HotfixLoader.resolveSafe(root, "a/../b/Patch.class");
        assertNotNull(target);
        assertEquals(root.resolve("b/Patch.class"), target);
    }

    @Test
    @DisplayName("文件名里的路径分隔符必须被拒绝（resolve 入口）")
    void resolveRejectsSeparators() {
        // 构造一个不存在的 HotFix 目录，只验证输入过滤，不依赖真实文件
        java.nio.file.Path dir = Paths.get("build", "hotfix-folder-test");
        for (String bad : new String[]{
                "../../../../tmp/evil.zip",
                "..\\..\\evil.zip",
                "sub/dir/patch.hotfix",
                "C:\\Windows\\evil.zip",
                "..",
        }) {
            assertNull(HotfixLoader.resolveInFolder(dir, bad),
                    "应拒绝带路径分隔符的文件名: " + bad);
        }
        assertNull(HotfixLoader.resolveInFolder(dir, null));
        assertNull(HotfixLoader.resolveInFolder(dir, ""));
    }

    @Test
    @DisplayName("只接受 .hotfix 扩展名")
    void resolveRejectsOtherExtensions() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("lb-hotfix");
        try {
            java.nio.file.Files.writeString(dir.resolve("ok.hotfix"), "x");
            java.nio.file.Files.writeString(dir.resolve("bad.zip"), "x");
            java.nio.file.Files.writeString(dir.resolve("bad.jar"), "x");

            assertNotNull(HotfixLoader.resolveInFolder(dir, "ok.hotfix"));
            assertNotNull(HotfixLoader.resolveInFolder(dir, "ok"), "不带扩展名时自动补 .hotfix");
            assertNull(HotfixLoader.resolveInFolder(dir, "bad.zip"));
            assertNull(HotfixLoader.resolveInFolder(dir, "bad.jar"));
        } finally {
            java.nio.file.Files.walk(dir)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> p.toFile().delete());
        }
    }
}
