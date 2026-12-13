package com.litebrawl.display;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.cosmetic.Cosmetic;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 玩家名字展示：<code>[Lv.n]玩家名[称号]</code>。
 *
 * <p>三个地方各用不同手段：</p>
 * <ul>
 *   <li><b>Tab 列表</b>：{@code playerListName(Component)}，完整支持渐变色</li>
 *   <li><b>聊天</b>：聊天里插入 {@code %display%} 组件，完整支持渐变色</li>
 *   <li><b>头顶铭牌</b>：只能用 Scoreboard 队伍的 prefix/suffix + 队伍颜色，
 *       所以渐变改不了，会退化成队伍颜色（这是客户端渲染限制，不是偷懒）</li>
 * </ul>
 */
public final class DisplayService implements org.bukkit.event.Listener {

    private static final String TEAM_PREFIX = "lb_";

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, ObserverState> appliedTeams = new HashMap<>();
    private final Set<UUID> dirtyTargets = new HashSet<>();
    private boolean dirtyScheduled;
    private BukkitTask task;

    private record Snapshot(Component listName, Component prefix, Component suffix,
                            net.kyori.adventure.text.format.NamedTextColor color) {
    }

    private record Applied(Component prefix, Component suffix,
                           net.kyori.adventure.text.format.NamedTextColor color) {
    }

    private record ObserverState(Scoreboard board, Map<UUID, Applied> targets) {
    }

    public DisplayService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        long ticks = Math.max(5, plugin.settings().displayRefreshTicks());
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshAll, ticks, ticks);
    }

    /** 受伤/回血后立刻刷一次，让血量条跟得上战斗节奏。 */
    @org.bukkit.event.EventHandler
    public void onDamage(org.bukkit.event.entity.EntityDamageEvent event) {
        if (!plugin.settings().healthDisplay()) {
            return;
        }
        if (event.getEntity() instanceof Player player) {
            markDirty(player);
        }
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        appliedTeams.clear();
        dirtyTargets.clear();
    }

    public void restart() {
        stop();
        start();
    }

    public void refreshAll() {
        List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
        Set<UUID> onlineIds = new HashSet<>();
        for (Player player : online) {
            onlineIds.add(player.getUniqueId());
        }
        appliedTeams.entrySet().removeIf(entry -> !onlineIds.contains(entry.getKey()));
        for (ObserverState state : appliedTeams.values()) {
            state.targets().keySet().removeIf(id -> !onlineIds.contains(id));
        }
        Map<UUID, Snapshot> snapshots = snapshots(online);
        for (Player target : online) {
            Snapshot snapshot = snapshots.get(target.getUniqueId());
            if (!Objects.equals(target.playerListName(), snapshot.listName())) {
                target.playerListName(snapshot.listName());
            }
        }
        for (Player observer : online) {
            applyObserver(observer, snapshots);
        }
    }

    /** 标记一个目标玩家变化，下一 tick 合并刷新所有观察者。 */
    public void refresh(Player player) {
        markDirty(player);
    }

    private void markDirty(Player player) {
        dirtyTargets.add(player.getUniqueId());
        if (dirtyScheduled) {
            return;
        }
        dirtyScheduled = true;
        Bukkit.getScheduler().runTask(plugin, this::flushDirty);
    }

    private void flushDirty() {
        dirtyScheduled = false;
        Set<UUID> pending = new HashSet<>(dirtyTargets);
        dirtyTargets.clear();
        List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
        Map<UUID, Snapshot> snapshots = snapshots(online);
        for (Player target : online) {
            if (!pending.contains(target.getUniqueId())) {
                continue;
            }
            Snapshot snapshot = snapshots.get(target.getUniqueId());
            if (!Objects.equals(target.playerListName(), snapshot.listName())) {
                target.playerListName(snapshot.listName());
            }
        }
        Map<UUID, Snapshot> changed = new HashMap<>();
        for (UUID id : pending) {
            Snapshot snapshot = snapshots.get(id);
            if (snapshot != null) {
                changed.put(id, snapshot);
            }
        }
        for (Player observer : online) {
            applyObserver(observer, changed);
        }
    }

    private Map<UUID, Snapshot> snapshots(List<Player> players) {
        Map<UUID, Snapshot> snapshots = new HashMap<>();
        for (Player player : players) {
            snapshots.put(player.getUniqueId(), snapshot(player));
        }
        return snapshots;
    }

    private Snapshot snapshot(Player player) {
        Cosmetic style = plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.NAME_STYLE);
        return new Snapshot(displayName(player), prefix(player), suffix(player),
                style == null || style.color() == null
                        ? net.kyori.adventure.text.format.NamedTextColor.WHITE
                        : style.color());
    }

    private void applyObserver(Player observer, Map<UUID, Snapshot> snapshots) {
        Scoreboard board = observer.getScoreboard();
        ObserverState state = appliedTeams.get(observer.getUniqueId());
        if (state == null || state.board() != board) {
            state = new ObserverState(board, new HashMap<>());
            appliedTeams.put(observer.getUniqueId(), state);
        }
        for (Map.Entry<UUID, Snapshot> entry : snapshots.entrySet()) {
            Player target = Bukkit.getPlayer(entry.getKey());
            if (target != null && target.isOnline()) {
                updateTeam(board, state.targets(), target, entry.getValue());
            }
        }
    }

    /** 完整名字：[Lv.n] + 已购买名字样式 + [称号]。 */
    public Component displayName(Player player) {
        Profile profile = plugin.profiles().getIfLoaded(player.getUniqueId());
        int level = profile == null ? 1 : plugin.profiles().levelOf(profile.getExperience());

        Component levelPart = Msg.mini(Msg.replace(plugin.settings().levelFormat(),
                "level", String.valueOf(level)));

        Cosmetic style = plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.NAME_STYLE);
        Component namePart;
        if (style != null && !style.payload().isBlank()) {
            namePart = Msg.mini(style.payload().replace("%name%", player.getName()));
        } else {
            namePart = Component.text(player.getName());
        }

        return levelPart.append(namePart).append(suffix(player));
    }

    /** 头顶铭牌的前缀：等级（可在 config 里关掉，关掉后 vanilla 消息也不会再带 [Lv.n]）。 */
    public Component prefix(Player player) {
        if (!plugin.settings().nametagLevel()) {
            return Component.empty();
        }
        Profile profile = plugin.profiles().getIfLoaded(player.getUniqueId());
        int level = profile == null ? 1 : plugin.profiles().levelOf(profile.getExperience());
        return Msg.mini(Msg.replace(plugin.settings().levelFormat(), "level", String.valueOf(level)));
    }

    /** 头顶铭牌的后缀：[称号] + 血量条（Tab 也用这一份）。 */
    public Component suffix(Player player) {
        Component component = Component.empty();
        Cosmetic title = plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.TITLE);
        if (title != null && !title.payload().isBlank()) {
            component = component.append(Msg.mini(
                    Msg.replace(plugin.settings().titleSuffix(), "title", title.payload())));
        }
        return component.append(health(player));
    }

    /** 血量条：❤ 满格 + ♡ 空格，总数按最大血量换算，最多 max-hearts 个。 */
    public Component health(Player player) {
        if (!plugin.settings().healthDisplay()) {
            return Component.empty();
        }
        int maxHearts = plugin.settings().healthMaxHearts();
        int total = Math.min(maxHearts, (int) Math.ceil(player.getMaxHealth() / 2.0D));
        int full = (int) Math.ceil(player.getHealth() / 2.0D);
        full = Math.max(0, Math.min(total, full));
        String fullText = "❤".repeat(full);
        String emptyText = "♡".repeat(total - full);
        String rendered = plugin.settings().healthFormat()
                .replace("%full%", fullText)
                .replace("%empty%", emptyText);
        return Msg.mini(plugin.settings().healthSeparator() + rendered);
    }

    /** 在指定记分板上维护某个玩家的队伍（前缀/后缀/颜色）。 */
    private void updateTeam(Scoreboard scoreboard, Map<UUID, Applied> applied,
                            Player player, Snapshot snapshot) {
        String name = TEAM_PREFIX + player.getUniqueId().toString().substring(0, 8);
        Team team = scoreboard.getTeam(name);
        if (team == null) {
            try {
                team = scoreboard.registerNewTeam(name);
            } catch (IllegalArgumentException ex) {
                // 同名队伍已存在（多线程刷新撞车），下一轮刷新会复用
                return;
            }
        }
        Applied next = new Applied(snapshot.prefix(), snapshot.suffix(), snapshot.color());
        if (next.equals(applied.get(player.getUniqueId())) && team.hasEntry(player.getName())) {
            return;
        }
        if (!team.hasEntry(player.getName())) {
            // 改名或换了玩家时清掉旧 entry，避免残留
            for (String entry : new java.util.ArrayList<>(team.getEntries())) {
                team.removeEntry(entry);
            }
            team.addEntry(player.getName());
        }
        team.prefix(snapshot.prefix());
        team.suffix(snapshot.suffix());
        team.color(snapshot.color());
        applied.put(player.getUniqueId(), next);
    }
}
