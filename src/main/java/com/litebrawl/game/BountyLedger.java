package com.litebrawl.game;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 赏金与连杀的纯逻辑部分（不依赖 Bukkit，可以直接单测）。
 *
 * <p>N5：赏金原来是「退出即清零」，被追杀的人拔线重连就把赏金洗掉了，
 * 追杀他的人永远领不到。现在退出只清**连杀**，赏金保留，
 * 由内存治理（{@link #purgeIdle(long, long)}）兜底：长时间没人动的赏金自动过期。</p>
 */
public final class BountyLedger {

    private final Map<UUID, Integer> streaks = new ConcurrentHashMap<>();
    private final Map<UUID, Long> bounties = new ConcurrentHashMap<>();
    /** 最后一次变动时刻：用来判断赏金是不是已经没人管了。 */
    private final Map<UUID, Long> lastActivity = new ConcurrentHashMap<>();

    public int streak(UUID uuid) {
        return streaks.getOrDefault(uuid, 0);
    }

    public long bounty(UUID uuid) {
        return bounties.getOrDefault(uuid, 0L);
    }

    public boolean hasBounty(UUID uuid) {
        return bounty(uuid) > 0L;
    }

    /**
     * 记录一次击杀。
     *
     * @param minStreak 达到多少连杀才开始挂赏金
     * @param base      首个赏金
     * @param perKill   之后每多一个击杀叠加多少
     * @return 本次新增的赏金；0 表示还没到悬赏线或系统关闭
     */
    public long onKill(UUID uuid, int minStreak, long base, long perKill, long now) {
        int current = streaks.merge(uuid, 1, Integer::sum);
        lastActivity.put(uuid, now);
        if (current < minStreak) {
            return 0L;
        }
        long existing = bounties.getOrDefault(uuid, 0L);
        long added = existing <= 0L ? base : perKill;
        if (added <= 0L) {
            return 0L;
        }
        bounties.put(uuid, existing + added);
        return added;
    }

    /**
     * 被击杀：取走赏金并清零连杀。
     *
     * @return 该玩家身上的赏金（可能为 0）
     */
    public long claim(UUID uuid, long now) {
        lastActivity.put(uuid, now);
        // 注意：没有赏金时 remove 返回 null，直接拆箱会 NPE
        Long amount = bounties.remove(uuid);
        streaks.remove(uuid);
        return amount == null || amount <= 0L ? 0L : amount;
    }

    /** 只清连杀、保留赏金。 */
    public void clearStreak(UUID uuid) {
        streaks.remove(uuid);
    }

    /**
     * 玩家退出：只清连杀，赏金保留（N5）。
     *
     * <p>原来这里直接 {@code reset}，把赏金一起删了 —— 被追杀的人拔线重连
     * 就等于把赏金洗掉，追杀者永远领不到。</p>
     */
    public void markQuit(UUID uuid) {
        streaks.remove(uuid);
    }

    /** 手动清零（例如被管理员踢出对局）。 */
    public void reset(UUID uuid) {
        streaks.remove(uuid);
        bounties.remove(uuid);
        lastActivity.remove(uuid);
    }

    public void clearAll() {
        streaks.clear();
        bounties.clear();
        lastActivity.clear();
    }

    /**
     * 内存治理：清掉长时间没人动的赏金与连杀。
     *
     * <p>赏金不落库，退出又不能直接删（见 {@link #markQuit}），那就给它一个上限：
     * 30 分钟内既没有新增也没有被领取的赏金视为「没人管了」，清掉。</p>
     *
     * @param now     当前时刻（毫秒）
     * @param idleMs  空闲多久算过期
     * @return 被清掉的赏金条目数
     */
    public int purgeIdle(long now, long idleMs) {
        int removed = 0;
        for (Map.Entry<UUID, Long> entry : bounties.entrySet()) {
            Long active = lastActivity.get(entry.getKey());
            if (active == null || now - active > idleMs) {
                bounties.remove(entry.getKey(), entry.getValue());
                streaks.remove(entry.getKey());
                lastActivity.remove(entry.getKey());
                removed++;
            }
        }
        // 没有赏金的连杀计数同样会过期（打完就没人管了）
        streaks.entrySet().removeIf(entry -> {
            Long active = lastActivity.get(entry.getKey());
            return active == null || now - active > idleMs;
        });
        lastActivity.entrySet().removeIf(entry -> now - entry.getValue() > idleMs);
        return removed;
    }
}
