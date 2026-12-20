package com.litebrawl.extensions.fullbag;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.Settings;
import com.litebrawl.data.Profile;
import com.litebrawl.shop.ShopItem;
import com.litebrawl.util.Msg;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 读写扩展自己的 36 格布局，并在主插件发完基础装备后应用位置。
 *
 * <p>基础四件装备和玩家选中的自动购买商品共用同一个背包网格；自动购买商品
 * 购买后会记录待落位顺序，下一次开局发放时再移动到保存的位置。</p>
 */
public final class FullBagService {

    static final String SETTING_PREFIX = "lbfullbag.";
    static final String BUY_PREFIX = "buy:";
    static final String BUY_PLACEMENTS_SETTING = "lbfullbag.buy.placements";

    private final FullInventoryRespawnExtension extension;
    private final LiteBrawlPlugin plugin;

    public FullBagService(FullInventoryRespawnExtension extension) {
        this.extension = extension;
        this.plugin = extension.plugin();
    }

    public FullBagLayout current(Player player) {
        Profile profile = plugin.profiles().get(player);
        Map<String, Integer> slots = new LinkedHashMap<>();
        for (int i = 0; i < FullBagLayout.KEYS.size(); i++) {
            String key = FullBagLayout.KEYS.get(i);
            Integer saved = parse(profile.setting(SETTING_PREFIX + key, null));
            slots.put(key, saved == null ? coreSlot(player, key, i) : saved);
        }
        return FullBagLayout.fromMap(slots);
    }

    /** 编辑器视图：基础装备 + 当前选中的普通自动购买商品。 */
    public FullBagLayout editorLayout(Player player) {
        return buildEditorLayout(player, true);
    }

    /** 恢复编辑器默认位置：基础装备跟随主插件，自动购买商品依次填入空格。 */
    public FullBagLayout defaultEditorLayout(Player player) {
        return buildEditorLayout(player, false);
    }

    private FullBagLayout buildEditorLayout(Player player, boolean useSavedBuySlots) {
        FullBagLayout base = useSavedBuySlots ? current(player) : defaults(player);
        Map<String, Integer> source = new LinkedHashMap<>(base.asMap());
        List<String> keys = new ArrayList<>(FullBagLayout.KEYS);
        Map<String, Integer> savedBuy = useSavedBuySlots
                ? decodePlacements(profile(player).setting(BUY_PLACEMENTS_SETTING, ""))
                : Map.of();

        for (String buyKey : extension.autoBuy().selectedKeys(player)) {
            ShopItem item = extension.autoBuy().itemByKey(buyKey);
            if (item == null || item.special() != ShopItem.Special.NONE || keys.size() >= 36) {
                continue;
            }
            String key = BUY_PREFIX + buyKey;
            keys.add(key);
            Integer saved = savedBuy.get(buyKey);
            if (saved != null) {
                source.put(key, saved);
            }
        }
        return FullBagLayout.fromEntries(keys, source);
    }

    /** 扩展未保存覆盖时使用的布局，也就是玩家在主插件个人设置中的当前槽位。 */
    public FullBagLayout defaults(Player player) {
        Map<String, Integer> slots = new LinkedHashMap<>();
        for (int i = 0; i < FullBagLayout.KEYS.size(); i++) {
            String key = FullBagLayout.KEYS.get(i);
            slots.put(key, coreSlot(player, key, i));
        }
        return FullBagLayout.fromMap(slots);
    }

    public boolean hasCustomLayout(Player player) {
        Profile profile = plugin.profiles().get(player);
        for (String key : FullBagLayout.KEYS) {
            if (profile.setting(SETTING_PREFIX + key, null) != null) {
                return true;
            }
        }
        return false;
    }

    public void save(Player player, FullBagLayout layout) {
        saveEditorLayout(player, layout);
    }

    public void saveEditorLayout(Player player, FullBagLayout layout) {
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        for (String key : FullBagLayout.KEYS) {
            profile.setSetting(SETTING_PREFIX + key, String.valueOf(layout.slot(key)));
        }
        Map<String, Integer> placements = new LinkedHashMap<>();
        for (String key : layout.keys()) {
            if (key.startsWith(BUY_PREFIX) && layout.contains(key)) {
                placements.put(key.substring(BUY_PREFIX.length()), layout.slot(key));
            }
        }
        String encoded = encodePlacements(placements);
        profile.setSetting(BUY_PLACEMENTS_SETTING, encoded.isEmpty() ? null : encoded);
        plugin.profiles().saveAsync(profile);
    }

    public void reset(Player player) {
        resetEditorLayout(player);
    }

    public void resetEditorLayout(Player player) {
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        for (String key : FullBagLayout.KEYS) {
            profile.setSetting(SETTING_PREFIX + key, null);
        }
        profile.setSetting(BUY_PLACEMENTS_SETTING, null);
        plugin.profiles().saveAsync(profile);
    }

    /**
     * 把主插件刚发放的四件装备从原快捷栏位置移动到扩展保存的完整背包位置。
     * 目标格原有的其他物品会先移出，再尝试放进空槽；背包已满时才掉落。
     */
    public ApplyResult apply(Player player) {
        if (!plugin.profiles().isAvailable(player.getUniqueId())
                || !plugin.game().isPlaying(player)) {
            return ApplyResult.skipped();
        }

        ApplyResult base = hasCustomLayout(player)
                ? applyBaseItems(player) : ApplyResult.skipped();
        AutoApply auto = applyAutoBuyPositions(player);
        int moved = base.moved() + auto.moved();
        int relocated = base.relocated() + auto.relocated();
        return new ApplyResult(moved, relocated, base.dropped(),
                base.applied() || auto.moved() > 0);
    }

    private ApplyResult applyBaseItems(Player player) {
        PlayerInventory inventory = player.getInventory();
        FullBagLayout layout = current(player);
        Settings settings = plugin.settings();
        boolean[] claimedSources = new boolean[FullBagLayout.STORAGE_SIZE];
        List<Piece> pieces = new ArrayList<>();

        for (int i = 0; i < FullBagLayout.KEYS.size(); i++) {
            String key = FullBagLayout.KEYS.get(i);
            Material expected = expectedMaterial(key, settings);
            if (expected == null || expected.isAir()) {
                continue;
            }
            int source = coreSlot(player, key, i);
            ItemStack stack = inventory.getItem(source);
            if (!matches(stack, expected) || claimedSources[source]) {
                source = findHotbarItem(inventory, expected, claimedSources);
                stack = source < 0 ? null : inventory.getItem(source);
            }
            if (source < 0 || stack == null || !matches(stack, expected)) {
                continue;
            }
            claimedSources[source] = true;
            pieces.add(new Piece(key, source, stack.clone()));
        }

        if (pieces.isEmpty()) {
            return new ApplyResult(0, 0, 0, false);
        }

        Set<Integer> sourceSlots = new HashSet<>();
        for (Piece piece : pieces) {
            sourceSlots.add(piece.source());
            inventory.setItem(piece.source(), null);
        }

        List<ItemStack> displaced = new ArrayList<>();
        for (Piece piece : pieces) {
            int target = layout.slot(piece.key());
            if (sourceSlots.contains(target)) {
                continue;
            }
            ItemStack occupied = inventory.getItem(target);
            if (occupied != null && !occupied.getType().isAir()) {
                displaced.add(occupied.clone());
                inventory.setItem(target, null);
            }
        }

        for (Piece piece : pieces) {
            inventory.setItem(layout.slot(piece.key()), piece.stack());
        }

        int dropped = 0;
        for (ItemStack item : displaced) {
            Map<Integer, ItemStack> leftover = inventory.addItem(item);
            for (ItemStack rest : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
                dropped++;
            }
        }
        return new ApplyResult(pieces.size(), displaced.size(), dropped, true);
    }

    /**
     * 自动购买普通商品已由主插件加入背包后，把对应物品交换到玩家指定的槽位。
     * 未设置位置的商品保持原发放位置。
     */
    private AutoApply applyAutoBuyPositions(Player player) {
        List<String> queue = extension.autoBuy().deliveryQueue(player);
        if (queue.isEmpty()) {
            return new AutoApply(0, 0);
        }
        Map<String, Integer> placements = decodePlacements(
                profile(player).setting(BUY_PLACEMENTS_SETTING, ""));
        if (placements.isEmpty()) {
            extension.autoBuy().setDeliveryQueue(player, List.of());
            return new AutoApply(0, 0);
        }

        Set<Integer> protectedBaseSlots = new HashSet<>(current(player).asMap().values());
        PlayerInventory inventory = player.getInventory();
        List<String> remaining = new ArrayList<>();
        int moved = 0;
        int relocated = 0;

        for (String key : queue) {
            ShopItem item = extension.autoBuy().itemByKey(key);
            if (item == null || item.special() != ShopItem.Special.NONE) {
                continue;
            }
            Integer target = placements.get(item.key());
            if (target == null) {
                continue;
            }
            target = FullBagLayout.clamp(target);
            if (protectedBaseSlots.contains(target)) {
                remaining.add(key);
                continue;
            }

            int source = findPurchasedItem(inventory, item, protectedBaseSlots);
            if (source < 0) {
                remaining.add(key);
                continue;
            }
            if (source == target || matchesPurchasedItem(inventory.getItem(target), item)) {
                continue;
            }

            ItemStack targetStack = inventory.getItem(target);
            if (targetStack != null && !targetStack.getType().isAir()) {
                relocated++;
            }
            ItemStack sourceStack = inventory.getItem(source);
            inventory.setItem(source, targetStack == null ? null : targetStack.clone());
            inventory.setItem(target, sourceStack == null ? null : sourceStack.clone());
            moved++;
        }
        extension.autoBuy().setDeliveryQueue(player, remaining);
        return new AutoApply(moved, relocated);
    }

    private int findPurchasedItem(PlayerInventory inventory, ShopItem item,
                                  Set<Integer> protectedBaseSlots) {
        ItemStack[] storage = inventory.getStorageContents();
        for (int slot = 0; slot < Math.min(FullBagLayout.STORAGE_SIZE, storage.length); slot++) {
            if (!protectedBaseSlots.contains(slot)
                    && matchesPurchasedItem(inventory.getItem(slot), item)) {
                return slot;
            }
        }
        return -1;
    }

    private boolean matchesPurchasedItem(ItemStack stack, ShopItem item) {
        if (stack == null || stack.getType() != item.material() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.displayName() == null) {
            return false;
        }
        String expected = Msg.plain(Msg.mini(item.name()));
        return expected.equals(Msg.plain(meta.displayName()));
    }

    private Material expectedMaterial(String key, Settings settings) {
        return switch (key) {
            case "sword" -> settings.kitSword();
            case "bow" -> settings.kitBow();
            case "arrows" -> Material.ARROW;
            case "food" -> settings.kitFood();
            default -> null;
        };
    }

    private int coreSlot(Player player, String key, int fallback) {
        return FullBagLayout.clamp(plugin.playerSettings().slot(player, key, fallback));
    }

    private int findHotbarItem(PlayerInventory inventory, Material expected,
                               boolean[] claimedSources) {
        for (int slot = 0; slot < Math.min(9, FullBagLayout.STORAGE_SIZE); slot++) {
            if (!claimedSources[slot] && matches(inventory.getItem(slot), expected)) {
                return slot;
            }
        }
        return -1;
    }

    private boolean matches(ItemStack stack, Material expected) {
        return stack != null && stack.getType() == expected;
    }

    private Integer parse(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return FullBagLayout.clamp(Integer.parseInt(raw));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Profile profile(Player player) {
        return plugin.profiles().get(player);
    }

    static String encodePlacements(Map<String, Integer> placements) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : placements.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                parts.add(entry.getKey().toLowerCase(java.util.Locale.ROOT)
                        + ":" + FullBagLayout.clamp(entry.getValue()));
            }
        }
        return String.join(",", parts);
    }

    static Map<String, Integer> decodePlacements(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, Integer> placements = new LinkedHashMap<>();
        for (String part : raw.split(",")) {
            int separator = part.lastIndexOf(':');
            if (separator <= 0 || separator + 1 >= part.length()) {
                continue;
            }
            String key = part.substring(0, separator).trim()
                    .toLowerCase(java.util.Locale.ROOT);
            try {
                placements.put(key, FullBagLayout.clamp(
                        Integer.parseInt(part.substring(separator + 1).trim())));
            } catch (NumberFormatException ignored) {
                // 忽略损坏的单条位置记录
            }
        }
        return Map.copyOf(placements);
    }

    private record Piece(String key, int source, ItemStack stack) {
    }

    private record AutoApply(int moved, int relocated) {
    }

    public record ApplyResult(int moved, int relocated, int dropped, boolean applied) {
        private static ApplyResult skipped() {
            return new ApplyResult(0, 0, 0, false);
        }
    }
}
