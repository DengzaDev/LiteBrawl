package com.litebrawl.extensions.fullbag;

import com.litebrawl.Settings;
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
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Arrays;
import java.util.List;

/**
 * 扩展自己的完整背包 GUI。
 *
 * <p>上三行对应主背包槽位 9-35，第四行对应快捷栏槽位 0-8。
 * 点击第一件物品选中，再点击目标格即可移动；目标格有物品时自动交换。</p>
 */
public final class FullBagEditorGui implements Listener {

    private static final int SIZE = 54;
    private static final int INVENTORY_SLOTS = 36;
    private static final int SLOT_INFO = 40;
    private static final int SLOT_RESTORE = 45;
    private static final int SLOT_SAVE = 49;
    private static final int SLOT_CANCEL = 53;

    private final FullInventoryRespawnExtension extension;

    FullBagEditorGui(FullInventoryRespawnExtension extension) {
        this.extension = extension;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private FullBagLayout layout;
        private String selected;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        Holder holder = new Holder();
        holder.layout = extension.layout().editorLayout(player);
        Inventory inventory = Bukkit.createInventory(
                holder, SIZE, Msg.mini("<dark_gray>编辑完整背包"));
        holder.inventory = inventory;
        render(holder);
        player.openInventory(inventory);
    }

    private void render(Holder holder) {
        Inventory inventory = holder.inventory;
        inventory.clear();

        for (int displaySlot = 0; displaySlot < INVENTORY_SLOTS; displaySlot++) {
            int storageSlot = storageSlot(displaySlot);
            String key = holder.layout.keyAt(storageSlot);
            inventory.setItem(displaySlot, key == null
                    ? emptySlot()
                    : previewItem(key, storageSlot, key.equals(holder.selected)));
        }

        ItemStack filler = simple(Material.BLACK_STAINED_GLASS_PANE, " ");
        for (int slot = INVENTORY_SLOTS; slot < SIZE; slot++) {
            inventory.setItem(slot, filler);
        }
        inventory.setItem(SLOT_INFO, simple(Material.PAPER, "<gold>完整背包编辑</gold>",
                "<gray>上三行是主背包，第四行是快捷栏。</gray>",
                "<gray>已选自动购买商品也可以在这里调整位置。</gray>",
                "<gray>先点一件物品，再点目标格进行移动或交换。</gray>",
                "<yellow>点击保存后，下一局生效。</yellow>"));
        inventory.setItem(SLOT_RESTORE, simple(Material.GRAY_DYE, "<yellow>恢复默认位置</yellow>",
                "<gray>基础装备使用主插件当前槽位，自动购买商品依次填入空格。</gray>"));
        inventory.setItem(SLOT_SAVE, simple(Material.LIME_DYE, "<green>保存布局</green>",
                "<gray>保存后下一局按这个完整背包位置发装备。</gray>"));
        inventory.setItem(SLOT_CANCEL, simple(Material.RED_DYE, "<red>取消</red>",
                "<gray>不保存本次修改。</gray>"));
    }

    private ItemStack previewItem(String key, int storageSlot, boolean selected) {
        if (key.startsWith(FullBagService.BUY_PREFIX)) {
            return autoBuyPreview(key, storageSlot, selected);
        }
        Settings settings = extension.plugin().settings();
        Material material = switch (key) {
            case "sword" -> fallback(settings.kitSword(), Material.IRON_SWORD);
            case "bow" -> fallback(settings.kitBow(), Material.BOW);
            case "arrows" -> Material.ARROW;
            case "food" -> fallback(settings.kitFood(), Material.COOKED_BEEF);
            default -> Material.PAPER;
        };
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini((selected ? "<green>" : "<white>")
                    + label(key) + (selected ? "（已选中）</green>" : "</white>")));
            meta.lore(List.of(
                    Msg.mini("<gray>背包槽位 <white>" + storageSlot + "</white>（0-35）</gray>"),
                    Msg.mini(selected
                            ? "<green>点击目标格移动或交换</green>"
                            : "<yellow>点击选中</yellow>")
            ));
            if (selected) {
                meta.setEnchantmentGlintOverride(true);
                meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack autoBuyPreview(String key, int storageSlot, boolean selected) {
        String buyKey = key.substring(FullBagService.BUY_PREFIX.length());
        var item = extension.autoBuy().itemByKey(buyKey);
        if (item == null) {
            return simple(Material.BARRIER, "<red>自动购买商品已失效</red>",
                    "<gray>" + buyKey + "</gray>");
        }
        ItemStack stack = new ItemStack(item.material(), item.amount());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(item.name()));
            List<net.kyori.adventure.text.Component> lore = new java.util.ArrayList<>();
            for (String line : item.lore()) {
                lore.add(Msg.mini(Msg.replace(line, "price", String.valueOf(item.price()))));
            }
            if (!lore.isEmpty()) {
                lore.add(net.kyori.adventure.text.Component.empty());
            }
            lore.add(Msg.mini("<gold>自动购买商品</gold> <dark_gray>·</dark_gray> "
                    + "<gray>背包槽位 <white>" + storageSlot + "</white>（0-35）</gray>"));
            lore.add(Msg.mini(selected
                    ? "<green>点击目标格移动或交换</green>"
                    : "<yellow>点击选中</yellow>"));
            meta.lore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            if (selected) {
                meta.setEnchantmentGlintOverride(true);
                meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private String label(String key) {
        return switch (key) {
            case "sword" -> "剑";
            case "bow" -> "弓";
            case "arrows" -> "箭";
            case "food" -> "食物";
            default -> key;
        };
    }

    private Material fallback(Material material, Material fallback) {
        return material == null || material.isAir() ? fallback : material;
    }

    private ItemStack emptySlot() {
        return simple(Material.GRAY_STAINED_GLASS_PANE, "<dark_gray>空格</dark_gray>");
    }

    private ItemStack simple(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(Arrays.stream(lore).map(Msg::mini).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** GUI 的前三行显示主背包，第四行显示快捷栏。 */
    private int storageSlot(int displaySlot) {
        return displaySlot < 27 ? displaySlot + 9 : displaySlot - 27;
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
        handleEditorClick(event, holder, player);
    }

    private void handleEditorClick(InventoryClickEvent event, Holder holder, Player player) {
        int slot = event.getRawSlot();
        if (slot >= 0 && slot < INVENTORY_SLOTS) {
            int storageSlot = storageSlot(slot);
            String atTarget = holder.layout.keyAt(storageSlot);
            if (holder.selected == null) {
                if (atTarget == null) {
                    return;
                }
                holder.selected = atTarget;
            } else {
                holder.layout.moveOrSwap(holder.selected, storageSlot);
                holder.selected = null;
            }
            render(holder);
            return;
        }

        if (slot == SLOT_RESTORE) {
            holder.layout = extension.layout().defaultEditorLayout(player);
            holder.selected = null;
            render(holder);
        } else if (slot == SLOT_SAVE) {
            extension.layout().save(player, holder.layout);
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<green>完整背包与自动购买位置已保存</green> <gray>(下一局生效)</gray>");
            player.closeInventory();
        } else if (slot == SLOT_CANCEL) {
            player.closeInventory();
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
