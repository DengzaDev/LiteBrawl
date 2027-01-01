package com.litebrawl.progress;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 玩家成长系统：日/周任务、成就、精力、赛季 ELO、段位和排行榜。
 *
 * <p>数据全部存进现有 {@link Profile} 的 settings 字段，避免新增 SQL 列并保持
 * 旧档案兼容。每个任务只保存一个滚动值：周期:进度:已领取。</p>
 */
public final class ProgressionService {

    public static final int MAX_ENERGY = 100;
    public static final int DUEL_ENERGY_COST = 10;
    private static final int START_ELO = 1000;
    private static final int ELO_K = 32;

    public enum Scope {
        DAILY,
        WEEKLY
    }

    public record QuestDef(String id, Scope scope, String name, String description,
                           int target, long rewardCoins, long rewardExp, int rewardEnergy) {
    }

    public enum AchievementMetric {
        KILLS,
        WINS,
        GAMES,
        ELO
    }

    public record AchievementDef(String id, String name, String description,
                                 AchievementMetric metric, int target,
                                 long rewardCoins, long rewardExp) {
    }

    public record RankInfo(String name, String badge, int minElo) {
    }

    public record QuestView(QuestDef def, int progress, boolean claimed) {
        public boolean complete() {
            return progress >= def.target();
        }
    }

    public record AchievementView(AchievementDef def, int progress, boolean unlocked) {
        public boolean complete() {
            return unlocked || progress >= def.target();
        }
    }

    public record SeasonView(String season, int elo, int wins, int losses,
                             int games, RankInfo rank) {
    }

    public record LeaderEntry(String name, int elo, RankInfo rank) {
    }

    public record EloResult(int winnerBefore, int winnerAfter,
                            int loserBefore, int loserAfter) {
    }

    public record DuelHistoryEntry(String season, String opponent,
                                   boolean win, int eloDelta) {
    }

    public record DailyRewardResult(boolean success, int streak,
                                    long coins, long exp, int energy) {
    }

    private record QuestState(String period, int progress, boolean claimed) {
    }

    private record SeasonState(String season, int elo, int wins, int losses, int games) {
    }

    private record EnergyState(String date, int value) {
    }

    private static final List<QuestDef> QUESTS = List.of(
            new QuestDef("daily_kills", Scope.DAILY, "今日击杀",
                    "在任意对局中击杀 3 名玩家", 3, 50, 20, 10),
            new QuestDef("daily_matches", Scope.DAILY, "今日对局",
                    "完成 2 场约战/重赛", 2, 40, 20, 10),
            new QuestDef("daily_wins", Scope.DAILY, "今日首胜",
                    "赢得 1 场约战", 1, 80, 40, 20),
            new QuestDef("daily_energy", Scope.DAILY, "精力消耗",
                    "消耗 20 点精力", 20, 30, 10, 0),
            new QuestDef("weekly_kills", Scope.WEEKLY, "本周击杀",
                    "本周累计击杀 15 名玩家", 15, 300, 100, 30),
            new QuestDef("weekly_matches", Scope.WEEKLY, "本周对局",
                    "本周完成 10 场约战/重赛", 10, 250, 100, 30),
            new QuestDef("weekly_wins", Scope.WEEKLY, "本周胜场",
                    "本周赢得 5 场约战", 5, 400, 150, 50),
            new QuestDef("weekly_energy", Scope.WEEKLY, "本周精力",
                    "本周累计消耗 100 点精力", 100, 200, 80, 0)
    );

    private static final List<AchievementDef> ACHIEVEMENTS = List.of(
            new AchievementDef("first_win", "初战告捷", "赢得第一场约战",
                    AchievementMetric.WINS, 1, 100, 50),
            new AchievementDef("kills_10", "小有名气", "累计击杀 10 名玩家",
                    AchievementMetric.KILLS, 10, 100, 50),
            new AchievementDef("kills_100", "百人斩", "累计击杀 100 名玩家",
                    AchievementMetric.KILLS, 100, 500, 250),
            new AchievementDef("kills_1000", "千人斩", "累计击杀 1000 名玩家",
                    AchievementMetric.KILLS, 1000, 2000, 1000),
            new AchievementDef("duel_10", "约战高手", "本赛季赢得 10 场约战",
                    AchievementMetric.WINS, 10, 300, 150),
            new AchievementDef("elo_1300", "铂金之心", "赛季 ELO 达到 1300",
                    AchievementMetric.ELO, 1300, 300, 150),
            new AchievementDef("elo_1500", "钻石意志", "赛季 ELO 达到 1500",
                    AchievementMetric.ELO, 1500, 600, 300),
            new AchievementDef("season_50", "百战不殆", "本赛季完成 50 场约战",
                    AchievementMetric.GAMES, 50, 500, 250),
            new AchievementDef("wins_25", "常胜将军", "本赛季赢得 25 场约战",
                    AchievementMetric.WINS, 25, 800, 400),
            new AchievementDef("season_100", "百战之王", "本赛季完成 100 场约战",
                    AchievementMetric.GAMES, 100, 1200, 600),
            new AchievementDef("elo_1700", "大师风范", "赛季 ELO 达到 1700",
                    AchievementMetric.ELO, 1700, 800, 400),
            new AchievementDef("elo_1900", "宗师之境", "赛季 ELO 达到 1900",
                    AchievementMetric.ELO, 1900, 1500, 750)
    );

    private static final RankInfo[] RANKS = {
            new RankInfo("青铜", "<dark_gray>[</dark_gray><gold>青铜</gold><dark_gray>]</dark_gray>", 0),
            new RankInfo("白银", "<dark_gray>[</dark_gray><white>白银</white><dark_gray>]</dark_gray>", 1100),
            new RankInfo("黄金", "<dark_gray>[</dark_gray><yellow>黄金</yellow><dark_gray>]</dark_gray>", 1250),
            new RankInfo("铂金", "<dark_gray>[</dark_gray><aqua>铂金</aqua><dark_gray>]</dark_gray>", 1400),
            new RankInfo("钻石", "<dark_gray>[</dark_gray><blue>钻石</blue><dark_gray>]</dark_gray>", 1550),
            new RankInfo("大师", "<dark_gray>[</dark_gray><light_purple>大师</light_purple><dark_gray>]</dark_gray>", 1700),
            new RankInfo("宗师", "<dark_gray>[</dark_gray><gradient:#ffdc73:#ff6b6b><bold>宗师</bold></gradient><dark_gray>]</dark_gray>", 1900)
    };

    private final LiteBrawlPlugin plugin;
    private final Queue<Consumer<List<LeaderEntry>>> leaderboardWaiters =
            new ConcurrentLinkedQueue<>();
    private final AtomicBoolean leaderboardLoading = new AtomicBoolean();
    private volatile List<LeaderEntry> leaderboardCache = List.of();
    private volatile long leaderboardExpiresAt;
    private volatile long leaderboardVersion;

    public ProgressionService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public List<QuestDef> questDefinitions() {
        return QUESTS;
    }

    public List<AchievementDef> achievementDefinitions() {
        return ACHIEVEMENTS;
    }

    public RankInfo rankInfo(int elo) {
        RankInfo result = RANKS[0];
        for (RankInfo rank : RANKS) {
            if (elo >= rank.minElo()) {
                result = rank;
            }
        }
        return result;
    }

    public String rankName(Player player) {
        return season(player).rank().name();
    }

    public String rankBadge(Player player) {
        return season(player).rank().badge();
    }

    public int elo(Player player) {
        return season(player).elo();
    }

    public SeasonView season(Player player) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        if (profile == null) {
            return new SeasonView(currentSeason(), START_ELO, 0, 0, 0,
                    rankInfo(START_ELO));
        }
        ensureSeasonRollover(player, profile, true);
        return seasonView(profile);
    }

    /** 只读快照，供 Web 查看离线资料时使用，不触发赛季发奖。 */
    public SeasonView seasonView(Profile profile) {
        SeasonState state = readSeason(profile);
        return new SeasonView(state.season(), state.elo(), state.wins(),
                state.losses(), state.games(), rankInfo(state.elo()));
    }

    public int energy(Player player) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        if (profile == null) {
            return MAX_ENERGY;
        }
        synchronized (profile) {
            EnergyState state = readEnergy(profile);
            if (!state.date().equals(currentDate())) {
                writeEnergy(profile, new EnergyState(currentDate(), MAX_ENERGY));
                plugin.profiles().saveAsync(profile);
                return MAX_ENERGY;
            }
            return state.value();
        }
    }

    public boolean dailyAvailable(Player player) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        return dailyAvailableFor(profile);
    }

    public boolean dailyAvailableFor(Profile profile) {
        return profile != null
                && !currentDate().equals(profile.setting("progress.daily.date", ""));
    }

    public int nextDailyStreak(Player player) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        if (profile == null) {
            return 1;
        }
        String today = currentDate();
        String lastDate = profile.setting("progress.daily.date", "");
        int stored = Math.max(1, Math.min(7,
                parseInt(profile.setting("progress.daily.streak", "0"), 0)));
        if (today.equals(lastDate)) {
            return stored;
        }
        return previousDate().equals(lastDate) ? Math.min(7, stored + 1) : 1;
    }

    /** 每日签到：连续 7 天为一轮，中断后从第 1 天重新开始。 */
    public DailyRewardResult claimDaily(Player player) {
        Profile profile = writable(player);
        if (profile == null) {
            return new DailyRewardResult(false, 1, 0, 0, 0);
        }
        synchronized (profile) {
            String today = currentDate();
            if (today.equals(profile.setting("progress.daily.date", ""))) {
                int streak = Math.max(1, Math.min(7,
                        parseInt(profile.setting("progress.daily.streak", "1"), 1)));
                return new DailyRewardResult(false, streak, 0, 0, 0);
            }
            String lastDate = profile.setting("progress.daily.date", "");
            int previous = parseInt(profile.setting("progress.daily.streak", "0"), 0);
            int streak = previousDate().equals(lastDate)
                    ? Math.min(7, Math.max(1, previous) + 1) : 1;
            long coins = dailyCoins(streak);
            long exp = dailyExp(streak);
            int energy = 10;
            profile.setSetting("progress.daily.date", today);
            profile.setSetting("progress.daily.streak", String.valueOf(streak));
            profile.addCoins(coins);
            profile.addExperience(exp);
            addEnergy(profile, energy);
            plugin.profiles().saveAsync(profile);
            DailyRewardResult result =
                    new DailyRewardResult(true, streak, coins, exp, energy);
            PlatformScheduler.runEntity(plugin, player, () ->
                    Msg.info(player, plugin.settings().prefix(),
                            "<gold>每日签到</gold> <dark_gray>·</dark_gray> "
                                    + "连续第 <yellow>%streak%</yellow> 天"
                                    + " <green>+%coins% 硬币</green>"
                                    + " <aqua>+%exp% 经验</aqua>"
                                    + " <white>+%energy% 精力</white>",
                            "streak", String.valueOf(streak),
                            "coins", String.valueOf(coins),
                            "exp", String.valueOf(exp),
                            "energy", String.valueOf(energy)));
            return result;
        }
    }

    public boolean consumeEnergy(Player player, int amount) {
        if (player == null || amount <= 0) {
            return true;
        }
        Profile profile = writable(player);
        if (profile == null) {
            return false;
        }
        synchronized (profile) {
            EnergyState state = readEnergy(profile);
            int current = currentDate().equals(state.date()) ? state.value() : MAX_ENERGY;
            if (current < amount) {
                return false;
            }
            writeEnergy(profile, new EnergyState(currentDate(), current - amount));
            addQuest(profile, "daily_energy", amount);
            addQuest(profile, "weekly_energy", amount);
            plugin.profiles().saveAsync(profile);
            return true;
        }
    }

    /** 约战创建失败时退回预扣精力，避免因异步克隆异常损失次数。 */
    public void refundEnergy(Player player, int amount) {
        Profile profile = writable(player);
        if (profile != null && amount > 0) {
            addEnergy(profile, amount);
            plugin.profiles().saveAsync(profile);
        }
    }

    public void recordKill(Player player) {
        recordKill(player, true);
    }

    /** 供击杀结算把成长数据合并到同一份档案保存，减少一次异步落库。 */
    public void recordKill(Player player, boolean save) {
        Profile profile = writable(player);
        if (profile == null) {
            return;
        }
        addQuest(profile, "daily_kills", 1);
        addQuest(profile, "weekly_kills", 1);
        checkAchievements(player, profile);
        if (save) {
            plugin.profiles().saveAsync(profile);
        }
    }

    public EloResult recordDuelResult(Player winner, Player loser) {
        Profile winnerProfile = writable(winner);
        Profile loserProfile = writable(loser);
        if (winnerProfile == null || loserProfile == null || winner.equals(loser)) {
            return new EloResult(START_ELO, START_ELO, START_ELO, START_ELO);
        }
        ensureSeasonRollover(winner, winnerProfile, false);
        ensureSeasonRollover(loser, loserProfile, false);
        SeasonState winnerState = readSeason(winnerProfile);
        SeasonState loserState = readSeason(loserProfile);
        int[] next = eloAfter(winnerState.elo(), loserState.elo());
        int winnerAfter = next[0];
        int loserAfter = next[1];
        writeSeason(winnerProfile, new SeasonState(currentSeason(), winnerAfter,
                winnerState.wins() + 1, winnerState.losses(), winnerState.games() + 1));
        writeSeason(loserProfile, new SeasonState(currentSeason(), loserAfter,
                loserState.wins(), loserState.losses() + 1, loserState.games() + 1));

        addQuest(winnerProfile, "daily_matches", 1);
        addQuest(loserProfile, "daily_matches", 1);
        addQuest(winnerProfile, "weekly_matches", 1);
        addQuest(loserProfile, "weekly_matches", 1);
        addQuest(winnerProfile, "daily_wins", 1);
        addQuest(winnerProfile, "weekly_wins", 1);
        appendHistory(winnerProfile, loser.getName(), true, winnerAfter - winnerState.elo());
        appendHistory(loserProfile, winner.getName(), false, loserAfter - loserState.elo());

        checkAchievements(winner, winnerProfile);
        checkAchievements(loser, loserProfile);
        invalidateLeaderboard();
        plugin.profiles().saveAsync(winnerProfile);
        plugin.profiles().saveAsync(loserProfile);
        return new EloResult(winnerState.elo(), winnerAfter,
                loserState.elo(), loserAfter);
    }

    public List<QuestView> quests(Player player, Scope scope) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        return questViews(profile, scope);
    }

    public List<QuestView> questViews(Profile profile, Scope scope) {
        List<QuestView> result = new ArrayList<>();
        for (QuestDef def : QUESTS) {
            if (def.scope() != scope) {
                continue;
            }
            QuestState state = profile == null
                    ? new QuestState(currentPeriod(scope), 0, false)
                    : readQuest(profile, def);
            result.add(new QuestView(def, state.progress(), state.claimed()));
        }
        return result;
    }

    public List<AchievementView> achievements(Player player) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        List<AchievementView> result = new ArrayList<>();
        int kills = profile == null ? 0 : profile.getKills();
        SeasonState seasonState = profile == null
                ? new SeasonState(currentSeason(), START_ELO, 0, 0, 0)
                : readSeason(profile);
        for (AchievementDef def : ACHIEVEMENTS) {
            boolean unlocked = profile != null
                    && profile.settingBool("progress.a." + def.id(), false);
            int progress = switch (def.metric()) {
                case KILLS -> kills;
                case WINS -> seasonState.wins();
                case GAMES -> seasonState.games();
                case ELO -> seasonState.elo();
            };
            result.add(new AchievementView(def, progress, unlocked));
        }
        return result;
    }

    public boolean claim(Player player, String questId) {
        Profile profile = writable(player);
        QuestDef def = QUESTS.stream().filter(quest -> quest.id().equalsIgnoreCase(questId))
                .findFirst().orElse(null);
        if (profile == null || def == null) {
            return false;
        }
        synchronized (profile) {
            QuestState state = readQuest(profile, def);
            if (state.claimed() || state.progress() < def.target()) {
                return false;
            }
            writeQuest(profile, def, new QuestState(state.period(), state.progress(), true));
            profile.addCoins(def.rewardCoins());
            profile.addExperience(def.rewardExp());
            if (def.rewardEnergy() > 0) {
                addEnergy(profile, def.rewardEnergy());
            }
            plugin.profiles().saveAsync(profile);
        }
        plugin.callApiEvent(new com.litebrawl.api.event.LiteBrawlQuestCompleteEvent(
                plugin, player, def.id(), def.rewardCoins(), def.rewardExp()));
        Msg.info(player, plugin.settings().prefix(),
                "<green>任务已领取</green> <dark_gray>·</dark_gray> <white>%name%</white>"
                        + " <gray>(+%coins% 硬币, +%exp% 经验%energy%)</gray>",
                "name", def.name(),
                "coins", String.valueOf(def.rewardCoins()),
                "exp", String.valueOf(def.rewardExp()),
                "energy", def.rewardEnergy() > 0
                        ? ", +" + def.rewardEnergy() + " 精力" : "");
        return true;
    }

    public List<DuelHistoryEntry> history(Player player) {
        Profile profile = player == null ? null : plugin.profiles().getIfLoaded(player.getUniqueId());
        return profile == null ? List.of()
                : parseHistory(profile.setting("progress.duel-history", ""));
    }

    /** 一次领取当前周期所有已完成任务，减少玩家逐个点击。 */
    public int claimAll(Player player) {
        int claimed = 0;
        for (Scope scope : Scope.values()) {
            for (QuestView view : quests(player, scope)) {
                if (view.complete() && !view.claimed() && claim(player, view.def().id())) {
                    claimed++;
                }
            }
        }
        return claimed;
    }

    public void leaderboard(Consumer<List<LeaderEntry>> callback) {
        if (callback != null) {
            leaderboardWaiters.add(callback);
        }
        if (System.currentTimeMillis() < leaderboardExpiresAt) {
            flushLeaderboardWaiters(leaderboardCache);
            return;
        }
        if (!leaderboardLoading.compareAndSet(false, true)) {
            return;
        }
        long version = leaderboardVersion;
        PlatformScheduler.runAsync(plugin, () -> {
            List<LeaderEntry> entries = new ArrayList<>();
            String season = currentSeason();
            try {
                for (Profile profile : plugin.profiles().all()) {
                    // 上赛季未参赛的旧档案不进入本赛季榜，避免大量 1000 分占位。
                    if (!profile.setting("progress.season", "").startsWith(season + ":")) {
                        continue;
                    }
                    SeasonState state = readSeason(profile);
                    entries.add(new LeaderEntry(profile.getName(), state.elo(),
                            rankInfo(state.elo())));
                }
                entries.sort(Comparator.comparingInt(LeaderEntry::elo).reversed()
                        .thenComparing(LeaderEntry::name, String.CASE_INSENSITIVE_ORDER));
            } finally {
                List<LeaderEntry> top = List.copyOf(
                        entries.subList(0, Math.min(10, entries.size())));
                if (version == leaderboardVersion) {
                    leaderboardCache = top;
                    leaderboardExpiresAt = System.currentTimeMillis() + 30_000L;
                } else {
                    leaderboardCache = List.of();
                    leaderboardExpiresAt = 0L;
                }
                leaderboardLoading.set(false);
                PlatformScheduler.run(plugin, () -> flushLeaderboardWaiters(top));
            }
        });
    }

    /** 纯计算入口，便于单元测试且保证胜负 ELO 变化严格零和。 */
    public static int[] eloAfter(int winnerElo, int loserElo) {
        double expectedWinner = 1.0D / (1.0D + Math.pow(10.0D,
                (loserElo - winnerElo) / 400.0D));
        int delta = Math.max(1, (int) Math.round(ELO_K * (1.0D - expectedWinner)));
        return new int[]{
                Math.max(0, winnerElo + delta),
                Math.max(0, loserElo - delta)
        };
    }

    private Profile writable(Player player) {
        if (player == null || !plugin.profiles().isAvailable(player.getUniqueId())) {
            return null;
        }
        return plugin.profiles().get(player);
    }

    private void flushLeaderboardWaiters(List<LeaderEntry> entries) {
        List<LeaderEntry> snapshot = List.copyOf(entries);
        Consumer<List<LeaderEntry>> waiter;
        while ((waiter = leaderboardWaiters.poll()) != null) {
            try {
                waiter.accept(snapshot);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("执行 ELO 排行榜回调失败: " + ex.getMessage());
            }
        }
    }

    private void invalidateLeaderboard() {
        leaderboardVersion++;
        leaderboardExpiresAt = 0L;
        leaderboardCache = List.of();
    }

    /** 新赛季首次读取时，按上月最终段位发放一次赛季奖励。 */
    private void ensureSeasonRollover(Player player, Profile profile, boolean save) {
        String season = currentSeason();
        synchronized (profile) {
            String raw = profile.setting("progress.season", "");
            if (raw.isBlank() || raw.startsWith(season + ":")) {
                return;
            }
            String[] parts = raw.split(":", -1);
            if (parts.length < 5 || parts[0].isBlank()) {
                return;
            }
            String previousSeason = parts[0];
            if (!previousSeason.matches("\\d{4}-\\d{2}")) {
                return;
            }
            String rewardKey = "progress.season-reward." + previousSeason;
            if (profile.settingBool(rewardKey, false)) {
                return;
            }
            int previousElo;
            try {
                previousElo = Math.max(0, Integer.parseInt(parts[1]));
            } catch (NumberFormatException ex) {
                return;
            }
            RankInfo previousRank = rankInfo(previousElo);
            if (plugin.seasonArchive() != null) {
                plugin.seasonArchive().archiveIfNeeded(player, profile, previousSeason);
            }
            long coins = seasonRewardCoins(previousRank.name());
            long exp = Math.max(25L, coins / 2L);
            profile.setSetting(rewardKey, true);
            profile.addCoins(coins);
            profile.addExperience(exp);
            if (save) {
                plugin.profiles().saveAsync(profile);
            }
            if (player != null && player.isOnline()) {
                PlatformScheduler.runEntity(plugin, player, () ->
                        Msg.info(player, plugin.settings().prefix(),
                                "<gold>上赛季结算</gold> <dark_gray>·</dark_gray> "
                                        + previousSeason + " " + previousRank.badge()
                                        + " <green>+%coins% 硬币</green>"
                                        + " <aqua>+%exp% 经验</aqua>",
                                "coins", String.valueOf(coins),
                                "exp", String.valueOf(exp)));
            }
        }
    }

    static long seasonRewardCoins(String rankName) {
        return switch (rankName == null ? "" : rankName) {
            case "白银" -> 200L;
            case "黄金" -> 350L;
            case "铂金" -> 550L;
            case "钻石" -> 800L;
            case "大师" -> 1200L;
            case "宗师" -> 2000L;
            default -> 100L;
        };
    }

    void appendHistory(Profile profile, String opponent,
                       boolean win, int eloDelta) {
        String safeOpponent = opponent == null ? "未知"
                : opponent.replace('|', '_').replace(';', '_')
                .replace('<', '_').replace('>', '_');
        synchronized (profile) {
            List<String> entries = new ArrayList<>();
            entries.add(currentSeason() + "|" + safeOpponent + "|"
                    + (win ? "W" : "L") + "|" + eloDelta);
            String raw = profile.setting("progress.duel-history", "");
            if (raw.length() > 4_096) {
                raw = raw.substring(0, 4_096);
            }
            if (!raw.isBlank()) {
                for (String item : raw.split(";")) {
                    if (!item.isBlank() && entries.size() < 8) {
                        entries.add(item);
                    }
                }
            }
            profile.setSetting("progress.duel-history", String.join(";", entries));
        }
    }

    static List<DuelHistoryEntry> parseHistory(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        if (raw.length() > 4_096) {
            raw = raw.substring(0, 4_096);
        }
        List<DuelHistoryEntry> result = new ArrayList<>();
        for (String item : raw.split(";")) {
            if (result.size() >= 8) {
                break;
            }
            String[] parts = item.split("\\|", -1);
            if (parts.length < 4) {
                continue;
            }
            try {
                String season = parts[0].matches("\\d{4}-\\d{2}") ? parts[0] : "历史";
                String opponent = parts[1].replace('<', '_').replace('>', '_');
                int delta = Math.max(-10_000,
                        Math.min(10_000, Integer.parseInt(parts[3])));
                result.add(new DuelHistoryEntry(season,
                        opponent.isBlank() ? "未知" : opponent,
                        "W".equals(parts[2]), delta));
            } catch (NumberFormatException ignored) {
                // 跳过损坏的单条历史，不影响其余记录
            }
        }
        return List.copyOf(result);
    }

    private void addQuest(Profile profile, String questId, int delta) {
        QuestDef def = QUESTS.stream().filter(quest -> quest.id().equals(questId))
                .findFirst().orElse(null);
        if (def == null || delta <= 0) {
            return;
        }
        synchronized (profile) {
            QuestState state = readQuest(profile, def);
            int next = Math.min(def.target(), state.progress() + delta);
            writeQuest(profile, def, new QuestState(state.period(), next, state.claimed()));
        }
    }

    private QuestState readQuest(Profile profile, QuestDef def) {
        String period = currentPeriod(def.scope());
        String raw = profile.setting(questKey(def), "");
        String[] parts = raw.split(":", -1);
        if (parts.length >= 3 && period.equals(parts[0])) {
            try {
                return new QuestState(period, Math.max(0, Integer.parseInt(parts[1])),
                        "1".equals(parts[2]));
            } catch (NumberFormatException ignored) {
                // 损坏值按新周期处理
            }
        }
        return new QuestState(period, 0, false);
    }

    private void writeQuest(Profile profile, QuestDef def, QuestState state) {
        profile.setSetting(questKey(def), state.period() + ":" + state.progress()
                + ":" + (state.claimed() ? "1" : "0"));
    }

    private String questKey(QuestDef def) {
        return "progress.q." + (def.scope() == Scope.DAILY ? "d." : "w.") + def.id();
    }

    private SeasonState readSeason(Profile profile) {
        String season = currentSeason();
        String raw = profile.setting("progress.season", "");
        String[] parts = raw.split(":", -1);
        if (parts.length >= 5 && season.equals(parts[0])) {
            try {
                return new SeasonState(season, Math.max(0, Integer.parseInt(parts[1])),
                        Math.max(0, Integer.parseInt(parts[2])),
                        Math.max(0, Integer.parseInt(parts[3])),
                        Math.max(0, Integer.parseInt(parts[4])));
            } catch (NumberFormatException ignored) {
                // 损坏值按新赛季处理
            }
        }
        return new SeasonState(season, START_ELO, 0, 0, 0);
    }

    private void writeSeason(Profile profile, SeasonState state) {
        profile.setSetting("progress.season", state.season() + ":" + state.elo() + ":"
                + state.wins() + ":" + state.losses() + ":" + state.games());
    }

    private EnergyState readEnergy(Profile profile) {
        String raw = profile.setting("progress.energy", "");
        String[] parts = raw.split(":", -1);
        if (parts.length >= 2) {
            try {
                return new EnergyState(parts[0],
                        Math.max(0, Math.min(MAX_ENERGY, Integer.parseInt(parts[1]))));
            } catch (NumberFormatException ignored) {
                // 损坏值重置
            }
        }
        return new EnergyState("", MAX_ENERGY);
    }

    private void writeEnergy(Profile profile, EnergyState state) {
        profile.setSetting("progress.energy", state.date() + ":" + state.value());
    }

    private void addEnergy(Profile profile, int amount) {
        synchronized (profile) {
            EnergyState state = readEnergy(profile);
            int current = currentDate().equals(state.date()) ? state.value() : MAX_ENERGY;
            writeEnergy(profile, new EnergyState(currentDate(),
                    Math.max(0, Math.min(MAX_ENERGY, current + amount))));
        }
    }

    private String currentPeriod(Scope scope) {
        if (scope == Scope.DAILY) {
            return currentDate();
        }
        LocalDate now = LocalDate.now();
        return now.get(IsoFields.WEEK_BASED_YEAR) + "-W"
                + String.format(Locale.ROOT, "%02d", now.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    private String currentDate() {
        return LocalDate.now().toString().replace("-", "");
    }

    private String previousDate() {
        return LocalDate.now().minusDays(1).toString().replace("-", "");
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    static long dailyCoins(int streak) {
        int safe = Math.max(1, Math.min(7, streak));
        return 40L + safe * 20L;
    }

    static long dailyExp(int streak) {
        int safe = Math.max(1, Math.min(7, streak));
        return 20L + safe * 10L;
    }

    private String currentSeason() {
        return YearMonth.now().toString();
    }

    private void checkAchievements(Player player, Profile profile) {
        List<String> unlocked = new ArrayList<>();
        synchronized (profile) {
            int kills = profile.getKills();
            SeasonState seasonState = readSeason(profile);
            for (AchievementDef def : ACHIEVEMENTS) {
                int progress = switch (def.metric()) {
                    case KILLS -> kills;
                    case WINS -> seasonState.wins();
                    case GAMES -> seasonState.games();
                    case ELO -> seasonState.elo();
                };
                if (profile.settingBool("progress.a." + def.id(), false)
                        || progress < def.target()) {
                    continue;
                }
                profile.setSetting("progress.a." + def.id(), true);
                profile.addCoins(def.rewardCoins());
                profile.addExperience(def.rewardExp());
                unlocked.add(def.name());
            }
        }
        if (unlocked.isEmpty() || !player.isOnline()) {
            return;
        }
        PlatformScheduler.runEntity(plugin, player, () ->
                Msg.info(player, plugin.settings().prefix(),
                        "<gold>成就达成</gold> <dark_gray>·</dark_gray> <white>%names%</white>",
                        "names", String.join("、", unlocked)));
    }

}
