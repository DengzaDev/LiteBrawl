package com.litebrawl.settings;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.cosmetic.Cosmetic;
import com.litebrawl.cosmetic.CosmeticType;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * 个人设置：物品栏预设 + 外观（名字样式 / 称号 / 各种特效）。
 *
 * <p>外观那一排是「点一下切到下一个」，已购买的循环切换，切到末尾就是卸下，
 * 这样不用为每个类型再开子界面。</p>
 */
public final class PersonalGui implements Listener {

    private static final int SIZE = 36;
    private static final int SLOT_CLEAR = 35;

    private static final CosmeticType[] CATEGORIES = {
            CosmeticType.NAME_STYLE,
            CosmeticType.TITLE,
            CosmeticType.KILL_MESSAGE,
            CosmeticType.DEATH_MESSAGE,
            CosmeticType.KILL_EFFECT,
            CosmeticType.CHAT_EFFECT
    };

    private final LiteBrawlPlugin plugin;

    public PersonalGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private final List<String> layoutIds = new ArrayList<>();

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini(plugin.messages().text(player, "gui.personal.title")));
        holder.inventory = inventory;

        // 第一排：物品栏预设
        int slot = 0;
        String current = plugin.playerSettings().layout(player);
        for (var layout : plugin.settings().layouts()) {
            if (slot >= 9) {
                break;
            }
            inventory.setItem(slot, layoutItem(player, layout, layout.id().equalsIgnoreCase(current)));
            holder.layoutIds.add(layout.id());
            slot++;
        }

        // 第二排：外观类别
        int index = 9;
        for (CosmeticType type : CATEGORIES) {
            inventory.setItem(index++, cosmeticItem(player, type));
        }

        // 第三排：自己调物品栏槽位
        inventory.setItem(18, slotItem(player, "sword", "gui.personal.item.sword", Material.IRON_SWORD));
        inventory.setItem(19, slotItem(player, "bow", "gui.personal.item.bow", Material.BOW));
        inventory.setItem(20, slotItem(player, "arrows", "gui.personal.item.arrows", Material.ARROW));
        inventory.setItem(21, slotItem(player, "food", "gui.personal.item.food", Material.COOKED_BEEF));
        inventory.setItem(23, botsItem(player));
        inventory.setItem(25, simple(player, Material.BOOK, "gui.personal.item.board",
                "gui.personal.board-lore.left",
                "gui.personal.board-lore.right",
                "gui.personal.board-lore.open"));

        ItemStack clear = new ItemStack(Material.BARRIER);
        ItemMeta meta = clear.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(player, "gui.personal.item.clear")));
            clear.setItemMeta(meta);
        }
        inventory.setItem(SLOT_CLEAR, clear);

        player.openInventory(inventory);
    }

    private ItemStack layoutItem(Player viewer, com.litebrawl.Settings.KitLayout layout, boolean selected) {
        ItemStack stack = new ItemStack(selected ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini((selected ? "<green>" : "<gray>") + layout.name()));
            meta.lore(List.of(
                    Msg.mini(plugin.messages().text(viewer, "gui.personal.layout.lore",
                            "sword", String.valueOf(layout.slot("sword", 0)),
                            "bow", String.valueOf(layout.slot("bow", 1)),
                            "arrows", String.valueOf(layout.slot("arrows", 2)),
                            "food", String.valueOf(layout.slot("food", 3)))),
                    Msg.mini(plugin.messages().text(viewer, selected
                            ? "gui.personal.layout.selected" : "gui.personal.layout.unselected"))
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** 单个物品的槽位调节项。 */
    private ItemStack slotItem(Player viewer, String key, String labelKey, Material material) {
        int slot = plugin.playerSettings().slot(viewer, key, switch (key) {
            case "bow" -> 1;
            case "arrows" -> 2;
            case "food" -> 3;
            default -> 0;
        });
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(viewer, "gui.personal.slot.name",
                    "label", plugin.messages().text(viewer, labelKey),
                    "slot", String.valueOf(slot + 1))));
            meta.lore(List.of(
                    Msg.mini(plugin.messages().text(viewer, "gui.personal.slot.lore",
                            "slot", String.valueOf(slot))),
                    Msg.mini(plugin.messages().text(viewer, "gui.personal.slot.hint"))
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** 假人开关。 */
    private ItemStack botsItem(Player viewer) {
        boolean on = plugin.playerSettings().bots(viewer);
        ItemStack stack = new ItemStack(on ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(viewer, "gui.personal.bots.name")));
            meta.lore(List.of(
                    Msg.mini(plugin.messages().text(viewer,
                            on ? "gui.personal.bots.lore.on" : "gui.personal.bots.lore.off")),
                    Msg.mini(plugin.messages().text(viewer, "gui.personal.bots.hint"))
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack simple(Player viewer, Material material, String nameKey, String... loreKeys) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(viewer, nameKey)));
            List<Component> lore = new ArrayList<>();
            for (String loreKey : loreKeys) {
                lore.add(Msg.mini(plugin.messages().text(viewer, loreKey)));
            }
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack cosmeticItem(Player viewer, CosmeticType type) {
        String current = plugin.profiles().get(viewer).equippedCosmetic(type.name());
        Cosmetic equipped = plugin.cosmetics().get(current);
        long owned = plugin.cosmetics().ownedOf(viewer).stream()
                .filter(c -> c.type() == type).count();

        ItemStack stack = new ItemStack(equipped == null ? Material.GRAY_DYE : Material.LIME_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<white>"
                    + plugin.messages().text(viewer, "cosmetic.type." + type.name()) + "</white>"));
            List<String> lore = new ArrayList<>();
            lore.add(equipped == null
                    ? plugin.messages().text(viewer, "gui.personal.cosmetic.none")
                    : plugin.messages().text(viewer, "gui.personal.cosmetic.current",
                    "name", equipped.name()));
            lore.add(plugin.messages().text(viewer, "gui.personal.cosmetic.owned",
                    "count", String.valueOf(owned)));
            lore.add(plugin.messages().text(viewer, owned == 0
                    ? "gui.personal.cosmetic.not-owned" : "gui.personal.cosmetic.switch"));
            meta.lore(lore.stream().map(Msg::mini).toList());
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

        if (slot < 9 && slot < holder.layoutIds.size()) {
            String id = holder.layoutIds.get(slot);
            plugin.playerSettings().setLayout(player, id);
            plugin.messages().send(player, "gui.personal.msg.layout-switched",
                    "name", plugin.settings().layout(id).name());
            open(player);
            return;
        }

        if (slot >= 9 && slot < 9 + CATEGORIES.length) {
            cycle(player, CATEGORIES[slot - 9]);
            open(player);
            return;
        }

        if (slot == 25) {
            player.closeInventory();
            plugin.boardPanel().open(player);
            return;
        }

        if (slot == 23) {
            boolean on = plugin.playerSettings().toggle(player,
                    PlayerSettingsService.KEY_BOTS, true);
            plugin.bots().refreshVisibility(player);
            plugin.messages().send(player, on
                    ? "gui.personal.msg.bots-on" : "gui.personal.msg.bots-off");
            open(player);
            return;
        }

        if (slot >= 18 && slot <= 21) {
            String key = switch (slot) {
                case 18 -> "sword";
                case 19 -> "bow";
                case 20 -> "arrows";
                default -> "food";
            };
            int current = plugin.playerSettings().slot(player, key, 0);
            plugin.playerSettings().setSlot(player, key, (current + 1) % 9);
            open(player);
            return;
        }

        if (slot == SLOT_CLEAR) {
            for (CosmeticType type : CosmeticType.values()) {
                plugin.cosmetics().unequip(player, type);
            }
            plugin.display().refresh(player);
            plugin.messages().send(player, "gui.personal.msg.cleared");
            open(player);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    /** 在已拥有的同类外观之间循环，越界表示卸下。 */
    private void cycle(Player player, CosmeticType type) {
        List<Cosmetic> owned = plugin.cosmetics().ownedOf(player).stream()
                .filter(c -> c.type() == type)
                .toList();
        if (owned.isEmpty()) {
            plugin.messages().send(player, "gui.personal.msg.no-cosmetic");
            return;
        }
        String current = plugin.profiles().get(player).equippedCosmetic(type.name());
        int index = -1;
        for (int i = 0; i < owned.size(); i++) {
            if (owned.get(i).id().equals(current)) {
                index = i;
                break;
            }
        }
        int next = index + 1;
        if (next >= owned.size()) {
            plugin.cosmetics().unequip(player, type);
            plugin.messages().send(player, "gui.personal.msg.unequipped",
                    "type", plugin.messages().text(player, "cosmetic.type." + type.name()));
        } else {
            plugin.cosmetics().equip(player, owned.get(next).id());
            plugin.messages().send(player, "gui.personal.msg.equipped",
                    "name", Msg.plain(Msg.mini(owned.get(next).name())));
        }
        plugin.display().refresh(player);
    }
}
