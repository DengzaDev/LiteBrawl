package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 单局结算：换图时统计上一局的击杀/死亡，全服播 TOP N，并私聊每个人自己的战绩。
 *
 * <p>数据只存在内存里，按 player UUID 累计；换图结算后清空，
 * 所以不会污染总榜（总榜走 Profile 落库）。</p>
 */
public final class MatchSummaryService {

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, int[]> stats = new LinkedHashMap<>();
    private String mapName = "";
    private boolean active;

    public MatchSummaryService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 开始一局（进场或换图后调用）。 */
    public synchronized void start(String mapName) {
        stats.clear();
        this.mapName = mapName == null ? "" : mapName;
        this.active = true;
    }

    /** 记一次击杀。 */
    public synchronized void recordKill(UUID uuid) {
        if (!active || uuid == null) {
            return;
        }
        stats.computeIfAbsent(uuid, k -> new int[2])[0]++;
    }

    /** 记一次死亡。 */
    public synchronized void recordDeath(UUID uuid) {
        if (!active || uuid == null) {
            return;
        }
        stats.computeIfAbsent(uuid, k -> new int[2])[1]++;
    }

    public synchronized int participants() {
        return stats.size();
    }

    public synchronized boolean isActive() {
        return active;
    }

    /** 排序规则：击杀降序 → 死亡升序 → 名字升序。抽出来便于单测。 */
    static void sortEntries(List<Entry> entries) {
        entries.sort(Comparator.comparingInt((Entry e) -> -e.kills)
                .thenComparingInt(Entry::deaths)
                .thenComparing(Entry::name));
    }

    /** 单条结算记录。 */
    record Entry(String name, int kills, int deaths) {
    }

    /** 结算上一局并广播。 */
    public boolean finish() {
        List<Entry> sorted;
        String titleMap;
        synchronized (this) {
            active = false;
            titleMap = mapName;
            if (stats.isEmpty()) {
                return false;
            }
            sorted = new ArrayList<>(stats.size());
            stats.forEach((uuid, pair) -> {
                Player player = Bukkit.getPlayer(uuid);
                String name = player == null ? "" : player.getName();
                if (name.isEmpty()) {
                    var offline = Bukkit.getOfflinePlayer(uuid);
                    name = offline.getName() == null ? uuid.toString().substring(0, 8) : offline.getName();
                }
                sorted.add(new Entry(name, pair[0], pair[1]));
            });
            stats.clear();
        }
        MatchSummaryService.sortEntries(sorted);

        int minimum = plugin.getConfig().getInt("match-summary.minimum-players", 2);
        if (!plugin.getConfig().getBoolean("match-summary.enabled", true)
                || sorted.size() < Math.max(1, minimum)) {
            return false;
        }
        String prefix = plugin.settings().prefix();
        String title = Msg.replace(plugin.getConfig().getString("match-summary.title",
                "<gold><bold>本局结算</bold></gold>"), "map", titleMap);
        plugin.roomMessages().broadcastPublic(prefix + title);

        int topN = Math.max(1, plugin.getConfig().getInt("match-summary.top-n", 3));
        String lineFormat = plugin.getConfig().getString("match-summary.line",
                "<gray>%rank%.</gray> <white>%player%</white> <dark_gray>击杀</dark_gray> <yellow>%kills%</yellow>");
        for (int i = 0; i < Math.min(topN, sorted.size()); i++) {
            Entry e = sorted.get(i);
            plugin.roomMessages().broadcastPublic(prefix + Msg.replace(lineFormat,
                    "rank", String.valueOf(i + 1),
                    "player", e.name(),
                    "kills", String.valueOf(e.kills()),
                    "deaths", String.valueOf(e.deaths())));
        }
        if (plugin.getConfig().getBoolean("match-summary.private-line", true)) {
            String privateFormat = plugin.getConfig().getString("match-summary.private-line-format",
                    "<gray>本局战绩：</gray><yellow>%kills%</yellow> <dark_gray>击杀 · </dark_gray>"
                            + "<red>%deaths%</red> <dark_gray>死亡</dark_gray>");
            for (Player player : Bukkit.getOnlinePlayers()) {
                for (Entry e : sorted) {
                    if (e.name().equals(player.getName())) {
                        Msg.info(player, prefix, privateFormat,
                                "kills", String.valueOf(e.kills()),
                                "deaths", String.valueOf(e.deaths()));
                        break;
                    }
                }
            }
        }
        return true;
    }
}
