package com.litebrawl.cosmetic;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.util.Msg;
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
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 分类外观管理界面：按类别查看、装备和右键预览外观。 */
public final class CosmeticGui implements Listener {

    private static final int SIZE = 54;
    private static final int CONTENT_START = 9;
    private static final int CONTENT_END = 44;
    private static final int PAGE_SIZE = CONTENT_END - CONTENT_START + 1;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_BACK = 47;
    private static final int SLOT_SHOP = 48;
    private static final int SLOT_CLEAR = 49;
    private static final int SLOT_NEXT = 53;
    private static final int SLOT_CLOSE = 50;
    private static final long PREVIEW_COOLDOWN_MS = 500L;

    private static final int[] CATEGORY_SLOTS = {
            10, 11, 12, 13, 14,
            19, 20, 21, 22, 23
    };

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Long> previewAt = new ConcurrentHashMap<>();

    public CosmeticGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    private enum Mode {
        MENU,
        CATEGORY
    }

    private static final class Holder implements InventoryHolder {
        private final Mode mode;
        private final CosmeticType category;
        private final int page;
        private final int pages;
        private Inventory inventory;
        private final Map<Integer, Cosmetic> items = new LinkedHashMap<>();
        private final Map<Integer, CosmeticType> categories = new LinkedHashMap<>();

        private Holder(Mode mode, CosmeticType category, int page, int pages) {
            this.mode = mode;
            this.category = category;
            this.page = page;
            this.pages = pages;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再管理外观。</red>");
            return;
        }
        openMenu(player);
    }

    public void openMenu(Player player) {
        Holder holder = new Holder(Mode.MENU, null, 0, 1);
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini("<dark_gray>外观管理 · 分类</dark_gray>"));
        holder.inventory = inventory;

        List<Cosmetic> all = plugin.cosmetics().all();
        Set<String> ownedIds = plugin.cosmetics().ownedIds(player);
        for (int i = 0; i < CATEGORY_SLOTS.length && i < CosmeticType.values().length; i++) {
            int slot = CATEGORY_SLOTS[i];
            CosmeticType type = CosmeticType.values()[i];
            inventory.setItem(slot, categoryItem(player, type, all, ownedIds));
            holder.categories.put(slot, type);
        }

        inventory.setItem(4, actionItem(Material.NETHER_STAR,
                "<gold>外观管理</gold>",
                "<gray>已按类别整理，不再在一堆纸张和箭里找</gray>",
                "<yellow>点击分类查看、装备和预览</yellow>"));
        inventory.setItem(SLOT_SHOP, actionItem(Material.CHEST,
                "<gold>前往外观商店</gold>",
                "<gray>购买新的播报、特效、称号和轨迹</gray>"));
        inventory.setItem(SLOT_CLEAR, clearItem());
        inventory.setItem(SLOT_CLOSE, actionItem(Material.BARRIER,
                "<gray>关闭界面</gray>"));
        player.openInventory(inventory);
    }

    public void openCategory(Player player, CosmeticType type, int requestedPage) {
        List<Cosmetic> items = plugin.cosmetics().all().stream()
                .filter(cosmetic -> cosmetic.type() == type)
                .toList();
        int pages = pageCount(items.size());
        int page = Math.max(0, Math.min(pages - 1, requestedPage));
        Holder holder = new Holder(Mode.CATEGORY, type, page, pages);
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini("<dark_gray>外观管理 · " + type.label() + "</dark_gray>"));
        holder.inventory = inventory;

        int from = page * PAGE_SIZE;
        int to = Math.min(items.size(), from + PAGE_SIZE);
        Set<String> ownedIds = plugin.cosmetics().ownedIds(player);
        Cosmetic equipped = plugin.cosmetics().equipped(player, type);
        String equippedId = equipped == null ? "" : equipped.id();
        for (int i = from, slot = CONTENT_START; i < to; i++, slot++) {
            Cosmetic cosmetic = items.get(i);
            inventory.setItem(slot, cosmeticItem(cosmetic,
                    ownedIds.contains(cosmetic.id()),
                    cosmetic.id().equals(equippedId)));
            holder.items.put(slot, cosmetic);
        }
        if (items.isEmpty()) {
            inventory.setItem(13, actionItem(Material.CHEST,
                    "<gray>这个分类暂无外观</gray>",
                    "<gray>去外观商店添加新的商品吧</gray>"));
        }

        inventory.setItem(4, actionItem(Material.PAPER,
                "<white>" + type.label() + "</white> <dark_gray>·</dark_gray> <yellow>" + items.size() + "</yellow> 个",
                pages > 1 ? "<gray>第 " + (page + 1) + " / " + pages + " 页</gray>" : "<gray>单页显示</gray>"));
        if (pages > 1 && page > 0) {
            inventory.setItem(SLOT_PREV, pageItem("<yellow>上一页</yellow>"));
        }
        if (pages > 1 && page + 1 < pages) {
            inventory.setItem(SLOT_NEXT, pageItem("<yellow>下一页</yellow>"));
        }
        inventory.setItem(SLOT_BACK, actionItem(Material.ARROW,
                "<yellow>返回分类</yellow>", "<gray>回到外观分类总览</gray>"));
        inventory.setItem(SLOT_SHOP, actionItem(Material.CHEST,
                "<gold>前往外观商店</gold>", "<gray>购买更多外观</gray>"));
        inventory.setItem(SLOT_CLEAR, clearItem());
        inventory.setItem(SLOT_CLOSE, actionItem(Material.BARRIER,
                "<gray>关闭界面</gray>"));
        player.openInventory(inventory);
    }

    private ItemStack categoryItem(Player player, CosmeticType type, List<Cosmetic> all,
                                   Set<String> ownedIds) {
        long owned = all.stream().filter(cosmetic -> cosmetic.type() == type)
                .filter(cosmetic -> ownedIds.contains(cosmetic.id()))
                .count();
        long total = all.stream().filter(cosmetic -> cosmetic.type() == type).count();
        Cosmetic equipped = plugin.cosmetics().equipped(player, type);
        List<String> lore = new ArrayList<>();
        lore.add("<gray>已拥有：<white>" + owned + " / " + total + "</white></gray>");
        lore.add(equipped == null
                ? "<dark_gray>当前：未装备</dark_gray>"
                : "<gray>当前：</gray><white>" + equipped.name() + "</white>");
        lore.add("<yellow>点击进入这个分类</yellow>");
        lore.add("<gray>进入后右键可预览外观和音效</gray>");
        return simpleItem(categoryMaterial(type), "<gold>" + type.label() + "</gold>", lore);
    }

    private ItemStack cosmeticItem(Cosmetic cosmetic, boolean owned, boolean equipped) {
        List<String> lore = new ArrayList<>();
        lore.add("<gray>分类：<white>" + cosmetic.type().label() + "</white></gray>");
        lore.add(equipped ? "<green>当前已装备</green>"
                : owned ? "<yellow>已拥有</yellow>" : "<red>尚未拥有</red>");
        if (cosmetic.particle() != null) {
            lore.add("<gray>粒子：<white>" + cosmetic.particle().name() + "</white></gray>");
        }
        if (cosmetic.sound() != null) {
            lore.add("<gray>音效：<white>" + cosmetic.sound().name() + "</white></gray>");
        }
        if (!cosmetic.payload().isBlank()) {
            lore.add("<dark_gray>内容：</dark_gray><gray>" + cosmetic.payload() + "</gray>");
        }
        lore.add(owned ? "<yellow>左键装备</yellow>" : "<red>左键查看购买提示</red>");
        lore.add("<gray>右键预览外观和音效</gray>");
        ItemStack stack = simpleItem(categoryMaterial(cosmetic.type()),
                (equipped ? "<green>" : owned ? "<white>" : "<gray>")
                        + cosmetic.name()
                        + (equipped ? "</green>" : owned ? "</white>" : "</gray>"),
                lore);
        if (equipped && stack.getItemMeta() != null) {
            ItemMeta meta = stack.getItemMeta();
            meta.setEnchantmentGlintOverride(true);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private Material categoryMaterial(CosmeticType type) {
        return switch (type) {
            case KILL_MESSAGE -> Material.NAME_TAG;
            case DEATH_MESSAGE -> Material.SKELETON_SKULL;
            case KILL_EFFECT -> Material.NETHER_STAR;
            case HIT_EFFECT -> Material.DIAMOND_SWORD;
            case DEATH_EFFECT -> Material.WITHER_ROSE;
            case SPAWN_EFFECT -> Material.ENDER_PEARL;
            case PROJECTILE_TRAIL -> Material.SPECTRAL_ARROW;
            case CHAT_EFFECT -> Material.WRITABLE_BOOK;
            case NAME_STYLE -> Material.NAME_TAG;
            case TITLE -> Material.GOLDEN_HELMET;
        };
    }

    private ItemStack simpleItem(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(lore.stream().map(Msg::mini).toList());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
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

    private ItemStack pageItem(String name) {
        return actionItem(Material.ARROW, name);
    }

    private ItemStack clearItem() {
        return actionItem(Material.BARRIER, "<red>全部卸下</red>",
                "<gray>卸下当前所有类别的外观</gray>");
    }

    static int pageCount(int owned) {
        return Math.max(1, (Math.max(0, owned) + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getClickedInventory() != null
                && event.getClickedInventory().equals(event.getInventory()))
                || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int slot = event.getRawSlot();
        if (holder.mode == Mode.MENU) {
            if (slot == SLOT_SHOP) {
                player.closeInventory();
                plugin.cosmeticShop().open(player);
                return;
            }
            if (slot == SLOT_CLEAR) {
                unequipAll(player);
                openMenu(player);
                return;
            }
            if (slot == SLOT_CLOSE) {
                player.closeInventory();
                return;
            }
            CosmeticType category = holder.categories.get(slot);
            if (category != null) {
                openCategory(player, category, 0);
            }
            return;
        }

        if (slot == SLOT_PREV && holder.page > 0) {
            openCategory(player, holder.category, holder.page - 1);
            return;
        }
        if (slot == SLOT_NEXT && holder.page + 1 < holder.pages) {
            openCategory(player, holder.category, holder.page + 1);
            return;
        }
        if (slot == SLOT_BACK) {
            openMenu(player);
            return;
        }
        if (slot == SLOT_SHOP) {
            player.closeInventory();
            plugin.cosmeticShop().open(player);
            return;
        }
        if (slot == SLOT_CLEAR) {
            unequipAll(player);
            openCategory(player, holder.category, holder.page);
            return;
        }
        if (slot == SLOT_CLOSE) {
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
        if (!plugin.cosmetics().owns(player, cosmetic)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>你还没有这个外观。</red> <gray>右键可先预览，点击界面底部"
                            + "“前往外观商店”购买。</gray>");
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
        openCategory(player, holder.category, holder.page);
    }

    private void unequipAll(Player player) {
        for (CosmeticType type : CosmeticType.values()) {
            plugin.cosmetics().unequip(player, type);
        }
        plugin.display().refresh(player);
        Msg.info(player, plugin.settings().prefix(), "<gray>已卸下全部外观。</gray>");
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
}
