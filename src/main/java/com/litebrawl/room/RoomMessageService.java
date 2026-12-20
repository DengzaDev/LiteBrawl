package com.litebrawl.room;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 私人房间 / 公共房间消息路由。
 *
 * <p>开启 {@code private-room.isolate-messages} 后，玩家聊天和玩法播报只会在
 * 自己所在的频道中传递：公共频道包含所有未进入私人房间的玩家，每个私人房间
 * 则是独立频道。管理员全服广播使用 {@link #broadcastAll(String, String...)}，
 * 不受频道隔离影响。</p>
 */
public final class RoomMessageService {

    private final LiteBrawlPlugin plugin;

    public RoomMessageService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isolationEnabled() {
        return plugin.settings().privateRoomIsolateMessages();
    }

    /** 当前玩家所在频道；关闭隔离时所有玩家使用同一个通配频道。 */
    public String channelKey(Player player) {
        if (!isolationEnabled()) {
            return "*";
        }
        return channelKeyFromRoom(plugin.privateRooms().roomOf(
                player == null ? null : player.getUniqueId()));
    }

    public static String channelKeyFromRoom(PrivateRoomService.Room room) {
        return room == null ? "public" : "room:" + room.id();
    }

    public boolean sameChannel(Player left, Player right) {
        return left != null && right != null
                && Objects.equals(channelKey(left), channelKey(right));
    }

    /** 在 Paper 聊天事件中过滤掉不同频道的玩家接收者。 */
    public void filterChatViewers(AsyncChatEvent event) {
        if (!isolationEnabled()) {
            return;
        }
        String sourceChannel = channelKey(event.getPlayer());
        event.viewers().removeIf(viewer -> {
            if (!(viewer instanceof Player player)) {
                return true;
            }
            return !Objects.equals(sourceChannel, channelKey(player));
        });
    }

    public List<Player> recipientsFor(Player context) {
        if (!isolationEnabled()) {
            return List.copyOf(Bukkit.getOnlinePlayers());
        }
        PrivateRoomService.Room room = plugin.privateRooms().roomOf(
                context == null ? null : context.getUniqueId());
        return room == null ? publicRecipients() : roomRecipients(room);
    }

    public List<Player> publicRecipients() {
        if (!isolationEnabled()) {
            return List.copyOf(Bukkit.getOnlinePlayers());
        }
        List<Player> recipients = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (plugin.privateRooms().roomOf(player.getUniqueId()) == null) {
                recipients.add(player);
            }
        }
        return recipients;
    }

    public List<Player> roomRecipients(PrivateRoomService.Room room) {
        if (room == null) {
            return List.of();
        }
        List<Player> recipients = new ArrayList<>();
        for (UUID id : room.members()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                recipients.add(player);
            }
        }
        return recipients;
    }

    /** 发给某个玩家所在的频道，附带 LiteBrawl 前缀。 */
    public void broadcastFor(Player context, String mini, String... placeholders) {
        send(recipientsFor(context), prefixed(mini, placeholders));
    }

    /** 发给某个玩家所在的频道，不额外添加前缀；用于死亡消息等已完成渲染的组件。 */
    public void sendToChannel(Player context, Component component) {
        if (component == null) {
            return;
        }
        Bukkit.getConsoleSender().sendMessage(component);
        send(recipientsFor(context), component);
    }

    /** 公共频道播报；开启隔离时不会进入任何私人房间。 */
    public void broadcastPublic(String mini, String... placeholders) {
        Component component = prefixed(mini, placeholders);
        Bukkit.getConsoleSender().sendMessage(component);
        send(publicRecipients(), component);
    }

    /** 只发给指定私人房间，不依赖全局隔离开关。 */
    public void broadcastRoom(PrivateRoomService.Room room, String mini,
                              String... placeholders) {
        if (room == null) {
            return;
        }
        send(roomRecipients(room), prefixed(mini, placeholders));
    }

    /** 管理员全服播报，明确允许跨频道且带前缀。 */
    public void broadcastAll(String mini, String... placeholders) {
        broadcastAll(prefixed(mini, placeholders));
    }

    /** 已渲染组件的显式全服广播，用于热更新或运维通知。 */
    public void broadcastAll(Component component) {
        if (component == null) {
            return;
        }
        Bukkit.getConsoleSender().sendMessage(component);
        PlatformScheduler.forEachPlayer(plugin, List.copyOf(Bukkit.getOnlinePlayers()),
                player -> player.sendMessage(component));
    }

    private Component prefixed(String mini, String... placeholders) {
        return Msg.mini(plugin.settings().prefix() + Msg.replace(mini, placeholders));
    }

    private void send(List<Player> recipients, Component component) {
        if (recipients.isEmpty()) {
            return;
        }
        PlatformScheduler.forEachPlayer(plugin, recipients, player -> player.sendMessage(component));
    }

}
