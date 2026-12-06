package com.litebrawl.board;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 点击冷却（R2）：同一玩家在窗口内只放行一次。
 *
 * <p>不依赖 Bukkit，可以直接单测。</p>
 */
public final class ClickCooldown {

    private final Map<UUID, Long> last = new ConcurrentHashMap<>();
    private final long windowMs;

    public ClickCooldown(long windowMs) {
        this.windowMs = windowMs;
    }

    /**
     * 是否放行这次点击。
     *
     * @return true = 放行（并记下这次点击的时刻）；false = 还在冷却里
     */
    public boolean allow(UUID uuid, long now) {
        if (uuid == null) {
            return false;
        }
        Long previous = last.get(uuid);
        if (previous != null && now - previous < windowMs) {
            return false;
        }
        last.put(uuid, now);
        return true;
    }

    /** 清理窗口外的记录，返回清理掉多少条。 */
    public int prune(long now) {
        int before = last.size();
        last.entrySet().removeIf(entry -> now - entry.getValue() > windowMs);
        return before - last.size();
    }

    public int size() {
        return last.size();
    }

    public void clear() {
        last.clear();
    }
}
