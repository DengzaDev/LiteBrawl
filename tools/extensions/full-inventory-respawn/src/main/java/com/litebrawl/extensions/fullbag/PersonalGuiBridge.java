package com.litebrawl.extensions.fullbag;

import com.litebrawl.util.Msg;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.Arrays;

/** 在主插件“个人设置”界面中注入完整背包和玩家购买方案入口。 */
public final class PersonalGuiBridge implements Listener {

    private static final int SIZE = 54;
    private static final int DEFAULT_FULLBAG_SLOT = 35;
    private static final int DEFAULT_AUTOBUY_SLOT = 36;
    private static final String ACTION_FULLBAG = "fullbag";
    private static final String ACTION_AUTOBUY = "autobuy";

    private final FullInventoryRespawnExtension extension;
    private final NamespacedKey actionKey;

    PersonalGuiBridge(FullInventoryRespawnExtension extension) {
        this.extension = extension;
        this.actionKey = new NamespacedKey(extension.plugin(), "fullbag_personal_button");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryOpen(InventoryOpenEvent event) {
        Inventory top = event.getInventory();
        if (top.getSize() != SIZE) {
            return;
        }
        String title = PlainTextComponentSerializer.plainText().serialize(event.getView().title());
        if (!"个人设置".equals(title)) {
            return;
        }

        if (extension.config().getBoolean("editor.show-in-personal-gui", true)) {
            inject(top, extension.config().getInt("editor.button-slot", DEFAULT_FULLBAG_SLOT),
                    DEFAULT_FULLBAG_SLOT,
                    button(Material.ENDER_CHEST, ACTION_FULLBAG, "<aqua>编辑完整背包</aqua>",
                            "<gray>在 36 格背包中移动剑、弓、箭和食物</gray>",
                            "<yellow>点击打开完整背包编辑器</yellow>"));
        }
        if (extension.config().getBoolean("auto-buy.show-in-personal-gui", true)) {
            inject(top, extension.config().getInt("auto-buy.button-slot", DEFAULT_AUTOBUY_SLOT),
                    DEFAULT_AUTOBUY_SLOT,
                    button(Material.GOLD_INGOT, ACTION_AUTOBUY, "<gold>重生自动购买</gold>",
                            "<gray>选择每次重生后自动购买的商品</gray>",
                            "<yellow>点击设置个人方案</yellow>"));
        }
    }

    private void inject(Inventory top, int rawSlot, int fallbackSlot, ItemStack button) {
        int preferred = clamp(rawSlot);
        if (putIfEmpty(top, preferred, button)) {
            return;
        }
        int fallback = clamp(fallbackSlot);
        if (fallback != preferred && putIfEmpty(top, fallback, button)) {
            return;
        }
        // 不覆盖私人房间等主插件按钮；仅在留空的普通槽位中继续寻找。
        for (int slot = DEFAULT_FULLBAG_SLOT; slot < SIZE - 1; slot++) {
            if (slot != preferred && slot != fallback && putIfEmpty(top, slot, button)) {
                return;
            }
        }
    }

    private boolean putIfEmpty(Inventory inventory, int slot, ItemStack button) {
        ItemStack current = inventory.getItem(slot);
        if (current != null && !current.getType().isAir() && !isBlankGlass(current)) {
            return false;
        }
        inventory.setItem(slot, button);
        return true;
    }

    /** 新版个人设置会先铺满空白玻璃板；这些格子可以被扩展入口安全替换。 */
    private boolean isBlankGlass(ItemStack stack) {
        if (stack.getType() != Material.GRAY_STAINED_GLASS_PANE) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null || meta.displayName() == null
                || Msg.plain(meta.displayName()).isBlank();
    }

    private int clamp(int slot) {
        return Math.max(0, Math.min(SIZE - 1, slot));
    }

    private ItemStack button(Material material, String action, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(Arrays.stream(lore).map(Msg::mini).toList());
            meta.getPersistentDataContainer().set(
                    actionKey, PersistentDataType.STRING, action);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private String actionOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? null
                : meta.getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }
        String action = actionOf(event.getCurrentItem());
        if (action == null) {
            return;
        }
        event.setCancelled(true);
        player.closeInventory();
        extension.runSync(() -> {
            if (!player.isOnline()) {
                return;
            }
            if (ACTION_FULLBAG.equals(action)) {
                extension.editor().open(player);
            } else if (ACTION_AUTOBUY.equals(action)) {
                extension.autoBuyEditor().open(player);
            }
        });
    }
}
