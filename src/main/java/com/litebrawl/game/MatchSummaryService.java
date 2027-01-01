package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.Settings;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 公共战场按地图结算。只保留当前地图和最近五张有玩家参加的地图，不读写玩家数据库。 */
public final class MatchSummaryService {
    private static final int HISTORY_LIMIT = 5;
    private static final String REJOIN = "<click:run_command:'/start'><green><bold>[再来一局]</bold></green></click>";
    private final LiteBrawlPlugin plugin;
    private final Map<UUID, BattleStats> stats = new LinkedHashMap<>();
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final Deque<Map<UUID, BattleReport>> history = new ArrayDeque<>();
    private String mapName = "";
    private boolean active;

    public MatchSummaryService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start(String mapName) {
        stats.clear();
        names.clear();
        this.mapName = mapName == null ? "" : mapName;
        active = true;
    }

    public synchronized void enter(UUID id, String name, String map) {
        if (!active) {
            start(map);
        }
        names.put(id, name);
        stats.computeIfAbsent(id, k -> new BattleStats()).enter(System.currentTimeMillis());
    }

    public synchronized void leave(UUID id) {
        BattleStats player = stats.get(id);
        if (player != null) {
            player.leave(System.currentTimeMillis());
        }
    }

    public synchronized void recordKill(UUID id) {
        recordKill(id, true, 0L, 0L);
    }

    public synchronized void recordKill(UUID id, boolean countsForStreak, long coins, long exp) {
        if (active && id != null) {
            stats.computeIfAbsent(id, k -> new BattleStats()).kill(countsForStreak, coins, exp);
        }
    }

    public synchronized void recordAssist(UUID id, long coins, long exp) {
        if (active && id != null) {
            stats.computeIfAbsent(id, k -> new BattleStats()).assist(coins, exp);
        }
    }

    public synchronized void recordDeath(UUID id) {
        recordDeath(id, true);
    }

    public synchronized void recordDeath(UUID id, boolean counted) {
        if (active && id != null) {
            stats.computeIfAbsent(id, k -> new BattleStats()).death(counted, System.currentTimeMillis());
        }
    }

    public synchronized void shoot(UUID shooter, UUID arrow) {
        BattleStats player = stats.get(shooter);
        if (player != null) {
            player.shoot(arrow);
        }
    }

    public synchronized void damage(UUID attacker, UUID victim, double damage, UUID arrow) {
        BattleStats source = stats.get(attacker);
        BattleStats target = stats.get(victim);
        if (source != null && target != null && source != target) {
            source.hit(victim, damage, arrow, System.currentTimeMillis());
            target.hurt(damage);
        }
    }

    public synchronized int participants() {
        return stats.size();
    }

    public synchronized boolean isActive() {
        return active;
    }

    public record Reports(BattleReport current, List<BattleReport> recent) {
        public Reports {
            recent = List.copyOf(recent);
        }
    }

    /** 单次读取同一时刻的当前战报和历史战报，供指令与已绑定的 Web 玩家面板使用。 */
    public synchronized Reports reports(UUID id) {
        BattleStats current = stats.get(id);
        List<BattleReport> recent = new ArrayList<>(HISTORY_LIMIT);
        for (Map<UUID, BattleReport> round : history) {
            BattleReport report = round.get(id);
            if (report != null) {
                recent.add(report);
            }
        }
        return new Reports(current == null ? null : current.snapshot(mapName, System.currentTimeMillis(), false),
                recent);
    }

    static void sortEntries(List<Entry> entries) {
        entries.sort(Comparator.comparingInt(Entry::kills).reversed()
                .thenComparingInt(Entry::deaths)
                .thenComparing(Entry::name));
    }

    record Entry(String name, int kills, int deaths) {
    }

    record Round(String map, Map<UUID, BattleReport> reports, List<Entry> ranking) {
    }

    synchronized Round archive(long now) {
        active = false;
        Map<UUID, BattleReport> reports = new LinkedHashMap<>();
        List<Entry> ranking = new ArrayList<>(stats.size());
        stats.forEach((id, player) -> {
            BattleReport report = player.snapshot(mapName, now, true);
            reports.put(id, report);
            String name = names.get(id);
            ranking.add(new Entry(name == null ? id.toString().substring(0, 8) : name,
                    report.kills(), report.deaths()));
        });
        stats.clear();
        names.clear();
        Map<UUID, BattleReport> snapshot = Map.copyOf(reports);
        if (!reports.isEmpty()) {
            history.addFirst(snapshot);
            if (history.size() > HISTORY_LIMIT) {
                history.removeLast();
            }
        }
        sortEntries(ranking);
        return new Round(mapName, snapshot, List.copyOf(ranking));
    }

    /** 结算与个人记录独立于是否开启全服播报。 */
    public boolean finish() {
        Round round = archive(System.currentTimeMillis());
        Settings.MatchSummary config = plugin.settings().matchSummary();
        List<Entry> sorted = round.ranking();
        if (!config.enabled() || sorted.size() < config.minimumPlayers()) {
            return false;
        }
        plugin.roomMessages().broadcastPublic(Msg.replace(config.title(), "map", round.map()));
        for (int i = 0; i < Math.min(config.topN(), sorted.size()); i++) {
            Entry e = sorted.get(i);
            plugin.roomMessages().broadcastPublic(Msg.replace(config.line(),
                    "rank", String.valueOf(i + 1), "player", e.name(),
                    "kills", String.valueOf(e.kills()), "deaths", String.valueOf(e.deaths())));
        }
        if (config.privateLine()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                BattleReport report = round.reports().get(player.getUniqueId());
                if (report != null && !plugin.privateRooms().isInRoom(player)
                        && !plugin.privateRooms().isWatchingDuel(player)) {
                    Msg.info(player, plugin.settings().prefix(), report.placeholders(config.privateFormat()));
                    prompt(player, true);
                }
            }
        }
        return true;
    }

    public void prompt(Player player, boolean finished) {
        Settings.MatchSummary config = plugin.settings().matchSummary();
        if (config.enabled() && config.rejoinPrompt()) {
            String command = finished ? "/battle last" : "/battle";
            Msg.info(player, plugin.settings().prefix(), "<click:run_command:'" + command
                    + "'><aqua>[查看战报]</aqua></click>  " + REJOIN);
        }
    }

    public void show(Player player, String[] args) {
        Reports data = reports(player.getUniqueId());
        String prefix = plugin.settings().prefix();
        if (args.length == 1 && args[0].equalsIgnoreCase("history")) {
            if (data.recent().isEmpty()) {
                Msg.info(player, prefix, "<gray>最近五局还没有你的结算记录。</gray>");
                return;
            }
            Msg.info(player, prefix, "<gold>最近参战的地图</gold> <gray>点击查看详情</gray>");
            int index = 0;
            for (BattleReport report : data.recent()) {
                index++;
                Msg.send(player, report.placeholders("  <click:run_command:'/battle " + index + "'><aqua>["
                        + index + "] %map%</aqua> <gray>击杀 %kills% · 死亡 %deaths% · 助攻 %assists%</gray></click>"));
            }
            return;
        }
        int index;
        if (args.length == 0) {
            index = 0;
        } else if (args.length == 1 && args[0].equalsIgnoreCase("last")) {
            index = 1;
        } else if (args.length == 1 && args[0].matches("[1-5]")) {
            index = Integer.parseInt(args[0]);
        } else {
            Msg.info(player, prefix, "<gray>用法：/battle [last|history|1-5]</gray>");
            return;
        }
        BattleReport report = index == 0 ? data.current()
                : index <= data.recent().size() ? data.recent().get(index - 1) : null;
        if (report == null) {
            Msg.info(player, prefix, index == 0
                    ? "<gray>本局还没有参战。</gray> <click:run_command:'/battle history'><aqua>[历史战报]</aqua></click>"
                    : "<gray>找不到这场战报，请用 /battle history 查看最近的记录。</gray>");
            return;
        }
        Msg.info(player, prefix, report.placeholders("<gold><bold>" + (index == 0 ? "本局战报" : "历史战报")
                + "</bold></gold> <white>%map%</white>"
                + "<newline>  <yellow>击杀 %kills%</yellow> · <red>死亡 %deaths%</red> · <aqua>助攻 %assists%</aqua> · K/D %kd%"
                + "<newline>  <gray>造成伤害 %dealt% · 承受伤害 %taken% · 箭命中 %hits%/%shots%（%accuracy%）</gray>"
                + "<newline>  <gray>最高连击 %combo% · 最高连杀 %streak% · 最长存活 %survival%</gray>"
                + "<newline>  <green>战斗收益 +%coins% 硬币 · +%exp% 经验</green>"
                + "<newline>  <click:run_command:'/battle history'><aqua>[历史战报]</aqua></click>"));
    }
}
