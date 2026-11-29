package com.litebrawl.hotfix;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 热更新解压路径校验（ZIP Slip）。 */
class HotfixPathTest {

    private final Path root = Paths.get("build", "hotfix-cache").toAbsolutePath().normalize();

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
}
