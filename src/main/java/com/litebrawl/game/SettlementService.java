package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 战斗结算（调研 M2）：纯内存，不落库。
 *
 * <p>数据由三个地方喂进来：</p>
 * <ul>
 *   <li>{@code CombatListener} → {@link #recordDealt} / {@link #recordTaken}（玩家对玩家伤害）；</li>
 *   <li>{@code GameService.handleDeath} → {@link #recordKill} 与硬币累加；</li>
 *   <li>{@code ShopService} → {@link #recordCoins} 负数（扣币）。</li>
 * </ul>
 *
 * <p>统计口径写在 {@link RoundStats} 的类注释里，并且同步抄到 docs/core-loop.md，
 * 不要在播报里手改数字（玩家对不上账就会质疑）。</p>
 */
public final class SettlementService {

    private final LiteBrawlPlugin plugin;
    private final RoundStatsBook book = new RoundStatsBook();
    private final SettlementGui gui = new SettlementGui();

    public SettlementService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public SettlementGui gui() {
        return gui;
    }

    /** 进战场：开一局新统计（重复进场会覆盖上一局）。 */
    public void begin(Player player) {
        if (player == null) {
            return;
        }
        book.begin(player.getUniqueId(), System.currentTimeMillis());
    }

    public RoundStats stats(UUID uuid) {
        return book.get(uuid);
    }

    /** 退出服务器：整条清掉（D6）。 */
    public void clear(UUID uuid) {
        book.clear(uuid);
    }

    public void clearAll() {
        book.clearAll();
    }

    public int trackedPlayers() {
        return book.size();
    }

    public void recordDealt(Player attacker, double amount) {
        RoundStats stats = statsOf(attacker);
        if (stats != null) {
            stats.dealtDamage(amount, System.currentTimeMillis());
        }
    }

    public void recordTaken(Player victim, double amount) {
        RoundStats stats = statsOf(victim);
        if (stats != null) {
            stats.tookDamage(amount);
        }
    }

    public void recordKill(Player killer) {
        RoundStats stats = statsOf(killer);
        if (stats != null) {
            stats.kill();
        }
    }

    /** 正数 = 获得，负数 = 花掉；只登记插件自己的发币 / 扣币入口。 */
    public void recordCoins(Player player, long delta) {
        RoundStats stats = statsOf(player);
        if (stats == null || delta == 0L) {
            return;
        }
        if (delta > 0L) {
            stats.earnCoins(delta);
        } else {
            stats.spendCoins(-delta);
        }
    }

    /**
     * 死亡时结算并清空。无论功能开关如何都要调用，否则这条记录会留在内存里。
     *
     * @return 结算后的统计（可能为 null = 这个玩家本来就不在统计里）
     */
    public RoundStats finish(Player player) {
        if (player == null) {
            return null;
        }
        return book.finish(player.getUniqueId(), System.currentTimeMillis());
    }

    /** 把结算发出去（聊天优先，GUI 可选）。未启用的功能也要先把 {@link #finish} 掉。 */
    public void report(Player victim, Player killer, RoundStats stats) {
        if (victim == null || stats == null || !plugin.settings().settlementEnabled()) {
            return;
        }
        String mode = plugin.settings().settlementMode();
        if ("OFF".equals(mode)) {
            return;
        }
        long now = System.currentTimeMillis();
        List<String> lines = render(stats, killer, now);
        Msg.info(victim, plugin.settings().prefix(), plugin.messages().settlementTitle());
        for (String line : lines) {
            victim.sendMessage(Msg.mini(line));
        }
        if ("GUI".equals(mode)) {
            // 死亡瞬间玩家还躺在死亡界面上，箱子要等重生后再开，否则会被服务端关掉
            Bukkit.getScheduler().runTaskLater(plugin,
                    () -> gui.open(victim, plugin.messages().settlementTitle(), lines), 20L);
        }
    }

    /** 渲染好的正文行（聊天与 GUI 共用，保证两处数字一致）。 */
    public List<String> render(RoundStats stats, Player killer, long nowMillis) {
        String[] placeholders = {
                "dealt", formatDamage(stats.damageDealt()),
                "taken", formatDamage(stats.damageTaken()),
                "kills", String.valueOf(stats.kills()),
                "hits", String.valueOf(stats.hits()),
                "combo", String.valueOf(stats.longestCombo()),
                "survived", formatDuration(stats.survivedMillis(nowMillis)),
                "earned", String.valueOf(stats.coinsEarned()),
                "spent", String.valueOf(stats.coinsSpent()),
                "killer", killer == null ? "-" : killer.getName(),
        };
        List<String> out = new ArrayList<>();
        for (String line : plugin.messages().settlementLines()) {
            out.add(Msg.replace(line, placeholders));
        }
        return out;
    }

    public static String formatDamage(double value) {
        return String.format(Locale.ROOT, "%.1f", Math.max(0.0D, value));
    }

    public static String formatDuration(long millis) {
        long seconds = Math.max(0L, millis) / 1000L;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L);
    }

    private RoundStats statsOf(Player player) {
        return player == null ? null : book.get(player.getUniqueId());
    }
}
