package com.litebrawl.data;

import com.litebrawl.LiteBrawlPlugin;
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
 * <p><b>线程模型</b>：{@link #get(Player)} 只读内存缓存，**绝不在主线程读库**
 * （原来缓存未命中时会直接 JDBC，进服 5 tick 就被侧边栏触发，数据库稍慢就是卡顿）。
 * 未命中时先放一个占位对象进缓存并触发异步载入，载入完成后把数据灌进同一个实例。
 * 占位对象在载入前禁止保存（见 {@link #save(Profile)}），否则会把真实余额覆盖成 0。</p>
 *
 * <p>等级由累计经验纯函数计算，不入库，避免两处数值漂移。</p>
 */
public final class ProfileService {

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Profile> cache = new ConcurrentHashMap<>();
    /** 正在异步载入的玩家，避免 join 与 get() 各触发一次读库。 */
    private final java.util.Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private BukkitTask autoSaveTask;

    public ProfileService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 主线程安全：只读缓存，未命中时建占位 + 异步载入。 */
    public Profile get(Player player) {
        UUID uuid = player.getUniqueId();
        Profile profile = cache.get(uuid);
        if (profile == null) {
            profile = cache.computeIfAbsent(uuid, id -> new Profile(id, player.getName()));
        }
        profile.setName(player.getName());
        if (!profile.isHydrated()) {
            loadAsync(player);
        }
        return profile;
    }

    public Profile getIfLoaded(UUID uuid) {
        return cache.get(uuid);
    }

    /**
     * 读库并把数据灌进缓存里的那个实例（同一对象，引用不会失效）。
     * 只允许在异步线程调用。
     */
    public Profile load(UUID uuid, String name) {
        // 已有缓存就以缓存为准：loadAsync 与主线程 get() 可能并发，
        // 直接 cache.put 会把内存里的最新数据（刚加的硬币/经验）覆盖成库里的旧值。
        Profile profile = cache.computeIfAbsent(uuid, id -> new Profile(id, name));
        if (profile.isHydrated()) {
            profile.setName(name);
            return profile;
        }
        Profile stored = plugin.storage().find(uuid).orElse(null);
        if (stored == null) {
            // 库里没有这行：新玩家，当前的 0 就是正确值
            profile.markHydrated();
        } else {
            profile.hydrateFrom(stored);
        }
        profile.setName(name);
        return profile;
    }

    /** 异步预载，避免主线程读库阻塞。 */
    public void loadAsync(Player player) {
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        if (!loading.add(uuid)) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                load(uuid, name);
            } finally {
                loading.remove(uuid);
            }
        });
    }

    public void save(Profile profile) {
        // 还没读到库的占位对象不能写：否则 INSERT/UPDATE 会把真实余额、外观覆盖成空值
        if (profile == null || !profile.isHydrated()) {
            return;
        }
        plugin.storage().save(profile);
    }

    public void saveAsync(Profile profile) {
        if (profile == null) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> save(profile));
    }

    /**
     * 下线：先保存、成功后再移出缓存。
     *
     * <p>原来是「先移出再异步保存」：退出后立刻重连时，{@link #load} 会从库里读到旧值，
     * 随后旧对象那次异步保存又把旧值写回去，玩家看到「刚赚的硬币回退了」。
     * 顺序调过来以后，重连读到的一定是已落库的数据。</p>
     */
    public void unload(Player player) {
        UUID uuid = player.getUniqueId();
        Profile profile = cache.get(uuid);
        if (profile == null) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            save(profile);
            // 保存期间玩家可能已经重连：此时缓存里还是这个对象，不能删，否则要重新读库
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player online = Bukkit.getPlayer(uuid);
                if (online == null || !online.isOnline()) {
                    cache.remove(uuid, profile);
                }
            });
        });
    }

    public void startAutoSave() {
        long ticks = plugin.settings().storageSaveInterval() * 20L;
        autoSaveTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            for (Profile profile : cache.values()) {
                if (profile.isDirty()) {
                    save(profile);
                }
            }
        }, ticks, ticks);
    }

    public void shutdown() {
        if (autoSaveTask != null) {
            autoSaveTask.cancel();
            autoSaveTask = null;
        }
        for (Profile profile : new ArrayList<>(cache.values())) {
            save(profile);
        }
        cache.clear();
    }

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
        UUID uuid = profile.getUuid();
        String name = profile.getName();
        // 四个桶的键先算好再丢到后台：一是避免在击杀回调里同步写库卡主线程，
        // 二是保证日/周/月/年四条用的是同一时刻的键（跨午夜时不会分裂到两天）
        List<String> keys = new ArrayList<>();
        for (Period period : Period.tracked()) {
            keys.add(period.key());
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            for (String key : keys) {
                plugin.storage().recordStat(uuid, name, key, column, 1);
            }
        });
    }

    /** 按周期取榜；ALL 走总数表。 */
    public List<Profile> topPeriod(Period period, String column, int limit) {
        String key = period == null ? null : period.key();
        if (key == null) {
            return top(column, limit);
        }
        return plugin.storage().topPeriod(key, column, limit);
    }

    /** 累计经验换算等级（1 级起步，0 经验）。 */
    public int levelOf(long experience) {
        int max = plugin.settings().levelMax();
        double base = plugin.settings().levelBaseExp();
        double growth = plugin.settings().levelGrowth();
        int level = 1;
        long accumulated = 0L;
        double step = base;
        while (level < max) {
            accumulated += Math.max(1L, Math.round(step));
            if (experience < accumulated) {
                break;
            }
            level++;
            step *= growth;
        }
        return level;
    }

    /** 当前等级内的经验进度，0..1。 */
    public double progressOf(long experience) {
        int level = levelOf(experience);
        long lower = experienceForLevel(level);
        long upper = experienceForLevel(level + 1);
        if (upper <= lower) {
            return 1.0D;
        }
        return Math.max(0.0D, Math.min(1.0D, (double) (experience - lower) / (double) (upper - lower)));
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
