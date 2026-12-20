package com.litebrawl.shop;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.config.ConfigMerger;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 独立的特效/外观商店。
 *
 * <p>商品数据只读 cosmetics-shop.yml，外观效果定义只读 cosmetics.yml；
 * 普通物品商店不再加载外观商品，避免每次打开时重复解析整套商店数据。</p>
 */
public final class CosmeticShopService implements Listener {

    private final LiteBrawlPlugin plugin;
    private final File file;
    private final NamespacedKey actionKey;
    private YamlConfiguration config;
    private final Map<String, ShopItem> byKey = new LinkedHashMap<>();
    private final Map<Integer, Map<Integer, ShopItem>> byPage = new LinkedHashMap<>();
    private int rows = 4;
    private int totalPages = 1;

    public CosmeticShopService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "cosmetics-shop.yml");
        this.actionKey = new NamespacedKey(plugin, "cosmetic_shop_action");
    }

    public void load() {
        byKey.clear();
        byPage.clear();
        ensureConfig();
        ConfigurationSection section = config.getConfigurationSection("cosmetics-shop.items");
        if (section == null) {
            rows = 4;
            totalPages = 1;
            return;
        }
        int configuredRows = Math.max(2, Math.min(6, config.getInt("cosmetics-shop.rows", 4)));
        int largestSlot = 0;
        for (String key : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(key);
            if (entry != null) {
                largestSlot = Math.max(largestSlot, entry.getInt("slot", 0));
            }
        }
        rows = Math.min(6, Math.max(configuredRows, largestSlot / 9 + 2));
        int contentSize = (rows - 1) * 9;
        int highestPage = 0;
        for (String key : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(key);
            if (entry == null) {
                continue;
            }
            String materialName = entry.getString("material", "PAPER");
            Material material = Material.matchMaterial(
                    materialName == null ? "PAPER" : materialName.toUpperCase(Locale.ROOT));
            if (material == null || material.isAir()) {
                plugin.getLogger().warning("cosmetics-shop.items." + key
                        + " 的 material 无效: " + materialName);
                continue;
            }
            if (!"cosmetic".equalsIgnoreCase(entry.getString("special", ""))) {
                plugin.getLogger().warning("cosmetics-shop.items." + key + " 必须设置 special: cosmetic");
                continue;
            }
            String cosmeticId = entry.getString("cosmetic", "");
            if (plugin.cosmetics().get(cosmeticId) == null) {
                plugin.getLogger().warning("cosmetics-shop.items." + key
                        + " 的 cosmetic 无效: " + cosmeticId);
                continue;
            }
            int page = Math.max(0, Math.min(64, entry.getInt("page", 0)));
            int slot = entry.getInt("slot", 0);
            if (slot < 0 || slot >= contentSize) {
                plugin.getLogger().warning("cosmetics-shop.items." + key + " 的 slot "
                        + slot + " 超出商品区，已跳过");
                continue;
            }
            Map<Integer, ShopItem> items =
                    byPage.computeIfAbsent(page, ignored -> new LinkedHashMap<>());
            if (items.containsKey(slot)) {
                plugin.getLogger().warning("cosmetics-shop.items." + key + " 的 page "
                        + page + " slot " + slot + " 已被占用，已跳过");
                continue;
            }
            String lookup = key.toLowerCase(Locale.ROOT);
            if (byKey.containsKey(lookup)) {
                plugin.getLogger().warning("cosmetics-shop.items." + key + " 与已有商品仅大小写不同，已跳过");
                continue;
            }
            ShopItem item = new ShopItem(key, page, slot, material,
                    entry.getInt("amount", 1),
                    entry.getLong("price", 0L),
                    entry.getString("name", key),
                    entry.getStringList("lore"),
                    null,
                    entry.getInt("duration", 200),
                    entry.getInt("amplifier", 0),
                    ShopItem.Special.COSMETIC,
                    cosmeticId);
            byKey.put(lookup, item);
            items.put(slot, item);
            highestPage = Math.max(highestPage, page);
        }
        totalPages = highestPage + 1;
    }

    public YamlConfiguration config() {
        if (config == null) {
            ensureConfig();
        }
        return config;
    }

    public boolean lobbyOnly() {
        return config().getBoolean("cosmetics-shop.lobby-only", true);
    }

    public boolean save() {
        try {
            config().save(file);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().warning("保存 cosmetics-shop.yml 失败: " + ex.getMessage());
            return false;
        }
    }

    public int totalPages() {
        return totalPages;
    }

    public int itemCount() {
        return byKey.size();
    }

    public void open(Player player) {
        open(player, 0);
    }

    public void open(Player player, int requestedPage) {
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再打开外观商店。</red>");
            return;
        }
        if (lobbyOnly() && plugin.game().isPlaying(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>战斗中不能打开特效商店，回大厅再买。</red>");
            return;
        }
        int page = Math.max(0, Math.min(totalPages - 1, requestedPage));
        String title = config().getString("cosmetics-shop.title", "<dark_gray>特效商店");
        Holder holder = new Holder(page);
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, Msg.mini(title));
        holder.inventory = inventory;

        for (Map.Entry<Integer, ShopItem> entry
                : byPage.getOrDefault(page, Map.of()).entrySet()) {
            inventory.setItem(entry.getKey(), renderItem(entry.getValue()));
            holder.items.put(entry.getKey(), entry.getValue());
        }
        renderFooter(inventory, player, page);
        player.openInventory(inventory);
        player.playSound(player.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 0.7F, 1.3F);
    }

    private void renderFooter(Inventory inventory, Player player, int page) {
        int base = (rows - 1) * 9;
        inventory.setItem(base + 4, plugin.shop().balanceItem(player));
        if (page > 0) {
            inventory.setItem(base, actionItem(Material.ARROW, "<yellow>上一页</yellow>", "prev"));
        }
        inventory.setItem(base + 1, actionItem(Material.BARRIER, "<red>关闭商店</red>", "close"));
        inventory.setItem(base + 2, actionItem(Material.CHEST,
                "<gold>我的外观</gold>", "owned"));
        inventory.setItem(base + 3, actionItem(Material.PAPER,
                "<white>第 " + (page + 1) + " / " + totalPages + " 页</white>", "page"));
        if (page + 1 < totalPages) {
            inventory.setItem(base + 8, actionItem(Material.ARROW, "<yellow>下一页</yellow>", "next"));
        }
    }

    /**
     * 外观商品即使没有配置 Lore，也必须在商店里明确显示价格。
     * 已配置 {@code %price%} 或“价格”字样的商品沿用原 Lore，避免重复。
     */
    private ItemStack renderItem(ShopItem item) {
        ItemStack stack = plugin.shop().render(item);
        if (hasConfiguredPrice(item.lore())) {
            return stack;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        List<net.kyori.adventure.text.Component> lore = meta.lore() == null
                ? new ArrayList<>() : new ArrayList<>(meta.lore());
        lore.add(Msg.mini(priceLine(item.price())));
        meta.lore(lore);
        stack.setItemMeta(meta);
        return stack;
    }

    static boolean hasConfiguredPrice(List<String> lore) {
        return lore != null && lore.stream().anyMatch(line ->
                line != null && (line.contains("%price%") || line.contains("价格")));
    }

    static String priceLine(long price) {
        return price <= 0L
                ? "<gray>价格：<green>免费</green></gray>"
                : "<gray>价格：<gold>" + price + "</gold> <gray>硬币</gray>";
    }

    private ItemStack actionItem(Material material, String name, String action) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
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
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())
                || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        ItemMeta meta = clicked == null ? null : clicked.getItemMeta();
        String action = meta == null ? null
                : meta.getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
        if (action != null) {
            switch (action) {
                case "prev" -> open(player, holder.page - 1);
                case "next" -> open(player, holder.page + 1);
                case "close" -> player.closeInventory();
                case "owned" -> plugin.cosmeticGui().open(player);
                default -> {
                }
            }
            return;
        }
        int slot = event.getRawSlot();
        ShopItem item = holder.items.get(slot);
        if (item == null) {
            return;
        }
        if (plugin.shop().purchase(player, item)) {
            open(player, holder.page);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    private void ensureConfig() {
        boolean first = !file.exists();
        if (first) {
            plugin.saveResource("cosmetics-shop.yml", false);
        }
        config = YamlConfiguration.loadConfiguration(file);
        int layoutVersion = first
                ? config.getInt("cosmetics-shop.layout-version",
                ShopLayoutMigrator.CURRENT_VERSION)
                : config.getInt("cosmetics-shop.layout-version", 0);
        boolean legacyMigrated = first && migrateLegacyCosmeticsShop();
        try (InputStream defaults = plugin.getResource("cosmetics-shop.yml")) {
            ConfigMerger.mergeMissing(file, defaults, config);
        } catch (IOException ex) {
            plugin.getLogger().warning("自动合并 cosmetics-shop.yml 失败: " + ex.getMessage());
        }
        if (layoutVersion < ShopLayoutMigrator.CURRENT_VERSION || legacyMigrated) {
            migrateLayout();
        }
    }

    private void migrateLayout() {
        try (InputStream defaults = plugin.getResource("cosmetics-shop.yml")) {
            if (ShopLayoutMigrator.migrate(
                    config, defaults, "cosmetics-shop", ShopLayoutMigrator.CURRENT_VERSION)) {
                save();
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("自动修正 cosmetics-shop.yml 排版失败: " + ex.getMessage());
        }
    }

    private boolean migrateLegacyCosmeticsShop() {
        ConfigurationSection oldItems = plugin.getConfig()
                .getConfigurationSection("shop.items");
        if (oldItems == null) {
            return false;
        }
        config.set("cosmetics-shop.lobby-only",
                plugin.getConfig().getBoolean("shop.lobby-only", true));
        for (String key : oldItems.getKeys(false)) {
            ConfigurationSection entry = oldItems.getConfigurationSection(key);
            if (entry == null
                    || !"cosmetic".equalsIgnoreCase(entry.getString("special", ""))) {
                continue;
            }
            for (String path : entry.getKeys(true)) {
                if (!entry.isConfigurationSection(path)) {
                    config.set("cosmetics-shop.items." + key + "." + path, entry.get(path));
                }
            }
        }
        save();
        return true;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private final int page;
        private final Map<Integer, ShopItem> items = new LinkedHashMap<>();

        private Holder(int page) {
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
