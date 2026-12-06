package com.litebrawl.board;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 榜单面板注册表（N7）。
 *
 * <p>原来这里是 {@code LinkedHashMap}，而刷新定时器在**异步线程**遍历它，
 * 与主线程的 place/remove/load 撞上就是 {@code ConcurrentModificationException}
 * ——榜单直接刷不出来，甚至把定时任务搞挂。</p>
 *
 * <p>现在内部用 {@link ConcurrentHashMap} 存内容、用独立的顺序表保序：
 * 任何时候遍历都安全，写进 boards.yml 的顺序也保持不变（原来靠 LinkedHashMap 的插入序）。</p>
 *
 * @param <T> 面板内容类型
 */
public final class BoardRegistry<T> {

    private final Map<String, T> byFamily = new ConcurrentHashMap<>();
    /** 注册顺序（写进 boards.yml 的顺序）。 */
    private final List<String> order = new CopyOnWriteArrayList<>();

    /** 放置/更新一个面板。 */
    public void put(String family, T value) {
        if (family == null || value == null) {
            return;
        }
        if (byFamily.put(family, value) == null) {
            order.add(family);
        }
    }

    public T get(String family) {
        return byFamily == null ? null : byFamily.get(family);
    }

    /** 移除一个面板；没有则返回 null。 */
    public T remove(String family) {
        T removed = byFamily.remove(family);
        if (removed != null) {
            order.remove(family);
        }
        return removed;
    }

    public boolean containsKey(String family) {
        return byFamily.containsKey(family);
    }

    public int size() {
        return byFamily.size();
    }

    public void clear() {
        byFamily.clear();
        order.clear();
    }

    /**
     * 按注册顺序取一份**不可变快照**。
     *
     * <p>快照与注册表脱钩：拿到它之后注册表怎么改都不影响它，
     * 遍历它也不会抛 {@code ConcurrentModificationException}。</p>
     */
    public Map<String, T> snapshot() {
        Map<String, T> copy = new LinkedHashMap<>();
        for (String family : order) {
            T value = byFamily.get(family);
            if (value != null) {
                copy.put(family, value);
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
