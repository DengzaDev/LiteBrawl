package com.litebrawl.duel;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.room.PrivateRoomService;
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

/** 当前进行中的约战列表与一键观战界面。 */
public final class DuelSpectateGui implements Listener {

    private static final int SIZE = 54;
    private static final List<Integer> ITEM_SLOTS = List.of(
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34);

    private static final class Holder implements InventoryHolder {
        private final Map<Integer, String> rooms = new LinkedHashMap<>();
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final LiteBrawlPlugin plugin;

    public DuelSpectateGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录。</red>");
            return;
        }
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini("<dark_gray>正在进行的约战</dark_gray>"));
        holder.inventory = inventory;
        decorate(inventory);
        List<PrivateRoomService.Room> rooms = plugin.privateRooms().activeDuels();
        if (rooms.isEmpty()) {
            inventory.setItem(22, item(Material.GRAY_DYE, "<gray>当前没有进行中的约战</gray>",
                    "<dark_gray>可以先用 /duel queue 加入快速匹配</dark_gray>"));
        } else {
            for (int index = 0; index < Math.min(rooms.size(), ITEM_SLOTS.size()); index++) {
                PrivateRoomService.Room room = rooms.get(index);
                int slot = ITEM_SLOTS.get(index);
                inventory.setItem(slot, roomItem(room));
                holder.rooms.put(slot, room.id());
            }
        }
        inventory.setItem(49, item(Material.BARRIER, "<gray>关闭</gray>"));
        player.openInventory(inventory);
    }

    private ItemStack roomItem(PrivateRoomService.Room room) {
        List<String> names = new ArrayList<>();
        for (UUID id : room.members()) {
            Player player = Bukkit.getPlayer(id);
            names.add(player == null ? id.toString().substring(0, 8) : player.getName());
        }
        String title = names.isEmpty() ? room.ownerName()
                : String.join(" <dark_gray>vs</dark_gray> ", names);
        return item(Material.IRON_SWORD,
                "<gold>" + title + "</gold>",
                "<gray>模式：<white>" + (room.casualDuel() ? "休闲" : "排位") + "</white></gray>",
                "<gray>进行中：<green>" + room.aliveCount() + "</green> 人存活</gray>",
                "<gray>来源地图：<white>" + room.sourceMapId() + "</white></gray>",
                "<yellow>点击进入观战</yellow>");
    }

    private ItemStack item(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(java.util.Arrays.stream(lore).map(Msg::mini).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void decorate(Inventory inventory) {
        ItemStack filler = item(Material.BLACK_STAINED_GLASS_PANE, "");
        for (int i = 0; i < SIZE; i++) {
            inventory.setItem(i, filler.clone());
        }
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
        if (event.getRawSlot() == 49) {
            player.closeInventory();
            return;
        }
        String roomId = holder.rooms.get(event.getRawSlot());
        if (roomId == null) {
            return;
        }
        PrivateRoomService.Room room = plugin.privateRooms().activeDuels().stream()
                .filter(candidate -> candidate.id().equals(roomId))
                .findFirst().orElse(null);
        if (room == null || !plugin.privateRooms().watchDuel(player, room)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>这场约战已经结束，或你当前无法观战。</red>");
            open(player);
            return;
        }
        player.closeInventory();
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
