package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.Settings;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/** 发装备、发大厅物品。 */
public final class KitService {

    private final LiteBrawlPlugin plugin;
    private final NamespacedKey startKey;
    private final NamespacedKey shopKey;
    private final NamespacedKey cosmeticKey;
    private final NamespacedKey lobbyKey;
    private final NamespacedKey settingsKey;
    private final NamespacedKey personalKey;

    public KitService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.startKey = new NamespacedKey(plugin, "start_item");
        this.shopKey = new NamespacedKey(plugin, "shop_item_button");
        this.cosmeticKey = new NamespacedKey(plugin, "cosmetic_item_button");
        this.lobbyKey = new NamespacedKey(plugin, "lobby_item_button");
        this.settingsKey = new NamespacedKey(plugin, "settings_button");
        this.personalKey = new NamespacedKey(plugin, "personal_button");
    }

    /** 清空并发放整套基础装备。 */
    public void giveKit(Player player) {
        Settings settings = plugin.settings();
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setArmorContents(new ItemStack[]{null, null, null, null});
        inventory.setItemInOffHand(null);

        // 玩家自定义槽位优先，没调过就用预设布局
        inventory.setItem(plugin.playerSettings().slot(player, "sword", 0),
                gear(settings.kitSword(), settings.swordEnchants()));
        inventory.setItem(plugin.playerSettings().slot(player, "bow", 1),
                gear(settings.kitBow(), settings.bowEnchants()));
        inventory.setItem(plugin.playerSettings().slot(player, "arrows", 2),
                new ItemStack(Material.ARROW, settings.kitArrows()));
        if (settings.kitFood() != null) {
            inventory.setItem(plugin.playerSettings().slot(player, "food", 3),
                    new ItemStack(settings.kitFood(), settings.kitFoodAmount()));
        }

        if (settings.kitBoots() != null) {
            inventory.setBoots(gear(settings.kitBoots()));
        }
        if (settings.kitLeggings() != null) {
            inventory.setLeggings(gear(settings.kitLeggings()));
        }
        if (settings.kitChestplate() != null) {
            inventory.setChestplate(gear(settings.kitChestplate()));
        }
        if (settings.kitHelmet() != null) {
            inventory.setHelmet(gear(settings.kitHelmet()));
        }
    }

    /** 大厅：开始 / 组队 / 商店 / 外观 / 返回大厅。物品名与 lore 按玩家语言渲染。 */
    public void giveLobbyItems(Player player) {
        Settings settings = plugin.settings();
        PlayerInventory inventory = player.getInventory();
        inventory.setItem(settings.startSlot(), startItem(player));
        inventory.setItem(settings.teamItemSlot(), plugin.teams().teamItem(player));
        inventory.setItem(settings.shopItemSlot(), button(player, settings.shopItemMaterial(),
                "gui.lobby.shop.name", "gui.lobby.shop.lore", shopKey));
        inventory.setItem(settings.cosmeticItemSlot(), button(player, settings.cosmeticItemMaterial(),
                "gui.lobby.cosmetic.name", "gui.lobby.cosmetic.lore", cosmeticKey));
        inventory.setItem(settings.lobbyItemSlot(), button(player, settings.lobbyItemMaterial(),
                "gui.lobby.spawn.name", "gui.lobby.spawn.lore", lobbyKey));
        inventory.setItem(settings.settingsItemSlot(), button(player, settings.settingsItemMaterial(),
                "gui.lobby.settings.name", "gui.lobby.settings.lore", settingsKey));
        inventory.setItem(settings.personalItemSlot(), button(player, settings.personalItemMaterial(),
                "gui.lobby.personal.name", "gui.lobby.personal.lore", personalKey));
    }

    /** 大厅物品：右键开始。 */
    public ItemStack startItem(Player player) {
        Settings settings = plugin.settings();
        ItemStack stack = new ItemStack(settings.startMaterial());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(player, "gui.lobby.start.name")));
            meta.lore(plugin.messages().lines(player, "gui.lobby.start.lore").stream().map(Msg::mini).toList());
            meta.getPersistentDataContainer().set(startKey, PersistentDataType.STRING, "true");
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_UNBREAKABLE);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack button(Player player, Material material, String nameKey, String loreKey, NamespacedKey key) {
        ItemStack stack = new ItemStack(material == null ? Material.STONE : material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(player, nameKey)));
            List<Component> lore = new ArrayList<>();
            for (String line : plugin.messages().lines(player, loreKey)) {
                lore.add(Msg.mini(line));
            }
            meta.lore(lore);
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, "true");
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_UNBREAKABLE);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public boolean isStartItem(ItemStack stack) {
        return marked(stack, startKey);
    }

    public boolean isShopButton(ItemStack stack) {
        return marked(stack, shopKey);
    }

    public boolean isCosmeticButton(ItemStack stack) {
        return marked(stack, cosmeticKey);
    }

    public boolean isLobbyButton(ItemStack stack) {
        return marked(stack, lobbyKey);
    }

    public boolean isSettingsButton(ItemStack stack) {
        return marked(stack, settingsKey);
    }

    public boolean isPersonalButton(ItemStack stack) {
        return marked(stack, personalKey);
    }

    private boolean marked(ItemStack stack, NamespacedKey key) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(key, PersistentDataType.STRING);
    }

    private ItemStack gear(Material material) {
        return gear(material, java.util.Map.of());
    }

    private ItemStack gear(Material material,
                           java.util.Map<org.bukkit.enchantments.Enchantment, Integer> enchants) {
        if (material == null || material == Material.AIR) {
            return new ItemStack(Material.AIR);
        }
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            boolean changed = false;
            if (plugin.settings().kitUnbreakable() && material.getMaxDurability() > 0) {
                meta.setUnbreakable(true);
                meta.addItemFlags(ItemFlag.HIDE_UNBREAKABLE, ItemFlag.HIDE_ATTRIBUTES);
                changed = true;
            }
            if (enchants != null && !enchants.isEmpty()) {
                for (var entry : enchants.entrySet()) {
                    meta.addEnchant(entry.getKey(), entry.getValue(), true);
                }
                changed = true;
            }
            if (changed) {
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }
}
