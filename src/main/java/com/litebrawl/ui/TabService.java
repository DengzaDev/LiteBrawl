package com.litebrawl.ui;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tab 列表上下方文字（玩家列表的 header / footer）。
 *
 * <p>支持占位符：%player% %online% %map% %countdown% %alive%，
 * 文案在 config.yml 的 tab.header / tab.footer 里改，<newline> 可以换行。</p>
 */
public final class TabService {

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();
    private PlatformScheduler.Handle task;

    private record GlobalSnapshot(String map, String countdown, int online, long alive) {
    }

    private record Cached(String headerText, String footerText,
                          Component header, Component footer) {
    }

    public TabService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!plugin.settings().tabEnabled()) {
            return;
        }
        long ticks = plugin.settings().tabUpdateSeconds() * 20L;
        task = PlatformScheduler.runTimer(plugin, 20L, ticks, this::refresh);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        cache.clear();
        List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
        PlatformScheduler.forEachPlayer(plugin, online,
                player -> player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty()));
    }

    public void restart() {
        stop();
        start();
    }

    public void refresh() {
        if (!plugin.settings().tabEnabled()) {
            return;
        }
        List<Player> onlinePlayers = List.copyOf(Bukkit.getOnlinePlayers());
        GlobalSnapshot global = snapshot(onlinePlayers);
        PlatformScheduler.forEachPlayer(plugin, onlinePlayers, player -> {
            if (!plugin.playerSettings().tab(player)) {
                return;
            }
            send(player, global);
        });
    }

    public void refresh(Player player) {
        if (!plugin.settings().tabEnabled()) {
            return;
        }
        send(player, snapshot(List.copyOf(Bukkit.getOnlinePlayers())));
    }

    private GlobalSnapshot snapshot(List<Player> online) {
        long alive = 0L;
        for (Player player : online) {
            if (plugin.game().isPlaying(player)) {
                alive++;
            }
        }
        int countdown = plugin.rotation().remainingSeconds();
        return new GlobalSnapshot(
                plugin.maps().active().map(m -> m.displayName()).orElse("-"),
                countdown <= 0 ? "-" : String.valueOf(countdown),
                online.size(), alive);
    }

    private void send(Player player, GlobalSnapshot global) {
        String headerText = renderText(player, plugin.settings().tabHeader(), global);
        String footerText = renderText(player, plugin.settings().tabFooter(), global);
        Cached previous = cache.get(player.getUniqueId());
        if (previous != null && Objects.equals(previous.headerText(), headerText)
                && Objects.equals(previous.footerText(), footerText)) {
            return;
        }
        Component header = Msg.mini(headerText);
        Component footer = Msg.mini(footerText);
        player.sendPlayerListHeaderAndFooter(header, footer);
        cache.put(player.getUniqueId(), new Cached(headerText, footerText, header, footer));
    }

    private String renderText(Player viewer, String template, GlobalSnapshot global) {
        if (template == null || template.isBlank()) {
            return "";
        }
        var season = plugin.progression().season(viewer);
        return Msg.replace(template,
                "player", viewer.getName(),
                "online", String.valueOf(global.online()),
                "map", global.map(),
                "countdown", global.countdown(),
                "alive", String.valueOf(global.alive()),
                "rank", season.rank().name(),
                "rank_badge", season.rank().badge(),
                "elo", String.valueOf(season.elo()),
                "energy", String.valueOf(plugin.progression().energy(viewer)),
                "season", season.season());
    }
}
