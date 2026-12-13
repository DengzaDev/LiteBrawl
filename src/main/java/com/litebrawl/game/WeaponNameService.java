package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Per-player sword/bow display names bought with coins. */
public final class WeaponNameService {

    public enum Weapon {
        SWORD("sword", "剑"),
        BOW("bow", "弓");

        private final String id;
        private final String label;

        Weapon(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String id() {
            return id;
        }

        public String label() {
            return label;
        }

        public static Weapon byId(String raw) {
            if (raw == null) {
                return null;
            }
            for (Weapon weapon : values()) {
                if (weapon.id.equalsIgnoreCase(raw)) {
                    return weapon;
                }
            }
            return null;
        }
    }

    private static final String SETTING_PREFIX = "weapon-name-";
    private static final int MAX_LENGTH = 32;

    private final LiteBrawlPlugin plugin;

    public WeaponNameService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** @return null 表示成功，否则是错误原因 */
    public String rename(Player player, Weapon weapon, String rawName) {
        if (!plugin.features().weaponRename()) {
            return "武器改名功能已被服主关闭";
        }
        if (plugin.game().isPlaying(player)) {
            return "请先回到大厅再修改武器名称";
        }
        String value = rawName == null ? "" : rawName.trim();
        if (value.isBlank()) {
            return "名称不能为空";
        }
        if (value.length() > MAX_LENGTH) {
            return "名称最多 " + MAX_LENGTH + " 个字符";
        }
        Component colored = LegacyComponentSerializer.legacyAmpersand().deserialize(value);
        if (PlainTextComponentSerializer.plainText().serialize(colored).isBlank()) {
            return "名称不能只包含颜色代码";
        }
        Profile profile = plugin.profiles().get(player);
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return "玩家数据尚未加载，请稍后再试";
        }
        boolean first = profile.setting(settingKey(weapon), "").isBlank();
        long price = first ? plugin.settings().weaponRenameInitialCost()
                : plugin.settings().weaponRenameChangeCost();
        boolean paid = profile.spendCoinsAtomically(price, () -> profile.setSetting(settingKey(weapon), value));
        if (!paid) {
            return "硬币不足，需要 " + price;
        }
        plugin.profiles().saveAsync(profile);
        refresh(player, weapon);
        Msg.info(player, plugin.settings().prefix(),
                "<green>%weapon%名称已更新</green> <dark_gray>·</dark_gray> <gold>-%price%</gold> <gray>硬币</gray>",
                "weapon", weapon.label(), "price", String.valueOf(price));
        return null;
    }

    public void apply(Player player, Weapon weapon, ItemMeta meta) {
        if (player == null || weapon == null || meta == null) {
            return;
        }
        String raw = plugin.profiles().get(player).setting(settingKey(weapon), "");
        if (raw != null && !raw.isBlank()) {
            meta.displayName(LegacyComponentSerializer.legacyAmpersand().deserialize(raw));
        }
    }

    public void refresh(Player player, Weapon weapon) {
        Material material = weapon == Weapon.SWORD ? plugin.settings().kitSword() : plugin.settings().kitBow();
        if (material == null || material == Material.AIR) {
            return;
        }
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType() != material || !stack.hasItemMeta()) {
                continue;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                continue;
            }
            apply(player, weapon, meta);
            stack.setItemMeta(meta);
        }
    }

    public Component preview(Player player, Weapon weapon, String rawName) {
        String raw = rawName == null || rawName.isBlank()
                ? player == null ? "" : plugin.profiles().get(player).setting(settingKey(weapon), "")
                : rawName;
        return raw.isBlank() ? Component.empty()
                : LegacyComponentSerializer.legacyAmpersand().deserialize(raw);
    }

    private static String settingKey(Weapon weapon) {
        return SETTING_PREFIX + weapon.id;
    }
}
