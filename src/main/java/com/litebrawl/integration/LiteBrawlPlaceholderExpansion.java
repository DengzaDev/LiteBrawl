package com.litebrawl.integration;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** PlaceholderAPI expansion: %litebrawl_&lt;key&gt;%. */
public final class LiteBrawlPlaceholderExpansion extends PlaceholderExpansion {

    private final LiteBrawlPlugin plugin;

    public LiteBrawlPlaceholderExpansion(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "litebrawl";
    }

    @Override
    public String getAuthor() {
        return "DengzaDev";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public String onRequest(OfflinePlayer requested, String params) {
        if (requested == null || params == null) {
            return "";
        }
        if (!Bukkit.isPrimaryThread()) {
            try {
                return Bukkit.getScheduler().callSyncMethod(
                        plugin, () -> onMain(requested, params)).get(2, TimeUnit.SECONDS);
            } catch (Exception ex) {
                return "";
            }
        }
        return onMain(requested, params);
    }

    private String onMain(OfflinePlayer requested, String params) {
        String key = params.toLowerCase(Locale.ROOT);
        Player player = requested.getPlayer();
        Profile profile = plugin.profiles().getIfLoaded(requested.getUniqueId());
        return switch (key) {
            case "coins" -> String.valueOf(profile == null ? 0L : profile.getCoins());
            case "experience", "exp" -> String.valueOf(profile == null ? 0L : profile.getExperience());
            case "level" -> String.valueOf(profile == null ? 1 : plugin.profiles().levelOf(profile.getExperience()));
            case "exp_left", "exp_remaining" -> String.valueOf(profile == null ? 0L
                    : plugin.profiles().experienceRemaining(profile.getExperience()));
            case "exp_required" -> String.valueOf(profile == null ? 0L
                    : plugin.profiles().experienceRequiredForCurrentLevel(profile.getExperience()));
            case "exp_next" -> {
                int level = profile == null ? 1 : plugin.profiles().levelOf(profile.getExperience());
                yield String.valueOf(level >= plugin.settings().levelMax() ? 0L
                        : plugin.profiles().experienceForLevel(level + 1));
            }
            case "exp_percent" -> String.valueOf(profile == null ? 0
                    : plugin.profiles().experienceProgressPercent(profile.getExperience()));
            case "kills" -> String.valueOf(profile == null ? 0 : profile.getKills());
            case "deaths" -> String.valueOf(profile == null ? 0 : profile.getDeaths());
            case "assists" -> String.valueOf(profile == null ? 0 : profile.getAssists());
            case "kd", "kdr" -> String.format(Locale.ROOT, "%.2f", profile == null ? 0.0D : profile.kd());
            case "streak" -> String.valueOf(plugin.bounty().streak(requested.getUniqueId()));
            case "bounty" -> String.valueOf(plugin.bounty().bounty(requested.getUniqueId()));
            case "playing" -> String.valueOf(player != null && plugin.game().isPlaying(player));
            case "team" -> plugin.teams().teamNameOf(requested.getUniqueId());
            case "arrows" -> player == null ? "0" : String.valueOf(plugin.quivers().count(player));
            case "arrows_max" -> player == null ? "0" : String.valueOf(plugin.quivers().maxFor(player));
            case "protection" -> player == null ? "0" : String.valueOf(plugin.protection().remainingSeconds(player));
            case "status" -> player != null && plugin.game().isPlaying(player) ? "playing" : "idle";
            case "map" -> plugin.maps().active().map(map -> map.displayName()).orElse("");
            case "countdown" -> String.valueOf(Math.max(0, plugin.rotation().remainingSeconds()));
            case "join_locked" -> String.valueOf(plugin.rotation().joinLocked());
            case "alive" -> String.valueOf(plugin.getServer().getOnlinePlayers().stream()
                    .filter(plugin.game()::isPlaying).count());
            case "bots" -> String.valueOf(plugin.bots().count());
            case "weapon_name_sword" -> profile == null ? ""
                    : profile.setting("weapon-name-sword", "");
            case "weapon_name_bow" -> profile == null ? ""
                    : profile.setting("weapon-name-bow", "");
            case "online" -> String.valueOf(plugin.getServer().getOnlinePlayers().size());
            case "max_players" -> String.valueOf(plugin.getServer().getMaxPlayers());
            default -> null;
        };
    }
}
