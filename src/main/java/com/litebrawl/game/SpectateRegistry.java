package com.litebrawl.game;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 观战状态表：谁在观战、什么时候自动结束。
 *
 * <p>只存状态与截止时间，负责三件事：进入、退出（幂等）、把到期的挑出来。
 * Bukkit 侧（{@link SpectateService}）拿着它做「不能计入存活人数 / 不能被假人锁定 /
 * 退出服务器与切图必须清」的判定，逻辑本身不碰服务端，方便单测。</p>
 */
public final class SpectateRegistry {

    private final Map<UUID, Long> deadlines = new HashMap<>();

    /** 进入观战（重复进入就刷新截止时间）。 */
    public void enter(UUID uuid, long untilMillis) {
        if (uuid != null) {
            deadlines.put(uuid, untilMillis);
        }
    }

    public boolean isSpectating(UUID uuid) {
        return uuid != null && deadlines.containsKey(uuid);
    }

    /** @return 是否真的从观战状态里移除了 */
    public boolean exit(UUID uuid) {
        return uuid != null && deadlines.remove(uuid) != null;
    }

    public void clear() {
        deadlines.clear();
    }

    public int size() {
        return deadlines.size();
    }

    public Long deadline(UUID uuid) {
        return uuid == null ? null : deadlines.get(uuid);
    }

    /**
     * 取出所有已经到期的观战者，并把他们从表里移除（调用方负责把人送回大厅）。
     *
     * <p>目前生产路径**没有**调用它：观战超时走的是 {@code SpectateService} 里的定时任务。
     * 这里保留是因为它是 registry 的完整语义（到期即出局），而且有单测守着
     * 「没到期的不能被踢出」「同一批不会被重复挑出」这两条 —— 真要用批量清扫时直接接上即可。</p>
     */
    public List<UUID> expired(long nowMillis) {
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, Long> entry : deadlines.entrySet()) {
            if (entry.getValue() <= nowMillis) {
                out.add(entry.getKey());
            }
        }
        for (UUID uuid : out) {
            deadlines.remove(uuid);
        }
        return out;
    }
}
