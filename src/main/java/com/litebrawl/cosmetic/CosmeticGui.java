package com.litebrawl.cosmetic;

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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 外观管理界面：列出已购买的外观，点击装备。 */
public final class CosmeticGui implements Listener {

    private static final int SIZE = 54;
    private static final int CONTENT_START = 9;
    private static final int CONTENT_END = 44;
    private static final int PAGE_SIZE = CONTENT_END - CONTENT_START + 1;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_CLEAR = 49;
    private static final int SLOT_NEXT = 53;
    private static final long PREVIEW_COOLDOWN_MS = 500L;

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Long> previewAt = new ConcurrentHashMap<>();

    public CosmeticGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private final Map<Integer, Cosmetic> items = new LinkedHashMap<>();
        private final int page;
        private final int pages;

        private Holder(int page, int pages) {
            this.page = page;
            this.pages = pages;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        open(player, 0);
    }

    public void open(Player player, int requestedPage) {
        List<Cosmetic> owned = plugin.cosmetics().ownedOf(player);
        int pages = pageCount(owned.size());
        int page = Math.max(0, Math.min(pages - 1, requestedPage));
        Holder holder = new Holder(page, pages);
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Msg.mini("<dark_gray>我的外观"));
        holder.inventory = inventory;

        int from = page * PAGE_SIZE;
        int to = Math.min(owned.size(), from + PAGE_SIZE);
        int slot = CONTENT_START;
        for (int i = from; i < to; i++) {
            Cosmetic cosmetic = owned.get(i);
            ItemStack stack = new ItemStack(Material.PAPER);
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                boolean equipped = cosmetic.id().equals(
                        plugin.profiles().get(player).equippedCosmetic(cosmetic.type().name()));
                meta.displayName(Msg.mini(cosmetic.name()));
                meta.lore(List.of(
                        Msg.mini("<gray>类型：</gray><white>" + cosmetic.type().label() + "</white>"),
                        Msg.mini(equipped ? "<green>已装备</green>" : "<yellow>左键装备</yellow>"),
                        Msg.mini("<gray>右键预览</gray>")
                ));
                stack.setItemMeta(meta);
            }
            inventory.setItem(slot++, stack);
            holder.items.put(slot - 1, cosmetic);
        }

        if (pages > 1) {
            inventory.setItem(4, pageItem("<white>第 " + (page + 1) + " / " + pages + " 页</white>"));
            if (page > 0) {
                inventory.setItem(SLOT_PREV, pageItem("<yellow>上一页</yellow>"));
            }
            if (page + 1 < pages) {
                inventory.setItem(SLOT_NEXT, pageItem("<yellow>下一页</yellow>"));
            }
        }

        ItemStack clear = new ItemStack(Material.BARRIER);
        ItemMeta clearMeta = clear.getItemMeta();
        if (clearMeta != null) {
            clearMeta.displayName(Msg.mini("<red>全部卸下</red>"));
            clear.setItemMeta(clearMeta);
        }
        inventory.setItem(SLOT_CLEAR, clear);

        if (owned.isEmpty()) {
            ItemStack empty = new ItemStack(Material.CHEST);
            ItemMeta meta = empty.getItemMeta();
            if (meta != null) {
                meta.displayName(Msg.mini("<gray>还没有外观</gray>"));
                meta.lore(List.of(Msg.mini("<gray>去 <white>/shop</white> 买吧</gray>")));
                empty.setItemMeta(meta);
            }
            inventory.setItem(13, empty);
        }

        player.openInventory(inventory);
    }

    static int pageCount(int owned) {
        return Math.max(1, (Math.max(0, owned) + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private ItemStack pageItem(String name) {
        ItemStack stack = new ItemStack(Material.ARROW);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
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
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == SLOT_PREV && holder.page > 0) {
            open(player, holder.page - 1);
            return;
        }
        if (slot == SLOT_NEXT && holder.page + 1 < holder.pages) {
            open(player, holder.page + 1);
            return;
        }
        if (slot == SLOT_CLEAR) {
            for (CosmeticType type : CosmeticType.values()) {
                plugin.cosmetics().unequip(player, type);
            }
            Msg.info(player, plugin.settings().prefix(), "<gray>已卸下全部外观。</gray>");
            player.closeInventory();
            return;
        }
        Cosmetic cosmetic = holder.items.get(slot);
        if (cosmetic == null) {
            return;
        }
        if (event.isRightClick()) {
            long now = System.currentTimeMillis();
            Long previous = previewAt.put(player.getUniqueId(), now);
            if (previous != null && now - previous < PREVIEW_COOLDOWN_MS) {
                return;
            }
            plugin.cosmetics().preview(player, cosmetic);
            return;
        }
        String error = plugin.cosmetics().equip(player, cosmetic.id());
        if (error != null) {
            Msg.info(player, plugin.settings().prefix(), "<red>%error%</red>", "error", error);
        } else {
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已装备</green> <white>%name%</white>",
                    "name", Msg.plain(Msg.mini(cosmetic.name())));
        }
        open(player, holder.page);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        previewAt.remove(event.getPlayer().getUniqueId());
    }

    static Component emptyLine() {
        return Component.empty();
    }
}
