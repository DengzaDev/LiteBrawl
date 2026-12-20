package com.litebrawl.extensions.fullbag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基础装备和自动购买商品在 36 格 storage 中的位置。
 *
 * <p>0-8 是快捷栏，9-35 是主背包。模型会去重损坏数据，保证四件物品不会落在同一格。</p>
 */
public final class FullBagLayout {

    public static final int STORAGE_SIZE = 36;
    public static final List<String> KEYS = List.of("sword", "bow", "arrows", "food");

    private final List<String> orderedKeys;
    private final Map<String, Integer> slots = new LinkedHashMap<>();

    private FullBagLayout(List<String> orderedKeys) {
        this.orderedKeys = List.copyOf(orderedKeys);
    }

    public static FullBagLayout fromMap(Map<String, Integer> source) {
        Map<String, Integer> defaults = new LinkedHashMap<>();
        for (int i = 0; i < KEYS.size(); i++) {
            defaults.put(KEYS.get(i), i);
        }
        return fromEntries(KEYS, source == null ? defaults : source);
    }

    /**
     * 按给定 key 顺序构建动态布局；缺失或冲突的条目会依次放入剩余空格。
     */
    public static FullBagLayout fromEntries(List<String> keys, Map<String, Integer> source) {
        List<String> ordered = keys == null ? List.of() : keys.stream()
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .toList();
        FullBagLayout layout = new FullBagLayout(ordered);
        boolean[] used = new boolean[STORAGE_SIZE];
        for (int i = 0; i < ordered.size(); i++) {
            String key = ordered.get(i);
            Integer raw = source == null ? null : source.get(key);
            int preferred = clamp(raw == null ? i : raw);
            int desired = raw == null || used[preferred]
                    ? firstFree(used, preferred)
                    : preferred;
            if (desired < 0) {
                continue;
            }
            used[desired] = true;
            layout.slots.put(key, desired);
        }
        return layout;
    }

    public List<String> keys() {
        return orderedKeys;
    }

    public int slot(String key) {
        Integer slot = slots.get(key);
        return slot == null ? 0 : slot;
    }

    public boolean contains(String key) {
        return slots.containsKey(key);
    }

    public String keyAt(int slot) {
        for (Map.Entry<String, Integer> entry : slots.entrySet()) {
            if (entry.getValue() == slot) {
                return entry.getKey();
            }
        }
        return null;
    }

    public void moveOrSwap(String key, int targetSlot) {
        if (!slots.containsKey(key)) {
            throw new IllegalArgumentException("未知物品键: " + key);
        }
        int target = clamp(targetSlot);
        int source = slot(key);
        if (source == target) {
            return;
        }
        String occupied = keyAt(target);
        slots.put(key, target);
        if (occupied != null && !occupied.equals(key)) {
            slots.put(occupied, source);
        }
    }

    public Map<String, Integer> asMap() {
        return Map.copyOf(slots);
    }

    public static int clamp(int slot) {
        return Math.max(0, Math.min(STORAGE_SIZE - 1, slot));
    }

    private static int firstFree(boolean[] used, int preferred) {
        for (int offset = 0; offset < STORAGE_SIZE; offset++) {
            int candidate = (preferred + offset) % STORAGE_SIZE;
            if (!used[candidate]) {
                return candidate;
            }
        }
        return -1;
    }
}
