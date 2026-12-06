package com.litebrawl.board;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N7：榜单注册表在并发改动下遍历不能抛 CME。
 *
 * <p>原状：{@code panels} 是 {@code LinkedHashMap}，刷新定时器在异步线程遍历它，
 * 与主线程的 place/remove/load 撞上就是 {@code ConcurrentModificationException}。</p>
 */
class BoardRegistryTest {

    @Test
    @DisplayName("N7：放置 / 取出 / 移除按家族（family）来")
    void basicOperations() {
        BoardRegistry<String> registry = new BoardRegistry<>();
        registry.put("kills", "日榜");
        registry.put("level", "等级榜");

        assertEquals("日榜", registry.get("kills"));
        assertTrue(registry.containsKey("level"));
        assertEquals(2, registry.size());

        assertEquals("等级榜", registry.remove("level"));
        assertNull(registry.get("level"));
        assertFalse(registry.containsKey("level"));
        assertEquals(1, registry.size());
    }

    @Test
    @DisplayName("N7：快照保持注册顺序")
    void snapshotKeepsOrder() {
        BoardRegistry<String> registry = new BoardRegistry<>();
        registry.put("kills", "a");
        registry.put("deaths", "b");
        registry.put("level", "c");

        assertEquals(java.util.List.of("kills", "deaths", "level"),
                java.util.List.copyOf(registry.snapshot().keySet()));
    }

    @Test
    @DisplayName("N7：快照是不可变的，且与注册表脱钩")
    void snapshotIsImmutableAndDetached() {
        BoardRegistry<String> registry = new BoardRegistry<>();
        registry.put("kills", "a");

        Map<String, String> snapshot = registry.snapshot();
        registry.put("level", "b");
        registry.remove("kills");

        assertEquals(1, snapshot.size(), "快照不随后续改动变化");
        assertEquals("a", snapshot.get("kills"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("x", "y"),
                "快照必须不可修改");
    }

    @Test
    @DisplayName("N7：一边遍历一边增删不会抛 ConcurrentModificationException")
    void concurrentModificationDoesNotThrow() throws Exception {
        BoardRegistry<String> registry = new BoardRegistry<>();
        for (int i = 0; i < 50; i++) {
            registry.put("family-" + i, "value-" + i);
        }

        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean failed = new AtomicBoolean(false);
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread writer = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < 2_000; i++) {
                    registry.put("family-" + i, "value-" + i);
                    registry.remove("family-" + (i % 50));
                }
            } catch (Throwable ex) {
                failed.set(true);
                error.set(ex);
            }
        });
        Thread reader = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < 2_000; i++) {
                    for (Map.Entry<String, String> entry : registry.snapshot().entrySet()) {
                        entry.getKey();
                    }
                }
            } catch (Throwable ex) {
                failed.set(true);
                error.set(ex);
            }
        });

        writer.start();
        reader.start();
        start.countDown();
        writer.join(10_000);
        reader.join(10_000);

        assertFalse(failed.get(), "并发遍历不得抛异常: " + error.get());
    }

    @Test
    @DisplayName("N7：重复放置同一个家族不改变顺序，也不产生重复项")
    void repeatedPutKeepsOrder() {
        BoardRegistry<String> registry = new BoardRegistry<>();
        registry.put("kills", "a");
        registry.put("level", "b");
        registry.put("kills", "a2");

        assertEquals(java.util.List.of("kills", "level"),
                java.util.List.copyOf(registry.snapshot().keySet()));
        assertEquals("a2", registry.get("kills"));
    }

    @Test
    @DisplayName("N7：clear 之后一切归零")
    void clearEmptiesRegistry() {
        BoardRegistry<String> registry = new BoardRegistry<>();
        registry.put("kills", "a");
        registry.clear();

        assertEquals(0, registry.size());
        assertTrue(registry.snapshot().isEmpty());
        assertNull(registry.get("kills"));
    }

    @Test
    @DisplayName("N7：null 键值被忽略")
    void nullsAreIgnored() {
        BoardRegistry<String> registry = new BoardRegistry<>();
        registry.put(null, "a");
        registry.put("kills", null);
        assertEquals(0, registry.size());
    }

    @Test
    @DisplayName("N7：取出后放回同一个对象")
    void getReturnsSameInstance() {
        BoardRegistry<Object> registry = new BoardRegistry<>();
        Object value = new Object();
        registry.put("kills", value);
        assertSame(value, registry.get("kills"));
    }
}
