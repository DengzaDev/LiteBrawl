package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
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

import java.util.ArrayList;
import java.util.List;

/** 地图设置向导：把常用命令集中到一个可点击的 GUI。 */
public final class MapWizardGui implements Listener {

    private static final int SLOT_INFO = 4;
    private static final int SLOT_SPAWN = 10;
    private static final int SLOT_SCAN = 12;
    private static final int SLOT_CORNER_A = 14;
    private static final int SLOT_CORNER_B = 15;
    private static final int SLOT_RESET_TOGGLE = 16;
    private static final int SLOT_SNAPSHOT = 20;
    private static final int SLOT_RESET = 22;
    private static final int SLOT_VALIDATE = 24;
    private static final int SLOT_CLOSE = 26;

    private final LiteBrawlPlugin plugin;
    private final NamespacedKey actionKey;

    public MapWizardGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "map_wizard_action");
    }

    public void open(Player player) {
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>没有激活地图，先使用 </red><white>/maps create</white>");
            return;
        }
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, 27,
                Msg.mini("<dark_gray>地图设置向导</dark_gray>"));
        holder.inventory = inventory;
        inventory.setItem(SLOT_INFO, infoItem(map));
        inventory.setItem(SLOT_SPAWN, action(Material.COMPASS, "<green>设置大厅出生点</green>",
                "<gray>以你当前脚下位置作为大厅出生点</gray>", "spawn"));
        inventory.setItem(SLOT_SCAN, action(Material.EMERALD_BLOCK, "<aqua>扫描出生方块</aqua>",
                "<gray>扫描配置的出生方块并记录随机出生点</gray>", "scan"));
        inventory.setItem(SLOT_CORNER_A, action(Material.RED_DYE, "<red>设置区域角点 1</red>",
                "<gray>以当前方块位置作为区域角点 A</gray>", "corner_a"));
        inventory.setItem(SLOT_CORNER_B, action(Material.BLUE_DYE, "<blue>设置区域角点 2</blue>",
                "<gray>以当前方块位置作为区域角点 B</gray>", "corner_b"));
        inventory.setItem(SLOT_RESET_TOGGLE,
                action(map.regionResetEnabled() ? Material.LIME_DYE : Material.GRAY_DYE,
                        "<gold>区域重置：" + (map.regionResetEnabled()
                                ? "<green>开启</green>" : "<red>关闭</red>") + "</gold>",
                        "<gray>换出地图时自动恢复快照</gray>", "toggle_reset"));
        inventory.setItem(SLOT_SNAPSHOT, action(Material.WRITABLE_BOOK, "<yellow>保存区域快照</yellow>",
                "<gray>保存当前区域方块作为重置基线</gray>", "snapshot"));
        inventory.setItem(SLOT_RESET, action(Material.TNT, "<red>立即重置区域</red>",
                "<gray>清空并恢复最近一次快照</gray>", "reset"));
        inventory.setItem(SLOT_VALIDATE, action(Material.SPYGLASS, "<light_purple>验证地图配置</light_purple>",
                "<gray>检查世界、出生点和区域是否可用</gray>", "validate"));
        inventory.setItem(SLOT_CLOSE, action(Material.BARRIER, "<red>关闭</red>", "", "close"));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getItemMeta() == null) {
            return;
        }
        String action = clicked.getItemMeta().getPersistentDataContainer()
                .get(actionKey, PersistentDataType.STRING);
        if (action == null) {
            return;
        }
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null) {
            player.closeInventory();
            return;
        }
        switch (action) {
            case "spawn" -> {
                plugin.maps().setSpawn(player.getLocation());
                replyAndReopen(player, "<green>大厅出生点已更新。</green>");
            }
            case "scan" -> {
                player.closeInventory();
                plugin.maps().scanActive(new EmeraldScanner.Callback() {
                    @Override
                    public void done(List<int[]> points) {
                        map.setSpawnPoints(points);
                        plugin.maps().save();
                        PlatformScheduler.runEntity(plugin, player, () -> Msg.info(player,
                                plugin.settings().prefix(),
                                "<green>扫描完成，记录 %count% 个出生点。</green>",
                                "count", String.valueOf(points.size())));
                    }

                    @Override
                    public void failed(String reason) {
                        PlatformScheduler.runEntity(plugin, player, () -> Msg.info(player,
                                plugin.settings().prefix(), "<red>扫描失败：%reason%</red>",
                                "reason", reason));
                    }
                });
            }
            case "corner_a" -> {
                String error = plugin.maps().setRegionCorner(1, player.getLocation());
                reply(player, error, error == null ? "<green>已设置区域角点 1。</green>"
                        : "<red>%error%</red>");
            }
            case "corner_b" -> {
                String error = plugin.maps().setRegionCorner(2, player.getLocation());
                reply(player, error, error == null ? "<green>已设置区域角点 2。</green>"
                        : "<red>%error%</red>");
            }
            case "toggle_reset" -> {
                boolean next = !map.regionResetEnabled();
                String error = plugin.maps().setRegionResetEnabled(next);
                reply(player, error, error == null
                        ? "<green>区域重置已" + (next ? "开启" : "关闭") + "。</green>"
                        : "<red>%error%</red>");
            }
            case "snapshot" -> {
                player.closeInventory();
                plugin.regions().captureAsync(map,
                        result -> PlatformScheduler.runEntity(plugin, player, () -> {
                            Msg.info(player, plugin.settings().prefix(), result.success()
                                    ? "<green>%message%</green>" : "<red>%message%</red>",
                                    "message", result.message());
                            if (player.isOnline()) {
                                open(player);
                            }
                        }));
            }
            case "reset" -> {
                player.closeInventory();
                plugin.regions().resetMapAsync(map,
                        result -> PlatformScheduler.runEntity(plugin, player, () -> {
                            Msg.info(player, plugin.settings().prefix(), result.success()
                                    ? "<green>%message%</green>" : "<red>%message%</red>",
                                    "message", result.message());
                            if (player.isOnline()) {
                                open(player);
                            }
                        }));
            }
            case "validate" -> {
                player.closeInventory();
                validate(player, map);
            }
            case "close" -> player.closeInventory();
            default -> {
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    private void replyAndReopen(Player player, String message) {
        Msg.info(player, plugin.settings().prefix(), message);
        open(player);
    }

    private void reply(Player player, String error, String message) {
        if (error == null) {
            Msg.info(player, plugin.settings().prefix(), message);
        } else {
            Msg.info(player, plugin.settings().prefix(), message, "error", error);
        }
        open(player);
    }

    private void validate(Player player, LiteMap map) {
        List<String> errors = new ArrayList<>();
        if (map.world() == null) {
            errors.add("世界未加载: " + map.worldName());
        }
        if (!map.hasSpawn()) {
            errors.add("还没有设置大厅出生点");
        }
        if (map.spawnPoints().isEmpty()) {
            errors.add("还没有扫描随机出生方块");
        }
        MapRegion region = map.region();
        if (region == null) {
            errors.add("还没有设置完整区域角点");
        } else if (map.world() != null && (region.minY() < map.world().getMinHeight()
                || region.maxY() >= map.world().getMaxHeight())) {
            errors.add("区域高度超出世界范围");
        }
        if (region != null && region.volume() > plugin.settings().mapRegionMaxBlocks()) {
            errors.add("区域超过方块上限 " + plugin.settings().mapRegionMaxBlocks());
        }
        if (map.regionResetEnabled() && !plugin.regions().hasSnapshot(map.id())) {
            errors.add("区域重置已开启，但还没有保存快照");
        }
        if (errors.isEmpty()) {
            Msg.info(player, plugin.settings().prefix(), "<green>地图配置验证通过。</green>");
        } else {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>发现 %count% 个问题：</red><newline><gray>· %issues%</gray>",
                    "count", String.valueOf(errors.size()),
                    "issues", String.join("<newline>· ", errors));
        }
    }

    private ItemStack infoItem(LiteMap map) {
        ItemStack stack = new ItemStack(Material.MAP);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini("<gold>" + map.displayName() + "</gold>"));
            List<String> lore = new ArrayList<>();
            lore.add("<gray>ID：<white>" + map.id() + "</white></gray>");
            lore.add("<gray>世界：<white>" + map.worldName() + "</white></gray>");
            lore.add("<gray>大厅出生点：" + (map.hasSpawn()
                    ? "<green>已设置</green>" : "<red>未设置</red>") + "</gray>");
            lore.add("<gray>随机出生点：<white>" + map.spawnPoints().size() + "</white> 个</gray>");
            MapRegion region = map.region();
            lore.add("<gray>区域：" + (region == null ? "<red>未设置"
                    : "<white>" + region.describe() + "</white>（" + region.volume() + " 方块）") + "</gray>");
            lore.add("<gray>区域重置：" + (map.regionResetEnabled()
                    ? "<green>开启</green>" : "<red>关闭</red>") + "</gray>");
            lore.add("<gray>快照：" + (plugin.regions().hasSnapshot(map.id())
                    ? "<green>已保存</green>" : "<red>未保存</red>") + "</gray>");
            meta.lore(lore.stream().map(Msg::mini).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack action(Material material, String name, String lore, String action) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            if (lore != null && !lore.isBlank()) {
                meta.lore(List.of(Msg.mini(lore)));
            }
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
