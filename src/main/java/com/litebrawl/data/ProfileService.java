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

    /** 读库失败后的重试冷却：避免侧边栏每秒触发一次 get() 把挂掉的库刷成风暴。 */
    private static final long RETRY_DELAY_MS = 5_000L;
    /** 同一玩家「数据加载失败」提示的最短间隔，防止每 tick 刷屏。 */
    private static final long FAILURE_NOTICE_INTERVAL_MS = 15_000L;

    private final LiteBrawlPlugin plugin;
    /** 档案缓存 + 下线/载入竞态的收口（N3）。 */
    private final ProfileCache cache = new ProfileCache();
    /** 正在异步载入的玩家，避免 join 与 get() 各触发一次读库。 */
    private final java.util.Set<UUID> loading = ConcurrentHashMap.newKeySet();
    /** 读失败后的冷却截止时间：到点前不再重试。 */
    private final Map<UUID, Long> retryAfter = new ConcurrentHashMap<>();
    /** 上次给该玩家/该日志发"加载失败"提示的时间，用于限频。 */
    private final Map<UUID, Long> lastFailureNotice = new ConcurrentHashMap<>();
    private BukkitTask autoSaveTask;

    public ProfileService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 主线程安全：只读缓存，未命中时建占位 + 异步载入。 */
    public Profile get(Player player) {
        UUID uuid = player.getUniqueId();
        Profile profile = cache.get(uuid);
        if (profile == null) {
            profile = cache.computeIfAbsent(uuid, player.getName());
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
     *
     * <p><b>读失败必须保持未载入</b>（N1）：{@code find} 返回
     * {@link FindResult.Failed} 时，档案不 hydrate、不写库，只记一条限频日志 + 给玩家一句可见提示，
     * 冷却 5 秒后由下一次 {@code get()} 重新触发 {@link #loadAsync(Player)}。
     * 原来这里把失败当成"库里没有这行"并 {@code markHydrated()}，
     * 于是下一次自动存档就把真实余额/经验/外观覆盖成 0。</p>
     *
     * <p><b>玩家已经下线时，这份档案不进缓存</b>（N3）：进服后异步读库还没回来就秒退，
     * 读库回来再塞一条新对象进缓存，下次进服命中的就是陈旧值。</p>
     */
    public Profile load(UUID uuid, String name) {
        Profile cached = cache.get(uuid);
        boolean wasCached = cached != null;
        // 不在缓存里时先用一个临时对象：只有确认玩家还在线才把它放进缓存
        Profile profile = wasCached ? cached : new Profile(uuid, name);
        if (profile.isHydrated()) {
            profile.setName(name);
            return profile;
        }
        FindResult result = plugin.storage().find(uuid);
        if (!applyFindResult(profile, result)) {
            onLoadFailed(uuid, name, result);
            return profile;
        }
        retryAfter.remove(uuid);
        lastFailureNotice.remove(uuid);
        profile.setName(name);
        cache.adoptLoaded(uuid, profile, wasCached);
        if (profile.needsResave()) {
            // N4：载入期间攒下的改动（管理员发放、击杀收益等）必须再落一次库，
            // 否则管理员看到的「已发放」只是内存里的数字，重启就没了。
            saveAsync(profile);
        }
        return profile;
    }

    /**
     * 把一次查询结果应用到占位档案上。
     *
     * <p>抽成静态方法是为了能在不启动 Bukkit 的单元测试里断言三态语义：
     * 「有行」灌数据、「无行」允许入库、「读失败」保持未载入。</p>
     *
     * @return true 表示档案已就绪（可以写库）；false 表示读失败，调用方必须放弃这次载入
     */
    static boolean applyFindResult(Profile placeholder, FindResult result) {
        if (result instanceof FindResult.Found found) {
            placeholder.hydrateFrom(found.profile());
            return true;
        }
        if (result instanceof FindResult.Missing) {
            // 库里确实没有这行：新玩家，当前的 0 就是正确值
            placeholder.markHydrated();
            return true;
        }
        // Failed 或未来新增的状态：一律不确认数据有效
        return false;
    }

    /** 读失败：限频记日志 + 给玩家可见提示，并安排下一次重试。 */
    private void onLoadFailed(UUID uuid, String name, FindResult result) {
        String reason = result instanceof FindResult.Failed failed ? failed.reason() : "未知原因";
        long now = System.currentTimeMillis();
        retryAfter.put(uuid, now + RETRY_DELAY_MS);
        long last = lastFailureNotice.getOrDefault(uuid, 0L);
        if (now - last < FAILURE_NOTICE_INTERVAL_MS) {
            return;
        }
        lastFailureNotice.put(uuid, now);
        plugin.getLogger().warning("玩家数据加载失败 (" + name + "/" + uuid + "): " + reason
                + " —— 已保持未载入，不会用 0 覆盖库里的数据，" + (RETRY_DELAY_MS / 1000) + " 秒后重试");
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player online = Bukkit.getPlayer(uuid);
            if (online != null && online.isOnline()) {
                com.litebrawl.util.Msg.info(online, plugin.settings().prefix(),
                        "<red>数据加载失败</red> <gray>· 正在重试，请稍等再操作（余额显示可能不是最新）。</gray>");
            }
        });
    }

    /** 异步预载，避免主线程读库阻塞；失败后按 {@link #RETRY_DELAY_MS} 冷却再试。 */
    public void loadAsync(Player player) {
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        // 玩家又回来了：不再是「正在下线」的状态（N3）
        cache.clearUnloading(uuid);
        cache.pruneUnloading(System.currentTimeMillis(), ProfileCache.UNLOADING_TTL_MS);
        Long until = retryAfter.get(uuid);
        if (until != null) {
            if (System.currentTimeMillis() < until) {
                return;
            }
            retryAfter.remove(uuid);
        }
        if (!loading.add(uuid)) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                load(uuid, name);
            } catch (RuntimeException ex) {
                // 驱动层异常（不是 SQLException）也不能把占位档案标成已载入
                plugin.getLogger().warning("玩家数据载入异常 (" + uuid + "): " + ex.getMessage());
                retryAfter.put(uuid, System.currentTimeMillis() + RETRY_DELAY_MS);
            } finally {
                loading.remove(uuid);
            }
        });
    }

    /**
     * @return true 仅当整行（含待发放/外观/设置）真的写进库；false 表示被守卫拦下或只能降级保存
     */
    public boolean save(Profile profile) {
        // 还没读到库的占位对象不能写：否则 INSERT/UPDATE 会把真实余额、外观覆盖成空值
        if (profile == null || !profile.isHydrated()) {
            return false;
        }
        return plugin.storage().save(profile);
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
     *
     * <p><b>下线标记必须留下</b>（N3）：进服后异步读库还没回来就秒退时，
     * 那次还在飞的载入会把一份陈旧档案塞回缓存。这里先记下「这个人下线了」，
     * {@link #load} 回来时据此拒绝入缓存。</p>
     */
    public void unload(Player player) {
        UUID uuid = player.getUniqueId();
        // 先记下线：即使缓存里还没有对象（异步载入还没回来）也要记
        cache.markUnloading(uuid, System.currentTimeMillis());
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
                    // 失败态的两张表也按玩家清掉，否则长服上这两个 map 只增不减
                    retryAfter.remove(uuid);
                    lastFailureNotice.remove(uuid);
                    // 注意：**不能**在这里清掉「下线标记」——
                    // 还在飞的那次载入可能正好在这之后才回来（N3），
                    // 标记先清掉就会把陈旧档案塞回缓存。标记由下次进服（loadAsync）清理。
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
        retryAfter.clear();
        lastFailureNotice.clear();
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
