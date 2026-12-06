package com.litebrawl.data;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 玩家档案缓存，以及「下线 / 异步载入」竞态的收口（N3）。
 *
 * <p>原状：{@code ProfileService.load()} 里用 {@code cache.computeIfAbsent} 建占位对象，
 * 进服后异步读库还没回来就秒退时，{@code unload()} 的 {@code cache.remove} 先执行，
 * 读库回来 {@code computeIfAbsent} 又塞一条**新对象**进缓存 ——
 * 下次进服命中的是陈旧值，它还可能被自动存档写回库里。</p>
 *
 * <p>这里把规则收在一处：玩家下线后，那次还在飞的载入**不允许**再把档案塞回缓存。
 * 纯逻辑不依赖 Bukkit，可以直接单测。</p>
 */
public final class ProfileCache {

    /** 下线标记的最长保留时间：10 分钟。超过就当没人管了，清掉。 */
    public static final long UNLOADING_TTL_MS = 10L * 60L * 1000L;

    private final Map<UUID, Profile> cache = new ConcurrentHashMap<>();
    /** 正在下线（或已经下线）的玩家 + 下线时刻。 */
    private final Map<UUID, Long> unloading = new ConcurrentHashMap<>();

    public Profile get(UUID uuid) {
        return cache.get(uuid);
    }

    /** 取不到就建一个占位对象（主线程路径）。 */
    public Profile computeIfAbsent(UUID uuid, String name) {
        return cache.computeIfAbsent(uuid, id -> new Profile(id, name));
    }

    /** 移除并返回某人的档案。 */
    public Profile remove(UUID uuid) {
        return cache.remove(uuid);
    }

    /** 只在缓存里还是这个对象时才移除（避免误删新对象）。 */
    public boolean remove(UUID uuid, Profile profile) {
        return cache.remove(uuid, profile);
    }

    public Collection<Profile> values() {
        return cache.values();
    }

    public int size() {
        return cache.size();
    }

    public void clear() {
        cache.clear();
        unloading.clear();
    }

    /** 记下「这个人下线了」。 */
    public void markUnloading(UUID uuid, long now) {
        unloading.put(uuid, now);
    }

    /** 玩家又回来了：不再是下线状态。 */
    public void clearUnloading(UUID uuid) {
        unloading.remove(uuid);
    }

    public boolean isUnloading(UUID uuid) {
        return unloading.containsKey(uuid);
    }

    /** 清理太久以前的下线标记（免得长服上只增不减）。 */
    public void pruneUnloading(long now, long maxAgeMs) {
        unloading.entrySet().removeIf(entry -> now - entry.getValue() > maxAgeMs);
    }

    /**
     * 载入完成：这份档案要不要进缓存？
     *
     * <p>已经在缓存里的（{@code wasCached = true}）照旧留在缓存里；
     * 原来不在、而玩家这时已经下线了 —— 绝不能塞回去（N3）。</p>
     *
     * @return true 表示这份档案现在在缓存里
     */
    public boolean adoptLoaded(UUID uuid, Profile loaded, boolean wasCached) {
        if (!wasCached && isUnloading(uuid)) {
            return false;
        }
        cache.putIfAbsent(uuid, loaded);
        return cache.get(uuid) == loaded;
    }
}
