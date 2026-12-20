package com.litebrawl.display;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private final Map<UUID, ObserverState> appliedTeams = new ConcurrentHashMap<>();
    private final Set<UUID> dirtyTargets = ConcurrentHashMap.newKeySet();
    private final Map<String, Component> miniCache = new ConcurrentHashMap<>();
    private final Map<UUID, Snapshot> latestSnapshots = new ConcurrentHashMap<>();
    private final AtomicBoolean dirtyScheduled = new AtomicBoolean();
    private PlatformScheduler.Handle task;

    private record Snapshot(Component listName, Component prefix, Component suffix,
                            net.kyori.adventure.text.format.NamedTextColor color,
                            String teamName) {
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
        task = PlatformScheduler.runTimer(plugin, ticks, ticks, this::refreshAll);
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
        miniCache.clear();
        latestSnapshots.clear();
    }

    public void restart() {
        stop();
        start();
    }

    public void refreshAll() {
        List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
        Map<UUID, Player> onlineById = new HashMap<>(online.size());
        for (Player player : online) {
            onlineById.put(player.getUniqueId(), player);
        }
        Set<UUID> onlineIds = onlineById.keySet();
        appliedTeams.entrySet().removeIf(entry -> !onlineIds.contains(entry.getKey()));
        for (ObserverState state : appliedTeams.values()) {
            state.targets().keySet().removeIf(id -> !onlineIds.contains(id));
        }
        if (PlatformScheduler.isFolia()) {
            refreshAllFolia(onlineById, onlineIds);
            return;
        }
        Map<UUID, Snapshot> changed = new HashMap<>();
        for (Player target : onlineById.values()) {
            Snapshot snapshot = snapshot(target);
            Snapshot previous = latestSnapshots.put(target.getUniqueId(), snapshot);
            if (!Objects.equals(previous, snapshot)) {
                changed.put(target.getUniqueId(), snapshot);
            }
            if (!Objects.equals(target.playerListName(), snapshot.listName())) {
                target.playerListName(snapshot.listName());
            }
        }
        if (changed.isEmpty()) {
            return;
        }
        for (Player observer : online) {
            applyObserver(observer, onlineById, changed);
        }
    }

    private void refreshAllFolia(Map<UUID, Player> onlineById, Set<UUID> onlineIds) {
        latestSnapshots.keySet().removeIf(id -> !onlineIds.contains(id));
        Map<UUID, Snapshot> changed = new ConcurrentHashMap<>();
        for (Player target : onlineById.values()) {
            PlatformScheduler.runEntity(plugin, target, () -> {
                Snapshot snapshot = snapshot(target);
                Snapshot previous = latestSnapshots.put(target.getUniqueId(), snapshot);
                if (!Objects.equals(previous, snapshot)) {
                    changed.put(target.getUniqueId(), snapshot);
                }
                if (!Objects.equals(target.playerListName(), snapshot.listName())) {
                    target.playerListName(snapshot.listName());
                }
            });
        }
        PlatformScheduler.runLater(plugin, 1L, () -> {
            if (changed.isEmpty()) {
                return;
            }
            List<Player> current = List.copyOf(Bukkit.getOnlinePlayers());
            Map<UUID, Player> currentById = new HashMap<>(current.size());
            for (Player player : current) {
                currentById.put(player.getUniqueId(), player);
            }
            for (Player observer : current) {
                PlatformScheduler.runEntity(plugin, observer,
                        () -> applyObserver(observer, currentById, changed));
            }
        });
    }

    /** 标记一个目标玩家变化，下一 tick 合并刷新所有观察者。 */
    public void refresh(Player player) {
        markDirty(player);
    }

    private void markDirty(Player player) {
        dirtyTargets.add(player.getUniqueId());
        if (!dirtyScheduled.compareAndSet(false, true)) {
            return;
        }
        PlatformScheduler.runLater(plugin, 1L, this::flushDirty);
    }

    private void flushDirty() {
        dirtyScheduled.set(false);
        Set<UUID> pending = new HashSet<>(dirtyTargets);
        dirtyTargets.clear();
        List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
        if (PlatformScheduler.isFolia()) {
            flushDirtyFolia(online, pending);
            return;
        }
        Map<UUID, Snapshot> changed = new HashMap<>(pending.size());
        for (Player target : online) {
            UUID id = target.getUniqueId();
            if (!pending.contains(id)) {
                continue;
            }
            Snapshot snapshot = snapshot(target);
            changed.put(id, snapshot);
            if (!Objects.equals(target.playerListName(), snapshot.listName())) {
                target.playerListName(snapshot.listName());
            }
        }
        if (changed.isEmpty()) {
            return;
        }
        Map<UUID, Player> onlineById = new HashMap<>(online.size());
        for (Player player : online) {
            onlineById.put(player.getUniqueId(), player);
        }
        for (Player observer : online) {
            applyObserver(observer, onlineById, changed);
        }
    }

    private void flushDirtyFolia(List<Player> online, Set<UUID> pending) {
        Map<UUID, Snapshot> changed = new ConcurrentHashMap<>();
        for (Player target : online) {
            UUID id = target.getUniqueId();
            if (!pending.contains(id)) {
                continue;
            }
            PlatformScheduler.runEntity(plugin, target, () -> {
                Snapshot snapshot = snapshot(target);
                changed.put(id, snapshot);
                latestSnapshots.put(id, snapshot);
                if (!Objects.equals(target.playerListName(), snapshot.listName())) {
                    target.playerListName(snapshot.listName());
                }
            });
        }
        PlatformScheduler.runLater(plugin, 1L, () -> {
            if (changed.isEmpty()) {
                return;
            }
            Map<UUID, Player> onlineById = new HashMap<>(online.size());
            for (Player player : online) {
                onlineById.put(player.getUniqueId(), player);
            }
            for (Player observer : online) {
                PlatformScheduler.runEntity(plugin, observer,
                        () -> applyObserver(observer, onlineById, changed));
            }
        });
    }

    private Snapshot snapshot(Player player) {
        Profile profile = plugin.profiles().getIfLoaded(player.getUniqueId());
        Cosmetic style = plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.NAME_STYLE);
        Cosmetic title = plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.TITLE);
        Component suffix = suffix(player, title);
        Component listName = levelPart(profile).append(namePart(player, style)).append(suffix);
        return new Snapshot(listName, prefix(player, profile), suffix,
                style == null || style.color() == null
                        ? net.kyori.adventure.text.format.NamedTextColor.WHITE
                        : style.color(),
                TEAM_PREFIX + player.getUniqueId().toString().substring(0, 8));
    }

    private void applyObserver(Player observer, Map<UUID, Player> targetsById,
                               Map<UUID, Snapshot> snapshots) {
        Scoreboard board = observer.getScoreboard();
        ObserverState state = appliedTeams.get(observer.getUniqueId());
        if (state == null || state.board() != board) {
            state = new ObserverState(board, new ConcurrentHashMap<>());
            appliedTeams.put(observer.getUniqueId(), state);
        }
        for (Map.Entry<UUID, Snapshot> entry : snapshots.entrySet()) {
            Player target = targetsById.get(entry.getKey());
            if (target != null) {
                updateTeam(board, state.targets(), target, entry.getValue());
            }
        }
    }

    /** 完整名字：[Lv.n] + 已购买名字样式 + [称号]。 */
    public Component displayName(Player player) {
        Profile profile = plugin.profiles().getIfLoaded(player.getUniqueId());
        Cosmetic style = plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.NAME_STYLE);
        return levelPart(profile).append(namePart(player, style)).append(suffix(player));
    }

    private Component levelPart(Profile profile) {
        int level = profile == null ? 1 : plugin.profiles().levelOf(profile.getExperience());
        String text = Msg.replace(plugin.settings().levelFormat(),
                "level", String.valueOf(level));
        return miniCache.computeIfAbsent(text, Msg::mini);
    }

    private Component namePart(Player player, Cosmetic style) {
        if (style != null && !style.payload().isBlank()) {
            return Msg.mini(style.payload().replace("%name%", player.getName()));
        }
        return Component.text(player.getName());
    }

    /** 头顶铭牌的前缀：等级（可在 config 里关掉，关掉后 vanilla 消息也不会再带 [Lv.n]）。 */
    public Component prefix(Player player) {
        return prefix(player, plugin.profiles().getIfLoaded(player.getUniqueId()));
    }

    private Component prefix(Player player, Profile profile) {
        if (!plugin.settings().nametagLevel()) {
            return Component.empty();
        }
        return levelPart(profile);
    }

    /** 头顶铭牌的后缀：[称号] + 血量条（Tab 也用这一份）。 */
    public Component suffix(Player player) {
        return suffix(player,
                plugin.cosmetics().equipped(player, com.litebrawl.cosmetic.CosmeticType.TITLE));
    }

    private Component suffix(Player player, Cosmetic title) {
        Component component = Component.empty();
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
        String text = plugin.settings().healthSeparator() + rendered;
        return miniCache.computeIfAbsent(text, Msg::mini);
    }

    /** 在指定记分板上维护某个玩家的队伍（前缀/后缀/颜色）。 */
    private void updateTeam(Scoreboard scoreboard, Map<UUID, Applied> applied,
                            Player player, Snapshot snapshot) {
        String name = snapshot.teamName();
        Team team = scoreboard.getTeam(name);
        if (team == null) {
            try {
                team = scoreboard.registerNewTeam(name);
            } catch (IllegalArgumentException ex) {
                // 同名队伍已存在（多线程刷新撞车），下一轮刷新会复用
                return;
            }
        }
        Applied previous = applied.get(player.getUniqueId());
        if (previous != null
                && Objects.equals(previous.prefix(), snapshot.prefix())
                && Objects.equals(previous.suffix(), snapshot.suffix())
                && previous.color() == snapshot.color()
                && team.hasEntry(player.getName())) {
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
        applied.put(player.getUniqueId(), new Applied(
                snapshot.prefix(), snapshot.suffix(), snapshot.color()));
    }
}
