package com.litebrawl.shop;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 硬币商店。
 *
 * <p>商品完全由 config.yml 的 shop.items 驱动：普通物品、药水（带效果）、
 * 以及特殊商品（箭袋扩容）都走同一套配置，加道具不用改代码。</p>
 */
public final class ShopService {

    private final LiteBrawlPlugin plugin;
    private final NamespacedKey priceKey;

    private final Map<String, ShopItem> byKey = new LinkedHashMap<>();
    private final Map<Integer, ShopItem> bySlot = new LinkedHashMap<>();
    private int rows = 3;

    public ShopService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.priceKey = new NamespacedKey(plugin, "shop_item");
    }

    public void load() {
        byKey.clear();
        bySlot.clear();
        rows = Math.max(1, Math.min(6, plugin.getConfig().getInt("shop.rows", 3)));
        int size = rows * 9;

        ConfigurationSection section = plugin.getConfig().getConfigurationSection("shop.items");
        if (section == null) {
            return;
        }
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
            int slot = Math.max(0, Math.min(size - 1, entry.getInt("slot", 0)));
            if (bySlot.containsKey(slot)) {
                plugin.getLogger().warning("shop.items." + key + " 的 slot " + slot + " 已被占用，已跳过");
                continue;
            }
            // YAML 键区分大小写，但查找时统一转小写：Apple / apple 会映射到同一个 map key，
            // 后写入的会覆盖前一个，玩家点 A 却买到 B 的货（D11）。直接跳过并告警。
            String lookupKey = key.toLowerCase(Locale.ROOT);
            if (byKey.containsKey(lookupKey)) {
                plugin.getLogger().warning("shop.items." + key + " 与已有商品仅大小写不同，已跳过"
                        + "（商品 key 不区分大小写）");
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
                if (plugin.cosmetics().get(cosmeticId) == null) {
                    plugin.getLogger().warning("shop.items." + key + " 的 cosmetic 无效: " + cosmeticId);
                    continue;
                }
                special = ShopItem.Special.COSMETIC;
            }

            ShopItem item = new ShopItem(key, slot, material,
                    entry.getInt("amount", 1),
                    entry.getLong("price", 0L),
                    entry.getString("name", key),
                    entry.getStringList("lore"),
                    effect,
                    entry.getInt("duration", 200),
                    entry.getInt("amplifier", 0),
                    special,
                    cosmeticId);
            byKey.put(lookupKey, item);
            bySlot.put(slot, item);
        }
    }

    public Map<String, ShopItem> items() {
        return byKey;
    }

    public void open(Player player) {
        if (plugin.settings().shopLobbyOnly() && plugin.game().isPlaying(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>战斗中不能打开商店，回大厅再买。</red>");
            return;
        }
        String title = plugin.getConfig().getString("shop.title", "<dark_gray>杂货铺");
        ShopHolder holder = new ShopHolder();
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, Msg.mini(title));
        holder.inventory(inventory);

        for (ShopItem item : bySlot.values()) {
            inventory.setItem(item.slot(), render(item));
        }
        inventory.setItem(rows * 9 - 5, balanceItem(player));
        player.openInventory(inventory);
        player.playSound(player.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 0.6F, 1.2F);
    }

    private ItemStack render(ShopItem item) {
        ItemStack stack = new ItemStack(item.material(), item.amount());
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
        // 存小写，和 byKey 的查找键保持一致（旧物品里可能是原始大小写，itemOf 仍然兼容）
        meta.getPersistentDataContainer().set(priceKey, PersistentDataType.STRING,
                item.key().toLowerCase(Locale.ROOT));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack balanceItem(Player player) {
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

    /**
     * 取走待发放物品（进战场时调用）。
     *
     * <p><b>先落库、再发放</b>（N13）：队列清空后的那一版数据必须落库成功，才把物品交给调用方。
     * 原来是 {@code saveAsync} 排队 + 立刻 decode 发放，异步落库前进程被杀就会重复发放。</p>
     *
     * <p><b>主线程零等待</b>（R3）：原来这里是「丢到异步线程 + 主线程等一下（最多 5 秒）」，
     * 库慢或库挂时每个进战场的玩家都把主线程按住最多 5 秒。
     * 现在取件与落库都在后台线程做，主线程只在最后把物品交到背包里。</p>
     *
     * <p>落库失败（库不可用）时把队列放回内存并且**不发件**：
     * 玩家这一局少拿几件、日志里有一条 warning，比"每局都重复发"安全得多。</p>
     *
     * @param deliver 物品到手后的回调（主线程）
     */
    public void consumePending(Player player, java.util.function.Consumer<List<ItemStack>> deliver) {
        Profile profile = plugin.profiles().get(player);
        if (!profile.isHydrated()) {
            // 数据还没载入：这时候既不能发（可能发的是别人的存档）也不能清队列
            plugin.getLogger().warning("玩家数据未载入，跳过待发放物品: " + player.getName());
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            // 批次号：与清空队列在同一次落库里写进去，重复批次直接丢弃
            long batch = profile.nextDeliveryBatch();
            PendingDelivery.Outcome outcome =
                    PendingDelivery.takeWithBatch(profile, batch, this::persistBeforeDelivery);
            if (outcome.saveFailed()) {
                plugin.getLogger().warning("待发放物品落库失败，已放回队列稍后重试: " + player.getName());
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    Msg.info(player, plugin.settings().prefix(),
                            "<red>商店购买的道具暂时无法发放</red> <gray>· 数据保存失败，已保留，请稍后再进一次战场。</gray>");
                });
                return;
            }
            if (outcome.items().isEmpty()) {
                return;
            }
            List<ItemStack> items = new ArrayList<>(outcome.items().size());
            for (String raw : outcome.items()) {
                ItemStack stack = decodePending(raw);
                if (stack == null) {
                    plugin.getLogger().warning("待发放物品无法还原，已跳过: " + raw);
                    continue;
                }
                items.add(stack);
            }
            if (items.isEmpty()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) {
                    return;
                }
                // 重复批次直接丢弃：已经有更新的批次提交了，这一批不能再发一遍
                if (!profile.isCurrentBatch(batch)) {
                    plugin.getLogger().warning("待发放批次 " + batch
                            + " 已被更新的批次取代，丢弃: " + player.getName());
                    return;
                }
                deliver.accept(items);
            });
        });
    }

    /**
     * 在交付前把档案写进库。
     *
     * <p>调用方已经在后台线程上，这里直接写库即可：远端 MySQL 建连失败时
     * JDBC 会阻塞到操作系统的 TCP 超时（可能几十秒），但那条卡顿落在后台线程上，
     * 不会拖住所有玩家（原来这条等待落在主线程，每个进战场的玩家都中招）。</p>
     */
    private boolean persistBeforeDelivery(Profile profile) {
        try {
            return plugin.storage().save(profile);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("待发放物品落库异常: " + ex.getMessage());
            return false;
        }
    }

    public int pendingCount(Player player) {
        return plugin.profiles().get(player).pendingItems().size();
    }

    /**
     * 待发放物品的存储编码：{@code key|MATERIAL|amount|effect|duration|amplifier}。
     *
     * <p>不直接序列化 ItemStack：那串二进制依赖 Bukkit 内部注册表，跨版本/跨端容易炸；
     * 这里只存「还原一件物品真正需要的字段」，配置文件改了商品也能按材质还原。</p>
     */
    private String encodePending(ShopItem item) {
        String effect = item.potionEffect() == null ? "-" : item.potionEffect().getKey().getKey();
        return item.key().toLowerCase(Locale.ROOT) + "|"
                + item.material().name() + "|"
                + item.amount() + "|"
                + effect + "|"
                + item.duration() + "|"
                + item.amplifier();
    }

    private ItemStack decodePending(String encoded) {
        String[] parts = encoded.split("\\|", -1);
        if (parts.length < 3) {
            return null;
        }
        ShopItem configItem = byKey.get(parts[0]);
        Material material = configItem != null
                ? configItem.material() : Material.matchMaterial(parts[1].toUpperCase(Locale.ROOT));
        if (material == null || material.isAir()) {
            return null;
        }
        int amount = 1;
        try {
            amount = Math.max(1, Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException ignored) {
            // 用默认值 1
        }
        ItemStack stack = new ItemStack(material, amount);
        ItemMeta rawMeta = stack.getItemMeta();
        if (rawMeta == null) {
            return stack;
        }
        ItemMeta meta = rawMeta;
        PotionEffectType effectType = parts.length > 3 && !"-".equals(parts[3])
                ? PotionEffectType.getByName(parts[3].toUpperCase(Locale.ROOT)) : null;
        if (effectType != null && rawMeta instanceof PotionMeta potionMeta) {
            potionMeta.setBasePotionType(PotionType.WATER);
            potionMeta.addCustomEffect(new PotionEffect(effectType,
                    parseInt(parts, 4, 200, 1), parseInt(parts, 5, 0, 0)), true);
            meta = potionMeta;
        }
        if (configItem != null) {
            meta.displayName(Msg.mini(configItem.name()));
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        stack.setItemMeta(meta);
        return stack;
    }

    private static int parseInt(String[] parts, int index, int fallback, int min) {
        if (parts.length <= index) {
            return fallback;
        }
        try {
            return Math.max(min, Integer.parseInt(parts[index].trim()));
        } catch (NumberFormatException ex) {
            return fallback;
        }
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

    /** @return 是否购买成功 */
    public boolean purchase(Player player, ShopItem item) {
        Profile profile = plugin.profiles().get(player);
        // 数据还在异步载入时不要扣钱：载入完成会整体覆盖这个占位对象，刚扣的款和刚买的东西都会消失
        if (!profile.isHydrated()) {
            Msg.info(player, plugin.settings().prefix(), "<yellow>数据还在加载，请稍后再试。</yellow>");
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

        // 待发放队列有硬上限（N2）：必须在扣款前拦住，否则扣了钱入库失败等于吞币。
        // 队列是一列文本，攒太多会让整行保存失败，连硬币经验一起不落库。
        boolean queuesForBattle = item.special() == ShopItem.Special.NONE;
        if (queuesForBattle && profile.pendingItemsFull()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>背包里的待发放道具太多了（%max% 件）</red> <gray>· 先进战场消耗一下再来买。</gray>",
                    "max", String.valueOf(Profile.MAX_PENDING_ITEMS));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
            return false;
        }

        // 扣款结果直接决定后续：takeCoins 在余额不足时返回 false 且不扣钱。
        // 原来是「先 getCoins() 预检 + 再 takeCoins() 丢掉返回值」，两次加锁之间有空窗，
        // 任何把经济挪到异步线程的改动都会立刻变成免费购买（D7）。
        if (!profile.takeCoins(item.price())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>硬币不足</red> <dark_gray>·</dark_gray> <gray>需要 <gold>%price%</gold>，你有 <gold>%have%</gold></gray>",
                    "price", String.valueOf(item.price()),
                    "have", String.valueOf(profile.getCoins()));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6F, 1.0F);
            return false;
        }
        // 本局结算：只在本局统计里记「花掉的硬币」；买了再退款的路径（箭袋到顶）下面会加回去
        plugin.settlement().recordCoins(player, -item.price());

        if (item.special() == ShopItem.Special.COSMETIC) {
            var cosmetic = plugin.cosmetics().get(item.cosmeticId());
            plugin.cosmetics().unlockAndEquip(player, cosmetic);
            plugin.profiles().saveAsync(profile);
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已解锁并装备</green> <white>%name%</white> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                    "name", Msg.plain(Msg.mini(cosmetic.name())),
                    "price", String.valueOf(item.price()));
        } else if (item.special() == ShopItem.Special.QUIVER) {
            int newMax = plugin.quivers().upgrade(player);
            if (newMax < 0) {
                // 理论上预检已经挡住；真发生了就退款，绝不吞硬币
                profile.addCoins(item.price());
                plugin.settlement().recordCoins(player, item.price());
                plugin.profiles().saveAsync(profile);
                Msg.info(player, plugin.settings().prefix(), "<red>箭袋已经到上限了，硬币已退回。</red>");
                return false;
            }
            // upgrade() 内部已经把扩容写进 Profile 并异步保存，这里不再重复保存
            Msg.info(player, plugin.settings().prefix(),
                    "<green>箭袋上限提升到</green> <white>%max%</white> <gray>支</gray> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                    "max", String.valueOf(newMax),
                    "price", String.valueOf(item.price()));
        } else {
            // 不立刻发放：进玩家数据里的待发放队列（重启不丢），下一次进战场时由 giveKit 一起给
            if (!profile.addPendingItem(encodePending(item))) {
                // 预检之后又被塞满（理论上只在并发/回滚后出现）：退钱，绝不让玩家付了钱没货
                profile.addCoins(item.price());
                plugin.settlement().recordCoins(player, item.price());
                plugin.profiles().saveAsync(profile);
                Msg.info(player, plugin.settings().prefix(),
                        "<red>待发放队列已满，硬币已退回。</red>");
                return false;
            }
            plugin.profiles().saveAsync(profile);
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已购买</green> <white>%name%</white> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                    "name", Msg.plain(Msg.mini(item.name())),
                    "price", String.valueOf(item.price()));
        }

        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7F, 1.4F);
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() instanceof ShopHolder) {
            top.setItem(rows * 9 - 5, balanceItem(player));
        }
        return true;
    }

    /** 商店 GUI 的持有者标记，用于安全识别点击来源。 */
    public static final class ShopHolder implements InventoryHolder {

        private Inventory inventory;

        void inventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
