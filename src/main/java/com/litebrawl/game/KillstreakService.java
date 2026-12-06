package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import com.litebrawl.util.SoundFx;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 连杀阶梯 + 多杀 + 首杀（调研 S1）。
 *
 * <p>连杀计数<b>独立于赏金</b>：赏金的连杀会被 {@code bounty.enabled} 与反刷分因子影响，
 * 拿它当阶梯计数会出现「关了赏金就没有连杀播报」。这里自己数。</p>
 *
 * <p>播报分级：杀数达到 {@code killstreak.broadcast-from} 才全服广播，低于它只发给本人；
 * 达到 {@code killstreak.title-from} 再给本人发 Title。多杀同理，用
 * {@code multikill.broadcast-from} 控制（默认双杀只给自己看）。</p>
 *
 * <p>所有入口都先判 {@link com.litebrawl.map.MapService#isMapWorld}，
 * 只在地图世界产生副作用（与 D3 的口径一致）。</p>
 */
public final class KillstreakService {

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Integer> streaks = new HashMap<>();
    private final MultiKillWindow multiKill = new MultiKillWindow();

    public KillstreakService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 记一次击杀并播报；返回击杀者当前的连杀数（未启用时为 0）。 */
    public int onKill(Player killer) {
        if (killer == null || !plugin.settings().killstreakEnabled()) {
            return 0;
        }
        if (!plugin.maps().isMapWorld(killer.getWorld())) {
            return 0;
        }
        UUID id = killer.getUniqueId();
        int streak = streaks.merge(id, 1, Integer::sum);
        long now = System.currentTimeMillis();
        int chain = multiKill.record(id, now, plugin.settings().killstreakMultikillWindowMillis());
        announceMultiKill(killer, chain, streak);
        announceTier(killer, streak);
        return streak;
    }

    public int streak(UUID uuid) {
        return uuid == null ? 0 : streaks.getOrDefault(uuid, 0);
    }

    /** 被击杀：连杀与多杀链都清零。 */
    public void onDeath(UUID victim) {
        if (victim == null) {
            return;
        }
        streaks.remove(victim);
        multiKill.clear(victim);
    }

    /** 退出服务器 / 被踢：整条状态清掉（D6）。 */
    public void clear(UUID uuid) {
        onDeath(uuid);
    }

    public void clearAll() {
        streaks.clear();
        multiKill.clearAll();
    }

    public int trackedPlayers() {
        return streaks.size();
    }

    private void announceTier(Player killer, int streak) {
        if (!plugin.messages().hasKillstreakTier(streak)) {
            return;
        }
        String key = "msg.killstreak.tier." + streak;
        boolean global = streak >= plugin.messages().killstreakBroadcastFrom();
        if (global) {
            // 全服通告：每个玩家看自己语言的那一条
            plugin.messages().broadcast(key,
                    "player", killer.getName(),
                    "streak", String.valueOf(streak));
        } else {
            Msg.info(killer, plugin.settings().prefix(), plugin.messages().text(killer, key,
                    "player", killer.getName(),
                    "streak", String.valueOf(streak)));
        }

        int titleFrom = plugin.messages().killstreakTitleFrom();
        if (titleFrom > 0 && streak >= titleFrom) {
            showTitle(killer, streak);
        }
        SoundFx.play(killer, plugin.messages().killstreakSound());
    }

    private void announceMultiKill(Player killer, int chain, int streak) {
        if (!plugin.messages().hasMultikillLabel(chain)) {
            return;
        }
        boolean global = chain >= plugin.messages().multikillBroadcastFrom();
        if (global) {
            // %tier%（双杀/三杀/Double Kill）本身也要按收件人语言取，所以这里自己分发，
            // 而不是把 tier 先渲染成一种语言再广播
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                viewer.sendMessage(line(viewer, chain, killer.getName(), streak));
            }
            Bukkit.getConsoleSender().sendMessage(
                    line(null, chain, killer.getName(), streak));
        } else {
            killer.sendMessage(line(killer, chain, killer.getName(), streak));
        }
        SoundFx.play(killer, plugin.messages().multikillSound());
    }

    /** 给某个收件人渲染多杀那一行（viewer 为 null = 控制台，用服务器默认语言）。 */
    private Component line(Player viewer, int chain, String playerName, int streak) {
        String lang = viewer == null
                ? plugin.messages().catalog().defaultCode()
                : plugin.messages().code(viewer);
        String prefix = viewer == null
                ? plugin.messages().prefix(null)
                : plugin.messages().prefix(viewer);
        String tier = plugin.messages().textFor(lang, "msg.multikill.tier." + chain);
        return Msg.mini(prefix + plugin.messages().textFor(lang, "msg.multikill.message",
                "player", playerName,
                "streak", String.valueOf(streak),
                "chain", String.valueOf(chain),
                "tier", tier));
    }

    private void showTitle(Player player, int streak) {
        String lang = plugin.messages().code(player);
        String title = plugin.messages().textFor(lang, "msg.killstreak.title",
                "player", player.getName(), "streak", String.valueOf(streak));
        String subtitle = plugin.messages().textFor(lang, "msg.killstreak.subtitle",
                "player", player.getName(), "streak", String.valueOf(streak));
        try {
            player.showTitle(Title.title(Msg.mini(title), Msg.mini(subtitle),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1200), Duration.ofMillis(400))));
        } catch (RuntimeException ignored) {
            // 文案格式写坏时不影响聊天播报
        }
    }
}
