package com.litebrawl.progress;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 赛季归档：跨月时把上一赛季的 ELO / 胜负 / 段位快照写入单独归档键，
 * 避免每个玩家无限攒 progress.season-reward.* 键，也方便事后查询历史赛季。
 *
 * <p>奖励本身仍由 {@link ProgressionService#ensureSeasonRollover} 按上月最终段位发放一次，
 * 这里只负责「留一份可读的历史」，不改任何余额。</p>
 */
public final class SeasonArchiveService {

    private static final int MAX_ARCHIVED_SEASONS = 12;

    private final LiteBrawlPlugin plugin;

    public SeasonArchiveService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 在赛季切换时保存旧赛季快照；已归档过的赛季跳过。 */
    public void archiveIfNeeded(Player player, Profile profile, String previousSeason) {
        if (profile == null || previousSeason == null
                || !previousSeason.matches("\\d{4}-\\d{2}")) {
            return;
        }
        String key = "progress.season-archive." + previousSeason;
        if (profile.settingBool(key, false)) {
            return;
        }
        String raw = profile.setting("progress.season", "");
        String[] parts = raw.split(":", -1);
        if (parts.length < 5 || !previousSeason.equals(parts[0])) {
            return;
        }
        int elo = parseInt(parts[1], 1000);
        int wins = parseInt(parts[2], 0);
        int losses = parseInt(parts[3], 0);
        int games = parseInt(parts[4], 0);
        String rank = plugin.progression().rankInfo(elo).name();
        profile.setSetting(key, true);
        profile.setSetting("progress.season-archive-data." + previousSeason,
                elo + ":" + wins + ":" + losses + ":" + games + ":" + rank);
        prune(profile);
        plugin.profiles().saveAsync(profile);
        if (player != null && player.isOnline()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<gold>上赛季已归档</gold> <dark_gray>·</dark_gray> <white>%season%</white>",
                    "season", previousSeason);
        }
    }

    /** 读某个玩家的历史赛季快照（最新在前）。 */
    public List<String> list(Profile profile) {
        if (profile == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, String> entry : profile.rawSettings().entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("progress.season-archive-data.") || !entry.getValue().contains(":")) {
                continue;
            }
            String season = key.substring("progress.season-archive-data.".length());
            String[] p = entry.getValue().split(":", -1);
            if (p.length < 5) {
                continue;
            }
            result.add(season + "  ELO " + p[0] + "  " + p[4]
                    + "  " + p[1] + "胜/" + p[2] + "负/" + p[3] + "局");
        }
        result.sort(java.util.Comparator.reverseOrder());
        return result;
    }

    /** 当前赛季 id。 */
    public String currentSeason() {
        return YearMonth.now().toString();
    }

    /** 只保留最近 MAX_ARCHIVED_SEASONS 个赛季的归档数据，防止设置列变长超限。 */
    private void prune(Profile profile) {
        List<String> seasons = new ArrayList<>();
        for (String key : profile.rawSettings().keySet()) {
            if (key.startsWith("progress.season-archive-data.")) {
                seasons.add(key.substring("progress.season-archive-data.".length()));
            }
        }
        if (seasons.size() <= MAX_ARCHIVED_SEASONS) {
            return;
        }
        seasons.sort(java.util.Comparator.reverseOrder());
        for (int i = MAX_ARCHIVED_SEASONS; i < seasons.size(); i++) {
            String s = seasons.get(i);
            profile.setSetting("progress.season-archive." + s, null);
            profile.setSetting("progress.season-archive-data." + s, null);
        }
    }

    private static int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
