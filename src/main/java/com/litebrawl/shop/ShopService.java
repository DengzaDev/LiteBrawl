package com.litebrawl.shop;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.api.event.LiteBrawlPurchaseEvent;
import com.litebrawl.config.ConfigMerger;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.Map;

/**
 * 硬币商店。
 *
 * <p>商品完全由 config.yml 的 shop.items 驱动：普通物品、药水（带效果）、
 * 以及特殊商品（箭袋扩容）都走同一套配置，加道具不用改代码。</p>
 */
public final class ShopService {

    private final LiteBrawlPlugin plugin;
    private final File file;
    private YamlConfiguration config;
    private final NamespacedKey priceKey;
    private final NamespacedKey pageKey;

    private final Map<String, ShopItem> byKey = new LinkedHashMap<>();
    private final Map<Integer, Map<Integer, ShopItem>> byPage = new LinkedHashMap<>();
    private final Map<String, ItemStack> templates = new LinkedHashMap<>();
    private int rows = 3;
    private int totalPages = 1;

    private static final int MAX_PENDING_ITEMS = 64;
    private static final int MAX_PENDING_CHARS = 16_000;

    public ShopService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "shop.yml");
        this.priceKey = new NamespacedKey(plugin, "shop_item");
        this.pageKey = new NamespacedKey(plugin, "shop_page");
    }

    public void load() {
        byKey.clear();
        byPage.clear();
        templates.clear();
        ensureConfig();
        ConfigurationSection section = config.getConfigurationSection("shop.items");
        if (section == null) {
            rows = Math.max(2, Math.min(6, config.getInt("shop.rows", 3)));
            totalPages = 1;
            return;
        }
        int configuredRows = Math.max(2, Math.min(6, config.getInt("shop.rows", 3)));
        int largestSlot = 0;
        for (String key : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(key);
            if (entry != null) {
                largestSlot = Math.max(largestSlot, entry.getInt("slot", 0));
            }
        }
        // 最后一行用于余额和翻页；配置行数不足时自动补足，避免低槽位商品被悄悄丢弃。
        rows = Math.min(6, Math.max(configuredRows, largestSlot / 9 + 2));
        int contentSize = (rows - 1) * 9;

        int highestPage = 0;
        for (String key : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(key);
            if (entry == null) {
                continue;
            }
            String rawMaterial = entry.getString("material", "STONE");
            Material material = Material.matchMaterial(rawMaterial == null ? "STONE" : rawMaterial.toUpperCase(Locale.ROOT));
            if (material == null || material.isAir()) {
                plugin.getLogger().warning("shop.items." + key + " 的 material 无效: " + rawMaterial);
                continue;
            }
            int page = Math.max(0, Math.min(64, entry.getInt("page", 0)));
            int slot = entry.getInt("slot", 0);
            if (slot < 0 || slot >= contentSize) {
                plugin.getLogger().warning("shop.items." + key + " 的 slot " + slot
                        + " 超出第 " + page + " 页商品区（0-" + (contentSize - 1) + "），已跳过");
                continue;
            }
            Map<Integer, ShopItem> pageItems =
                    byPage.computeIfAbsent(page, ignored -> new LinkedHashMap<>());
            if (pageItems.containsKey(slot)) {
                plugin.getLogger().warning("shop.items." + key + " 的 page " + page
                        + " slot " + slot + " 已被占用，已跳过");
                continue;
            }

            PotionEffectType effect = null;
            String effectName = entry.getString("potion-effect", null);
            if (effectName != null && !effectName.isBlank()) {
                effect = PotionEffectType.getByName(effectName.trim().toUpperCase(Locale.ROOT));
                if (effect == null) {
                    plugin.getLogger().warning("shop.items." + key + " 的 potion-effect 无效: " + effectName);
                }
            }

            ShopItem.Special special = ShopItem.Special.NONE;
            String specialName = entry.getString("special", "");
            String cosmeticId = entry.getString("cosmetic", "");
            if (specialName != null && specialName.equalsIgnoreCase("quiver")) {
                special = ShopItem.Special.QUIVER;
            } else if (specialName != null && specialName.equalsIgnoreCase("cosmetic")) {
                // 特效商品已迁移至 cosmetics-shop.yml；旧配置里的条目不再重复加载。
                continue;
            } else if (specialName != null && specialName.equalsIgnoreCase("weapon_rename")) {
                special = ShopItem.Special.WEAPON_RENAME;
            }

            ShopItem item = new ShopItem(key, page, slot, material,
                    entry.getInt("amount", 1),
                    entry.getLong("price", 0L),
                    entry.getString("name", key),
                    entry.getStringList("lore"),
                    effect,
                    entry.getInt("duration", 200),
                    entry.getInt("amplifier", 0),
                    special,
                    cosmeticId);
            byKey.put(key.toLowerCase(Locale.ROOT), item);
            pageItems.put(slot, item);
            highestPage = Math.max(highestPage, page);
        }
        totalPages = highestPage + 1;
    }

    public Map<String, ShopItem> items() {
        return byKey;
    }

    public YamlConfiguration config() {
        if (config == null) {
            ensureConfig();
        }
        return config;
    }

    public boolean lobbyOnly() {
        return config().getBoolean("shop.lobby-only", true);
    }

    public boolean save() {
        try {
            config().save(file);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().warning("保存 shop.yml 失败: " + ex.getMessage());
            return false;
        }
    }

    public void open(Player player) {
        open(player, 0);
    }

    public void open(Player player, int requestedPage) {
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再打开商店。</red>");
            return;
        }
        if (lobbyOnly() && plugin.game().isPlaying(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>战斗中不能打开商店，回大厅再买。</red>");
            return;
        }
        int page = Math.max(0, Math.min(totalPages - 1, requestedPage));
        String title = config().getString("shop.title", "<dark_gray>杂货铺");
        ShopHolder holder = new ShopHolder(page);
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, Msg.mini(title));
        holder.inventory(inventory);
        boolean privateFree = inPrivateFreeShop(player);

        for (ShopItem item : byPage.getOrDefault(page, Map.of()).values()) {
            inventory.setItem(item.slot(), render(item, privateFree));
        }
        renderFooter(inventory, player, page, privateFree);
        player.openInventory(inventory);
        player.playSound(player.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 0.6F, 1.2F);
    }

    private void renderFooter(Inventory inventory, Player player, int page, boolean privateFree) {
        int base = (rows - 1) * 9;
        inventory.setItem(base + 4, balanceItem(player, privateFree));
        if (totalPages <= 1) {
            return;
        }
        if (page > 0) {
            inventory.setItem(base, navigationItem(Material.ARROW, "<yellow>上一页</yellow>",
                    "<gray>第 " + page + " / " + totalPages + " 页</gray>", "prev"));
        }
        inventory.setItem(base + 2, navigationItem(Material.BARRIER, "<red>关闭商店</red>",
                "<gray>点击返回大厅</gray>", "close"));
        inventory.setItem(base + 3, navigationItem(Material.PAPER,
                "<white>第 " + (page + 1) + " / " + totalPages + " 页</white>",
                "<gray>用箭头切换商品页</gray>", "page"));
        if (page + 1 < totalPages) {
            inventory.setItem(base + 8, navigationItem(Material.ARROW, "<yellow>下一页</yellow>",
                    "<gray>第 " + (page + 2) + " / " + totalPages + " 页</gray>", "next"));
        }
    }

    private ItemStack navigationItem(Material material, String name, String lore, String action) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(List.of(Msg.mini(lore)));
            meta.getPersistentDataContainer().set(pageKey, PersistentDataType.STRING, action);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    ItemStack render(ShopItem item) {
        return render(item, false);
    }

    private ItemStack render(ShopItem item, boolean privateFree) {
        ItemStack cached = templates.get(item.key());
        ItemStack stack;
        if (cached != null) {
            stack = cached.clone();
        } else {
            stack = new ItemStack(item.material(), item.amount());
            ItemMeta rawMeta = stack.getItemMeta();
            if (rawMeta == null) {
                return stack;
            }
            ItemMeta meta = rawMeta;
            if (item.potionEffect() != null && rawMeta instanceof PotionMeta potionMeta) {
                potionMeta.setBasePotionType(PotionType.WATER);
                potionMeta.addCustomEffect(
                        new PotionEffect(item.potionEffect(), item.duration(), item.amplifier()), true);
                meta = potionMeta;
            }
            meta.displayName(Msg.mini(item.name()));
            List<Component> lore = new ArrayList<>();
            for (String line : item.lore()) {
                lore.add(Msg.mini(line.replace("%price%", String.valueOf(item.price()))));
            }
            meta.lore(lore);
            meta.getPersistentDataContainer().set(priceKey, PersistentDataType.STRING, item.key());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            stack.setItemMeta(meta);
            templates.put(item.key(), stack.clone());
        }
        if (privateFree) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                List<Component> lore = meta.lore() == null
                        ? new ArrayList<>() : new ArrayList<>(meta.lore());
                lore.add(Msg.mini("<aqua>私人房间免费</aqua>"));
                lore.add(Msg.mini("<gray>点击后加入本房间待发放队列</gray>"));
                meta.lore(lore);
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }

    ItemStack balanceItem(Player player) {
        return balanceItem(player, false);
    }

    private ItemStack balanceItem(Player player, boolean privateFree) {
        if (privateFree) {
            ItemStack stack = new ItemStack(Material.EMERALD);
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.displayName(Msg.mini("<aqua>私人房间免费商店</aqua>"));
                meta.lore(List.of(
                        Msg.mini("<green>不消耗硬币，也不改动公共档案</green>"),
                        Msg.mini("<gray>普通道具在下次开始时发放</gray>"),
                        Msg.mini("<gray>箭袋扩容仅在当前房间有效</gray>")
                ));
                stack.setItemMeta(meta);
            }
            return stack;
        }
        Profile profile = plugin.profiles().get(player);
        ItemStack stack = new ItemStack(Material.GOLD_NUGGET);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<gold>我的硬币</gold>"));
            meta.lore(List.of(
                    Msg.mini("<gray>余额：<gold>" + profile.getCoins() + "</gold></gray>"),
                    Msg.mini("<gray>等级：<yellow>Lv." + plugin.profiles().levelOf(profile.getExperience()) + "</yellow></gray>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void ensureConfig() {
        boolean first = !file.exists();
        if (first) {
            plugin.saveResource("shop.yml", false);
        }
        config = YamlConfiguration.loadConfiguration(file);
        int layoutVersion = first
                ? config.getInt("shop.layout-version", ShopLayoutMigrator.CURRENT_VERSION)
                : config.getInt("shop.layout-version", 0);
        boolean legacyMigrated = first && migrateLegacyShop();
        try (InputStream defaults = plugin.getResource("shop.yml")) {
            ConfigMerger.mergeMissing(file, defaults, config);
        } catch (IOException ex) {
            plugin.getLogger().warning("自动合并 shop.yml 失败: " + ex.getMessage());
        }
        if (layoutVersion < ShopLayoutMigrator.CURRENT_VERSION || legacyMigrated) {
            migrateLayout();
        }
    }

    private void migrateLayout() {
        try (InputStream defaults = plugin.getResource("shop.yml")) {
            if (ShopLayoutMigrator.migrate(
                    config, defaults, "shop", ShopLayoutMigrator.CURRENT_VERSION)) {
                save();
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("自动修正 shop.yml 排版失败: " + ex.getMessage());
        }
    }

    /** 首次升级时保留旧 config.yml 中普通商店的定制值。 */
    private boolean migrateLegacyShop() {
        ConfigurationSection legacy = plugin.getConfig().getConfigurationSection("shop");
        if (legacy == null) {
            return false;
        }
        for (String key : legacy.getKeys(false)) {
            if (!key.equals("items")) {
                config.set("shop." + key, legacy.get(key));
            }
        }
        ConfigurationSection oldItems = legacy.getConfigurationSection("items");
        if (oldItems == null) {
            return true;
        }
        for (String key : oldItems.getKeys(false)) {
            ConfigurationSection entry = oldItems.getConfigurationSection(key);
            if (entry == null || "cosmetic".equalsIgnoreCase(entry.getString("special", ""))) {
                continue;
            }
            copySection(entry, "shop.items." + key);
        }
        save();
        return true;
    }

    private void copySection(ConfigurationSection source, String target) {
        for (String key : source.getKeys(true)) {
            if (!source.isConfigurationSection(key)) {
                config.set(target + "." + key, source.get(key));
            }
        }
    }

    /** 读取待发放物品，但不立刻删除；确认发放成功后再调用 {@link #clearPending}。 */
    public List<ItemStack> pendingItems(Player player) {
        Profile profile = plugin.profiles().get(player);
        List<ItemStack> items = decodePending(profile.pendingItems());
        return items == null ? List.of() : items;
    }

    public int pendingCount(Player player) {
        List<ItemStack> items = decodePending(plugin.profiles().get(player).pendingItems());
        return items == null ? 0 : items.size();
    }

    /** 发放完成后清空待发队列；与金币扣款共用同一条 Profile。 */
    public void clearPending(Player player) {
        Profile profile = plugin.profiles().get(player);
        profile.setPendingItems("");
        plugin.profiles().saveAsync(profile);
    }

    public ShopItem itemOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        String key = meta.getPersistentDataContainer().get(priceKey, PersistentDataType.STRING);
        return key == null ? null : byKey.get(key.toLowerCase(Locale.ROOT));
    }

    /** 分页按钮的动作；商品物品返回 null。 */
    public String pageActionOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? null
                : meta.getPersistentDataContainer().get(pageKey, PersistentDataType.STRING);
    }

    private boolean inPrivateFreeShop(Player player) {
        return plugin.privateRooms() != null && plugin.privateRooms().freeShopFor(player);
    }

    private void refreshFooter(Player player) {
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() instanceof ShopHolder) {
            top.setItem((rows - 1) * 9 + 4, balanceItem(player, inPrivateFreeShop(player)));
        }
    }

    /** 私人房间免费商店：只改当前房间的临时状态，不扣硬币、不写公共档案。 */
    private boolean purchaseInPrivateRoom(Player player, ShopItem item) {
        if (item == null) {
            return false;
        }
        if (item.special() == ShopItem.Special.COSMETIC) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>私人房间免费商店不包含永久外观。</red> "
                            + "<gray>如需购买，请离开房间后使用硬币购买。</gray>");
            return false;
        }
        if (item.special() == ShopItem.Special.WEAPON_RENAME) {
            Msg.info(player, plugin.settings().prefix(),
                    "<gold>武器改名</gold> <dark_gray>·</dark_gray> "
                            + "<gray>这是公共档案功能，私人房间免费商店不会永久修改它。</gray>"
                            + "<newline><gray>离开房间后可使用 </gray><white>/weaponname sword|bow <名称></white>");
            player.closeInventory();
            return false;
        }

        LiteBrawlPurchaseEvent purchaseEvent = new LiteBrawlPurchaseEvent(plugin, player, item);
        plugin.callApiEvent(purchaseEvent);
        if (purchaseEvent.isCancelled()) {
            Msg.info(player, plugin.settings().prefix(), "<red>本次购买被其他插件取消。</red>");
            return false;
        }

        if (item.special() == ShopItem.Special.QUIVER) {
            int maxPossible = plugin.settings().kitArrows() + plugin.settings().quiverMaxBonus();
            int newMax = plugin.privateRooms().upgradeFreeQuiver(player);
            if (newMax < 0) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>房间箭袋已经到上限了（%max% 支）。</red>",
                        "max", String.valueOf(maxPossible));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
                return false;
            }
            Msg.info(player, plugin.settings().prefix(),
                    "<green>私人房间箭袋上限提升到</green> <white>%max%</white> <gray>支</gray>"
                            + " <dark_gray>·</dark_gray> <gray>免费，仅在当前房间有效</gray>",
                    "max", String.valueOf(newMax));
        } else if (item.special() == ShopItem.Special.NONE) {
            ItemStack stack = purchaseStack(item);
            if (!plugin.privateRooms().addFreeItem(player, stack)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>私人房间待发放队列已满（64 件），或房间正在关闭。</red>");
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
                return false;
            }
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已免费加入房间待发放队列</green> <dark_gray>·</dark_gray> <white>%name%</white>"
                            + "<newline><gray>下次点击开始时发放；离开房间后失效。</gray>",
                    "name", Msg.plain(Msg.mini(item.name())));
        } else {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>该商品不支持在私人房间免费购买。</red>");
            return false;
        }

        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7F, 1.4F);
        refreshFooter(player);
        return true;
    }

    /** @return 是否购买成功 */
    public boolean purchase(Player player, ShopItem item) {
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再购买商品。</red>");
            return false;
        }
        if (inPrivateFreeShop(player)) {
            return purchaseInPrivateRoom(player, item);
        }
        Profile profile = plugin.profiles().get(player);
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>玩家数据尚未成功加载，暂时不能购买，请稍后重试。</red>");
            return false;
        }

        if (item.special() == ShopItem.Special.COSMETIC) {
            var cosmetic = plugin.cosmetics().get(item.cosmeticId());
            if (cosmetic == null) {
                Msg.info(player, plugin.settings().prefix(), "<red>这个外观不存在了。</red>");
                return false;
            }
            if (plugin.cosmetics().owns(player, cosmetic)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>你已经拥有</red> <white>%name%</white><red> 了。</red>",
                        "name", Msg.plain(Msg.mini(cosmetic.name())));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
                return false;
            }
        }

        if (item.special() == ShopItem.Special.QUIVER) {
            int maxPossible = plugin.settings().kitArrows() + plugin.settings().quiverMaxBonus();
            if (plugin.quivers().maxFor(player) >= maxPossible) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>箭袋已经到上限了（%max% 支）。</red>", "max", String.valueOf(maxPossible));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
                return false;
            }
        }

        if (item.special() == ShopItem.Special.WEAPON_RENAME) {
            if (!plugin.features().weaponRename()) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>武器改名功能已被服主关闭。</red>");
                return false;
            }
            Msg.info(player, plugin.settings().prefix(),
                    "<gold>武器改名</gold> <dark_gray>·</dark_gray> "
                            + "<gray>使用</gray> <white>/weaponname sword|bow <名称></white>"
                            + "<newline><gray>首次 </gray><gold>%initial%</gold><gray> 硬币，之后每次 </gray>"
                            + "<gold>%change%</gold><gray> 硬币；支持 </gray><white>&a &b &c &l</white>",
                    "initial", String.valueOf(plugin.settings().weaponRenameInitialCost()),
                    "change", String.valueOf(plugin.settings().weaponRenameChangeCost()));
            player.closeInventory();
            return false;
        }

        LiteBrawlPurchaseEvent purchaseEvent = new LiteBrawlPurchaseEvent(plugin, player, item);
        plugin.callApiEvent(purchaseEvent);
        if (purchaseEvent.isCancelled()) {
            Msg.info(player, plugin.settings().prefix(), "<red>本次购买被其他插件取消。</red>");
            return false;
        }

        if (profile.getCoins() < item.price()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>硬币不足</red> <dark_gray>·</dark_gray> <gray>需要 <gold>%price%</gold>，你有 <gold>%have%</gold></gray>",
                    "price", String.valueOf(item.price()),
                    "have", String.valueOf(profile.getCoins()));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
            return false;
        }

        boolean paid;
        if (item.special() == ShopItem.Special.COSMETIC) {
            var cosmetic = plugin.cosmetics().get(item.cosmeticId());
            paid = profile.spendCoinsAtomically(item.price(), () -> {
                profile.addCosmetic(cosmetic.id());
                profile.equipCosmetic(cosmetic.type().name(), cosmetic.id());
            });
            if (!paid) {
                Msg.info(player, plugin.settings().prefix(), "<red>硬币不足，购买已取消。</red>");
                return false;
            }
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已解锁并装备</green> <white>%name%</white> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                    "name", Msg.plain(Msg.mini(cosmetic.name())),
                    "price", String.valueOf(item.price()));
        } else if (item.special() == ShopItem.Special.QUIVER) {
            int newMax = plugin.settings().kitArrows()
                    + profile.quiverBonus() + 1;
            paid = profile.spendCoinsAtomically(item.price(),
                    () -> profile.setQuiverBonus(profile.quiverBonus() + 1));
            if (!paid) {
                Msg.info(player, plugin.settings().prefix(), "<red>硬币不足，购买已取消。</red>");
                return false;
            }
            Msg.info(player, plugin.settings().prefix(),
                    "<green>箭袋上限提升到</green> <white>%max%</white> <gray>支</gray> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                    "max", String.valueOf(newMax),
                    "price", String.valueOf(item.price()));
        } else {
            ItemStack stack = purchaseStack(item);
            String nextPending = appendPending(profile.pendingItems(), stack);
            if (nextPending == null) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>待发放物品已达到上限，本次购买已取消。</red>");
                return false;
            }
            paid = profile.spendCoinsAtomically(item.price(),
                    () -> profile.setPendingItems(nextPending));
            if (!paid) {
                Msg.info(player, plugin.settings().prefix(), "<red>硬币不足，购买已取消。</red>");
                return false;
            }
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已购买</green> <white>%name%</white> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                    "name", Msg.plain(Msg.mini(item.name())),
                    "price", String.valueOf(item.price()));
        }
        plugin.profiles().saveAsync(profile);

        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7F, 1.4F);
        refreshFooter(player);
        return true;
    }

    private ItemStack purchaseStack(ShopItem item) {
        ItemStack stack = new ItemStack(item.material(), item.amount());
        ItemMeta rawMeta = stack.getItemMeta();
        if (rawMeta != null) {
            ItemMeta meta = rawMeta;
            if (item.potionEffect() != null && rawMeta instanceof PotionMeta potionMeta) {
                potionMeta.setBasePotionType(PotionType.WATER);
                potionMeta.addCustomEffect(
                        new PotionEffect(item.potionEffect(), item.duration(), item.amplifier()), true);
                meta = potionMeta;
            }
            meta.displayName(Msg.mini(item.name()));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private String appendPending(String encoded, ItemStack stack) {
        List<ItemStack> items = decodePending(encoded);
        if (items == null || items.size() >= MAX_PENDING_ITEMS) {
            return null;
        }
        items.add(stack.clone());
        String result = PendingItemCodec.encode(items);
        return result.length() > MAX_PENDING_CHARS ? null : result;
    }

    private List<ItemStack> decodePending(String encoded) {
        try {
            return PendingItemCodec.decode(encoded);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("待发放商店物品数据损坏: " + ex.getMessage());
            return null;
        }
    }

    /** 商店 GUI 的持有者标记，用于安全识别点击来源。 */
    public static final class ShopHolder implements InventoryHolder {

        private Inventory inventory;
        private final int page;

        ShopHolder(int page) {
            this.page = page;
        }

        public int page() {
            return page;
        }

        void inventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
