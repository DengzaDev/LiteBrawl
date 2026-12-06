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
        String template = plugin.messages().killstreakTierText(streak);
        if (template == null) {
            return;
        }
        Component line = Msg.mini(plugin.settings().prefix() + Msg.replace(template,
                "player", killer.getName(),
                "streak", String.valueOf(streak)));
        send(line, killer, streak >= plugin.messages().killstreakBroadcastFrom());

        int titleFrom = plugin.messages().killstreakTitleFrom();
        if (titleFrom > 0 && streak >= titleFrom) {
            showTitle(killer, plugin.messages().killstreakTitle(), plugin.messages().killstreakSubtitle(), streak);
        }
        SoundFx.play(killer, plugin.messages().killstreakSound());
    }

    private void announceMultiKill(Player killer, int chain, int streak) {
        String label = plugin.messages().multikillLabel(chain);
        if (label == null) {
            return;
        }
        Component line = Msg.mini(plugin.settings().prefix() + Msg.replace(plugin.messages().multikillMessage(),
                "player", killer.getName(),
                "streak", String.valueOf(streak),
                "chain", String.valueOf(chain),
                "tier", label));
        send(line, killer, chain >= plugin.messages().multikillBroadcastFrom());
        SoundFx.play(killer, plugin.messages().multikillSound());
    }

    private void send(Component line, Player killer, boolean global) {
        if (global) {
            Bukkit.getConsoleSender().sendMessage(line);
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(line);
            }
            return;
        }
        killer.sendMessage(line);
    }

    private void showTitle(Player player, String titleTemplate, String subtitleTemplate, int streak) {
        String title = Msg.replace(titleTemplate, "player", player.getName(), "streak", String.valueOf(streak));
        String subtitle = Msg.replace(subtitleTemplate, "player", player.getName(), "streak", String.valueOf(streak));
        try {
            player.showTitle(Title.title(Msg.mini(title), Msg.mini(subtitle),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1200), Duration.ofMillis(400))));
        } catch (RuntimeException ignored) {
            // 文案格式写坏时不影响聊天播报
        }
    }
}
