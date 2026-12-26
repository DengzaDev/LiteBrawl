package com.litebrawl.extensions.fullbag;

import com.litebrawl.room.PrivateRoomService;
import com.litebrawl.util.Msg;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 私人房间扩展工具：状态、战绩、治疗、发装、倒计时、标题、传送和开赛。 */
public final class RoomCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of(
            "status", "stats", "code", "ready", "start", "countdown",
            "heal", "kit", "title", "tp");

    private final FullInventoryRespawnExtension extension;
    private final RoomStatsService stats;
    private final Map<String, Integer> activeCountdowns = new ConcurrentHashMap<>();
    private volatile boolean enabled;

    RoomCommand(FullInventoryRespawnExtension extension, RoomStatsService stats) {
        this.extension = extension;
        this.stats = stats;
    }

    void start() {
        enabled = true;
    }

    void stop() {
        enabled = false;
        activeCountdowns.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!extension.config().getBoolean("room-tools.enabled", true)) {
            Msg.send(sender, "<red>私人房间扩展工具已关闭。</red>");
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("status")) {
            return status(sender);
        }
        Player player = sender instanceof Player value ? value : null;
        if (player == null) {
            Msg.send(sender, "<red>该子命令只能由玩家执行。</red>");
            return true;
        }
        PrivateRoomService.Room room = extension.plugin().privateRooms().roomOf(
                player.getUniqueId());
        if (room == null || room.closing()) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>你不在私人房间里。</red>");
            return true;
        }

        switch (sub) {
            case "code" -> Msg.info(player, extension.plugin().settings().prefix(),
                    "<gold>房间邀请码：</gold><white><bold>%code%</bold></white>",
                    "code", room.joinCode());
            case "ready" -> {
                if (!extension.plugin().privateRooms().toggleReady(player)) {
                    Msg.info(player, extension.plugin().settings().prefix(),
                            "<red>当前回合无法切换准备状态。</red>");
                }
            }
            case "start" -> startRound(player, room);
            case "countdown" -> countdown(player, room, args);
            case "stats" -> stats(player, room, args);
            case "heal" -> healAll(player, room);
            case "kit" -> kitAll(player, room);
            case "title" -> title(player, room, args);
            case "tp" -> teleport(player, room, args);
            default -> usage(sender);
        }
        return true;
    }

    private boolean status(CommandSender sender) {
        if (extension.plugin().privateRooms() == null) {
            Msg.send(sender, "<gray>私人房间功能不可用。</gray>");
            return true;
        }
        if (sender instanceof Player player) {
            PrivateRoomService.Room room = extension.plugin().privateRooms().roomOf(
                    player.getUniqueId());
            if (room == null) {
                Msg.send(sender, "<gray>你不在私人房间里。</gray>");
                return true;
            }
            Msg.send(sender,
                    "<gold>私人房间</gold> <gray>%room%</gray><newline>"
                            + "<gray>房主：</gray><white>%owner%</white><newline>"
                            + "<gray>成员：</gray><white>%members% / 16</white><newline>"
                            + "<gray>已准备：</gray><green>%ready%</green>"
                            + "<gray> · 观战：</gray><aqua>%spectators%</aqua><newline>"
                            + "<gray>回合：</gray><white>%round%</white><newline>"
                            + "<gray>邀请码：</gray><gold>%code%</gold>",
                    "room", room.id(),
                    "owner", room.ownerName(),
                    "members", String.valueOf(room.members().size()),
                    "ready", String.valueOf(room.readyMembers().size()),
                    "spectators", String.valueOf(room.spectators().size()),
                    "round", room.roundRunning() ? "进行中" : "等待准备",
                    "code", room.joinCode());
            return true;
        }
        Msg.send(sender, "<gold>私人房间</gold> <gray>%count% 间</gray>",
                "count", String.valueOf(extension.plugin().privateRooms().rooms().size()));
        return true;
    }

    private void startRound(Player player, PrivateRoomService.Room room) {
        if (!canManage(player, room)) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>只有房主或管理员可以开始回合。</red>");
            return;
        }
        PrivateRoomService.Result result =
                extension.plugin().privateRooms().startRound(room, player);
        Msg.info(player, extension.plugin().settings().prefix(),
                result.success() ? "<green>%message%</green>" : "<red>%message%</red>",
                "message", result.message());
    }

    private void countdown(Player player, PrivateRoomService.Room room, String[] args) {
        if (!canManage(player, room)) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>只有房主或管理员可以使用倒计时。</red>");
            return;
        }
        int requested = 5;
        if (args.length > 1) {
            try {
                requested = Integer.parseInt(args[1]);
            } catch (NumberFormatException ignored) {
                Msg.info(player, extension.plugin().settings().prefix(),
                        "<red>倒计时秒数必须是数字。</red>");
                return;
            }
        }
        int max = Math.max(3, Math.min(30,
                extension.config().getInt("room-tools.countdown-max-seconds", 10)));
        int seconds = Math.max(1, Math.min(max, requested));
        if (activeCountdowns.putIfAbsent(room.id(), seconds) != null) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<yellow>倒计时已经开始，请等待当前倒计时结束。</yellow>");
            return;
        }
        runCountdown(player, room, seconds);
    }

    private void runCountdown(Player actor, PrivateRoomService.Room room, int remaining) {
        if (!enabled || !activeCountdowns.containsKey(room.id())) {
            return;
        }
        if (room.closing() || room.roundRunning() || room.roundStarting()) {
            activeCountdowns.remove(room.id());
            return;
        }
        if (remaining > 0) {
            extension.plugin().roomMessages().broadcastRoom(room,
                    "<yellow>%seconds% 秒后开始回合…</yellow>",
                    "seconds", String.valueOf(remaining));
            extension.runSyncLater(20L, () -> runCountdown(actor, room, remaining - 1));
            return;
        }
        activeCountdowns.remove(room.id());
        PrivateRoomService.Result result =
                extension.plugin().privateRooms().startRound(room, actor);
        if (!result.success()) {
            extension.plugin().roomMessages().broadcastRoom(room,
                    "<red>倒计时结束，但回合未能开始：%reason%</red>",
                    "reason", result.message());
        }
    }

    private void stats(Player player, PrivateRoomService.Room room, String[] args) {
        if (args.length > 1 && args[1].equalsIgnoreCase("reset") && canManage(player, room)) {
            stats.reset(room.id());
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<green>本房间战绩已清零。</green>");
            return;
        }
        List<RoomStatsService.Entry> entries = stats.entries(room.id());
        if (entries.isEmpty()) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<gray>本房间还没有战绩。</gray>");
            return;
        }
        StringBuilder text = new StringBuilder("<gold>—— 房间战绩 ——</gold>");
        int rank = 0;
        for (RoomStatsService.Entry entry : entries) {
            if (++rank > 10) {
                break;
            }
            text.append("<newline><gray>")
                    .append(rank).append(".</gray> <white>").append(entry.name())
                    .append("</white> <dark_gray>胜 ").append(entry.wins())
                    .append(" · 击杀 ").append(entry.kills())
                    .append(" · 死亡 ").append(entry.deaths())
                    .append("</dark_gray>");
        }
        Msg.send(player, text.toString());
    }

    private void healAll(Player player, PrivateRoomService.Room room) {
        if (!canManage(player, room)) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>只有房主或管理员可以治疗全员。</red>");
            return;
        }
        for (UUID id : room.members()) {
            Player member = Bukkit.getPlayer(id);
            if (member != null && member.isOnline() && member.getWorld().getName()
                    .equals(room.worldName())) {
                member.setHealth(member.getMaxHealth());
                member.setFoodLevel(20);
                member.setSaturation(20.0F);
                member.setFireTicks(0);
                for (PotionEffectType type : List.of(
                        PotionEffectType.POISON, PotionEffectType.WITHER,
                        PotionEffectType.WEAKNESS, PotionEffectType.SLOWNESS,
                        PotionEffectType.BLINDNESS, PotionEffectType.HUNGER)) {
                    member.removePotionEffect(type);
                }
            }
        }
        extension.plugin().roomMessages().broadcastRoom(room,
                "<green>房主已恢复全员生命值并移除负面状态。</green>");
    }

    private void kitAll(Player player, PrivateRoomService.Room room) {
        if (!canManage(player, room)) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>只有房主或管理员可以给全员发装备。</red>");
            return;
        }
        int given = 0;
        for (UUID id : room.members()) {
            Player member = Bukkit.getPlayer(id);
            if (member != null && member.isOnline()
                    && !extension.plugin().game().isPlaying(member)
                    && member.getWorld().getName().equals(room.worldName())) {
                extension.plugin().kits().giveKit(member);
                given++;
            }
        }
        extension.plugin().roomMessages().broadcastRoom(room,
                "<green>房主已向 %count% 名大厅成员发放基础装备。</green>",
                "count", String.valueOf(given));
    }

    private void title(Player player, PrivateRoomService.Room room, String[] args) {
        if (!canManage(player, room)) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>只有房主或管理员可以发送房间标题。</red>");
            return;
        }
        if (args.length < 2) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<gray>/lbroom title <主标题|副标题></gray>");
            return;
        }
        String raw = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
        String[] parts = raw.split("\\|", 2);
        Title title = Title.title(Msg.mini(parts[0].trim()),
                parts.length > 1 ? Msg.mini(parts[1].trim())
                        : net.kyori.adventure.text.Component.empty());
        for (Player recipient : extension.plugin().roomMessages().roomRecipients(room)) {
            recipient.showTitle(title);
        }
    }

    private void teleport(Player player, PrivateRoomService.Room room, String[] args) {
        if (!canManage(player, room)) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>只有房主或管理员可以使用传送。</red>");
            return;
        }
        if (args.length < 2) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<gray>/lbroom tp <成员> [here]</gray>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null || !room.members().contains(target.getUniqueId())) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>找不到该房间成员。</red>");
            return;
        }
        if (!player.hasPermission("litebrawl.private-room.admin")
                && (extension.plugin().combatTag().inCombat(player)
                || extension.plugin().combatTag().inCombat(target))) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<red>战斗状态下不能使用房间传送。</red>");
            return;
        }
        boolean bringHere = args.length > 2 && args[2].equalsIgnoreCase("here");
        if (bringHere) {
            target.teleportAsync(player.getLocation());
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<green>已将 %target% 传送到你身边。</green>",
                    "target", target.getName());
        } else {
            player.teleportAsync(target.getLocation());
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<green>已传送到 %target% 身边。</green>",
                    "target", target.getName());
        }
    }

    private boolean canManage(Player player, PrivateRoomService.Room room) {
        return room.owner().equals(player.getUniqueId())
                || player.hasPermission("litebrawl.private-room.admin");
    }

    private void usage(CommandSender sender) {
        Msg.send(sender,
                "<gray>/lbroom status|stats|code|ready|start</gray>"
                        + "<newline><gray>/lbroom countdown [秒]|heal|kit|title <文本></gray>"
                        + "<newline><gray>/lbroom tp <成员> [here]</gray>");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                      String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return SUBCOMMANDS.stream().filter(value -> value.startsWith(prefix)).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("tp")
                && sender instanceof Player player) {
            PrivateRoomService.Room room = extension.plugin().privateRooms().roomOf(
                    player.getUniqueId());
            if (room != null) {
                return room.members().stream()
                        .map(Bukkit::getPlayer)
                        .filter(value -> value != null && value.isOnline())
                        .map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT)
                                .startsWith(args[1].toLowerCase(Locale.ROOT)))
                        .toList();
            }
        }
        return List.of();
    }
}
