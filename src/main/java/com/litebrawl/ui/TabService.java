package com.litebrawl.ui;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Tab 列表上下方文字（玩家列表的 header / footer）。
 *
 * <p>支持占位符：%player% %online% %map% %countdown% %alive%，
 * 文案在 config.yml 的 tab.header / tab.footer 里改，<newline> 可以换行。</p>
 */
public final class TabService {

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Cached> cache = new HashMap<>();
    private BukkitTask task;

    private record GlobalSnapshot(String map, String countdown, int online, long alive) {
    }

    private record Cached(Component header, Component footer) {
    }

    public TabService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!plugin.settings().tabEnabled()) {
            return;
        }
        long ticks = plugin.settings().tabUpdateSeconds() * 20L;
        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> refresh(), 20L, ticks);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        cache.clear();
        if (!Bukkit.getOnlinePlayers().isEmpty()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
            }
        }
    }

    public void restart() {
        stop();
        start();
    }

    public void refresh() {
        if (!plugin.settings().tabEnabled()) {
            return;
        }
        var onlinePlayers = org.bukkit.Bukkit.getOnlinePlayers();
        GlobalSnapshot global = snapshot(onlinePlayers.size());
        for (Player player : onlinePlayers) {
            if (!plugin.playerSettings().tab(player)) {
                continue;
            }
            send(player, global);
        }
    }

    public void refresh(Player player) {
        if (!plugin.settings().tabEnabled()) {
            return;
        }
        send(player, snapshot(org.bukkit.Bukkit.getOnlinePlayers().size()));
    }

    private GlobalSnapshot snapshot(int online) {
        long alive = org.bukkit.Bukkit.getOnlinePlayers().stream()
                .filter(plugin.game()::isPlaying).count();
        int countdown = plugin.rotation().remainingSeconds();
        return new GlobalSnapshot(
                plugin.maps().active().map(m -> m.displayName()).orElse("-"),
                countdown <= 0 ? "-" : String.valueOf(countdown),
                online, alive);
    }

    private void send(Player player, GlobalSnapshot global) {
        Component header = render(player, plugin.settings().tabHeader(), global);
        Component footer = render(player, plugin.settings().tabFooter(), global);
        Cached previous = cache.get(player.getUniqueId());
        if (previous != null && Objects.equals(previous.header(), header)
                && Objects.equals(previous.footer(), footer)) {
            return;
        }
        player.sendPlayerListHeaderAndFooter(header, footer);
        cache.put(player.getUniqueId(), new Cached(header, footer));
    }

    private Component render(Player viewer, String template, GlobalSnapshot global) {
        if (template == null || template.isBlank()) {
            return Component.empty();
        }
        return Msg.mini(Msg.replace(template,
                "player", viewer.getName(),
                "online", String.valueOf(global.online()),
                "map", global.map(),
                "countdown", global.countdown(),
                "alive", String.valueOf(global.alive())));
    }
}
