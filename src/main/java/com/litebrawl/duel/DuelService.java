package com.litebrawl.duel;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.progress.ProgressionService;
import com.litebrawl.room.PrivateRoomService;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 约战、重赛协调器。
 *
 * <p>约战复用私人房间的隔离克隆世界，但不收私人房间解锁费。请求 60 秒过期，
 * 接受时双方各消耗 10 点精力；首杀结束回合，胜者获得赛季 ELO。</p>
 */
public final class DuelService {

    private static final long REQUEST_TTL_MS = 60_000L;
    private static final int QUEUE_BASE_ELO_WINDOW = 180;
    private static final int QUEUE_MAX_ELO_WINDOW = 650;

    private record Request(UUID challenger, boolean rematch, long expiresAt) {
        private boolean expired(long now) {
            return now >= expiresAt;
        }
    }

    private record QueueTicket(UUID player, int elo, long joinedAt) {
    }

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Request> requestsByTarget = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastOpponent = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> creating = ConcurrentHashMap.newKeySet();
    private final Deque<QueueTicket> queue = new ArrayDeque<>();

    public DuelService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** @return null 表示请求已发出，否则为可直接显示的错误 */
    public String request(Player challenger, Player target) {
        return request(challenger, target, false);
    }

    /** @return null 表示重赛邀请已发出，否则为错误 */
    public String rematch(Player challenger) {
        if (challenger == null) {
            return "该命令只能由玩家执行";
        }
        UUID opponentId = lastOpponent.get(challenger.getUniqueId());
        Player opponent = opponentId == null ? null : Bukkit.getPlayer(opponentId);
        if (opponent == null || !opponent.isOnline()) {
            return "最近对手不在线，无法发起重赛";
        }
        return request(challenger, opponent, true);
    }

    private String request(Player challenger, Player target, boolean rematch) {
        if (challenger == null || target == null) {
            return "找不到约战对手";
        }
        if (challenger.getUniqueId().equals(target.getUniqueId())) {
            return "不能向自己发起约战";
        }
        if (!target.isOnline()) {
            return "对手必须在线";
        }
        if (!AuthMeCompat.isAuthenticated(challenger)
                || !AuthMeCompat.isAuthenticated(target)) {
            return "双方都必须先完成 AuthMe 登录";
        }
        PrivateRoomService.Room challengerRoom =
                plugin.privateRooms().roomOf(challenger.getUniqueId());
        PrivateRoomService.Room targetRoom =
                plugin.privateRooms().roomOf(target.getUniqueId());
        boolean sharedDuelRoom = challengerRoom != null && challengerRoom == targetRoom
                && challengerRoom.duelRoom() && !challengerRoom.closing();
        if ((challengerRoom != null || targetRoom != null) && !sharedDuelRoom) {
            return "请先退出私人房间再发起约战";
        }
        if (sharedDuelRoom && (challengerRoom.roundRunning()
                || challengerRoom.roundResetting())) {
            return "当前约战回合尚未结束或区域正在重置";
        }
        if (plugin.game().isPlaying(challenger) || plugin.game().isPlaying(target)) {
            return "双方都必须先回到大厅";
        }
        if (plugin.combatTag().inCombat(challenger)
                || plugin.combatTag().inCombat(target)) {
            return "战斗状态下不能发起约战";
        }
        if (plugin.progression().energy(challenger)
                < ProgressionService.DUEL_ENERGY_COST
                || plugin.progression().energy(target)
                < ProgressionService.DUEL_ENERGY_COST) {
            return "双方至少需要 " + ProgressionService.DUEL_ENERGY_COST + " 点精力";
        }
        pruneExpired();
        Request previous = requestsByTarget.get(target.getUniqueId());
        if (previous != null) {
            return target.getName() + " 当前还有未处理的约战请求";
        }
        requestsByTarget.put(target.getUniqueId(), new Request(
                challenger.getUniqueId(), rematch,
                System.currentTimeMillis() + REQUEST_TTL_MS));
        notifyPlayer(challenger, rematch
                        ? "<green>已向 <white>%target%</white> 发起重赛邀请。</green>"
                        : "<green>已向 <white>%target%</white> 发起约战。</green>",
                "target", target.getName());
        notifyPlayer(target, rematch
                        ? "<gold><white>%player%</white> 请求重赛！</gold> <gray>输入 </gray><white>/duel accept</white><gray> 接受</gray>"
                        : "<gold><white>%player%</white> 向你发起约战！</gold> <gray>输入 </gray><white>/duel accept</white><gray> 接受</gray>",
                "player", challenger.getName());
        return null;
    }

    /** 加入快速匹配；按 ELO 差与等待时间逐步扩大搜索窗口。 */
    public String joinQueue(Player player) {
        if (player == null) {
            return "该命令只能由玩家执行";
        }
        if (!AuthMeCompat.isAuthenticated(player)) {
            return "请先完成 AuthMe 登录";
        }
        if (plugin.privateRooms().isInRoom(player) || plugin.game().isPlaying(player)) {
            return "请先回到公共大厅再加入匹配队列";
        }
        if (plugin.combatTag().inCombat(player)) {
            return "战斗状态下不能匹配约战";
        }
        if (plugin.progression().energy(player) < ProgressionService.DUEL_ENERGY_COST) {
            return "至少需要 " + ProgressionService.DUEL_ENERGY_COST + " 点精力";
        }
        Player matched = null;
        QueueTicket matchedTicket = null;
        long now = System.currentTimeMillis();
        synchronized (queue) {
            if (queue.stream().anyMatch(ticket -> ticket.player().equals(player.getUniqueId()))) {
                return "你已经在快速匹配队列中";
            }
            Iterator<QueueTicket> iterator = queue.iterator();
            int bestDifference = Integer.MAX_VALUE;
            while (iterator.hasNext()) {
                QueueTicket ticket = iterator.next();
                Player candidate = Bukkit.getPlayer(ticket.player());
                if (candidate == null || !candidate.isOnline()
                        || !AuthMeCompat.isAuthenticated(candidate)
                        || plugin.game().isPlaying(candidate)
                        || plugin.privateRooms().isInRoom(candidate)
                        || plugin.progression().energy(candidate)
                        < ProgressionService.DUEL_ENERGY_COST) {
                    iterator.remove();
                    continue;
                }
                int elo = plugin.progression().elo(candidate);
                long waitedSeconds = Math.max(0L, (now - ticket.joinedAt()) / 1000L);
                int window = queueEloWindow(waitedSeconds);
                int difference = Math.abs(elo - plugin.progression().elo(player));
                if (difference <= window && difference < bestDifference) {
                    bestDifference = difference;
                    matched = candidate;
                    matchedTicket = ticket;
                }
            }
            if (matched != null) {
                queue.remove(matchedTicket);
            } else {
                queue.addLast(new QueueTicket(player.getUniqueId(),
                        plugin.progression().elo(player), now));
            }
        }
        if (matched == null) {
            notifyPlayer(player,
                    "<green>已加入快速匹配</green> <dark_gray>·</dark_gray> <gray>当前队列 <white>%count%</white> 人</gray>",
                    "count", String.valueOf(queueSize()));
            return null;
        }
        if (!reserve(player, matched)) {
            synchronized (queue) {
                queue.addFirst(new QueueTicket(player.getUniqueId(),
                        plugin.progression().elo(player), now));
                queue.addFirst(matchedTicket);
            }
            return "匹配对象正在准备另一场约战，你已保留在队列中";
        }
        notifyPlayers(player, matched,
                "<gold>快速匹配成功！</gold> <gray>正在创建隔离约战战场…</gray>");
        return beginReservedDuel(player, matched);
    }

    public boolean leaveQueue(Player player) {
        if (player == null) {
            return false;
        }
        synchronized (queue) {
            return queue.removeIf(ticket -> ticket.player().equals(player.getUniqueId()));
        }
    }

    public boolean isQueued(Player player) {
        if (player == null) {
            return false;
        }
        synchronized (queue) {
            return queue.stream().anyMatch(ticket ->
                    ticket.player().equals(player.getUniqueId()));
        }
    }

    public int queueSize() {
        int count = 0;
        synchronized (queue) {
            for (QueueTicket ticket : queue) {
                Player player = Bukkit.getPlayer(ticket.player());
                if (player != null && player.isOnline()) {
                    count++;
                }
            }
        }
        return count;
    }

    /** 取消自己尚未被接受的约战/重赛请求。 */
    public String cancel(Player challenger) {
        if (challenger == null) {
            return "该命令只能由玩家执行";
        }
        Player target = null;
        Iterator<Map.Entry<UUID, Request>> iterator =
                requestsByTarget.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Request> entry = iterator.next();
            if (challenger.getUniqueId().equals(entry.getValue().challenger())) {
                target = Bukkit.getPlayer(entry.getKey());
                iterator.remove();
                break;
            }
        }
        if (target == null) {
            return "没有可取消的约战请求";
        }
        notifyPlayer(challenger, "<gray>已取消发给 <white>%target%</white> 的约战请求。</gray>",
                "target", target.getName());
        notifyPlayer(target, "<gray>%player% 已取消约战请求。</gray>",
                "player", challenger.getName());
        return null;
    }

    /** @return null 表示已开始异步创建/开赛，否则为错误 */
    public String accept(Player responder) {
        if (responder == null) {
            return "该命令只能由玩家执行";
        }
        pruneExpired();
        Request request = requestsByTarget.remove(responder.getUniqueId());
        if (request == null) {
            return "没有待处理的约战请求";
        }
        Player challenger = Bukkit.getPlayer(request.challenger());
        if (challenger == null || !challenger.isOnline()) {
            return "发起者已经离线";
        }
        if (plugin.progression().energy(challenger)
                < ProgressionService.DUEL_ENERGY_COST
                || plugin.progression().energy(responder)
                < ProgressionService.DUEL_ENERGY_COST) {
            return "双方至少需要 " + ProgressionService.DUEL_ENERGY_COST + " 点精力";
        }
        if (!reserve(challenger, responder)) {
            return "其中一方正在准备另一场约战或重赛";
        }
        return beginReservedDuel(challenger, responder);
    }

    private String beginReservedDuel(Player challenger, Player responder) {
        PrivateRoomService.Room firstRoom =
                plugin.privateRooms().roomOf(challenger.getUniqueId());
        PrivateRoomService.Room secondRoom =
                plugin.privateRooms().roomOf(responder.getUniqueId());
        PrivateRoomService.Room shared = firstRoom != null && firstRoom == secondRoom
                && firstRoom.duelRoom() && !firstRoom.closing()
                ? firstRoom : null;
        if (shared != null && shared.roundResetting()) {
            release(challenger, responder);
            return "约战区域正在重置，请稍后再试";
        }
        if (shared != null && !shared.roundRunning() && !shared.roundStarting()) {
            consumePair(challenger, responder, () -> {
                lastOpponent.put(challenger.getUniqueId(), responder.getUniqueId());
                lastOpponent.put(responder.getUniqueId(), challenger.getUniqueId());
                PrivateRoomService.Result result =
                        plugin.privateRooms().startDuelRematch(shared, challenger);
                release(challenger, responder);
                if (!result.success()) {
                    plugin.progression().refundEnergy(challenger,
                            ProgressionService.DUEL_ENERGY_COST);
                    plugin.progression().refundEnergy(responder,
                            ProgressionService.DUEL_ENERGY_COST);
                    notifyPlayers(challenger, responder,
                            "<red>无法开始重赛：%error%</red>", "error", result.message());
                }
            }, error -> {
                release(challenger, responder);
                notifyPlayers(challenger, responder, "<red>%error%</red>",
                        "error", error);
            }, () -> {
                release(challenger, responder);
                notifyPlayers(challenger, responder,
                        "<red>精力不足，约战已取消。</red>");
            });
            return null;
        }

        notifyPlayers(challenger, responder,
                "<gray>正在创建隔离约战战场…</gray>");
        plugin.privateRooms().createDuel(challenger, responder, result -> {
            if (!result.success()) {
                release(challenger, responder);
                notifyPlayers(challenger, responder,
                        "<red>创建约战房间失败：%error%</red>",
                        "error", result.message());
                return;
            }
            String duelRoomId = result.roomId();
            consumePair(challenger, responder, () -> {
                lastOpponent.put(challenger.getUniqueId(), responder.getUniqueId());
                lastOpponent.put(responder.getUniqueId(), challenger.getUniqueId());
                release(challenger, responder);
                notifyPlayers(challenger, responder,
                        "<gold>约战开始！</gold> <gray>胜者获得赛季 ELO，首先阵亡的一方落败。</gray>");
            }, error -> {
                release(challenger, responder);
                closeFailedDuel(duelRoomId);
                notifyPlayers(challenger, responder, "<red>%error%</red>",
                        "error", error);
            }, () -> {
                release(challenger, responder);
                closeFailedDuel(duelRoomId);
                notifyPlayers(challenger, responder,
                        "<red>精力不足，约战已取消。</red>");
            });
        });
        return null;
    }

    public String deny(Player responder) {
        if (responder == null) {
            return "该命令只能由玩家执行";
        }
        Request request = requestsByTarget.remove(responder.getUniqueId());
        if (request == null) {
            return "没有待处理的约战请求";
        }
        Player challenger = Bukkit.getPlayer(request.challenger());
        if (challenger != null && challenger.isOnline()) {
            notifyPlayer(challenger,
                    "<yellow>%target% 拒绝了你的约战请求。</yellow>",
                    "target", responder.getName());
        }
        notifyPlayer(responder, "<gray>已拒绝约战请求。</gray>");
        return null;
    }

    /** /duel info 使用的状态摘要。 */
    public String status(Player player) {
        ProgressionService.SeasonView season = plugin.progression().season(player);
        pruneExpired();
        Request incoming = requestsByTarget.get(player.getUniqueId());
        UUID outgoingId = requestsByTarget.entrySet().stream()
                .filter(entry -> player.getUniqueId().equals(entry.getValue().challenger()))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        Player outgoing = outgoingId == null ? null : Bukkit.getPlayer(outgoingId);
        return "<gray>精力：<green>" + plugin.progression().energy(player)
                + "</green>/" + ProgressionService.MAX_ENERGY
                + " · 赛季：<white>" + season.season() + "</white>"
                + " · ELO：<yellow>" + season.elo() + "</yellow>"
                + " · 段位：" + season.rank().badge()
                + "<newline><gray>收到请求：</gray>"
                + (incoming == null ? "<dark_gray>无</dark_gray>"
                : "<white>" + playerName(incoming.challenger()) + "</white>")
                + " <gray>· 等待回复：</gray>"
                + (outgoing == null ? "<dark_gray>无</dark_gray>"
                : "<white>" + outgoing.getName() + "</white>")
                + "<newline><gray>快速匹配：</gray>"
                + (isQueued(player)
                ? "<green>队列中</green> <gray>(" + queueSize() + ")</gray>"
                : "<dark_gray>未加入</dark_gray>");
    }

    /** 私人房间约战回合结束时结算 ELO，并记录双方用于下一次重赛。 */
    public void onDuelFinished(PrivateRoomService.Room room, UUID winnerId,
                               UUID loserId, String reason) {
        Player winner = winnerId == null ? null : Bukkit.getPlayer(winnerId);
        Player loser = loserId == null ? null : Bukkit.getPlayer(loserId);
        if (winner == null || loser == null || winner.equals(loser)) {
            plugin.roomMessages().broadcastRoom(room,
                    "<yellow>本场约战无有效胜者，未结算 ELO。</yellow>");
            return;
        }
        lastOpponent.put(winner.getUniqueId(), loser.getUniqueId());
        lastOpponent.put(loser.getUniqueId(), winner.getUniqueId());
        ProgressionService.EloResult result =
                plugin.progression().recordDuelResult(winner, loser);
        int winnerDelta = result.winnerAfter() - result.winnerBefore();
        int loserDelta = result.loserAfter() - result.loserBefore();
        notifyPlayer(winner,
                "<gold><bold>约战胜利！</bold></gold> <gray>%loser% %reason%</gray>"
                        + "<newline><gray>ELO：<white>%before%</white> → <green>%after%</green> "
                        + "<gray>(%delta%)</gray></gray>",
                "loser", loser.getName(), "reason", reason,
                "before", String.valueOf(result.winnerBefore()),
                "after", String.valueOf(result.winnerAfter()),
                "delta", signed(winnerDelta));
        notifyPlayer(loser,
                "<red><bold>约战落败</bold></red> <gray>胜者：%winner%</gray>"
                        + "<newline><gray>ELO：<white>%before%</white> → <red>%after%</red> "
                        + "<gray>(%delta%)</gray></gray>",
                "winner", winner.getName(),
                "before", String.valueOf(result.loserBefore()),
                "after", String.valueOf(result.loserAfter()),
                "delta", signed(loserDelta));
        plugin.roomMessages().broadcastRoom(room,
                "<gold>约战结束</gold> <dark_gray>·</dark_gray> <white>%winner%</white> "
                        + "<green>获胜</green> <dark_gray>·</dark_gray> <gray>输入 </gray>"
                        + "<white>/duel rematch</white><gray> 可请求重赛</gray>",
                "winner", winner.getName());
    }

    public void onQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID id = player.getUniqueId();
        requestsByTarget.remove(id);
        requestsByTarget.entrySet().removeIf(entry -> id.equals(entry.getValue().challenger()));
        synchronized (queue) {
            queue.removeIf(ticket -> ticket.player().equals(id));
        }
        creating.remove(id);
    }

    private void consumePair(Player first, Player second, Runnable charged,
                             java.util.function.Consumer<String> failed,
                             Runnable insufficientEnergy) {
        PlatformScheduler.runEntity(plugin, first, () -> {
            if (!first.isOnline()) {
                failed.accept("约战玩家已离线");
                return;
            }
            if (!plugin.progression().consumeEnergy(first,
                    ProgressionService.DUEL_ENERGY_COST)) {
                insufficientEnergy.run();
                return;
            }
            PlatformScheduler.runEntity(plugin, second, () -> {
                if (!second.isOnline()) {
                    plugin.progression().refundEnergy(first,
                            ProgressionService.DUEL_ENERGY_COST);
                    failed.accept("约战玩家已离线");
                    return;
                }
                if (!plugin.progression().consumeEnergy(second,
                        ProgressionService.DUEL_ENERGY_COST)) {
                    plugin.progression().refundEnergy(first,
                            ProgressionService.DUEL_ENERGY_COST);
                    insufficientEnergy.run();
                    return;
                }
                charged.run();
            });
        });
    }

    private boolean reserve(Player first, Player second) {
        synchronized (creating) {
            if (creating.contains(first.getUniqueId())
                    || creating.contains(second.getUniqueId())) {
                return false;
            }
            creating.add(first.getUniqueId());
            creating.add(second.getUniqueId());
            return true;
        }
    }

    private void release(Player first, Player second) {
        creating.remove(first.getUniqueId());
        creating.remove(second.getUniqueId());
    }

    private void closeFailedDuel(String roomId) {
        plugin.privateRooms().rooms().stream()
                .filter(room -> room.id().equals(roomId))
                .findFirst()
                .ifPresent(room -> plugin.privateRooms().close(room, "约战启动失败"));
    }

    private void pruneExpired() {
        long now = System.currentTimeMillis();
        requestsByTarget.entrySet().removeIf(entry -> entry.getValue().expired(now));
    }

    private void notifyPlayers(Player first, Player second, String message,
                               String... placeholders) {
        if (first != null && first.isOnline()) {
            PlatformScheduler.runEntity(plugin, first,
                    () -> Msg.info(first, plugin.settings().prefix(),
                            message, placeholders));
        }
        if (second != null && second.isOnline()) {
            PlatformScheduler.runEntity(plugin, second,
                    () -> Msg.info(second, plugin.settings().prefix(),
                            message, placeholders));
        }
    }

    private void notifyPlayer(Player player, String message, String... placeholders) {
        if (player != null && player.isOnline()) {
            PlatformScheduler.runEntity(plugin, player,
                    () -> Msg.info(player, plugin.settings().prefix(),
                            message, placeholders));
        }
    }

    private static String signed(int value) {
        return (value >= 0 ? "+" : "") + value;
    }

    static int queueEloWindow(long waitedSeconds) {
        return (int) Math.min(QUEUE_MAX_ELO_WINDOW,
                QUEUE_BASE_ELO_WINDOW + Math.max(0L, waitedSeconds) * 15L);
    }

    private static String playerName(UUID id) {
        Player player = id == null ? null : Bukkit.getPlayer(id);
        return player == null ? "离线玩家" : player.getName();
    }
}
