package com.litebrawl.extensions.fullbag;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import com.litebrawl.shop.ShopItem;
import com.litebrawl.util.Msg;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 按玩家自己的方案，在重生后调用主插件商店购买指定商品。
 *
 * <p>扩展配置里的 {@code auto-buy.enabled} 是管理员总开关，
 * {@code auto-buy.items} 是玩家未自定义时使用的默认列表。</p>
 */
public final class AutoBuyService {

    public static final String PLAYER_ENABLED_SETTING = "lbfullbag.buy.enabled";
    public static final String PLAYER_ITEMS_SETTING = "lbfullbag.buy.items";
    public static final String PLAYER_CUSTOM_SETTING = "lbfullbag.buy.customized";
    public static final String PLAYER_DELIVERY_SETTING = "lbfullbag.buy.delivery";
    public static final String PLAYER_TIMING_SETTING = "lbfullbag.buy.timing";

    public enum Timing {
        AFTER_DEATH("after-death", "死后购买"),
        ALWAYS("always", "总是购买");

        private final String id;
        private final String label;

        Timing(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String id() {
            return id;
        }

        public String label() {
            return label;
        }

        public Timing next() {
            return this == AFTER_DEATH ? ALWAYS : AFTER_DEATH;
        }

        public static Timing parse(String raw) {
            if (raw == null) {
                return null;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "after-death", "after_death", "death", "respawn", "死后购买" ->
                        AFTER_DEATH;
                case "always", "start", "每次开局", "总是购买" -> ALWAYS;
                default -> null;
            };
        }
    }

    private final FullInventoryRespawnExtension extension;
    private volatile List<ShopItem> defaultItems = List.of();

    AutoBuyService(FullInventoryRespawnExtension extension) {
        this.extension = extension;
    }

    public void reload() {
        defaultItems = resolveKeys(extension.config().getStringList("auto-buy.items"), true);
    }

    public int purchaseAfterRespawn(Player player) {
        return purchase(player, "重生自动购买");
    }

    public int purchaseBeforeStart(Player player) {
        return purchase(player, "开局自动购买");
    }

    /** 立即执行一次同一套购买流程，用于管理员/玩家验证配置。 */
    public int purchaseNow(Player player) {
        return purchase(player, "立即测试自动购买");
    }

    private int purchase(Player player, String trigger) {
        LiteBrawlPlugin plugin = extension.plugin();
        if (!extension.config().getBoolean("auto-buy.enabled", false)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<yellow>%trigger%已跳过：管理员总开关 auto-buy.enabled 未开启。</yellow>",
                    "trigger", trigger);
            return 0;
        }
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>%trigger%已跳过：玩家数据尚未加载完成。</red>",
                    "trigger", trigger);
            return 0;
        }
        if (!playerEnabled(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<yellow>%trigger%已跳过：你的个人自动购买开关处于关闭状态。</yellow>",
                    "trigger", trigger);
            return 0;
        }
        List<ShopItem> items = itemsFor(player);
        if (items.isEmpty()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<yellow>%trigger%已跳过：当前没有选择任何有效商品。</yellow>",
                    "trigger", trigger);
            return 0;
        }

        if (extension.config().getBoolean("auto-buy.require-full-balance", true)) {
            long total = 0L;
            for (ShopItem item : items) {
                total = saturatedAdd(total, item.price());
            }
            long coins = plugin.profiles().get(player).getCoins();
            if (coins < total) {
                Msg.info(player, plugin.settings().prefix(),
                        "<yellow>自动购买已跳过</yellow> <dark_gray>·</dark_gray> "
                                + "<gray>整组需要 <gold>%price%</gold>，你有 <gold>%have%</gold> 硬币</gray>",
                        "price", String.valueOf(total),
                        "have", String.valueOf(coins));
                return 0;
            }
        }

        long coinsBefore = plugin.profiles().get(player).getCoins();
        int purchased = 0;
        List<String> purchasedItems = new ArrayList<>();
        for (ShopItem item : items) {
            if (!plugin.shop().purchase(player, item)) {
                break;
            }
            purchased++;
            purchasedItems.add(item.key());
        }
        if (purchased > 0) {
            appendDeliveryQueue(player, purchasedItems);
            long spent = Math.max(0L,
                    coinsBefore - plugin.profiles().get(player).getCoins());
            int pending = plugin.shop().pendingCount(player);
            Msg.info(player, plugin.settings().prefix(),
                    "<green>%trigger%完成</green> <dark_gray>·</dark_gray> "
                            + "<white>%count%</white> <gray>件，花费</gray> "
                            + "<gold>%price%</gold> <gray>硬币；普通商品将在下一次开局发放"
                            + "（当前公共待发队列 %pending% 件）。</gray>",
                    "trigger", trigger,
                    "count", String.valueOf(purchased),
                    "price", String.valueOf(spent),
                    "pending", String.valueOf(pending));
            extension.logger().info(trigger + ": player=" + player.getName()
                    + ", bought=" + purchased + ", spent=" + spent
                    + ", pending=" + pending);
        }
        return purchased;
    }

    /**
     * 普通商品购买成功后进入待发队列；记录它们的顺序，下一次开局发放时可应用
     * 玩家在完整背包编辑器里保存的自动购买位置。
     */
    private void appendDeliveryQueue(Player player, List<String> purchasedKeys) {
        List<String> normal = new ArrayList<>();
        for (String key : purchasedKeys) {
            ShopItem item = itemByKey(key);
            if (item != null && item.special() == ShopItem.Special.NONE) {
                normal.add(item.key());
            }
        }
        if (normal.isEmpty()) {
            return;
        }
        List<String> queue = new ArrayList<>(deliveryQueue(player));
        queue.addAll(normal);
        setDeliveryQueue(player, queue);
    }

    public List<String> deliveryQueue(Player player) {
        return decodeDeliveryQueue(profile(player).setting(PLAYER_DELIVERY_SETTING, ""));
    }

    public void setDeliveryQueue(Player player, List<String> keys) {
        LiteBrawlPlugin plugin = extension.plugin();
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        String encoded = encodeDeliveryQueue(keys);
        profile.setSetting(PLAYER_DELIVERY_SETTING, encoded.isEmpty() ? null : encoded);
        plugin.profiles().saveAsync(profile);
    }

    public ShopItem itemByKey(String key) {
        return key == null ? null
                : extension.plugin().shop().items().get(key.toLowerCase(Locale.ROOT));
    }

    /** 玩家启用状态；未设置时使用管理员配置的默认值。 */
    public boolean playerEnabled(Player player) {
        String raw = profile(player).setting(PLAYER_ENABLED_SETTING, null);
        return raw == null
                ? extension.config().getBoolean("auto-buy.players-enabled-by-default", true)
                : Boolean.parseBoolean(raw);
    }

    public Timing timing(Player player) {
        Timing saved = Timing.parse(profile(player).setting(PLAYER_TIMING_SETTING, null));
        if (saved != null) {
            return saved;
        }
        Timing configured = Timing.parse(extension.config().getString("auto-buy.timing", "after-death"));
        return configured == null ? Timing.AFTER_DEATH : configured;
    }

    /** 玩家当前选中商品 key；未自定义时回落到管理员默认列表。 */
    public List<String> selectedKeys(Player player) {
        Profile profile = profile(player);
        if (profile.setting(PLAYER_CUSTOM_SETTING, null) == null) {
            return defaultItems.stream().map(ShopItem::key).toList();
        }
        return resolveKeys(decodeKeys(profile.setting(PLAYER_ITEMS_SETTING, "")), false)
                .stream().map(ShopItem::key).toList();
    }

    public List<ShopItem> itemsFor(Player player) {
        Profile profile = profile(player);
        if (profile.setting(PLAYER_CUSTOM_SETTING, null) == null) {
            return defaultItems;
        }
        return resolveKeys(decodeKeys(profile.setting(PLAYER_ITEMS_SETTING, "")), false);
    }

    public void savePlayerSettings(Player player, boolean enabled, Collection<String> itemKeys,
                                   Timing timing) {
        LiteBrawlPlugin plugin = extension.plugin();
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        profile.setSetting(PLAYER_CUSTOM_SETTING, "true");
        profile.setSetting(PLAYER_ENABLED_SETTING, String.valueOf(enabled));
        profile.setSetting(PLAYER_ITEMS_SETTING, encodeKeys(itemKeys));
        profile.setSetting(PLAYER_TIMING_SETTING,
                (timing == null ? Timing.AFTER_DEATH : timing).id());
        plugin.profiles().saveAsync(profile);
    }

    public void setPlayerTiming(Player player, Timing timing) {
        LiteBrawlPlugin plugin = extension.plugin();
        if (!plugin.profiles().isAvailable(player.getUniqueId()) || timing == null) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        profile.setSetting(PLAYER_TIMING_SETTING, timing.id());
        plugin.profiles().saveAsync(profile);
    }

    public void resetPlayerSettings(Player player) {
        LiteBrawlPlugin plugin = extension.plugin();
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        profile.setSetting(PLAYER_CUSTOM_SETTING, null);
        profile.setSetting(PLAYER_ENABLED_SETTING, null);
        profile.setSetting(PLAYER_ITEMS_SETTING, null);
        profile.setSetting(PLAYER_TIMING_SETTING, null);
        plugin.profiles().saveAsync(profile);
    }

    public boolean hasCustomPlayerSettings(Player player) {
        return profile(player).setting(PLAYER_CUSTOM_SETTING, null) != null;
    }

    public int configuredCount() {
        return defaultItems.size();
    }

    public List<String> defaultKeys() {
        return defaultItems.stream().map(ShopItem::key).toList();
    }

    public boolean masterEnabled() {
        return extension.config().getBoolean("auto-buy.enabled", false);
    }

    private Profile profile(Player player) {
        return extension.plugin().profiles().get(player);
    }

    static List<String> decodeKeys(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        for (String value : raw.split(",")) {
            if (value != null && !value.isBlank()) {
                keys.add(value.trim().toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(keys);
    }

    static String encodeKeys(Collection<String> itemKeys) {
        Set<String> unique = new LinkedHashSet<>();
        for (String key : itemKeys) {
            if (key != null && !key.isBlank()) {
                unique.add(key.trim().toLowerCase(Locale.ROOT));
            }
        }
        return String.join(",", unique);
    }

    static String encodeDeliveryQueue(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return "";
        }
        return keys.stream()
                .filter(key -> key != null && !key.isBlank())
                .map(key -> key.trim().toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.joining(","));
    }

    static List<String> decodeDeliveryQueue(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(value -> value.toLowerCase(Locale.ROOT))
                .toList();
    }

    private List<ShopItem> resolveKeys(List<String> keys, boolean logProblems) {
        List<ShopItem> resolved = new ArrayList<>();
        for (String raw : keys) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String key = raw.trim().toLowerCase(Locale.ROOT);
            ShopItem item = extension.plugin().shop().items().get(key);
            if (item == null) {
                if (logProblems) {
                    extension.logger().warning("auto-buy.items 引用了不存在的商店商品: " + key);
                }
                continue;
            }
            if (item.special() == ShopItem.Special.WEAPON_RENAME) {
                if (logProblems) {
                    extension.logger().warning("auto-buy.items 不支持武器改名商品，已跳过: " + key);
                }
                continue;
            }
            if (!resolved.contains(item)) {
                resolved.add(item);
            }
        }
        return List.copyOf(resolved);
    }

    private long saturatedAdd(long left, long right) {
        if (right > 0L && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }
}
