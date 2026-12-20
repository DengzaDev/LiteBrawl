package com.litebrawl.settings;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.cosmetic.Cosmetic;
import com.litebrawl.cosmetic.CosmeticType;
import com.litebrawl.util.Msg;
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
 * <p>外观类别分两排居中展示，点击后进入对应分类外观管理界面。</p>
 */
public final class PersonalGui implements Listener {

    private static final int SIZE = 54;
    private static final int SLOT_CLEAR = 49;
    private static final int SLOT_PRIVATE_ROOM = 33;
    private static final int[] CATEGORY_SLOTS = {
            10, 11, 12, 13, 14,
            19, 20, 21, 22, 23
    };

    private static final CosmeticType[] CATEGORIES = {
            CosmeticType.NAME_STYLE,
            CosmeticType.TITLE,
            CosmeticType.KILL_MESSAGE,
            CosmeticType.DEATH_MESSAGE,
            CosmeticType.KILL_EFFECT,
            CosmeticType.HIT_EFFECT,
            CosmeticType.DEATH_EFFECT,
            CosmeticType.SPAWN_EFFECT,
            CosmeticType.PROJECTILE_TRAIL,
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
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再打开个人设置。</red>");
            return;
        }
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Msg.mini("<dark_gray>个人设置"));
        holder.inventory = inventory;
        decorate(inventory);

        // 第一排：物品栏预设
        int slot = 0;
        String current = plugin.playerSettings().layout(player);
        for (var layout : plugin.settings().layouts()) {
            if (slot >= 9) {
                break;
            }
            inventory.setItem(slot, layoutItem(layout, layout.id().equalsIgnoreCase(current)));
            holder.layoutIds.add(layout.id());
            slot++;
        }

        // 中上部：外观类别（5 + 5 居中排列）
        for (int i = 0; i < CATEGORIES.length && i < CATEGORY_SLOTS.length; i++) {
            inventory.setItem(CATEGORY_SLOTS[i], cosmeticItem(player, CATEGORIES[i]));
        }

        // 第三排：自己调物品栏槽位
        inventory.setItem(27, slotItem(player, "sword", "剑", Material.IRON_SWORD));
        inventory.setItem(28, slotItem(player, "bow", "弓", Material.BOW));
        inventory.setItem(29, slotItem(player, "arrows", "箭", Material.ARROW));
        inventory.setItem(30, slotItem(player, "food", "食物", Material.COOKED_BEEF));
        if (plugin.features().weaponRename()) {
            inventory.setItem(31, weaponNameItem(player));
        }
        inventory.setItem(32, botsItem(player));
        inventory.setItem(34, simple(Material.BOOK, "<gold>排行榜面板</gold>",
                "<gray>左键切时间维度</gray>", "<gray>右键反向 / Shift 切统计项</gray>", "<yellow>点击打开</yellow>"));
        if (showPrivateRoomEntry(player)) {
            inventory.setItem(SLOT_PRIVATE_ROOM, privateRoomItem(player));
        }

        ItemStack clear = new ItemStack(Material.BARRIER);
        ItemMeta meta = clear.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<red>卸下全部外观</red>"));
            clear.setItemMeta(meta);
        }
        inventory.setItem(SLOT_CLEAR, clear);

        player.openInventory(inventory);
    }

    private void decorate(Inventory inventory) {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = filler.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(""));
            filler.setItemMeta(meta);
        }
        for (int i = 0; i < SIZE; i++) {
            inventory.setItem(i, filler.clone());
        }
    }

    private ItemStack layoutItem(com.litebrawl.Settings.KitLayout layout, boolean selected) {
        ItemStack stack = new ItemStack(selected ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini((selected ? "<green>" : "<gray>") + layout.name()));
            meta.lore(List.of(
                    Msg.mini("<gray>剑 <white>" + layout.slot("sword", 0) + "</white>"
                            + " · 弓 <white>" + layout.slot("bow", 1) + "</white>"
                            + " · 箭 <white>" + layout.slot("arrows", 2) + "</white>"
                            + " · 食物 <white>" + layout.slot("food", 3) + "</white></gray>"),
                    Msg.mini(selected ? "<green>当前使用</green>" : "<yellow>点击使用</yellow>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** 单个物品的槽位调节项。 */
    private ItemStack slotItem(Player player, String key, String label, Material material) {
        int slot = plugin.playerSettings().slot(player, key, switch (key) {
            case "bow" -> 1;
            case "arrows" -> 2;
            case "food" -> 3;
            default -> 0;
        });
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<white>" + label + "</white> <dark_gray>·</dark_gray> <yellow>第 "
                    + (slot + 1) + " 格</yellow>"));
            meta.lore(List.of(
                    Msg.mini("<gray>值 <white>" + slot + "</white>（0-8）</gray>"),
                    Msg.mini("<yellow>点击切到下一格</yellow>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** 假人开关。 */
    private ItemStack botsItem(Player player) {
        boolean on = plugin.playerSettings().bots(player);
        ItemStack stack = new ItemStack(on ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<white>显示假人</white>"));
            meta.lore(List.of(
                    Msg.mini(on ? "<green>已开启</green> <gray>（会被假人攻击）</gray>"
                            : "<red>已关闭</red> <gray>（看不见也不会被打）</gray>"),
                    Msg.mini("<dark_gray>点击切换</dark_gray>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack weaponNameItem(Player player) {
        String sword = plugin.profiles().get(player).setting("weapon-name-sword", "");
        String bow = plugin.profiles().get(player).setting("weapon-name-bow", "");
        ItemStack stack = new ItemStack(Material.NAME_TAG);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<gold>自定义武器名称</gold>"));
            meta.lore(List.of(
                    net.kyori.adventure.text.Component.text(
                            "剑：" + (sword.isBlank() ? "未设置" : sword)),
                    net.kyori.adventure.text.Component.text(
                            "弓：" + (bow.isBlank() ? "未设置" : bow)),
                    Msg.mini("<gray>首次 499，之后每次 99</gray>"),
                    Msg.mini("<yellow>点击查看命令</yellow>")
            ));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack simple(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(java.util.Arrays.stream(lore).map(Msg::mini).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack cosmeticItem(Player player, CosmeticType type) {
        String current = plugin.profiles().get(player).equippedCosmetic(type.name());
        Cosmetic equipped = plugin.cosmetics().get(current);
        long owned = plugin.cosmetics().ownedOf(player).stream()
                .filter(c -> c.type() == type).count();

        ItemStack stack = new ItemStack(equipped == null ? Material.GRAY_DYE : Material.LIME_DYE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<white>" + type.label() + "</white>"));
            List<String> lore = new ArrayList<>();
            lore.add(equipped == null
                    ? "<dark_gray>未装备</dark_gray>"
                    : "<gray>当前：</gray>" + equipped.name());
            lore.add("<dark_gray>已拥有 " + owned + " 个</dark_gray>");
            lore.add(owned == 0 ? "<red>还没买，去 /shop</red>" : "<yellow>点击切换下一个</yellow>");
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
            Msg.info(player, plugin.settings().prefix(),
                    "<green>物品栏预设已切换</green> <dark_gray>·</dark_gray> <white>%name%</white>"
                            + " <gray>(下一局生效)</gray>",
                    "name", plugin.settings().layout(id).name());
            open(player);
            return;
        }

        for (int i = 0; i < CATEGORY_SLOTS.length; i++) {
            if (slot == CATEGORY_SLOTS[i]) {
                player.closeInventory();
                plugin.cosmeticGui().openCategory(player, CATEGORIES[i], 0);
                return;
            }
        }

        if (slot == 34) {
            player.closeInventory();
            plugin.boardPanel().open(player);
            return;
        }

        if (slot == SLOT_PRIVATE_ROOM) {
            openPrivateRoomEntry(player);
            return;
        }

        if (slot == 32) {
            boolean on = plugin.playerSettings().toggle(player,
                    PlayerSettingsService.KEY_BOTS, true);
            plugin.bots().refreshVisibility(player);
            Msg.info(player, plugin.settings().prefix(), on
                    ? "<green>已开启假人</green> <gray>（会被假人攻击）</gray>"
                    : "<gray>已关闭假人，看不见也不会被打。</gray>");
            open(player);
            return;
        }

        if (slot == 31) {
            player.closeInventory();
            Msg.info(player, plugin.settings().prefix(),
                    "<gray>使用</gray> <white>/weaponname sword|bow <名称></white>"
                            + " <dark_gray>·</dark_gray> <gray>支持 &a &b &c &l</gray>");
            return;
        }

        if (slot >= 27 && slot <= 30) {
            String key = switch (slot) {
                case 27 -> "sword";
                case 28 -> "bow";
                case 29 -> "arrows";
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
            Msg.info(player, plugin.settings().prefix(), "<gray>已卸下全部外观。</gray>");
            open(player);
        }
    }

    private boolean showPrivateRoomEntry(Player player) {
        if (plugin.privateRooms() == null || !plugin.settings().privateRoomEnabled()
                || !player.hasPermission("litebrawl.private-room.create")) {
            return false;
        }
        return plugin.privateRooms().isInRoom(player) || !plugin.game().isPlaying(player);
    }

    private ItemStack privateRoomItem(Player player) {
        var room = plugin.privateRooms().roomOf(player.getUniqueId());
        if (room != null) {
            return simple(Material.NETHER_STAR, "<gold>私人房间管理</gold>",
                    "<gray>当前房间：<white>" + room.id() + "</white></gray>",
                    "<gray>成员：<white>" + room.members().size() + "</white> 人</gray>",
                    "<yellow>点击打开独立管理界面</yellow>");
        }
        var team = plugin.teams().teamOf(player.getUniqueId());
        if (team != null && !team.leader().equals(player.getUniqueId())) {
            return simple(Material.GRAY_DYE, "<gray>私人房间</gray>",
                    "<red>只有组队长可以创建私人房间</red>",
                    "<dark_gray>请让队长打开个人设置</dark_gray>");
        }
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return simple(Material.GRAY_DYE, "<gray>私人房间</gray>",
                    "<red>玩家数据尚未加载完成</red>");
        }
        var profile = plugin.profiles().get(player);
        long cost = plugin.settings().privateRoomCost();
        return profile.privateRoomUnlocked()
                ? simple(Material.ENDER_PEARL, "<gold>私人房间</gold>",
                "<green>已永久解锁</green>",
                "<gray>点击立即克隆当前地图</gray>",
                "<yellow>点击创建</yellow>")
                : simple(Material.ENDER_PEARL, "<gold>开通私人房间</gold>",
                "<gray>首次需要 <gold>" + cost + "</gold> 硬币</gray>",
                "<gray>当前硬币：<gold>" + profile.getCoins() + "</gold></gray>",
                profile.getCoins() >= cost
                        ? "<yellow>点击直接开通并创建</yellow>"
                        : "<red>硬币不足</red>");
    }

    private void openPrivateRoomEntry(Player player) {
        if (plugin.privateRooms() == null || !plugin.settings().privateRoomEnabled()
                || !player.hasPermission("litebrawl.private-room.create")) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>你没有创建私人房间的权限。</red>");
            return;
        }
        var room = plugin.privateRooms().roomOf(player.getUniqueId());
        if (room != null) {
            player.closeInventory();
            plugin.privateRoomGui().open(player);
            return;
        }
        if (plugin.game().isPlaying(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先回到公共大厅，再创建私人房间。</red>");
            return;
        }
        var team = plugin.teams().teamOf(player.getUniqueId());
        if (team != null && !team.leader().equals(player.getUniqueId())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>只有组队长可以创建私人房间。</red>");
            return;
        }
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>玩家数据尚未加载完成，请稍后重试。</red>");
            return;
        }
        var profile = plugin.profiles().get(player);
        long cost = plugin.settings().privateRoomCost();
        if (!profile.privateRoomUnlocked() && profile.getCoins() < cost) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>首次开通需要 <gold>%cost%</gold> 硬币，当前只有 <gold>%have%</gold>。</red>",
                    "cost", String.valueOf(cost), "have", String.valueOf(profile.getCoins()));
            return;
        }
        player.closeInventory();
        Msg.info(player, plugin.settings().prefix(),
                profile.privateRoomUnlocked()
                        ? "<gray>已永久解锁，正在克隆当前地图，请稍候…</gray>"
                        : "<gray>正在开通并克隆当前地图，请稍候…</gray>");
        plugin.privateRooms().create(player, result -> Msg.info(player, plugin.settings().prefix(),
                result.success() ? "<green>%message%</green>" : "<red>%message%</red>",
                "message", result.message()));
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
            Msg.info(player, plugin.settings().prefix(),
                    "<red>你还没有这个类型的外观，去 </red><white>/shop</white><red> 看看。</red>");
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
            Msg.info(player, plugin.settings().prefix(),
                    "<gray>已卸下 %type%</gray>", "type", type.label());
        } else {
            plugin.cosmetics().equip(player, owned.get(next).id());
            Msg.info(player, plugin.settings().prefix(),
                    "<green>已装备</green> <white>%name%</white>",
                    "name", Msg.plain(Msg.mini(owned.get(next).name())));
        }
        plugin.display().refresh(player);
    }
}
