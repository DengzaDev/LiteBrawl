package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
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

import java.util.List;

/** 结算面板的箱子呈现（{@code settlement.mode: GUI} 时才用）。 */
public final class SettlementGui implements Listener {

    /** 用独立 holder 认领自己的界面，避免误取消别人的箱子点击。 */
    static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final int PAPER_SLOT = 13;
    private static final int CLOSE_SLOT = 22;

    private final LiteBrawlPlugin plugin;

    public SettlementGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player, String title, List<String> lines) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, 27, Msg.mini(title));
        holder.inventory = inventory;

        ItemStack paper = new ItemStack(Material.PAPER);
        ItemMeta paperMeta = paper.getItemMeta();
        if (paperMeta != null) {
            paperMeta.displayName(Msg.mini(plugin.messages().text(player, "settlement.gui.data-item")));
            paperMeta.lore(lines.stream().map(Msg::mini).toList());
            paper.setItemMeta(paperMeta);
        }
        inventory.setItem(PAPER_SLOT, paper);

        ItemStack close = new ItemStack(Material.BARRIER);
        ItemMeta closeMeta = close.getItemMeta();
        if (closeMeta != null) {
            closeMeta.displayName(Msg.mini(plugin.messages().text(player, "settlement.gui.close")));
            close.setItemMeta(closeMeta);
        }
        inventory.setItem(CLOSE_SLOT, close);

        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getRawSlot() == CLOSE_SLOT && event.getWhoClicked() instanceof Player player) {
            player.closeInventory();
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
