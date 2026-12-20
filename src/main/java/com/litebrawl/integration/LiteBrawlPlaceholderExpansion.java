package com.litebrawl.integration;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.data.Profile;
import com.litebrawl.progress.ProgressionService;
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
                return PlatformScheduler.callSync(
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
            case "private_room" -> {
                var room = player == null || plugin.privateRooms() == null
                        ? null : plugin.privateRooms().roomOf(player.getUniqueId());
                yield room == null ? "" : room.id();
            }
            case "private_room_owner" -> {
                var room = player == null || plugin.privateRooms() == null
                        ? null : plugin.privateRooms().roomOf(player.getUniqueId());
                yield room == null ? "" : room.ownerName();
            }
            case "replay_recording" -> String.valueOf(plugin.replays() != null
                    && plugin.replays().isRecording());
            case "replay_playing" -> String.valueOf(plugin.replays() != null
                    && plugin.replays().isPlaying());
            case "energy" -> player == null ? ""
                    : String.valueOf(plugin.progression().energy(player));
            case "elo", "season_elo" -> player == null ? ""
                    : String.valueOf(plugin.progression().elo(player));
            case "rank", "rank_name" -> player == null ? ""
                    : plugin.progression().rankName(player);
            case "rank_badge", "badge" -> player == null ? ""
                    : plugin.progression().rankBadge(player);
            case "season" -> player == null ? ""
                    : plugin.progression().season(player).season();
            case "season_wins" -> player == null ? ""
                    : String.valueOf(plugin.progression().season(player).wins());
            case "season_losses" -> player == null ? ""
                    : String.valueOf(plugin.progression().season(player).losses());
            case "season_games" -> player == null ? ""
                    : String.valueOf(plugin.progression().season(player).games());
            case "duel_last_opponent" -> player == null ? ""
                    : plugin.progression().history(player).stream()
                    .findFirst().map(ProgressionService.DuelHistoryEntry::opponent).orElse("");
            case "duel_last_result" -> player == null ? ""
                    : plugin.progression().history(player).stream().findFirst()
                    .map(entry -> entry.win() ? "WIN" : "LOSS").orElse("");
            case "duel_last_delta" -> player == null ? ""
                    : plugin.progression().history(player).stream().findFirst()
                    .map(entry -> String.valueOf(entry.eloDelta())).orElse("");
            default -> null;
        };
    }
}
