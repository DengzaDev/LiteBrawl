package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;

/**
 * 赏金系统（按连杀计算）。
 *
 * <p>规则：连续击杀达到 N 次（config）后开始被悬赏，首个赏金为基础值，
 * 之后每多杀一个再叠加一份。被人击杀时赏金归击杀者所有，连杀与赏金一起清零。
 * 用内存保存：不落库的代价是重启后清零，好处是不用改表结构，而且悬赏本来就该是短期的。</p>
 *
 * <p><b>退出不清赏金</b>（N5）：退出只清连杀，赏金保留 ——
 * 被追杀的人拔线重连不能把赏金洗掉，追杀者才领得到。
 * 兜底是内存治理：每 5 分钟扫一次，清掉 30 分钟没人动的赏金。
 * 纯逻辑在 {@link BountyLedger} 里（不依赖 Bukkit，可直接单测）。</p>
 */
public final class BountyService {

    /** 内存治理的扫描周期：5 分钟。 */
    private static final long PURGE_INTERVAL_TICKS = 5L * 60L * 20L;
    /** 空闲多久算没人管了：30 分钟。 */
    private static final long BOUNTY_IDLE_MS = 30L * 60L * 1000L;

    private final LiteBrawlPlugin plugin;
    private final BountyLedger ledger = new BountyLedger();
    private BukkitTask purgeTask;

    public BountyService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 启动内存治理定时任务（5 分钟一次）。 */
    public void start() {
        stop();
        purgeTask = plugin.getServer().getScheduler()
                .runTaskTimer(plugin, this::purgeIdle, PURGE_INTERVAL_TICKS, PURGE_INTERVAL_TICKS);
    }

    public void stop() {
        if (purgeTask != null) {
            purgeTask.cancel();
            purgeTask = null;
        }
    }

    public int streak(UUID uuid) {
        return ledger.streak(uuid);
    }

    public long bounty(UUID uuid) {
        return ledger.bounty(uuid);
    }

    public boolean hasBounty(UUID uuid) {
        return ledger.hasBounty(uuid);
    }

    /**
     * 记录一次击杀。
     *
     * @return 本次新增的赏金；0 表示还没到悬赏线或系统关闭
     */
    public long onKill(Player killer) {
        if (!plugin.settings().bountyEnabled()) {
            return 0L;
        }
        return ledger.onKill(killer.getUniqueId(),
                plugin.settings().bountyMinStreak(),
                plugin.settings().bountyBase(),
                plugin.settings().bountyPerKill(),
                System.currentTimeMillis());
    }

    /**
     * 被击杀：取走赏金并清零连杀。
     *
     * @return 该玩家身上的赏金（可能为 0）
     */
    public long claim(Player victim) {
        return ledger.claim(victim.getUniqueId(), System.currentTimeMillis());
    }

    /**
     * 只清连杀、保留赏金。
     *
     * <p>没有击杀者的死亡（掉岩浆、摔死、被假人打死）走这条：赏金还在尸体上，
     * 下一个人杀掉他仍然能领到，不会凭空蒸发。</p>
     */
    public void clearStreak(UUID uuid) {
        ledger.clearStreak(uuid);
    }

    /**
     * 玩家退出：只清连杀，赏金保留（N5）。
     *
     * <p>原来这里调 {@link #reset}，赏金一起被删了：被追杀的人拔线重连
     * 就把赏金洗掉，追杀者永远领不到。</p>
     */
    public void markQuit(UUID uuid) {
        if (uuid == null) {
            return;
        }
        ledger.markQuit(uuid);
    }

    /** 手动清零（例如被管理员踢出对局）。 */
    public void reset(UUID uuid) {
        ledger.reset(uuid);
    }

    /** 清掉长时间没人动的赏金（内存治理兜底）。 */
    public int purgeIdle() {
        return ledger.purgeIdle(System.currentTimeMillis(), BOUNTY_IDLE_MS);
    }

    public void clearAll() {
        ledger.clearAll();
    }
}
