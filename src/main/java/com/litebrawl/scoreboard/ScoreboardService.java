package com.litebrawl.scoreboard;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.data.Profile;
import com.litebrawl.data.ProfileService;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 侧边栏记分板。
 *
 * <p>每一行用一个纯颜色码字符串当 entry（不可见），真正的文字放在 Team 前缀里，
 * 这样既能改文字又不用重建整个 scoreboard。</p>
 */
public final class ScoreboardService {

    private static final int MAX_LINES = 15;
    private static final String OBJECTIVE_NAME = "litebrawl_sidebar";
    private static final String LEGACY_LEVEL_LINE =
            "<gray>等级 <yellow>Lv.%level%</yellow> <dark_gray>(%exp% exp)</dark_gray></gray>";
    private static final String LEVEL_LINE_WITH_REMAINING =
            "<gray>等级 <yellow>Lv.%level%</yellow> <dark_gray>(%exp% exp · 升级还差 <yellow>%exp_left%</yellow>)</dark_gray></gray>";
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder().character('\u00A7').hexColors().build();

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Set<UUID> hidden = ConcurrentHashMap.newKeySet();

    private PlatformScheduler.Handle task;

    public ScoreboardService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 一个玩家的记分板状态。 */
    private static final class Session {
        private final Scoreboard scoreboard;
        private final Objective objective;
        private final List<String> entries = new ArrayList<>();
        private final List<Team> teams = new ArrayList<>();
        private final List<Component> rendered = new ArrayList<>();
        private final List<String> renderedText = new ArrayList<>();
        private int lineCount = -1;
        private PlaceholderNeeds needs;

        private Session(Scoreboard scoreboard, Objective objective) {
            this.scoreboard = scoreboard;
            this.objective = objective;
        }
    }

    private record GlobalSnapshot(long alive, String map, String countdown) {
    }

    private record PlayerSnapshot(Profile profile, ProfileService.LevelProgress progress,
                                  String status, String health, int arrows, int arrowsMax,
                                  long bounty, int streak, int protection, String team, int combat) {
    }

    private record PlaceholderNeeds(boolean status, boolean health, boolean arrows,
                                    boolean arrowsMax, boolean bounty, boolean streak,
                                    boolean protection, boolean team, boolean combat) {

        private static PlaceholderNeeds from(List<String> primary, List<String> footer) {
            boolean status = false;
            boolean health = false;
            boolean arrows = false;
            boolean arrowsMax = false;
            boolean bounty = false;
            boolean streak = false;
            boolean protection = false;
            boolean team = false;
            boolean combat = false;
            for (List<String> lines : List.of(primary, footer)) {
                for (String line : lines) {
                    if (line == null || line.indexOf('%') < 0) {
                        continue;
                    }
                    status |= line.contains("%status%");
                    health |= line.contains("%health%");
                    arrows |= line.contains("%arrows%");
                    arrowsMax |= line.contains("%arrows_max%");
                    bounty |= line.contains("%bounty%");
                    streak |= line.contains("%streak%");
                    protection |= line.contains("%protection%");
                    team |= line.contains("%team%");
                    combat |= line.contains("%combat%");
                }
            }
            return new PlaceholderNeeds(status, health, arrows, arrowsMax,
                    bounty, streak, protection, team, combat);
        }
    }

    // ---------------- 生命周期 ----------------

    public void start() {
        if (!plugin.settings().sidebarEnabled()) {
            return;
        }
        long period = Math.max(1, plugin.settings().sidebarUpdateSeconds()) * 20L;
        task = PlatformScheduler.runTimer(plugin, 20L, period, this::tick);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                reset(player);
            }
        }
        sessions.clear();
        hidden.clear();
    }

    /** 配置重载后整体重建，避免新旧行数不一致。 */
    public void restart() {
        stop();
        start();
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        GlobalSnapshot global = globalSnapshot(online);
        for (Player player : online) {
            if (isEnabled(player)) {
                update(player, global);
            }
        }
    }

    private void tick() {
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        GlobalSnapshot global = globalSnapshot(online);
        PlatformScheduler.forEachPlayer(plugin, online, player -> {
            if (isEnabled(player)) {
                update(player, global);
            }
        });
    }

    // ---------------- 开关 ----------------

    public boolean isEnabled(Player player) {
        if (hidden.contains(player.getUniqueId())) {
            return false;
        }
        return plugin.playerSettings().sidebar(player);
    }

    /** @return 切换后的状态（与设置界面共用同一份持久化设置） */
    public boolean toggle(Player player) {
        boolean on = plugin.playerSettings().toggle(player,
                com.litebrawl.settings.PlayerSettingsService.KEY_SIDEBAR, true);
        if (on) {
            update(player);
        } else {
            remove(player);
        }
        return on;
    }

    // ---------------- 渲染 ----------------

    public void update(Player player) {
        update(player, globalSnapshot(Bukkit.getOnlinePlayers()));
    }

    private void update(Player player, GlobalSnapshot global) {
        if (!plugin.settings().sidebarEnabled()) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null || player.getScoreboard() != session.scoreboard) {
            session = create(player);
            if (session == null) {
                return;
            }
            sessions.put(player.getUniqueId(), session);
            player.setScoreboard(session.scoreboard);
        }
        apply(player, session, global);
    }

    public void remove(Player player) {
        Session session = sessions.remove(player.getUniqueId());
        if (session != null) {
            reset(player);
        }
    }

    private void reset(Player player) {
        var manager = Bukkit.getScoreboardManager();
        if (manager != null) {
            player.setScoreboard(manager.getMainScoreboard());
        }
    }

    private Session create(Player player) {
        var manager = Bukkit.getScoreboardManager();
        if (manager == null) {
            return null;
        }
        Scoreboard scoreboard = manager.getNewScoreboard();
        Objective objective;
        try {
            objective = scoreboard.registerNewObjective(OBJECTIVE_NAME, Criteria.DUMMY,
                    LEGACY.serialize(Msg.mini(plugin.settings().sidebarTitle())));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("创建记分板失败: " + ex.getMessage());
            return null;
        }
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        return new Session(scoreboard, objective);
    }

    private GlobalSnapshot globalSnapshot(Collection<? extends Player> online) {
        long alive = 0L;
        for (Player player : online) {
            if (plugin.game().isPlaying(player)) {
                alive++;
            }
        }
        return new GlobalSnapshot(alive,
                plugin.maps().active().map(m -> m.displayName()).orElse("-"),
                rotationCountdown());
    }

    private PlayerSnapshot playerSnapshot(Player player, PlaceholderNeeds needs) {
        Profile profile = plugin.profiles().get(player);
        boolean playing = plugin.game().isPlaying(player);
        ProfileService.LevelProgress progress =
                plugin.profiles().levelProgress(profile.getExperience());
        return new PlayerSnapshot(profile,
                progress,
                needs.status()
                        ? (playing ? plugin.settings().sidebarStatusPlaying()
                        : plugin.settings().sidebarStatusIdle())
                        : "",
                needs.health()
                        ? String.format(Locale.ROOT, "%.1f", player.getHealth()) : "",
                needs.arrows() ? plugin.quivers().count(player) : 0,
                needs.arrowsMax()
                        ? plugin.quivers().maxFor(player) : 0,
                needs.bounty() ? plugin.bounty().bounty(player.getUniqueId()) : 0L,
                needs.streak() ? plugin.bounty().streak(player.getUniqueId()) : 0,
                needs.protection() ? plugin.protection().remainingSeconds(player) : 0,
                needs.team() ? plugin.teams().teamNameOf(player.getUniqueId()) : "",
                needs.combat() ? plugin.combatTag().remainingSeconds(player) : 0);
    }

    private void apply(Player player, Session session, GlobalSnapshot global) {
        List<String> primary = plugin.settings().sidebarLines();
        List<String> footer = plugin.settings().sidebarFooter();
        int lineCount = Math.min(MAX_LINES, primary.size() + footer.size());

        // 行数变化（改配置后）需要重建，否则会残留旧行
        if (lineCount != session.lineCount) {
            rebuildLines(session, lineCount);
            session.needs = PlaceholderNeeds.from(primary, footer);
        }

        PlaceholderNeeds needs = session.needs == null
                ? PlaceholderNeeds.from(primary, footer) : session.needs;
        PlayerSnapshot personal = playerSnapshot(player, needs);
        String[] placeholders = placeholders(player, personal, global);

        for (int i = 0; i < lineCount; i++) {
            String template = i < primary.size()
                    ? primary.get(i)
                    : footer.get(i - primary.size());
            String resolved = renderText(template, placeholders);
            if (i < session.renderedText.size()
                    && Objects.equals(session.renderedText.get(i), resolved)) {
                continue;
            }
            Component rendered = Msg.mini(resolved);
            Team team = session.teams.get(i);
            team.prefix(rendered);
            if (i < session.renderedText.size()) {
                session.renderedText.set(i, resolved);
            } else {
                session.renderedText.add(resolved);
            }
            if (i < session.rendered.size()) {
                session.rendered.set(i, rendered);
            } else {
                session.rendered.add(rendered);
            }
        }
    }

    private void rebuildLines(Session session, int lineCount) {
        // 清掉旧的行
        for (int i = 0; i < session.entries.size(); i++) {
            Team team = session.teams.get(i);
            if (team != null) {
                team.unregister();
            }
        }
        session.entries.clear();
        session.teams.clear();
        session.rendered.clear();
        session.renderedText.clear();

        for (int i = 0; i < lineCount; i++) {
            String entry = entryKey(i);
            Team team = session.scoreboard.registerNewTeam(teamName(i));
            team.addEntry(entry);
            team.prefix(Component.empty());
            session.entries.add(entry);
            session.teams.add(team);
            session.objective.getScore(entry).setScore(lineCount - i);
        }
        session.lineCount = lineCount;
    }

    private String rotationCountdown() {
        int seconds = plugin.rotation().remainingSeconds();
        return seconds <= 0 ? "-" : String.valueOf(seconds);
    }

    /** 用纯颜色码做 entry：客户端不显示任何字符，只保留唯一性。 */
    private static String entryKey(int index) {
        return "\u00A70\u00A7" + Integer.toHexString(index);
    }

    private static String teamName(int index) {
        return "lbl" + index;
    }

    private String renderText(String template, String[] placeholders) {
        if (template == null || template.isBlank()) {
            return " ";
        }
        // 旧版默认配置没有“还差多少经验”，自动升级这一行，不覆盖服主自定义的其它行。
        template = upgradeTemplate(template);
        if (template.indexOf('%') < 0) {
            return template;
        }
        return Msg.replace(template, placeholders);
    }

    private String[] placeholders(Player player, PlayerSnapshot personal, GlobalSnapshot global) {
        Profile profile = personal.profile();
        long experience = profile.getExperience();
        ProfileService.LevelProgress progress = personal.progress();

        return new String[]{
                "player", player.getName(),
                "status", personal.status(),
                "level", String.valueOf(progress.level()),
                "exp", String.valueOf(experience),
                "exp_left", String.valueOf(progress.remaining()),
                "exp_remaining", String.valueOf(progress.remaining()),
                "exp_required", String.valueOf(progress.required()),
                "exp_next", String.valueOf(progress.nextAt()),
                "exp_percent", String.valueOf(progress.percent()),
                "coins", String.valueOf(profile.getCoins()),
                "kills", String.valueOf(profile.getKills()),
                "deaths", String.valueOf(profile.getDeaths()),
                "assists", String.valueOf(profile.getAssists()),
                "kd", String.format(Locale.ROOT, "%.2f", profile.kd()),
                "alive", String.valueOf(global.alive()),
                "health", personal.health(),
                "arrows", String.valueOf(personal.arrows()),
                "arrows_max", String.valueOf(personal.arrowsMax()),
                "bounty", String.valueOf(personal.bounty()),
                "streak", String.valueOf(personal.streak()),
                "protection", String.valueOf(personal.protection()),
                "team", personal.team(),
                "map", global.map(),
                "countdown", global.countdown(),
                "combat", String.valueOf(personal.combat())
        };
    }

    static String upgradeTemplate(String template) {
        return LEGACY_LEVEL_LINE.equals(template) ? LEVEL_LINE_WITH_REMAINING : template;
    }
}
