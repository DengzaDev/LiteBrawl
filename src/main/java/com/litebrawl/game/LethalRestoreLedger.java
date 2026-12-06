package com.litebrawl.game;

import org.bukkit.GameMode;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「即死方块临时切换的游戏模式」的纯逻辑部分（不依赖运行中的服务端，可直接单测）。
 *
 * <p>N11：创造模式的玩家踩到即死方块会被临时切成生存，死后要还回去。
 * 原来这条记录只在「重生事件」和「2 tick 兜底」两条路上清理，
 * 玩家在这两条路之间掉线，记录就永久留在内存里 ——
 * 下一次正常死亡会把他变回创造模式（竞技场里免伤 + 飞行）。</p>
 */
public final class LethalRestoreLedger {

    /**
     * 记录的最长存活时间：60 秒。
     *
     * <p>超过这个时间还没还原就算过期，直接丢掉，绝不能让一条陈年记录
     * 在玩家下次死亡时把他变成创造模式。</p>
     */
    public static final long TTL_MS = 60_000L;

    /** 一条记录：原来的模式 + 记下的时刻。 */
    public record Entry(GameMode original, long at) {
    }

    private final Map<UUID, Entry> records = new ConcurrentHashMap<>();

    /** 记住某个玩家原来的模式（临时切成生存前调用）。 */
    public void remember(UUID uuid, GameMode original, long now) {
        records.put(uuid, new Entry(original, now));
    }

    /** 是否还有一条待还原的记录。 */
    public boolean contains(UUID uuid) {
        return records.containsKey(uuid);
    }

    /**
     * 取走并返回某人的记录。
     *
     * @return 原来的模式；没有记录返回 null
     */
    public GameMode take(UUID uuid) {
        Entry entry = records.remove(uuid);
        return entry == null ? null : entry.original();
    }

    /** 清掉过期记录（60 秒以上的）。 */
    public int purgeExpired(long now) {
        int before = records.size();
        records.entrySet().removeIf(entry -> now - entry.getValue().at() > TTL_MS);
        return before - records.size();
    }

    public int size() {
        return records.size();
    }

    /** 当前所有待还原的玩家 id（快照）。 */
    public java.util.Set<UUID> all() {
        return java.util.Set.copyOf(records.keySet());
    }

    public void clear() {
        records.clear();
    }
}
