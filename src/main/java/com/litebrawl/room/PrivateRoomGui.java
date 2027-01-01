package com.litebrawl.room;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 私人房间独立管理界面：房主调整规则、进入战场和管理房间。 */
public final class PrivateRoomGui implements Listener {

    private static final int SIZE = 54;
    private static final int SLOT_INFO = 4;
    private static final int SLOT_READY = 2;
    private static final int SLOT_FRIENDLY_FIRE = 10;
    private static final int SLOT_IMMEDIATE_RESPAWN = 11;
    private static final int SLOT_FALL_DAMAGE = 12;
    private static final int SLOT_FREE_SHOP = 13;
    private static final int SLOT_CODE_JOIN = 14;
    private static final int SLOT_DAMAGE = 15;
    private static final int SLOT_DAY = 20;
    private static final int SLOT_NIGHT = 22;
    private static final int SLOT_CLEAR_WEATHER = 24;
    private static final int SLOT_MEMBERS = 28;
    private static final int SLOT_SYNC_TEAM = 30;
    private static final int SLOT_ALL_LOBBY = 32;
    private static final int SLOT_REGENERATE_CODE = 34;
    private static final int SLOT_START = 37;
    private static final int SLOT_LOBBY = 39;
    private static final int SLOT_LEAVE = 41;
    private static final int SLOT_CLOSE_ROOM = 43;
    private static final int SLOT_CLOSE_GUI = 49;

    private final LiteBrawlPlugin plugin;

    public PrivateRoomGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    private enum Mode {
        MAIN,
        MEMBERS
    }

    private static final class Holder implements InventoryHolder {
        private final String roomId;
        private final Mode mode;
        private Inventory inventory;
        private boolean confirmClose;
        private final Map<Integer, UUID> members = new LinkedHashMap<>();

        private Holder(String roomId, Mode mode) {
            this.roomId = roomId;
            this.mode = mode;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再管理私人房间。</red>");
            return;
        }
        PrivateRoomService.Room room = plugin.privateRooms().roomOf(player.getUniqueId());
        if (room == null || room.closing()) {
            Msg.info(player, plugin.settings().prefix(), "<red>你不在私人房间里。</red>");
            return;
        }
        if (room.duelRoom()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<yellow>约战规则固定。</yellow> <gray>使用 /duel info 查看约战信息，/private leave 离开。</gray>");
            return;
        }
        openMain(player, room);
    }

    private void openMain(Player player, PrivateRoomService.Room room) {
        Holder holder = new Holder(room.id(), Mode.MAIN);
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini("<dark_gray>私人房间管理"));
        holder.inventory = inventory;
        render(inventory, holder, player, room);
        player.openInventory(inventory);
    }

    private void render(Inventory inventory, Holder holder, Player player,
                        PrivateRoomService.Room room) {
        decorate(inventory);
        boolean manager = canManage(player, room);
        inventory.setItem(SLOT_INFO, infoItem(room));
        boolean ready = room.isReady(player.getUniqueId());
        inventory.setItem(SLOT_READY, actionItem(
                ready ? Material.LIME_DYE : Material.GRAY_DYE,
                ready ? "<green>已准备 · 点击取消</green>" : "<yellow>准备下一回合</yellow>",
                "<gray>已准备成员进入战场，未准备成员自动观战</gray>",
                room.roundRunning()
                        ? "<dark_gray>当前回合进行中</dark_gray>"
                        : "<yellow>点击切换准备状态</yellow>"));
        inventory.setItem(SLOT_FRIENDLY_FIRE, toggleItem(
                "友军伤害", room.friendlyFire(), manager));
        inventory.setItem(SLOT_IMMEDIATE_RESPAWN, toggleItem(
                "立即重生", room.immediateRespawn(), manager));
        inventory.setItem(SLOT_FALL_DAMAGE, toggleItem(
                "摔落伤害", room.fallDamage(), manager));
        inventory.setItem(SLOT_FREE_SHOP, toggleItem(
                "房间免费商店", room.freeShop(), manager));
        inventory.setItem(SLOT_CODE_JOIN, toggleItem(
                "邀请码加入", room.codeJoin(), manager));
        inventory.setItem(SLOT_DAMAGE, damageItem(room.pvpDamageMultiplier(), manager));
        inventory.setItem(SLOT_START, actionItem(Material.EMERALD_BLOCK,
                room.roundRunning() ? "<gray>回合进行中</gray>" : "<green>开始回合</green>",
                "<gray>所有已准备成员进入战场，其余成员观战</gray>",
                "<gray>已准备：<white>" + room.readyMembers().size()
                        + "</white> 人</gray>",
                "<yellow>仅房主或管理员可开始</yellow>"));
        inventory.setItem(SLOT_SYNC_TEAM, actionItem(Material.PLAYER_HEAD,
                "<gold>拉入在线队员</gold>",
                "<gray>把当前队伍中尚未进入房间的在线队员拉进来</gray>",
                "<yellow>点击同步队伍</yellow>"));
        inventory.setItem(SLOT_LOBBY, actionItem(Material.COMPASS,
                "<aqua>回到房间大厅</aqua>",
                "<gray>回到克隆世界的原地图大厅</gray>",
                "<yellow>点击传送</yellow>"));
        inventory.setItem(SLOT_LEAVE, actionItem(Material.OAK_DOOR,
                "<red>退出私人房间</red>",
                "<gray>离开房间并返回公共大厅</gray>",
                "<yellow>点击退出</yellow>"));
        if (manager) {
            inventory.setItem(SLOT_CLOSE_ROOM, closeRoomItem(holder.confirmClose));
            inventory.setItem(SLOT_MEMBERS, actionItem(Material.PLAYER_HEAD,
                    "<gold>成员管理</gold>",
                    "<gray>查看房间成员并移出指定玩家</gray>",
                    "<yellow>点击打开</yellow>"));
            inventory.setItem(SLOT_ALL_LOBBY, actionItem(Material.COMPASS,
                    "<aqua>全员回大厅</aqua>",
                    "<gray>把未在战斗中的成员送回房间大厅</gray>",
                    "<yellow>点击执行</yellow>"));
            inventory.setItem(SLOT_DAY, actionItem(Material.SUNFLOWER,
                    "<yellow>设为白天</yellow>", "<gray>将房间世界时间设为白天</gray>"));
            inventory.setItem(SLOT_NIGHT, actionItem(Material.CLOCK,
                    "<blue>设为夜晚</blue>", "<gray>将房间世界时间设为夜晚</gray>"));
            inventory.setItem(SLOT_CLEAR_WEATHER, actionItem(Material.WATER_BUCKET,
                    "<aqua>清除天气</aqua>", "<gray>停止当前世界下雨和雷暴</gray>"));
            inventory.setItem(SLOT_REGENERATE_CODE, actionItem(Material.ENDER_EYE,
                    "<gold>刷新邀请码</gold>",
                    "<gray>旧邀请码会立即失效</gray>",
                    "<yellow>点击刷新</yellow>"));
        }
        inventory.setItem(SLOT_CLOSE_GUI, actionItem(Material.BARRIER,
                "<gray>关闭界面</gray>", "<dark_gray>右键物品栏可再次打开</dark_gray>"));
    }

    private void openMembers(Player player, PrivateRoomService.Room room) {
        Holder holder = new Holder(room.id(), Mode.MEMBERS);
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini("<dark_gray>私人房间 · 成员管理</dark_gray>"));
        holder.inventory = inventory;
        decorate(inventory);
        inventory.setItem(4, infoItem(room));
        int slot = 9;
        for (UUID id : room.members()) {
            Player online = Bukkit.getPlayer(id);
            boolean owner = room.owner().equals(id);
            ItemStack stack = memberItem(online, id, owner);
            inventory.setItem(slot, stack);
            if (!owner) {
                holder.members.put(slot, id);
            }
            slot++;
            if (slot > 44) {
                break;
            }
        }
        inventory.setItem(SLOT_CLOSE_GUI, actionItem(Material.ARROW,
                "<yellow>返回房间管理</yellow>", "<gray>回到房间设置与操作</gray>"));
        player.openInventory(inventory);
    }

    private void decorate(Inventory inventory) {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = filler.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(""));
            filler.setItemMeta(meta);
        }
        for (int i = 0; i < SIZE; i++) {
            inventory.setItem(i, filler.clone());
        }
    }

    private ItemStack memberItem(Player online, UUID id, boolean owner) {
        ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String name = online == null ? id.toString().substring(0, 8) : online.getName();
            meta.displayName(Msg.mini((owner ? "<gold>" : "<white>") + name
                    + (owner ? " <gray>(房主)</gray>" : "")
                    + (owner ? "</gold>" : "</white>")));
            meta.lore(List.of(
                    Msg.mini(owner ? "<dark_gray>房主不能被移出</dark_gray>"
                            : "<yellow>点击将该成员移出房间</yellow>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack infoItem(PrivateRoomService.Room room) {
        ItemStack stack = new ItemStack(Material.NETHER_STAR);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<gold>私人房间</gold>"));
            meta.lore(List.of(
                    Msg.mini("<gray>房间：<white>" + room.id() + "</white></gray>"),
                    Msg.mini("<gray>房主：<white>" + room.ownerName() + "</white></gray>"),
                    Msg.mini("<gray>来源地图：<white>" + room.sourceMapId() + "</white></gray>"),
                    Msg.mini("<gray>邀请码：<gold><bold>" + room.joinCode()
                            + "</bold></gold></gray>"),
                    Msg.mini("<gray>成员：<white>" + room.members().size()
                            + " / " + PrivateRoomService.MAX_MEMBERS + "</white> 人</gray>"),
                    Msg.mini("<gray>已准备：<green>" + room.readyMembers().size()
                            + "</green> 人 · 观战：<aqua>"
                            + room.spectators().size() + "</aqua> 人</gray>"),
                    Msg.mini(room.roundRunning()
                            ? "<gold>当前回合：进行中</gold>"
                            : "<dark_gray>当前回合：等待准备</dark_gray>"),
                    Msg.mini("<dark_gray>房间世界与原世界隔离，退出后自动清理</dark_gray>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack toggleItem(String label, boolean on, boolean manager) {
        ItemStack stack = new ItemStack(on ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini((on ? "<green>" : "<gray>") + label
                    + (on ? "</green>" : "</gray>")));
            meta.lore(List.of(
                    Msg.mini(on ? "<green>当前：开启</green>" : "<red>当前：关闭</red>"),
                    Msg.mini(manager
                            ? "<yellow>点击切换</yellow>"
                            : "<dark_gray>仅房主或管理员可以修改</dark_gray>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack damageItem(double multiplier, boolean manager) {
        ItemStack stack = new ItemStack(Material.IRON_SWORD);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<gold>PvP 伤害倍率</gold> <yellow>"
                    + multiplier + "x</yellow>"));
            meta.lore(List.of(
                    Msg.mini("<gray>当前：<white>" + multiplier + "x</white></gray>"),
                    Msg.mini(manager
                            ? "<yellow>点击切换 0.5x / 1x / 2x</yellow>"
                            : "<dark_gray>仅房主或管理员可以修改</dark_gray>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack actionItem(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(java.util.Arrays.stream(lore).map(Msg::mini).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack closeRoomItem(boolean confirm) {
        ItemStack stack = new ItemStack(Material.BARRIER);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(confirm
                    ? "<red><bold>再次点击确认关闭房间</bold></red>"
                    : "<red>关闭并解散私人房间</red>"));
            meta.lore(List.of(
                    Msg.mini("<gray>所有队员都会被送回公共大厅</gray>"),
                    Msg.mini(confirm
                            ? "<red>再次点击后房间和克隆世界会被删除</red>"
                            : "<yellow>点击后需要再次确认</yellow>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }
        PrivateRoomService.Room room = plugin.privateRooms().roomOf(player.getUniqueId());
        if (room == null || room.duelRoom() || !room.id().equals(holder.roomId) || room.closing()) {
            player.closeInventory();
            return;
        }

        int slot = event.getRawSlot();
        if (holder.mode == Mode.MEMBERS) {
            if (slot == SLOT_CLOSE_GUI) {
                openMain(player, room);
                return;
            }
            UUID target = holder.members.get(slot);
            if (target == null) {
                return;
            }
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以移出成员。</red>");
                return;
            }
            if (plugin.privateRooms().kick(room, target)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<green>已将该成员移出私人房间。</green>");
            } else {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>无法移出该成员：对方可能正在战斗或已离开房间。</red>");
            }
            openMembers(player, room);
            return;
        }
        if (slot == SLOT_CLOSE_GUI) {
            player.closeInventory();
            return;
        }
        if (slot == SLOT_READY) {
            if (!plugin.privateRooms().toggleReady(player)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>当前无法切换准备状态。</red>");
            }
            openMain(player, room);
            return;
        }
        if (slot == SLOT_MEMBERS) {
            if (!canManage(player, room)) {
                return;
            }
            openMembers(player, room);
            return;
        }
        if (slot == SLOT_ALL_LOBBY) {
            if (!canManage(player, room)) {
                return;
            }
            int moved = plugin.privateRooms().sendAllToLobby(room);
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已把 %count% 名成员送回房间大厅。</green>",
                    "count", String.valueOf(moved));
            openMain(player, room);
            return;
        }
        if (slot == SLOT_DAMAGE) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以修改伤害倍率。</red>");
                return;
            }
            double current = room.pvpDamageMultiplier();
            double next = current < 0.75D ? 1.0D : current < 1.5D ? 2.0D : 0.5D;
            room.setPvpDamageMultiplier(next);
            broadcast(room, "<gray>房主已将 PvP 伤害倍率设置为 <yellow>%value%x</yellow>",
                    "value", String.valueOf(room.pvpDamageMultiplier()));
            openMain(player, room);
            return;
        }
        if (slot == SLOT_DAY || slot == SLOT_NIGHT) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以修改房间时间。</red>");
                return;
            }
            var world = Bukkit.getWorld(room.worldName());
            if (world == null) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>房间世界尚未加载。</red>");
                return;
            }
            boolean day = slot == SLOT_DAY;
            world.setTime(day ? 1000L : 13000L);
            broadcast(room, day ? "<yellow>房主已将房间时间设为白天。</yellow>"
                    : "<blue>房主已将房间时间设为夜晚。</blue>");
            openMain(player, room);
            return;
        }
        if (slot == SLOT_CLEAR_WEATHER) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以修改房间天气。</red>");
                return;
            }
            var world = Bukkit.getWorld(room.worldName());
            if (world == null) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>房间世界尚未加载。</red>");
                return;
            }
            world.setStorm(false);
            world.setThundering(false);
            broadcast(room, "<aqua>房主已清除房间天气。</aqua>");
            openMain(player, room);
            return;
        }
        if (slot == SLOT_REGENERATE_CODE) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以刷新邀请码。</red>");
                return;
            }
            String code = room.regenerateJoinCode();
            broadcast(room, "<gold>邀请码已刷新：<white>%code%</white></gold>",
                    "code", code);
            openMain(player, room);
            return;
        }
        if (slot == SLOT_START) {
            PrivateRoomService.Result result =
                    plugin.privateRooms().startRound(room, player);
            Msg.info(player, plugin.settings().prefix(),
                    (result.success() ? "<green>%message%</green>" : "<red>%message%</red>"),
                    "message", result.message());
            if (result.success()) {
                player.closeInventory();
            }
            return;
        }
        if (slot == SLOT_LOBBY) {
            if (plugin.combatTag().inCombat(player)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>战斗中无法返回房间大厅</red> <gray>(%seconds% 秒)</gray>",
                        "seconds", String.valueOf(plugin.combatTag().remainingSeconds(player)));
                return;
            }
            player.closeInventory();
            plugin.game().enterPrivateLobby(player);
            return;
        }
        if (slot == SLOT_SYNC_TEAM) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主可以拉入队员。</red>");
                return;
            }
            int added = plugin.privateRooms().syncTeam(player);
            if (added < 0) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>请先保持队长身份，并确保房间仍然可用。</red>");
            } else if (added == 0) {
                Msg.info(player, plugin.settings().prefix(),
                        "<gray>没有需要拉入的在线队员。</gray>");
            } else {
                Msg.info(player, plugin.settings().prefix(),
                        "<green>已把 %count% 名队员拉入私人房间。</green>",
                        "count", String.valueOf(added));
            }
            open(player);
            return;
        }
        if (slot == SLOT_LEAVE) {
            player.closeInventory();
            plugin.privateRooms().leave(player);
            return;
        }

        if (slot == SLOT_FRIENDLY_FIRE || slot == SLOT_IMMEDIATE_RESPAWN
                || slot == SLOT_FALL_DAMAGE || slot == SLOT_FREE_SHOP
                || slot == SLOT_CODE_JOIN) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以修改房间设置。</red>");
                return;
            }
            String label;
            boolean value;
            switch (slot) {
                case SLOT_FRIENDLY_FIRE -> {
                    value = !room.friendlyFire();
                    room.setFriendlyFire(value);
                    label = "友军伤害";
                }
                case SLOT_IMMEDIATE_RESPAWN -> {
                    value = !room.immediateRespawn();
                    room.setImmediateRespawn(value);
                    label = "立即重生";
                }
                case SLOT_FALL_DAMAGE -> {
                    value = !room.fallDamage();
                    room.setFallDamage(value);
                    label = "摔落伤害";
                }
                case SLOT_FREE_SHOP -> {
                    value = !room.freeShop();
                    room.setFreeShop(value);
                    label = "房间免费商店";
                }
                default -> {
                    value = !room.codeJoin();
                    room.setCodeJoin(value);
                    label = "邀请码加入";
                }
            }
            holder.confirmClose = false;
            broadcast(room, "<gray>房主已将 <white>%label%</white> 设置为 "
                            + (value ? "<green>开启</green>" : "<red>关闭</red>"),
                    "label", label);
            open(player);
            return;
        }

        if (slot == SLOT_CLOSE_ROOM) {
            if (!canManage(player, room)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>只有房主或管理员可以关闭房间。</red>");
                return;
            }
            if (!holder.confirmClose) {
                holder.confirmClose = true;
                holder.inventory.setItem(SLOT_CLOSE_ROOM, closeRoomItem(true));
                return;
            }
            player.closeInventory();
            plugin.privateRooms().close(room, "房主关闭");
        }
    }

    private boolean canManage(Player player, PrivateRoomService.Room room) {
        return room.owner().equals(player.getUniqueId())
                || player.hasPermission("litebrawl.private-room.admin");
    }

    private void broadcast(PrivateRoomService.Room room, String message, String... placeholders) {
        plugin.roomMessages().broadcastRoom(room, message, placeholders);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
