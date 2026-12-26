package com.litebrawl.extensions.fullbag;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.extension.ExtensionContext;
import com.litebrawl.extension.LiteBrawlExtension;
import com.litebrawl.util.Msg;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/** 完整背包布局、立即重生和重生后自动购买扩展入口。 */
public final class FullInventoryRespawnExtension implements LiteBrawlExtension,
        CommandExecutor, TabCompleter {

    private static final int CONFIG_VERSION = 5;
    private static final List<String> SUBCOMMANDS =
            List.of("open", "apply", "reset", "status", "reload");
    private static final List<String> BUY_SUBCOMMANDS =
            List.of("open", "test", "mode", "reset", "status");

    private ExtensionContext context;
    private LiteBrawlPlugin plugin;
    private FullBagService layout;
    private AutoBuyService autoBuy;
    private FullBagEditorGui editor;
    private AutoBuyEditorGui autoBuyEditor;
    private RoomStatsService roomStats;
    private RoomCommand roomCommand;

    @Override
    public void onEnable(ExtensionContext context) {
        this.context = context;
        this.plugin = context.plugin();
        int previousConfigVersion = context.config().getInt("config-version", 0);
        loadDefaults();
        migrateConfig(previousConfigVersion);

        this.layout = new FullBagService(this);
        this.autoBuy = new AutoBuyService(this);
        this.editor = new FullBagEditorGui(this);
        this.autoBuyEditor = new AutoBuyEditorGui(this);
        this.roomStats = new RoomStatsService(this);
        this.roomCommand = new RoomCommand(this, roomStats);
        autoBuy.reload();

        context.registerListener(editor);
        context.registerListener(autoBuyEditor);
        context.registerListener(new PersonalGuiBridge(this));
        context.registerListener(new RespawnListener(this));
        context.registerListener(roomStats);
        context.registerCommand(
                "lbfullbag",
                "编辑完整背包、立即重生与重生后自动购买",
                "/lbfullbag [open|apply|reset|status|reload]",
                List.of("fbag"),
                this,
                this);
        context.registerCommand(
                "lbrespawnbuy",
                "设置重生后自动购买的商品",
                "/lbrespawnbuy [open|reset|status]",
                List.of("lbbuy"),
                this,
                this);
        context.registerCommand(
                "lbroom",
                "私人房间扩展工具",
                "/lbroom status|stats|code|ready|start|countdown|heal|kit|title|tp",
                List.of("lbr"),
                roomCommand,
                roomCommand);
        roomStats.start();
        roomCommand.start();
        logger().info("完整背包与重生扩展已启用");
    }

    @Override
    public void onDisable() {
        if (roomCommand != null) {
            roomCommand.stop();
        }
        if (roomStats != null) {
            roomStats.stop();
        }
    }

    /**
     * v1 默认把两个入口放在 33/35；主插件私人房间也使用 33。
     * 升级后迁移到 35/36，避免私人房间入口覆盖扩展按钮。
     */
    private void migrateConfig(int previousVersion) {
        if (previousVersion >= CONFIG_VERSION) {
            return;
        }
        boolean slotsChanged = false;
        boolean autoBuyDefaultsAdded = false;
        boolean autoBuyDelayChanged = false;
        int fullBagSlot = context.config().getInt("editor.button-slot", 35);
        int migratedFullBagSlot = migrateFullBagSlot(fullBagSlot);
        if (migratedFullBagSlot != fullBagSlot) {
            context.config().set("editor.button-slot", migratedFullBagSlot);
            slotsChanged = true;
        }
        int autoBuySlot = context.config().getInt("auto-buy.button-slot", 36);
        int migratedAutoBuySlot = migrateAutoBuySlot(autoBuySlot);
        if (migratedAutoBuySlot != autoBuySlot) {
            context.config().set("auto-buy.button-slot", migratedAutoBuySlot);
            slotsChanged = true;
        }
        if (needsDefaultAutoBuyItems(previousVersion,
                context.config().getBoolean("auto-buy.enabled", true),
                context.config().getStringList("auto-buy.items"))) {
            context.config().set("auto-buy.items",
                    List.of("golden_apple", "healing"));
            context.config().set("auto-buy.require-full-balance", false);
            autoBuyDefaultsAdded = true;
        }
        int delay = context.config().getInt("auto-buy.delay-ticks", 0);
        if (previousVersion < 5 && delay > 0 && delay <= 2) {
            context.config().set("auto-buy.delay-ticks", 0);
            autoBuyDelayChanged = true;
        }
        context.config().set("config-version", CONFIG_VERSION);
        if (slotsChanged) {
            logger().info("已迁移个人设置入口槽位：完整背包 33→35，重生购买 35→36");
        }
        if (autoBuyDefaultsAdded) {
            logger().info("已为空的自动购买列表补充默认商品 golden_apple、healing");
        }
        if (autoBuyDelayChanged) {
            logger().info("自动购买延迟已调整为 0 tick，确保重生时立即结算并进入本次开局");
        }
        context.saveConfig();
    }

    static int migrateFullBagSlot(int slot) {
        return slot == 33 ? 35 : slot;
    }

    static int migrateAutoBuySlot(int slot) {
        return slot == 35 ? 36 : slot;
    }

    static boolean needsDefaultAutoBuyItems(int previousVersion, boolean enabled,
                                            List<String> items) {
        return previousVersion < 3 && enabled && (items == null || items.isEmpty());
    }

    private void loadDefaults() {
        try (InputStream input = getClass().getResourceAsStream("/config.yml")) {
            if (input == null) {
                return;
            }
            YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
            context.config().setDefaults(defaults);
            context.config().options().copyDefaults(true);
            context.saveConfig();
        } catch (IOException | RuntimeException ex) {
            logger().warning("读取扩展默认配置失败: " + ex.getMessage());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("lbrespawnbuy")) {
            return handleBuyCommand(sender, args);
        }
        String sub = args.length == 0 ? "open" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            reloadExtensionConfig(sender);
            return true;
        }
        if (sub.equals("status")) {
            status(sender);
            return true;
        }

        Player player = sender instanceof Player value ? value : null;
        if (player == null) {
            Msg.send(sender, "<red>该子命令只能由玩家执行。</red>");
            return true;
        }
        switch (sub) {
            case "open" -> editor.open(player);
            case "apply" -> {
                if (!plugin.game().isPlaying(player)) {
                    Msg.info(player, plugin.settings().prefix(),
                            "<yellow>只有进入战场并收到基础装备后才能手动重排布局。</yellow>");
                    return true;
                }
                FullBagService.ApplyResult result = layout.apply(player);
                if (!result.applied()) {
                    Msg.info(player, plugin.settings().prefix(),
                            "<yellow>当前没有可应用的完整背包布局或基础装备。</yellow>");
                } else {
                    Msg.info(player, plugin.settings().prefix(),
                            "<green>已重排 %count% 件基础装备</green>",
                            "count", String.valueOf(result.moved()));
                }
            }
            case "reset" -> {
                layout.reset(player);
                Msg.info(player, plugin.settings().prefix(),
                        "<green>已清除完整背包与自动购买商品的位置设置。</green>");
            }
            default -> usage(sender);
        }
        return true;
    }

    private boolean handleBuyCommand(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "open" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("status")) {
            buyStatus(sender);
            return true;
        }

        Player player = sender instanceof Player value ? value : null;
        if (player == null) {
            Msg.send(sender, "<red>该子命令只能由玩家执行。</red>");
            return true;
        }
        switch (sub) {
            case "open" -> autoBuyEditor.open(player);
            case "test" -> autoBuy.purchaseNow(player);
            case "mode" -> {
                AutoBuyService.Timing timing = args.length < 2
                        ? null : AutoBuyService.Timing.parse(args[1]);
                if (timing == null) {
                    Msg.send(sender, "<gray>/lbrespawnbuy mode <after-death|always></gray>");
                    return true;
                }
                autoBuy.setPlayerTiming(player, timing);
                Msg.info(player, plugin.settings().prefix(),
                        "<green>自动购买时机已设置为</green> <white>%timing%</white>",
                        "timing", timing.label());
            }
            case "reset" -> {
                autoBuy.resetPlayerSettings(player);
                Msg.info(player, plugin.settings().prefix(),
                        "<green>已清除个人重生购买方案，恢复使用管理员默认设置。</green>");
            }
            default -> Msg.send(sender,
                    "<gray>/lbrespawnbuy [open|test|mode <after-death|always>|reset|status]</gray>");
        }
        return true;
    }

    private void buyStatus(CommandSender sender) {
        if (sender instanceof Player player) {
            List<String> names = autoBuy.itemsFor(player).stream()
                    .map(item -> Msg.plain(Msg.mini(item.name())))
                    .toList();
            Msg.send(sender,
                    "<gold>重生自动购买</gold><newline>"
                            + "<gray>管理员总开关：</gray><white>%master%</white><newline>"
                            + "<gray>个人开关：</gray><white>%enabled%</white><newline>"
                            + "<gray>购买时机：</gray><white>%timing%</white><newline>"
                            + "<gray>方案来源：</gray><white>%source%</white><newline>"
                            + "<gray>已选商品：</gray><white>%items%</white><newline>"
                            + "<gray>待发队列：</gray><white>%pending%</white> <gray>件</gray>",
                    "master", String.valueOf(autoBuy.masterEnabled()),
                    "enabled", String.valueOf(autoBuy.playerEnabled(player)),
                    "timing", autoBuy.timing(player).label(),
                    "source", autoBuy.hasCustomPlayerSettings(player) ? "个人方案" : "管理员默认",
                    "items", names.isEmpty() ? "无" : String.join("、", names),
                    "pending", String.valueOf(plugin.shop().pendingCount(player)));
            return;
        }
        Msg.send(sender,
                "<gold>重生自动购买</gold><newline>"
                        + "<gray>管理员总开关：</gray><white>%master%</white><newline>"
                        + "<gray>默认商品数：</gray><white>%count%</white>",
                "master", String.valueOf(autoBuy.masterEnabled()),
                "count", String.valueOf(autoBuy.configuredCount()));
    }

    private void reloadExtensionConfig(CommandSender sender) {
        if (!sender.hasPermission("litebrawl.extension")) {
            Msg.send(sender, "<red>你没有权限重读扩展配置。</red>");
            return;
        }
        try {
            context.config().load(new File(context.dataFolder(), "config.yml"));
            migrateConfig(context.config().getInt("config-version", 0));
            autoBuy.reload();
            Msg.send(sender, "<green>完整背包与重生扩展配置已重读。</green>");
        } catch (Exception ex) {
            logger().warning("重读扩展配置失败: " + ex.getMessage());
            Msg.send(sender, "<red>重读失败，请查看控制台日志。</red>");
        }
    }

    private void status(CommandSender sender) {
        String layoutText = sender instanceof Player player
                ? layout.current(player).asMap().toString()
                : "仅玩家可查看个人布局";
        Msg.send(sender,
                "<gold>完整背包与重生扩展</gold><newline>"
                        + "<gray>立即重生：</gray><white>%immediate%</white><newline>"
                        + "<gray>自动购买：</gray><white>%buy%</white>"
                        + "<gray>（有效商品 %items% 件）</gray><newline>"
                        + "<gray>个人布局：</gray><white>%layout%</white>",
                "immediate", String.valueOf(
                        config().getBoolean("immediate-respawn.enabled", true)),
                "buy", String.valueOf(config().getBoolean("auto-buy.enabled", false)),
                "items", String.valueOf(autoBuy.configuredCount()),
                "layout", layoutText);
    }

    private void usage(CommandSender sender) {
        Msg.send(sender, "<gray>/lbfullbag [open|apply|reset|status|reload]</gray>");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                      String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("lbrespawnbuy")
                && args.length == 2
                && args[0].equalsIgnoreCase("mode")) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return List.of("after-death", "always").stream()
                    .filter(value -> value.startsWith(prefix))
                    .toList();
        }
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> source = command.getName().equalsIgnoreCase("lbrespawnbuy")
                ? BUY_SUBCOMMANDS : SUBCOMMANDS;
        return source.stream()
                .filter(value -> value.startsWith(prefix))
                .toList();
    }

    public LiteBrawlPlugin plugin() {
        return plugin;
    }

    public org.bukkit.configuration.file.FileConfiguration config() {
        return context.config();
    }

    public Logger logger() {
        return context.logger();
    }

    public FullBagService layout() {
        return layout;
    }

    public AutoBuyService autoBuy() {
        return autoBuy;
    }

    FullBagEditorGui editor() {
        return editor;
    }

    AutoBuyEditorGui autoBuyEditor() {
        return autoBuyEditor;
    }

    void runSync(Runnable task) {
        context.runSync(task);
    }

    void runSyncLater(long delayTicks, Runnable task) {
        context.runSyncLater(delayTicks, task);
    }
}
