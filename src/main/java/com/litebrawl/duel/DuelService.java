package com.litebrawl.duel;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.progress.ProgressionService;
import com.litebrawl.room.PrivateRoomService;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 约战、重赛协调器。
 *
 * <p>约战复用私人房间的隔离克隆世界，但不收私人房间解锁费。请求 60 秒过期，
 * 排位每人消耗 10 点精力，首杀结束后结算赛季 ELO；休闲不扣精力、不计分。</p>
 */
public final class DuelService {

    private static final long REQUEST_TTL_MS = 60_000L;
    private static final int QUEUE_BASE_ELO_WINDOW = 180;
    private static final int QUEUE_MAX_ELO_WINDOW = 650;

    private record Request(UUID challenger, boolean casual, long expiresAt, String id) {
        private boolean expired(long now) {
            return now >= expiresAt;
        }
    }

    private record Opponent(UUID id, boolean casual) {
    }

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Request> requestsByTarget = new ConcurrentHashMap<>();
    private final Map<UUID, Opponent> lastOpponent = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> creating = ConcurrentHashMap.newKeySet();
    private final DuelQueue queue = new DuelQueue();
    private PlatformScheduler.Handle queueTask;

    public DuelService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (queueTask == null) {
            queueTask = PlatformScheduler.runTimer(plugin, 20L, 20L, this::tickQueue);
        }
    }

    public void stop() {
        if (queueTask != null) {
            queueTask.cancel();
            queueTask = null;
        }
        queue.clear();
        creating.clear();
        requestsByTarget.clear();
        lastOpponent.clear();
    }

    public boolean isPreparing(Player player) {
        return player != null && creating.contains(player.getUniqueId());
    }

    /** @return null 表示请求已发出，否则为可直接显示的错误 */
    public String request(Player challenger, Player target) {
        return request(challenger, target, false, false);
    }

    public String requestCasual(Player challenger, Player target) {
        return request(challenger, target, false, true);
    }

    /** @return null 表示重赛邀请已发出，否则为错误 */
    public String rematch(Player challenger) {
        if (challenger == null) {
            return "该命令只能由玩家执行";
        }
        Opponent last = lastOpponent.get(challenger.getUniqueId());
        Player opponent = last == null ? null : Bukkit.getPlayer(last.id());
        if (opponent == null || !opponent.isOnline()) {
            return "最近对手不在线，无法发起重赛";
        }
        return request(challenger, opponent, true, last.casual());
    }

    private String checkPlayers(Player challenger, Player target, boolean casual) {
        if (challenger == null || target == null) {
            return "找不到约战对手";
        }
        if (challenger.getUniqueId().equals(target.getUniqueId())) {
            return "不能向自己发起约战";
        }
        if (!challenger.isOnline() || !target.isOnline()) {
            return "对手必须在线";
        }
        if (!AuthMeCompat.isAuthenticated(challenger)
                || !AuthMeCompat.isAuthenticated(target)) {
            return "双方都必须先完成 AuthMe 登录";
        }
        if (!plugin.profiles().isAvailable(challenger.getUniqueId())
                || !plugin.profiles().isAvailable(target.getUniqueId())) {
            return "双方玩家数据必须加载完成";
        }
        if (plugin.privateRooms().isWatchingDuel(challenger)
                || plugin.privateRooms().isWatchingDuel(target)) {
            return "请先结束观战";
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
        if (plugin.game().isPlaying(challenger) || plugin.game().isPlaying(target)
                || plugin.game().isStarting(challenger) || plugin.game().isStarting(target)) {
            return "双方都必须先回到大厅";
        }
        if (plugin.combatTag().inCombat(challenger)
                || plugin.combatTag().inCombat(target)) {
            return "战斗状态下不能发起约战";
        }
        if (!casual && (plugin.progression().energy(challenger)
                < ProgressionService.DUEL_ENERGY_COST
                || plugin.progression().energy(target)
                < ProgressionService.DUEL_ENERGY_COST)) {
            return "双方至少需要 " + ProgressionService.DUEL_ENERGY_COST + " 点精力";
        }
        return null;
    }

    private String request(Player challenger, Player target, boolean rematch, boolean casual) {
        String error = checkPlayers(challenger, target, casual);
        if (error != null) {
            return error;
        }
        if (isPreparing(challenger) || isPreparing(target)) {
            return "其中一方正在准备另一场约战";
        }
        pruneExpired();
        Request request = new Request(challenger.getUniqueId(), casual,
                System.currentTimeMillis() + REQUEST_TTL_MS, UUID.randomUUID().toString());
        if (requestsByTarget.putIfAbsent(target.getUniqueId(), request) != null) {
            return target.getName() + " 当前还有未处理的约战请求";
        }
        String mode = (casual ? "休闲" : "排位") + (rematch ? "重赛" : "约战");
        notifyPlayer(challenger, "<green>已向 <white>%target%</white> 发起%mode%邀请。</green>",
                "target", target.getName(), "mode", mode);
        notifyPlayer(target, "<gold><white>%player%</white> 邀请你参加%mode%</gold> <gray>%cost%</gray>"
                        + "<newline><click:run_command:'/duel accept %request%'><green>[接受]</green></click>  "
                        + "<click:run_command:'/duel deny %request%'><red>[拒绝]</red></click>",
                "player", challenger.getName(), "mode", mode, "request", request.id(), "cost", casual
                        ? "不扣精力，不计 ELO" : "消耗 " + ProgressionService.DUEL_ENERGY_COST + " 精力，计入 ELO");
        return null;
    }

    public String joinQueue(Player player) {
        return joinQueue(player, false);
    }

    public String joinQueue(Player player, boolean casual) {
        String error = queueError(player, casual);
        if (error != null) {
            return error;
        }
        if (!queue.add(player.getUniqueId(), System.currentTimeMillis(), casual)) {
            return "你已在快速匹配队列中，请先用 /duel leavequeue 退出";
        }
        plugin.game().cancelNextMap(player);
        notifyPlayer(player, "<green>已加入%mode%匹配。</green> <gray>%cost%</gray> "
                        + "<click:run_command:'/duel leavequeue'><yellow>[取消匹配]</yellow></click>",
                "mode", casual ? "休闲" : "排位", "cost", casual ? "不扣精力，不计 ELO"
                        : "开局扣 " + ProgressionService.DUEL_ENERGY_COST + " 精力，结算 ELO");
        return null;
    }

    private String queueError(Player player, boolean casual) {
        if (player == null || !player.isOnline() || !AuthMeCompat.isAuthenticated(player)) {
            return "请先完成登录";
        }
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return "玩家数据尚未加载完成";
        }
        if (isPreparing(player) || plugin.game().isStarting(player) || plugin.privateRooms().isInRoom(player)
                || plugin.privateRooms().isWatchingDuel(player) || plugin.game().isPlaying(player)) {
            return "请先回到公共大厅再加入匹配队列";
        }
        if (plugin.combatTag().inCombat(player)) {
            return "战斗状态下不能匹配约战";
        }
        if (!casual && plugin.progression().energy(player) < ProgressionService.DUEL_ENERGY_COST) {
            return "至少需要 " + ProgressionService.DUEL_ENERGY_COST + " 点精力";
        }
        return null;
    }

    /** 每秒重评旧队列。克隆世界一次只能创建一个，每轮至多取一对。 */
    private void tickQueue() {
        pruneExpired();
        if (queue.size() == 0) {
            return;
        }
        long now = System.currentTimeMillis();
        int timeout = plugin.settings().duelQueueTimeoutSeconds();
        var waiting = queue.snapshot();
        Map<UUID, Integer> ratings = new HashMap<>();
        for (DuelQueue.Ticket ticket : waiting) {
            Player player = Bukkit.getPlayer(ticket.player());
            String error = queueError(player, ticket.casual());
            if (error != null || ticket.expired(now, timeout)) {
                if (queue.discard(ticket) && player != null && player.isOnline()) {
                    notifyPlayer(player, "<yellow>已退出匹配：%reason%</yellow>", "reason",
                            error == null ? "等待超时，可重新排队" : error);
                }
                continue;
            }
            ratings.put(ticket.player(), ticket.casual() ? 0 : plugin.progression().elo(player));
            if (ticket.seconds(now) % 5 == 0) {
                PlatformScheduler.runEntity(plugin, player, () -> {
                    if (queue.get(ticket.player()) == ticket) {
                        player.sendActionBar(Msg.mini(queueStatus(ticket, now)));
                    }
                });
            }
        }
        if (ratings.size() < 2 || plugin.privateRooms().isCopying()) {
            return;
        }
        DuelQueue.Pair pair = DuelQueue.find(waiting, ratings, now);
        if (pair == null) {
            return;
        }
        Player first = Bukkit.getPlayer(pair.first().player());
        Player second = Bukkit.getPlayer(pair.second().player());
        if (first == null || second == null || !reserve(first, second)) {
            return;
        }
        if (!queue.claim(pair)) {
            release(first, second);
            return;
        }
        String error = beginReservedDuel(first, second, pair.first().casual());
        if (error != null) {
            notifyPlayers(first, second, "<red>%error%</red>", "error", error);
        }
    }

    private String queueStatus(DuelQueue.Ticket ticket, long now) {
        long seconds = ticket.seconds(now);
        return "<green>" + (ticket.casual() ? "休闲" : "排位") + "匹配中</green> <gray>· 已等待 "
                + seconds + " 秒" + (ticket.casual() ? "" : " · ELO ±" + queueEloWindow(seconds))
                + " · /duel leavequeue 退出</gray>";
    }

    public boolean leaveQueue(Player player) {
        return player != null && queue.remove(player.getUniqueId());
    }

    public boolean isQueued(Player player) {
        return player != null && queue.get(player.getUniqueId()) != null;
    }

    public record QueueCounts(int ranked, int casual) {
    }

    public QueueCounts queueCounts() {
        var waiting = queue.snapshot();
        int casual = (int) waiting.stream().filter(DuelQueue.Ticket::casual).count();
        return new QueueCounts(waiting.size() - casual, casual);
    }

    public int queueSize() {
        return queue.size();
    }

    /** 取消自己尚未被接受的约战/重赛请求。 */
    public String cancel(Player challenger) {
        if (challenger == null) {
            return "该命令只能由玩家执行";
        }
        Player target = null;
        pruneExpired();
        for (var entry : requestsByTarget.entrySet()) {
            if (challenger.getUniqueId().equals(entry.getValue().challenger())
                    && requestsByTarget.remove(entry.getKey(), entry.getValue())) {
                target = Bukkit.getPlayer(entry.getKey());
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

    /** 手输命令处理当前邀请，聊天按钮只处理生成该按钮的那一条邀请。 */
    private Request takeRequest(UUID player, String requestId) {
        Request request = requestsByTarget.get(player);
        if (request == null || (requestId != null && !request.id().equals(requestId))
                || !requestsByTarget.remove(player, request) || request.expired(System.currentTimeMillis())) {
            return null;
        }
        return request;
    }

    /** @return null 表示已开始异步创建/开赛，否则为错误 */
    public String accept(Player responder) {
        return accept(responder, null);
    }

    public String accept(Player responder, String requestId) {
        if (responder == null) {
            return "该命令只能由玩家执行";
        }
        Request request = takeRequest(responder.getUniqueId(), requestId);
        if (request == null) {
            return requestId == null ? "没有待处理的约战请求" : "这条邀请已失效，请查看最新的约战请求";
        }
        Player challenger = Bukkit.getPlayer(request.challenger());
        if (challenger == null || !challenger.isOnline()) {
            return "发起者已经离线";
        }
        String error = checkPlayers(challenger, responder, request.casual());
        if (error != null) {
            return error;
        }
        if (!reserve(challenger, responder)) {
            return "其中一方正在准备另一场约战或重赛";
        }
        leaveQueue(challenger);
        leaveQueue(responder);
        return beginReservedDuel(challenger, responder, request.casual());
    }

    private String beginReservedDuel(Player first, Player second, boolean casual) {
        plugin.game().cancelNextMap(first);
        plugin.game().cancelNextMap(second);
        PrivateRoomService.Room room = plugin.privateRooms().roomOf(first.getUniqueId());
        if (room != null && room == plugin.privateRooms().roomOf(second.getUniqueId())
                && room.duelRoom() && !room.closing()) {
            if (room.roundRunning() || room.roundResetting() || room.roundStarting()) {
                release(first, second);
                return "当前回合尚未结束或约战区域正在重置";
            }
            launch(first, second, room, casual, false);
            return null;
        }
        notifyPlayers(first, second, "<gray>正在创建隔离约战战场…</gray>");
        plugin.privateRooms().createDuel(first, second, result -> {
            PrivateRoomService.Room created = plugin.privateRooms().roomOf(first.getUniqueId());
            if (!result.success() || created == null || !created.id().equals(result.roomId())) {
                release(first, second);
                if (result.success()) {
                    closeFailedDuel(result.roomId());
                }
                notifyPlayers(first, second, "<red>创建约战房间失败：%error%</red>",
                        "error", result.success() ? "房间已关闭" : result.message());
                return;
            }
            launch(first, second, created, casual, true);
        });
        return null;
    }

    private void launch(Player first, Player second, PrivateRoomService.Room room,
                        boolean casual, boolean newRoom) {
        java.util.function.Consumer<String> abort = error -> {
            release(first, second);
            if (newRoom) {
                closeFailedDuel(room.id());
            }
            notifyPlayers(first, second, "<red>%error%</red>", "error", error);
        };
        Runnable start = () -> {
            PrivateRoomService.Result result = plugin.privateRooms().startDuelRound(room, first, casual);
            if (!result.success()) {
                if (!casual) {
                    plugin.progression().refundEnergy(first, ProgressionService.DUEL_ENERGY_COST);
                    plugin.progression().refundEnergy(second, ProgressionService.DUEL_ENERGY_COST);
                }
                abort.accept(result.message());
                return;
            }
            release(first, second);
            notifyPlayers(first, second, casual
                    ? "<green>休闲约战开始！</green> <gray>不扣精力，不计赛季分。</gray>"
                    : "<gold>排位约战开始！</gold> <gray>首先阵亡的一方落败，结算赛季 ELO。</gray>");
        };
        if (casual) {
            start.run();
        } else {
            consumePair(first, second, start, abort, () -> abort.accept("精力不足，约战已取消"));
        }
    }

    public String deny(Player responder) {
        return deny(responder, null);
    }

    public String deny(Player responder, String requestId) {
        if (responder == null) {
            return "该命令只能由玩家执行";
        }
        Request request = takeRequest(responder.getUniqueId(), requestId);
        if (request == null) {
            return requestId == null ? "没有待处理的约战请求" : "这条邀请已失效，请查看最新的约战请求";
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
        DuelQueue.Ticket ticket = queue.get(player.getUniqueId());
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
                + (ticket != null ? queueStatus(ticket, System.currentTimeMillis())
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
        lastOpponent.put(winnerId, new Opponent(loserId, room.casualDuel()));
        lastOpponent.put(loserId, new Opponent(winnerId, room.casualDuel()));
        if (room.casualDuel()) {
            plugin.roomMessages().broadcastRoom(room,
                    "<green>休闲约战结束</green> <white>%winner%</white> 获胜 <gray>· 不计 ELO</gray> "
                            + "<click:run_command:'/duel rematch'><aqua>[再战一局]</aqua></click>",
                    "winner", winner.getName());
            return;
        }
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
                        + "<green>获胜</green> <dark_gray>·</dark_gray> "
                        + "<click:run_command:'/duel rematch'><aqua>[再战一局]</aqua></click>",
                "winner", winner.getName());
    }

    public void onQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID id = player.getUniqueId();
        requestsByTarget.remove(id);
        requestsByTarget.entrySet().removeIf(entry -> id.equals(entry.getValue().challenger()));
        queue.remove(id);
        lastOpponent.remove(id);
        creating.remove(id);
    }

    private void consumePair(Player first, Player second, Runnable charged,
                             java.util.function.Consumer<String> failed,
                             Runnable insufficientEnergy) {
        PlatformScheduler.runEntityOrRetired(plugin, first, () -> {
            if (!first.isOnline()) {
                failed.accept("约战玩家已离线");
                return;
            }
            if (!plugin.progression().consumeEnergy(first,
                    ProgressionService.DUEL_ENERGY_COST)) {
                insufficientEnergy.run();
                return;
            }
            PlatformScheduler.runEntityOrRetired(plugin, second, () -> {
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
            }, () -> {
                plugin.progression().refundEnergy(first, ProgressionService.DUEL_ENERGY_COST);
                failed.accept("约战玩家已离线");
            });
        }, () -> failed.accept("约战玩家已离线"));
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
                QUEUE_BASE_ELO_WINDOW + Math.clamp(waitedSeconds, 0L, 60L) * 15L);
    }

    private static String playerName(UUID id) {
        Player player = id == null ? null : Bukkit.getPlayer(id);
        return player == null ? "离线玩家" : player.getName();
    }
}
