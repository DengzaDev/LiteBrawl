package com.litebrawl.data;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 玩家数据缓存 + 等级换算。
 *
 * <p>等级由累计经验纯函数计算，不入库，避免两处数值漂移。</p>
 */
public final class ProfileService {

    /** 一次循环算出的完整等级进度，避免侧边栏/占位符反复遍历等级曲线。 */
    public record LevelProgress(int level, long floor, long required, long remaining,
                                long nextAt, double fraction, int percent) {
    }

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Profile> cache = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> loaded = ConcurrentHashMap.newKeySet();
    private final java.util.Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> loadTokens = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong loadSequence =
            new java.util.concurrent.atomic.AtomicLong();
    private final Map<UUID, Long> retryAfter = new ConcurrentHashMap<>();
    private final Map<UUID, Object> loadLocks = new ConcurrentHashMap<>();
    private record PendingSave(Profile profile,
                               java.util.concurrent.CompletableFuture<Void> future) {
    }

    private final Map<UUID, PendingSave> pendingSaves = new ConcurrentHashMap<>();
    private PlatformScheduler.Handle autoSaveTask;

    public ProfileService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public Profile get(Player player) {
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        Profile profile = cache.get(uuid);
        if (profile == null) {
            profile = new Profile(uuid, name);
            Profile prev = cache.putIfAbsent(uuid, profile);
            profile = prev == null ? profile : prev;
        }
        profile.setName(name);
        Long retryAt = retryAfter.get(uuid);
        if (!loaded.contains(uuid) && (retryAt == null || retryAt <= System.currentTimeMillis())) {
            loadAsync(player);
        }
        return profile;
    }

    public Profile getIfLoaded(UUID uuid) {
        return cache.get(uuid);
    }

    private Profile load(UUID uuid, String name, long token) {
        Object lock = loadLocks.computeIfAbsent(uuid, ignored -> new Object());
        synchronized (lock) {
            Profile existing = cache.get(uuid);
            if (!Long.valueOf(token).equals(loadTokens.get(uuid))) {
                // 玩家在异步读库排队期间已经退出，禁止把结果重新塞回缓存。
                return existing == null ? new Profile(uuid, name) : existing;
            }
            PendingSave pendingSave = pendingSaves.get(uuid);
            if (pendingSave != null) {
                try {
                    pendingSave.future().get(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    plugin.getLogger().warning("等待玩家下线上传被中断 (" + uuid + ")");
                    Profile blocked = existing == null ? new Profile(uuid, name) : existing;
                    blocked.setName(name);
                    cache.put(uuid, blocked);
                    loaded.remove(uuid);
                    retryAfter.put(uuid, System.currentTimeMillis() + 5_000L);
                    return blocked;
                } catch (Exception ex) {
                    plugin.getLogger().warning("等待玩家下线上传完成失败 (" + uuid + "): " + ex.getMessage());
                    Profile blocked = existing == null ? new Profile(uuid, name) : existing;
                    blocked.setName(name);
                    cache.put(uuid, blocked);
                    loaded.remove(uuid);
                    retryAfter.put(uuid, System.currentTimeMillis() + 5_000L);
                    return blocked;
                }
            }
            // 同一玩家的异步预载与主线程 get 不能各读一次库，否则失败/成功结果可能互相覆盖。
            if (existing != null && loaded.contains(uuid)) {
                existing.setName(name);
                return existing;
            }
            Storage.FindResult result = plugin.storage().find(uuid);
            if (!Long.valueOf(token).equals(loadTokens.get(uuid))) {
                return existing == null ? new Profile(uuid, name) : existing;
            }
            Profile profile;
            if (result.status() == Storage.FindStatus.FAILED) {
                plugin.getLogger().warning("玩家数据读取失败，禁止保存空档案 (" + uuid + "): " + result.error());
                profile = existing == null ? new Profile(uuid, name) : existing;
                loaded.remove(uuid);
                retryAfter.put(uuid, System.currentTimeMillis() + 5_000L);
            } else {
                profile = result.status() == Storage.FindStatus.FOUND
                        ? result.profile()
                        : new Profile(uuid, name);
                loaded.add(uuid);
                retryAfter.remove(uuid);
            }
            profile.setName(name);
            cache.put(uuid, profile);
            return profile;
        }
    }

    /** 异步预载，避免主线程读库阻塞。 */
    public void loadAsync(Player player) {
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        if (loaded.contains(uuid)) {
            return;
        }
        if (!loading.add(uuid)) {
            return;
        }
        long token = loadSequence.incrementAndGet();
        loadTokens.put(uuid, token);
        try {
            PlatformScheduler.runAsync(plugin, () -> {
                try {
                    load(uuid, name, token);
                } finally {
                    if (Long.valueOf(token).equals(loadTokens.get(uuid))) {
                        loading.remove(uuid);
                    }
                }
            });
        } catch (RuntimeException ex) {
            loading.remove(uuid);
            loadTokens.remove(uuid, token);
            plugin.getLogger().warning("无法调度玩家数据加载 (" + uuid + "): " + ex.getMessage());
        }
    }

    public void save(Profile profile) {
        if (profile == null) {
            return;
        }
        if (!isAvailable(profile.getUuid())) {
            plugin.getLogger().warning("跳过未成功加载的玩家档案保存: " + profile.getUuid());
            return;
        }
        plugin.storage().save(profile);
    }

    public void saveAsync(Profile profile) {
        if (profile == null || !isAvailable(profile.getUuid())) {
            return;
        }
        PlatformScheduler.runAsync(plugin, () -> saveIfCurrent(profile));
    }

    /** 下线时由 unload 写入最终档案。跨重连延迟执行的旧任务不得覆盖新会话。 */
    private void saveIfCurrent(Profile profile) {
        Storage storage = plugin.storage();
        synchronized (storage) {
            if (cache.get(profile.getUuid()) == profile && isAvailable(profile.getUuid())) {
                storage.save(profile);
            }
        }
    }

    public void unload(Player player) {
        UUID uuid = player.getUniqueId();
        Profile profile = cache.remove(uuid);
        boolean writable = profile != null && isAvailable(uuid);
        loaded.remove(uuid);
        loading.remove(uuid);
        loadTokens.remove(uuid);
        retryAfter.remove(uuid);
        if (!writable) {
            return;
        }
        java.util.concurrent.CompletableFuture<Void> future = new java.util.concurrent.CompletableFuture<>();
        PendingSave pending = new PendingSave(profile, future);
        pendingSaves.put(uuid, pending);
        try {
            PlatformScheduler.runAsync(plugin, () -> {
                try {
                    plugin.storage().save(profile);
                } finally {
                    future.complete(null);
                    pendingSaves.remove(uuid, pending);
                }
            });
        } catch (RuntimeException ex) {
            // 关服阶段调度器可能已经拒绝新任务，直接同步写完再释放缓存。
            plugin.storage().save(profile);
            future.complete(null);
            pendingSaves.remove(uuid, pending);
        }
    }

    public void startAutoSave() {
        long ticks = plugin.settings().storageSaveInterval() * 20L;
        autoSaveTask = PlatformScheduler.runAsyncTimer(plugin, ticks, ticks, () -> {
            for (Profile profile : cache.values()) {
                if (profile.isDirty()) {
                    saveIfCurrent(profile);
                }
            }
        });
    }

    public void shutdown() {
        if (autoSaveTask != null) {
            autoSaveTask.cancel();
            autoSaveTask = null;
        }
        for (Profile profile : new ArrayList<>(cache.values())) {
            if (isAvailable(profile.getUuid())) {
                plugin.storage().save(profile);
            }
        }
        cache.clear();
        loaded.clear();
        loading.clear();
        loadTokens.clear();
        retryAfter.clear();
        for (PendingSave pending : new ArrayList<>(pendingSaves.values())) {
            try {
                pending.future().get(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // 关闭阶段只能尽力等待；超时后继续释放数据库连接
            }
            if (!pending.future().isDone()) {
                plugin.storage().save(pending.profile());
            }
        }
        pendingSaves.clear();
        loadLocks.clear();
    }

    /** 已加载且未发生过读取失败，才允许进入会修改资产的功能。 */
    public boolean isAvailable(UUID uuid) {
        return uuid != null && loaded.contains(uuid) && !isLoadFailed(uuid);
    }

    public boolean isLoadFailed(UUID uuid) {
        return uuid != null && retryAfter.containsKey(uuid);
    }

    /** 会访问数据库；调用方必须放在异步线程。 */
    public List<Profile> top(String column, int limit) {
        return plugin.storage().top(column, limit);
    }

    /** 记一次击杀（同时写日/周/月/年四个桶）。 */
    public void recordKill(Profile profile) {
        record(profile, "kills");
    }

    /** 记一次死亡。 */
    public void recordDeath(Profile profile) {
        record(profile, "deaths");
    }

    private void record(Profile profile, String column) {
        if (profile == null) {
            return;
        }
        if (!isAvailable(profile.getUuid())) {
            return;
        }
        UUID uuid = profile.getUuid();
        String name = profile.getName();
        // 四个桶的键先算好再丢到后台：一是避免在击杀回调里同步写库卡主线程，
        // 二是保证日/周/月/年四条用的是同一时刻的键（跨午夜时不会分裂到两天）
        List<String> keys = new ArrayList<>();
        for (Period period : Period.tracked()) {
            keys.add(period.key());
        }
        PlatformScheduler.runAsync(plugin, () -> {
            for (String key : keys) {
                plugin.storage().recordStat(uuid, name, key, column, 1);
            }
        });
    }

    /** 按周期取榜；ALL 走总数表。会访问数据库，调用方必须放在异步线程。 */
    public List<Profile> topPeriod(Period period, String column, int limit) {
        String key = period == null ? null : period.key();
        if (key == null) {
            return top(column, limit);
        }
        return plugin.storage().topPeriod(key, column, limit);
    }

    /** 会访问数据库；调用方必须放在异步线程。 */
    public List<Profile> all() {
        return plugin.storage().all();
    }

    /** 累计经验换算等级（1 级起步，0 经验）。 */
    public int levelOf(long experience) {
        return levelProgress(experience).level();
    }

    /** 一次 O(level) 计算等级、本级需求、剩余经验和进度。 */
    public LevelProgress levelProgress(long experience) {
        return computeLevelProgress(experience, plugin.settings().levelMax(),
                plugin.settings().levelBaseExp(), plugin.settings().levelGrowth());
    }

    static LevelProgress computeLevelProgress(long experience, int max,
                                              double base, double growth) {
        max = Math.max(1, max);
        base = Math.max(1.0D, base);
        growth = Math.max(1.0D, growth);
        int level = 1;
        long accumulated = 0L;
        double step = base;
        while (level < max) {
            long required = Math.max(1L, Math.round(step));
            long next = accumulated + required;
            if (experience < next) {
                double fraction = required <= 0L ? 1.0D
                        : Math.max(0.0D, Math.min(1.0D,
                        (double) (experience - accumulated) / (double) required));
                return new LevelProgress(level, accumulated, required,
                        Math.max(0L, next - experience), next,
                        fraction, (int) Math.round(fraction * 100.0D));
            }
            accumulated = next;
            level++;
            step *= growth;
        }
        return new LevelProgress(level, accumulated, 0L, 0L,
                accumulated, 1.0D, 100);
    }

    /** 当前等级内的经验进度，0..1。 */
    public double progressOf(long experience) {
        return levelProgress(experience).fraction();
    }

    /** 距离下一级还差多少经验；满级返回 0。 */
    public long experienceRemaining(long experience) {
        return levelProgress(experience).remaining();
    }

    /** 当前等级升到下一级总共需要多少经验；满级返回 0。 */
    public long experienceRequiredForCurrentLevel(long experience) {
        return levelProgress(experience).required();
    }

    /** 当前等级已完成的经验百分比（0-100）。 */
    public int experienceProgressPercent(long experience) {
        return levelProgress(experience).percent();
    }

    /** 达到某个等级所需的累计经验。 */
    public long experienceForLevel(int level) {
        if (level <= 1) {
            return 0L;
        }
        double base = plugin.settings().levelBaseExp();
        double growth = plugin.settings().levelGrowth();
        long accumulated = 0L;
        double step = base;
        for (int i = 1; i < level && i < plugin.settings().levelMax(); i++) {
            accumulated += Math.max(1L, Math.round(step));
            step *= growth;
        }
        return accumulated;
    }
}
