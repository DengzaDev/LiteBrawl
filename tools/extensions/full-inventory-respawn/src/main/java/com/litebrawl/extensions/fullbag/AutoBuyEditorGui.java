package com.litebrawl.extensions.fullbag;

import com.litebrawl.shop.ShopItem;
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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 玩家自己的重生自动购买方案：启用开关、勾选商品、保存或恢复默认。 */
public final class AutoBuyEditorGui implements Listener {

    private static final int SIZE = 54;
    private static final int CONTENT_SLOTS = 45;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_TOGGLE = 46;
    private static final int SLOT_DEFAULTS = 47;
    private static final int SLOT_CLEAR = 48;
    private static final int SLOT_INFO = 49;
    private static final int SLOT_SAVE = 50;
    private static final int SLOT_CANCEL = 51;
    private static final int SLOT_TIMING = 52;
    private static final int SLOT_NEXT = 53;

    private final FullInventoryRespawnExtension extension;

    AutoBuyEditorGui(FullInventoryRespawnExtension extension) {
        this.extension = extension;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private List<ShopItem> catalog;
        private Set<String> selected;
        private boolean enabled;
        private AutoBuyService.Timing timing;
        private int page;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        Holder holder = new Holder();
        holder.catalog = extension.plugin().shop().items().values().stream()
                .filter(item -> item.special() != ShopItem.Special.WEAPON_RENAME)
                .sorted(Comparator.comparingInt(ShopItem::page)
                        .thenComparingInt(ShopItem::slot))
                .toList();
        holder.selected = new LinkedHashSet<>(extension.autoBuy().selectedKeys(player));
        holder.enabled = extension.autoBuy().playerEnabled(player);
        holder.timing = extension.autoBuy().timing(player);
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini("<dark_gray>重生自动购买"));
        holder.inventory = inventory;
        render(holder);
        player.openInventory(inventory);
    }

    private void render(Holder holder) {
        Inventory inventory = holder.inventory;
        inventory.clear();

        ItemStack filler = simple(Material.BLACK_STAINED_GLASS_PANE, " ");
        for (int slot = CONTENT_SLOTS; slot < SIZE; slot++) {
            inventory.setItem(slot, filler);
        }

        int start = holder.page * CONTENT_SLOTS;
        for (int slot = 0; slot < CONTENT_SLOTS; slot++) {
            int index = start + slot;
            if (index >= holder.catalog.size()) {
                break;
            }
            ShopItem item = holder.catalog.get(index);
            inventory.setItem(slot, productItem(item, holder.selected.contains(item.key())));
        }
        if (holder.catalog.isEmpty()) {
            inventory.setItem(22, simple(Material.PAPER, "<yellow>商店里没有可选商品</yellow>",
                    "<gray>请管理员先配置 shop.yml。</gray>"));
        }

        int pages = Math.max(1, (holder.catalog.size() + CONTENT_SLOTS - 1) / CONTENT_SLOTS);
        if (holder.page > 0) {
            inventory.setItem(SLOT_PREV, simple(Material.ARROW, "<yellow>上一页</yellow>"));
        }
        if (holder.page + 1 < pages) {
            inventory.setItem(SLOT_NEXT, simple(Material.ARROW, "<yellow>下一页</yellow>"));
        }

        inventory.setItem(SLOT_TOGGLE, simple(
                holder.enabled ? Material.LIME_DYE : Material.GRAY_DYE,
                holder.enabled ? "<green>已启用个人自动购买</green>" : "<red>已停用个人自动购买</red>",
                "<gray>点击切换</gray>"));
        inventory.setItem(SLOT_TIMING, simple(Material.CLOCK,
                "<aqua>购买时机：<white>" + holder.timing.label() + "</white></aqua>",
                holder.timing == AutoBuyService.Timing.AFTER_DEATH
                        ? "<gray>每次死亡重生后购买</gray>"
                        : "<gray>每次点击开始进入战场前购买</gray>",
                "<yellow>点击切换为：" + holder.timing.next().label() + "</yellow>"));
        inventory.setItem(SLOT_DEFAULTS, simple(Material.CHEST, "<yellow>载入管理员默认商品</yellow>",
                "<gray>将当前选择替换为扩展配置的默认列表。</gray>"));
        inventory.setItem(SLOT_CLEAR, simple(Material.BARRIER, "<red>清空已选商品</red>"));
        inventory.setItem(SLOT_INFO, simple(Material.PAPER,
                "<gold>保存后按所选时机自动购买</gold>",
                "<gray>当前已选 <white>" + holder.selected.size() + "</white> 件</gray>",
                "<gray>购买时机：<white>" + holder.timing.label() + "</white></gray>",
                "<gray>第 <white>" + (holder.page + 1) + " / " + pages + "</white> 页</gray>",
                "<gray>管理员总开关："
                        + (extension.autoBuy().masterEnabled()
                        ? "<green>已开启</green>" : "<red>未开启</red>") + "</gray>"));
        inventory.setItem(SLOT_SAVE, simple(Material.LIME_DYE, "<green>保存个人方案</green>",
                "<gray>只影响你自己的重生购买。</gray>"));
        inventory.setItem(SLOT_CANCEL, simple(Material.RED_DYE, "<red>取消</red>",
                "<gray>不保存本次修改。</gray>"));
    }

    private ItemStack productItem(ShopItem item, boolean selected) {
        ItemStack stack = new ItemStack(item.material(), item.amount());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(item.name()));
            List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
            for (String line : item.lore()) {
                lore.add(Msg.mini(Msg.replace(line, "price", String.valueOf(item.price()))));
            }
            if (!lore.isEmpty()) {
                lore.add(net.kyori.adventure.text.Component.empty());
            }
            lore.add(Msg.mini("<gold>价格：" + item.price() + " 硬币</gold>"));
            lore.add(Msg.mini(selected
                    ? "<green>✔ 已选择</green> <gray>点击取消</gray>"
                    : "<gray>点击选择</gray>"));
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

    private ItemStack simple(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(java.util.Arrays.stream(lore).map(Msg::mini).toList());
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

        int slot = event.getRawSlot();
        if (slot >= 0 && slot < CONTENT_SLOTS) {
            int index = holder.page * CONTENT_SLOTS + slot;
            if (index >= holder.catalog.size()) {
                return;
            }
            String key = holder.catalog.get(index).key();
            if (!holder.selected.remove(key)) {
                holder.selected.add(key);
            }
            render(holder);
            return;
        }

        switch (slot) {
            case SLOT_PREV -> {
                if (holder.page > 0) {
                    holder.page--;
                    render(holder);
                }
            }
            case SLOT_NEXT -> {
                int pages = Math.max(1,
                        (holder.catalog.size() + CONTENT_SLOTS - 1) / CONTENT_SLOTS);
                if (holder.page + 1 < pages) {
                    holder.page++;
                    render(holder);
                }
            }
            case SLOT_TOGGLE -> {
                holder.enabled = !holder.enabled;
                render(holder);
            }
            case SLOT_TIMING -> {
                holder.timing = holder.timing.next();
                render(holder);
            }
            case SLOT_DEFAULTS -> {
                holder.selected = new LinkedHashSet<>(
                        extension.autoBuy().defaultKeys());
                render(holder);
            }
            case SLOT_CLEAR -> {
                holder.selected.clear();
                render(holder);
            }
            case SLOT_SAVE -> {
                extension.autoBuy().savePlayerSettings(
                        player, holder.enabled, holder.selected, holder.timing);
                player.closeInventory();
                Msg.info(player, extension.plugin().settings().prefix(),
                        "<green>个人自动购买方案已保存</green> <gray>(%timing% · %count% 件)</gray>",
                        "timing", holder.timing.label(),
                        "count", String.valueOf(holder.selected.size()));
                if (!extension.autoBuy().masterEnabled()) {
                    Msg.info(player, extension.plugin().settings().prefix(),
                            "<yellow>管理员尚未开启自动购买总开关，方案暂不会执行。</yellow>");
                }
            }
            case SLOT_CANCEL -> player.closeInventory();
            default -> {
                // 信息展示按钮不执行操作
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }
}
