package com.litebrawl.settings;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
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

/** 通用设置界面：记分板 / Tab / 战斗提示。 */
public final class SettingsGui implements Listener {

    private static final int SIZE = 27;
    private static final int SLOT_SIDEBAR = 11;
    private static final int SLOT_TAB = 13;
    private static final int SLOT_COMBAT = 15;

    private final LiteBrawlPlugin plugin;

    public SettingsGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini(plugin.messages().text(player, "gui.settings.title")));
        holder.inventory = inventory;

        PlayerSettingsService s = plugin.playerSettings();
        inventory.setItem(SLOT_SIDEBAR, toggle(player, Material.PAPER, "gui.settings.item.sidebar",
                s.sidebar(player)));
        inventory.setItem(SLOT_TAB, toggle(player, Material.PAPER, "gui.settings.item.tab", s.tab(player)));
        inventory.setItem(SLOT_COMBAT, toggle(player, Material.PAPER, "gui.settings.item.combat",
                s.combatNotify(player)));

        player.openInventory(inventory);
    }

    private ItemStack toggle(Player viewer, Material material, String labelKey, boolean on) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String label = plugin.messages().text(viewer, labelKey);
            meta.displayName(Msg.mini((on ? "<green>" : "<gray>") + label));
            meta.lore(List.of(
                    Msg.mini(plugin.messages().text(viewer,
                            on ? "gui.settings.state.on" : "gui.settings.state.off")),
                    Msg.mini(plugin.messages().text(viewer, "gui.settings.hint"))
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }
        PlayerSettingsService s = plugin.playerSettings();
        switch (event.getRawSlot()) {
            case SLOT_SIDEBAR -> {
                boolean on = s.toggle(player, PlayerSettingsService.KEY_SIDEBAR, true);
                if (on) {
                    plugin.sidebar().update(player);
                } else {
                    plugin.sidebar().remove(player);
                }
                plugin.messages().send(player,
                        on ? "gui.settings.msg.sidebar-on" : "gui.settings.msg.sidebar-off");
            }
            case SLOT_TAB -> {
                boolean on = s.toggle(player, PlayerSettingsService.KEY_TAB, true);
                if (on) {
                    plugin.tab().refresh(player);
                } else {
                    player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
                }
                plugin.messages().send(player,
                        on ? "gui.settings.msg.tab-on" : "gui.settings.msg.tab-off");
            }
            case SLOT_COMBAT -> {
                boolean on = s.toggle(player, PlayerSettingsService.KEY_COMBAT_NOTIFY, true);
                plugin.messages().send(player,
                        on ? "gui.settings.msg.combat-on" : "gui.settings.msg.combat-off");
            }
            default -> {
                return;
            }
        }
        open(player);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
