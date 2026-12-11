package com.litebrawl.command;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.board.BoardType;
import com.litebrawl.data.Profile;
import com.litebrawl.map.EmeraldScanner;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 所有命令的入口。 */
public final class RootCommand implements CommandExecutor, TabCompleter {

    private final LiteBrawlPlugin plugin;

    public RootCommand(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "litebrawl" -> admin(sender, args);
            case "maps" -> maps(sender, args);
            case "map" -> map(sender, args);
            case "shop" -> shop(sender);
            case "start" -> start(sender);
            case "stats" -> stats(sender, args);
            case "leaderboard" -> leaderboard(sender, args);
            case "sidebar" -> toggleSidebar(sender);
            case "team" -> team(sender, args);
            case "spawn" -> spawn(sender);
            case "board" -> board(sender);
            case "play" -> play(sender, args);
            case "vote" -> vote(sender, args);
            case "link" -> link(sender);
            case "cosmetic" -> cosmetic(sender, args);
            default -> {
            }
        }
        return true;
    }

    private void msg(CommandSender sender, String mini, String... placeholders) {
        // 前缀跟着收件人的语言走：语言文件里配了 prefix 就用它，没配才回落到 config.yml 的 prefix
        Msg.info(sender, plugin.messages().prefix(sender), mini, placeholders);
    }

    // ---------------- /litebrawl ----------------

    /** 管理类子命令的权限节点。 */
    public static final String PERMISSION_ADMIN = "litebrawl.admin";

    /**
     * 热更新子命令的权限节点：<b>单独一档</b>，与 litebrawl.admin 并列而不是包含。
     *
     * <p>理由：加载热更新 ≈ 给服务器装插件，权限应该比「改配置」更严一档。
     * 服主可以把 litebrawl.admin 给运营，但不给 litebrawl.hotfix。</p>
     */
    public static final String PERMISSION_HOTFIX = "litebrawl.hotfix";

    /**
     * 某个管理类子命令需要哪个权限节点。
     *
     * <p>只有 hotfix 是单独一档，其余都是 litebrawl.admin。</p>
     */
    public static String requiredPermission(String sub) {
        String key = sub == null ? "" : sub.trim().toLowerCase(Locale.ROOT);
        return "hotfix".equals(key) ? PERMISSION_HOTFIX : PERMISSION_ADMIN;
    }

    private void admin(CommandSender sender, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            help(sender);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        // /lb lang 是玩家命令：plugin.yml 里已经把整条命令的 permission 去掉，
        // 管理类子命令改在这里逐个校验，否则非管理员能用 /lb reload
        if (sub.equals("lang")) {
            lang(sender, args);
            return;
        }
        // 热更新单独一档权限：litebrawl.hotfix（与 litebrawl.admin 并列）
        if (!sender.hasPermission(requiredPermission(sub))) {
            plugin.messages().send(sender, "error.no-permission");
            return;
        }
        switch (sub) {
            case "reload" -> {
                int replayed = plugin.reload();
                plugin.messages().send(sender, "cmd.admin.reloaded");
                // 有热更新在跑时要说清楚：重读配置后覆盖已经重放过一遍，
                // 否则管理员会以为「reload 之后补丁就没了」（H1）
                if (replayed > 0) {
                    plugin.messages().send(sender, "cmd.admin.reloaded-hotfix",
                            "count", String.valueOf(replayed),
                            "patches", String.valueOf(plugin.hotfixes().loadedIds().size()));
                }
            }
            case "coins" -> economy(sender, args, true);
            case "exp" -> economy(sender, args, false);
            case "hotfix" -> hotfix(sender, args);
            case "npc" -> npc(sender, args);
            case "boost" -> boost(sender, args);
            case "status" -> status(sender);
            case "link" -> linkAdmin(sender, args);
            case "bot" -> bot(sender, args);
            case "backup" -> backup(sender, args);
            case "build" -> build(sender);
            default -> help(sender);
        }
    }

    /**
     * {@code /lb lang}：查看当前语言、列出可用语言、切换并持久化。
     *
     * <p>三种用法：</p>
     * <ul>
     *   <li>{@code /lb lang}：当前语言 + 服务器默认 + 用法</li>
     *   <li>{@code /lb lang list}：可用语言列表（代码 + 展示名）</li>
     *   <li>{@code /lb lang <代码>}：切换；代码可以是 zh_CN / en_US、文件名
     *       {@code en_us.yml}，或语言文件里配的别名（如 {@code en}）。</li>
     * </ul>
     */
    private void lang(CommandSender sender, String[] args) {
        com.litebrawl.chat.LanguageService languages = plugin.languages();

        if (args.length >= 2 && !args[1].equalsIgnoreCase("list")) {
            if (!(sender instanceof Player player)) {
                plugin.messages().send(sender, "cmd.lang.console",
                        "default", languages.defaultCode());
                return;
            }
            String switched = languages.set(player, args[1]);
            if (switched == null) {
                plugin.messages().send(sender, "cmd.lang.unknown", "input", args[1]);
                plugin.messages().send(sender, "cmd.lang.available",
                        "list", String.join(", ", languages.catalog().codes()));
                return;
            }
            plugin.messages().send(sender, "cmd.lang.switched",
                    "lang", languages.describeCurrent(player));
            return;
        }

        plugin.messages().send(sender, "cmd.lang.current",
                "lang", languages.describeCurrent(sender),
                "default", languages.defaultCode());

        StringBuilder builder = new StringBuilder(plugin.messages().text(sender, "cmd.lang.list-header"));
        for (String line : languages.describeFor(sender)) {
            builder.append("<newline>").append(line);
        }
        String first = languages.catalog().codes().stream().findFirst().orElse(languages.defaultCode());
        builder.append("<newline>").append(plugin.messages().text(sender, "cmd.lang.list-hint", "code", first));
        Msg.send(sender, plugin.messages().prefix(sender) + builder);
    }

    private void help(CommandSender sender) {
        plugin.messages().send(sender, sender.hasPermission("litebrawl.admin")
                ? "cmd.help.admin" : "cmd.help.player");
    }

    private void economy(CommandSender sender, String[] args, boolean coins) {
        String unit = coins ? "硬币" : "经验";
        String cmd = coins ? "coins" : "exp";
        if (args.length < 4) {
            msg(sender, "<red>用法: /litebrawl " + cmd + " <give|take|set> <玩家> <数量></red>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            msg(sender, "<red>找不到在线玩家: %target%</red>", "target", args[2]);
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(args[3]);
        } catch (NumberFormatException ex) {
            msg(sender, "<red>数量必须是整数。</red>");
            return;
        }
        if (amount < 0) {
            msg(sender, "<red>数量不能为负数。</red>");
            return;
        }

        Profile profile = plugin.profiles().get(target);
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "give" -> {
                if (coins) {
                    profile.addCoins(amount);
                } else {
                    profile.addExperience(amount);
                }
            }
            case "take" -> {
                if (coins) {
                    profile.takeCoins(amount);
                } else {
                    profile.setExperience(Math.max(0L, profile.getExperience() - amount));
                }
            }
            case "set" -> {
                if (coins) {
                    profile.setCoins(amount);
                } else {
                    profile.setExperience(amount);
                }
            }
            default -> {
                msg(sender, "<red>用法: /litebrawl " + cmd + " <give|take|set> <玩家> <数量></red>");
                return;
            }
        }
        plugin.profiles().saveAsync(profile);
        msg(sender, "<green>已把 <white>%player%</white> 的%unit%调整为 <gold>%value%</gold></green>",
                "player", target.getName(),
                "unit", unit,
                "value", String.valueOf(coins ? profile.getCoins() : profile.getExperience()));
    }

    // ---------------- /maps ----------------

    private void maps(CommandSender sender, String[] args) {
        if (args.length == 0) {
            msg(sender, "<gray>/maps create <目录名> <显示名> <dark_gray>|</dark_gray> /maps list <dark_gray>|</dark_gray> /maps select <id> <dark_gray>|</dark_gray> /maps delete <id></gray>");
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                if (args.length < 3) {
                    msg(sender, "<red>用法: /maps create <目录名> <显示名></red>");
                    return;
                }
                String displayName = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                var result = plugin.maps().create(args[1], displayName);
                if (result.error() != null) {
                    msg(sender, "<red>%error%</red>", "error", result.error());
                    return;
                }
                LiteMap createdMap = result.map();
                msg(sender, "<green>地图已创建: <white>%id%</white></green>"
                                + "<newline><gray>世界: <white>%world%</white></gray>",
                        "id", createdMap.id(), "world", createdMap.worldName());
                if (!createdMap.id().equalsIgnoreCase(args[1])) {
                    // 同一世界注册第二张图：id 会自动加后缀，说清楚否则管理员以为建错了
                    msg(sender, "<gray>这个世界已经有一张图，这张的 id 自动设为 <white>%id%</white>"
                                    + "（世界仍是 <white>%world%</white>）</gray>",
                            "id", createdMap.id(), "world", createdMap.worldName());
                }
                // 新建世界要补上时间/天气规则，否则新图会是默认的昼夜循环（D3）
                plugin.applyWorldRules();
                // 原来创建完只是发消息，创建者还站在原世界（用户报的第 10 条）
                teleportToCreatedMap(sender, createdMap);
                msg(sender, "<gray>下一步：站到出生点执行 </gray><white>/map setspawn "
                        + createdMap.id() + "</white>"
                        + "<newline><gray>然后执行 </gray><white>/map scan</white><gray> 扫描绿宝石出生点</gray>");
                if (!createdMap.id().equals(plugin.maps().activeId())) {
                    msg(sender, "<gray>它还不是当前地图，切换过去用</gray> <white>/maps select "
                            + createdMap.id() + "</white> <gray>（会把所有人送到那张图）</gray>");
                }
            }
            case "list" -> {
                if (plugin.maps().all().isEmpty()) {
                    msg(sender, "<gray>还没有任何地图。</gray>");
                    return;
                }
                StringBuilder builder = new StringBuilder("<gray>—— 地图列表 ——</gray>");
                for (LiteMap map : plugin.maps().all()) {
                    boolean active = map.id().equals(plugin.maps().activeId());
                    builder.append("<newline>")
                            .append(active ? "<green>● </green>" : "<dark_gray>○ </dark_gray>")
                            .append("<white>").append(map.id()).append("</white>")
                            .append(" <gray>(").append(map.displayName()).append(")</gray>")
                            .append(" <dark_gray>世界=").append(map.worldName()).append("</dark_gray>")
                            .append(" <dark_gray>出生点=").append(map.hasSpawn() ? "已设置" : "未设置").append("</dark_gray>")
                            .append(" <dark_gray>出生方块=").append(map.spawnPoints().size()).append("</dark_gray>");
                }
                msg(sender, builder.toString());
            }
            case "select" -> {
                if (args.length < 2) {
                    msg(sender, "<red>用法: /maps select <地图id></red>");
                    return;
                }
                // N8：扫描进行中不能切图 —— 扫描回调写的是「开始扫描时那张图」，
                // 中途切图会把 A 的出生点写进 B，玩家被传到 B 世界里不存在的坐标。
                if (plugin.maps().isScanning()) {
                    msg(sender, "<yellow>出生点扫描正在进行中，请等扫描结束再切图。</yellow>");
                    return;
                }
                String error = plugin.maps().setActiveChecked(args[1]);
                if (error != null) {
                    msg(sender, "<red>%error%</red>", "error", error);
                    return;
                }
                // 切图后把所有人送回新地图大厅，否则玩家会留在旧世界
                plugin.afterMapSwitch();
                msg(sender, "<green>已切换到地图 <white>%id%</white></green>", "id", args[1]);
                var switched = plugin.maps().active().orElse(null);
                if (switched != null && !switched.hasSpawn()) {
                    msg(sender, "<yellow>这张图还没设出生点，玩家不会被传送</yellow>"
                            + "<newline><gray>站到出生点执行</gray> <white>/map setspawn</white>");
                }
            }
            case "delete" -> {
                if (args.length < 2) {
                    msg(sender, "<red>用法: /maps delete <地图id></red>");
                    return;
                }
                String error = plugin.maps().delete(args[1]);
                if (error != null) {
                    msg(sender, "<red>%error%</red>", "error", error);
                    return;
                }
                msg(sender, "<green>已删除地图 <white>%id%</white> <gray>(世界文件未删除)</gray></green>", "id", args[1]);
            }
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    /**
     * 把创建者送到刚建好的地图。
     *
     * <p>有出生点就传到出生点；还没设出生点时传到世界的默认出生点并明确提示，
     * 不静默失败（原来创建完创建者还站在原世界，用户报的第 10 条）。</p>
     */
    private void teleportToCreatedMap(CommandSender sender, LiteMap map) {
        if (!(sender instanceof Player player)) {
            return;
        }
        org.bukkit.Location spawn = map.spawn();
        if (spawn != null) {
            player.teleportAsync(spawn);
            msg(sender, "<green>已把你传送到该地图的出生点。</green>");
            return;
        }
        org.bukkit.World world = map.world();
        if (world == null) {
            msg(sender, "<yellow>世界还没加载完，暂时无法传送；加载好后用 </yellow><white>/maps select "
                    + map.id() + "</white>");
            return;
        }
        org.bukkit.Location fallback = world.getSpawnLocation();
        player.teleportAsync(fallback);
        msg(sender, "<yellow>这张图还没有设置出生点，先把你放在世界的默认出生点</yellow> <gray>(%x%, %y%, %z%)</gray>",
                "x", String.valueOf(fallback.getBlockX()),
                "y", String.valueOf(fallback.getBlockY()),
                "z", String.valueOf(fallback.getBlockZ()));
        msg(sender, "<gray>站到想当出生点的位置后执行 </gray><white>/map setspawn</white>");
    }

    // ---------------- /map ----------------

    private void map(CommandSender sender, String[] args) {
        if (args.length == 0) {
            msg(sender, "<gray>/map setspawn <dark_gray>|</dark_gray> /map scan <dark_gray>|</dark_gray> /map info <dark_gray>|</dark_gray> /map bar set|remove|list <榜单></gray>");
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "setspawn" -> {
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                if (plugin.maps().active().isEmpty()) {
                    msg(sender, "<red>没有激活的地图，先执行 /maps create。</red>");
                    return;
                }
                if (args.length >= 2) {
                    // /map setspawn <地图id>：同一世界有多张图时必须能指定写哪一张
                    String error = plugin.maps().setSpawn(args[1], player.getLocation());
                    if (error != null) {
                        msg(sender, "<red>%error%</red>", "error", error);
                        return;
                    }
                    msg(sender, "<green>地图 <white>%id%</white> 的出生点已设置为当前位置。</green>",
                            "id", args[1]);
                    return;
                }
                plugin.maps().setSpawn(player.getLocation());
                msg(sender, "<green>出生点已设置为当前位置。</green>");
                int sameWorld = 0;
                for (LiteMap m : plugin.maps().all()) {
                    if (player.getWorld().getName().equals(m.worldName())) {
                        sameWorld++;
                    }
                }
                if (sameWorld > 1) {
                    msg(sender, "<gray>这个世界里有 %count% 张图，这次写的是当前激活的那张；"
                                    + "要改别的用</gray> <white>/map setspawn <地图id></white>",
                            "count", String.valueOf(sameWorld));
                }
            }
            case "scan" -> scan(sender, args);
            case "info" -> {
                msg(sender, plugin.maps().describeActive());
                int left = plugin.rotation().remainingSeconds();
                if (left > 0) {
                    msg(sender, "<gray>下次自动轮换：<white>%seconds%</white> 秒后</gray>",
                            "seconds", String.valueOf(left));
                }
            }
            case "next" -> {
                if (plugin.maps().all().size() < 2) {
                    msg(sender, "<red>至少要注册 2 张地图才能轮换（/maps create）。</red>");
                    return;
                }
                plugin.rotation().rotate();
            }
            case "bar" -> bar(sender, args);
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    private void scan(CommandSender sender, String[] args) {
        if (plugin.maps().isScanning()) {
            msg(sender, "<yellow>已有扫描任务在进行中。</yellow>");
            return;
        }
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null) {
            msg(sender, "<red>没有激活的地图。</red>");
            return;
        }
        if (map.world() == null) {
            msg(sender, "<red>地图世界未加载: %world%</red>", "world", map.worldName());
            return;
        }

        int radius = 0;
        if (args.length > 1) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                msg(sender, "<red>半径必须是整数（单位：方块）。</red>");
                return;
            }
        }
        int effective = radius > 0 ? Math.max(16, Math.min(1024, radius)) : plugin.settings().scanRadius();

        msg(sender, "<gray>开始扫描 <white>%id%</white> 的出生方块，半径 <white>%radius%</white> 格，可能需要几秒钟…</gray>",
                "id", map.id(), "radius", String.valueOf(effective));

        plugin.maps().scanActive(radius, new EmeraldScanner.Callback() {
            @Override
            public void done(LiteMap scanned, List<int[]> points) {
                // N8：写回**正在扫描的那张图**（由扫描器给出），
                // 不能用「回调时刻的当前图」—— 扫描期间切图/自动轮换会把
                // A 的坐标写进 B，玩家被传到 B 世界里不存在的坐标卡墙掉虚空。
                scanned.setSpawnPoints(points);
                plugin.maps().save();
                msg(sender, "<green>扫描完成：找到 <white>%count%</white> 个出生方块。</green>",
                        "count", String.valueOf(points.size()));
            }

            @Override
            public void failed(String reason) {
                msg(sender, "<red>扫描失败: %reason%</red>", "reason", reason);
            }
        });
    }

    private void bar(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "<gray>/map bar set <榜单> <dark_gray>|</dark_gray> /map bar remove <榜单> <dark_gray>|</dark_gray> /map bar list</gray>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "set" -> {
                if (args.length < 3) {
                    msg(sender, "<red>用法: /map bar set <kills|level|coins|deaths></red>");
                    return;
                }
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                BoardType type = BoardType.byId(args[2]);
                if (type == null) {
                    msg(sender, "<red>未知榜单，可用: kills / deaths / level / coins</red>");
                    return;
                }
                plugin.boards().place(type, player);
                msg(sender, "<green>已在当前位置放置 <white>%type%</white> 榜单。</green>", "type", type.id());
            }
            case "remove" -> {
                if (args.length < 3) {
                    msg(sender, "<red>用法: /map bar remove <kills|level|coins|deaths></red>");
                    return;
                }
                BoardType type = BoardType.byId(args[2]);
                if (type == null) {
                    msg(sender, "<red>未知榜单类型。</red>");
                    return;
                }
                if (!plugin.boards().remove(type)) {
                    msg(sender, "<red>该榜单还没有放置。</red>");
                    return;
                }
                msg(sender, "<green>已移除 <white>%type%</white> 榜单。</green>", "type", type.id());
            }
            case "list" -> {
                if (plugin.boards().placed().isEmpty()) {
                    msg(sender, "<gray>还没有放置任何榜单。</gray>");
                    return;
                }
                StringBuilder builder = new StringBuilder("<gray>—— 已放置榜单 ——</gray>");
                for (BoardType type : plugin.boards().placed()) {
                    builder.append("<newline><white>").append(type.id()).append("</white>");
                }
                msg(sender, builder.toString());
            }
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    // ---------------- 玩家命令 ----------------

    private void toggleSidebar(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (!plugin.settings().sidebarEnabled()) {
            msg(sender, "<red>服务器未启用记分板（config.yml 的 scoreboard.enabled）。</red>");
            return;
        }
        boolean on = plugin.sidebar().toggle(player);
        msg(sender, on ? "<green>记分板已开启。</green>" : "<gray>记分板已关闭。</gray>");
    }

    private void shop(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        plugin.shop().open(player);
    }

    private void start(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        plugin.game().start(player);
    }

    private void stats(CommandSender sender, String[] args) {
        Player target;
        if (args.length > 0) {
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                msg(sender, plugin.messages().text(sender, "cmd.stats.player-not-found", "target", args[0]));
                return;
            }
        } else if (sender instanceof Player player) {
            target = player;
        } else {
            msg(sender, plugin.messages().text(sender, "cmd.stats.console-needs-player"));
            return;
        }

        Profile profile = plugin.profiles().get(target);
        int level = plugin.profiles().levelOf(profile.getExperience());
        msg(sender, plugin.messages().text(sender, "cmd.stats.header", "player", target.getName()));
        plugin.messages().sendLines(sender, "cmd.stats.lines",
                "level", String.valueOf(level),
                "exp", String.valueOf(profile.getExperience()),
                "coins", String.valueOf(profile.getCoins()),
                "kills", String.valueOf(profile.getKills()),
                "deaths", String.valueOf(profile.getDeaths()),
                "assists", String.valueOf(profile.getAssists()),
                "kd", String.format(Locale.ROOT, "%.2f", profile.kd()));
    }

    private void leaderboard(CommandSender sender, String[] args) {
        if (args.length == 0) {
            msg(sender, plugin.messages().text(sender, "cmd.top.usage"));
            return;
        }
        BoardType type = BoardType.byId(args[0]);
        if (type == null) {
            msg(sender, plugin.messages().text(sender, "cmd.top.unknown"));
            return;
        }
        com.litebrawl.data.Period period = args.length > 1
                ? com.litebrawl.data.Period.byId(args[1])
                : type.period();
        // 榜单要查库：异步查完再回主线程发消息，避免 /top 卡主线程（D2）
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Profile> top = plugin.profiles().topPeriod(period, type.column(), 10);
            Bukkit.getScheduler().runTask(plugin, () -> sendLeaderboard(sender, type, period, top));
        });
    }

    private void sendLeaderboard(CommandSender sender, BoardType type,
                                 com.litebrawl.data.Period period, List<Profile> top) {
        String label = plugin.messages().textFor(plugin.messages().code(sender), type.labelKey())
                + (period == type.period() ? ""
                : " · " + plugin.messages().textFor(plugin.messages().code(sender), period.labelKey()));
        if (top.isEmpty()) {
            msg(sender, plugin.messages().text(sender, "cmd.top.empty", "label", label));
            return;
        }
        StringBuilder builder = new StringBuilder(plugin.messages().text(sender, "cmd.top.title", "label", label));
        int rank = 1;
        for (Profile profile : top) {
            String value = switch (type.column()) {
                case "experience" -> String.valueOf(plugin.profiles().levelOf(profile.getExperience()));
                case "coins" -> String.valueOf(profile.getCoins());
                case "deaths" -> String.valueOf(profile.getDeaths());
                default -> String.valueOf(profile.getKills());
            };
            builder.append("<newline>").append(plugin.messages().text(sender, "cmd.top.line",
                    "rank", String.valueOf(rank++),
                    "player", profile.getName(),
                    "value", value));
        }
        msg(sender, builder.toString());
    }

    /** /spawn：回出生点，战斗中不允许。 */
    private void spawn(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (plugin.combatTag().inCombat(player)) {
            msg(sender, plugin.messages().text(sender, "cmd.spawn.combat-blocked",
                    "seconds", String.valueOf(plugin.combatTag().remainingSeconds(player))));
            return;
        }
        // 主动回大厅 = 放弃自动再进场（观战状态由 prepareLobby 统一收口）
        plugin.autoRespawn().cancel(player.getUniqueId());
        plugin.game().prepareLobby(player);
        msg(sender, plugin.messages().text(sender, "cmd.spawn.returned"));
    }

    /** /board：一个面板里看 击杀/死亡/等级/硬币 × 总日周月年。 */
    private void board(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        plugin.boardPanel().open(player);
    }

    /** /vote [地图id]：投票下一张地图，不带参数看票数。 */
    private void vote(CommandSender sender, String[] args) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (!plugin.settings().rotationVoteMode()) {
            msg(sender, plugin.messages().text(sender, "cmd.vote.not-enabled"));
            return;
        }
        if (args.length > 0) {
            String error = plugin.votes().vote(player, args[0]);
            if (error != null) {
                plugin.messages().sendText(sender, error);
                return;
            }
            msg(sender, plugin.messages().text(sender, "cmd.vote.voted", "map", args[0]));
            return;
        }
        var tally = plugin.votes().tally();
        if (tally.isEmpty()) {
            msg(sender, plugin.messages().text(sender, "cmd.vote.empty"));
            return;
        }
        StringBuilder builder = new StringBuilder(plugin.messages().text(sender, "cmd.vote.tally-header"));
        for (var entry : tally) {
            builder.append("<newline>").append(plugin.messages().text(sender, "cmd.vote.tally-line",
                    "map", entry.getKey(),
                    "votes", String.valueOf(entry.getValue())));
        }
        builder.append("<newline>").append(plugin.messages().text(sender, "cmd.vote.hint"));
        msg(sender, builder.toString());
    }

    /** /link：生成网页面板绑定码。 */
    private void link(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (!plugin.settings().webEnabled()) {
            msg(sender, plugin.messages().text(sender, "cmd.link.disabled"));
            return;
        }
        String code = plugin.web().issueLinkCode(player);
        String base = "http://" + plugin.settings().webBind() + ":" + plugin.settings().webPort();
        plugin.messages().send(player, "cmd.link.code", "code", code);
        plugin.messages().send(player, "cmd.link.hint", "url", base + "/me");
    }

    /** /litebrawl link <玩家名>：管理员代发网页面板绑定码（玩家不在线也能发）。 */
    private void linkAdmin(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "<red>用法: /litebrawl link <玩家名></red>");
            return;
        }
        if (!plugin.settings().webEnabled()) {
            msg(sender, "<red>网页面板没开启（config.yml 的 web.enabled）</red>");
            return;
        }
        if (!(sender instanceof Player) && !sender.hasPermission("litebrawl.admin")) {
            msg(sender, "<red>只有管理员能替别人发绑定码</red>");
            return;
        }
        String name = args[1];
        org.bukkit.OfflinePlayer target = Bukkit.getPlayerExact(name);
        if (target == null) {
            target = Bukkit.getOfflinePlayerIfCached(name);
        }
        boolean known = target != null;
        if (target == null) {
            // 没缓存过：离线模式会按名字推导 UUID，至少能让已经进过服的玩家用上
            target = Bukkit.getOfflinePlayer(name);
        }
        if (!known && !target.hasPlayedBefore()) {
            msg(sender, "<yellow>注意：%target% 没在本服进过，按离线 UUID 发的码；"
                    + "如果他其实进过服，让他自己打 /link 更稳妥。</yellow>", "target", name);
        }
        String code = plugin.web().issueLinkCode(target.getUniqueId());
        String url = "http://" + plugin.settings().webBind() + ":" + plugin.settings().webPort() + "/me";
        msg(sender, "<gray>已为 </gray><white>%target%</white> <gray>生成绑定码：</gray>"
                        + "<gradient:#7ee8fa:#80ff72><bold>%code%</bold></gradient> <gray>（5 分钟内有效）</gray>",
                "target", name, "code", code);
        msg(sender, "<gray>打开 </gray><white>%url%</white> <gray>输这个码</gray>", "url", url);
        Player online = target.getPlayer();
        if (online != null && !online.equals(sender)) {
            Msg.info(online, plugin.settings().prefix(),
                    "<gray>管理员给你发了网页面板绑定码：</gray>"
                            + "<gradient:#7ee8fa:#80ff72><bold>%code%</bold></gradient>"
                            + "<newline><gray>打开 </gray><white>%url%</white> <gray>输这个码，5 分钟内有效</gray>",
                    "code", code, "url", url);
        }
    }

    /** /litebrawl status：一次性看清服务端状态，排查用。 */
    private void status(CommandSender sender) {
        var maps = plugin.maps();
        var active = maps.active().orElse(null);
        long playing = Bukkit.getOnlinePlayers().stream().filter(plugin.game()::isPlaying).count();
        int boosts = plugin.boost().activeBoosts().size();

        msg(sender, "<gray>—— <white>LiteBrawl</white> 状态 ——</gray>"
                        + "<newline><gray>版本：<white>" + plugin.getPluginMeta().getVersion() + "</white></gray>"
                        + "<newline><gray>存储：<white>" + plugin.storage().describe() + "</white></gray>"
                        + "<newline><gray>地图：<white>" + maps.all().size() + "</white> 张，当前 <white>"
                        + (active == null ? "无" : active.displayName()) + "</white>"
                        + (active == null ? "" : "（出生点 " + (active.hasSpawn() ? "已设" : "<red>未设</red>")
                        + " · 出生方块 " + active.spawnPoints().size() + "）") + "</gray>"
                        + "<newline><gray>在线：<white>" + Bukkit.getOnlinePlayers().size()
                        + "</white>，在战场：<white>" + playing + "</white>，假人：<white>"
                        + plugin.bots().count() + "</white></gray>"
                        + "<newline><gray>假人难度检查：<white>"
                        + (active != null && active.world() != null
                        ? active.world().getDifficulty().name() : "-") + "</white></gray>"
                        + "<newline><gray>加成：<white>"
                        + boosts + "</white> 项</gray>"
                        + "<newline><gray>周期数据保留：<white>"
                        + (plugin.settings().periodRetentionDays() <= 0
                        ? "不清理"
                        : plugin.settings().periodRetentionDays() + " 天")
                        + "</white></gray>"
                        + "<newline><gray>TPS：<white>"
                        + String.format(Locale.ROOT, "%.1f", Bukkit.getTPS()[0]) + "</white></gray>");
    }

    /** /play <服务器>：通过代理跳服。 */
    private void play(CommandSender sender, String[] args) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (!plugin.proxy().enabled()) {
            msg(sender, plugin.messages().text(sender, "proxy.error.disabled"));
            return;
        }
        String server = args.length > 0 ? args[0] : plugin.proxy().defaultServer();
        String error = plugin.proxy().connect(player, server);
        if (error != null) {
            plugin.messages().sendText(sender, error);
        }
    }

    private void team(CommandSender sender, String[] args) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length == 0) {
            plugin.teams().openGui(player);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                String error = plugin.teams().create(player);
                if (error == null) {
                    plugin.messages().send(sender, "team.msg.created");
                } else {
                    plugin.messages().sendText(sender, error);
                }
            }
            case "accept" -> {
                String error = plugin.teams().accept(player);
                if (error == null) {
                    plugin.messages().send(sender, "team.msg.joined");
                } else {
                    plugin.messages().sendText(sender, error);
                }
            }
            case "leave" -> {
                String error = plugin.teams().leave(player);
                if (error == null) {
                    plugin.messages().send(sender, "team.msg.left");
                } else {
                    plugin.messages().sendText(sender, error);
                }
            }
            case "invite" -> {
                if (args.length < 2) {
                    msg(sender, "<gray>/team invite <玩家></gray>");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    msg(sender, "<red>找不到在线玩家: %target%</red>", "target", args[1]);
                    return;
                }
                String error = plugin.teams().invite(player, target);
                if (error != null) {
                    plugin.messages().sendText(sender, error);
                }
            }
            default -> msg(sender, "<gray>/team <create|accept|leave|invite <玩家>></gray>");
        }
    }

    private void cosmetic(CommandSender sender, String[] args) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            var owned = plugin.cosmetics().ownedOf(player);
            if (owned.isEmpty()) {
                msg(sender, plugin.messages().text(sender, "cmd.cosmetic.empty"));
                return;
            }
            StringBuilder builder = new StringBuilder(plugin.messages().text(sender, "cmd.cosmetic.list-header"));
            for (var cosmetic : owned) {
                builder.append("<newline>").append(plugin.messages().text(sender, "cmd.cosmetic.list-line",
                        "id", cosmetic.id(),
                        "type", plugin.messages().text(sender, "cosmetic.type." + cosmetic.type().name()),
                        "name", cosmetic.name()));
            }
            builder.append("<newline>").append(plugin.messages().text(sender, "cmd.cosmetic.list-hint"));
            msg(sender, builder.toString());
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "equip" -> {
                if (args.length < 2) {
                    msg(sender, plugin.messages().text(sender, "cmd.cosmetic.equip-usage"));
                    return;
                }
                String error = plugin.cosmetics().equip(player, args[1]);
                if (error == null) {
                    plugin.messages().send(sender, "cmd.cosmetic.equipped");
                } else {
                    plugin.messages().sendText(sender, error);
                }
            }
            case "off" -> {
                if (args.length < 2) {
                    msg(sender, plugin.messages().text(sender, "cmd.cosmetic.off-usage"));
                    return;
                }
                var type = com.litebrawl.cosmetic.CosmeticType.byName(args[1]);
                if (type == null) {
                    msg(sender, plugin.messages().text(sender, "cmd.cosmetic.unknown-type"));
                    return;
                }
                plugin.cosmetics().unequip(player, type);
                msg(sender, plugin.messages().text(sender, "cmd.cosmetic.unequipped",
                        "type", plugin.messages().text(sender, "cosmetic.type." + type.name())));
            }
            default -> msg(sender, plugin.messages().text(sender, "cmd.cosmetic.usage"));
        }
    }

    /**
     * {@code /lb hotfix}：热更新的管理入口。
     *
     * <p>权限节点 {@code litebrawl.hotfix}（与 {@code litebrawl.admin} 并列）。
     * 文案全部走语言文件：玩家与管理员看到的每一句话都在 lang/ 里，
     * 两份语言文件键名一一对应。</p>
     */
    private void hotfix(CommandSender sender, String[] args) {
        com.litebrawl.hotfix.HotfixLoader hotfixes = plugin.hotfixes();
        if (hotfixes == null) {
            plugin.messages().send(sender, "cmd.hotfix.disabled");
            return;
        }
        if (args.length < 2) {
            plugin.messages().send(sender, "cmd.hotfix.usage");
            plugin.messages().send(sender, "cmd.hotfix.folder",
                    "folder", hotfixes.folder().getAbsolutePath());
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> hotfixList(sender, hotfixes);
            case "info" -> hotfixInfo(sender, hotfixes, args);
            case "check" -> hotfixCheck(sender, hotfixes, args);
            case "load" -> hotfixLoad(sender, hotfixes, args);
            case "reload" -> hotfixReload(sender, hotfixes, args);
            case "reloadall" -> hotfixReloadAll(sender, hotfixes);
            case "unload" -> hotfixUnload(sender, hotfixes, args);
            case "export" -> hotfixExport(sender, hotfixes, args);
            case "policy" -> hotfixPolicy(sender);
            case "keys" -> hotfixKeys(sender);
            default -> plugin.messages().send(sender, "cmd.hotfix.usage");
        }
    }

    private void hotfixList(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes) {
        java.util.List<com.litebrawl.hotfix.HotfixLoader.PatchSummary> list = hotfixes.summaries();
        if (list.isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.list-empty");
            return;
        }
        plugin.messages().send(sender, "cmd.hotfix.list-header");
        for (com.litebrawl.hotfix.HotfixLoader.PatchSummary summary : list) {
            plugin.messages().send(sender, "cmd.hotfix.list-line",
                    "id", summary.id(),
                    "description", summary.description(),
                    "rules", String.valueOf(summary.ruleCount()),
                    "module", summary.hasModule()
                            ? plugin.messages().text(sender, "cmd.hotfix.list-module") : "");
        }
    }

    private void hotfixInfo(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.hotfix.usage-sub", "command", "info <id>");
            return;
        }
        com.litebrawl.hotfix.HotfixLoader.PatchInfo info = hotfixes.detail(args[2]);
        if (info == null) {
            plugin.messages().send(sender, "cmd.hotfix.info-missing", "id", args[2]);
            return;
        }
        plugin.messages().send(sender, "cmd.hotfix.info-header");
        plugin.messages().send(sender, "cmd.hotfix.info-source", "id", info.id(), "source", info.source());
        if (!info.description().isBlank()) {
            plugin.messages().send(sender, "cmd.hotfix.info-description", "description", info.description());
        }
        plugin.messages().send(sender, "cmd.hotfix.info-loaded-at", "time", formatLoadedAt(info.loadedAt()));
        if (info.moduleName() == null || info.moduleName().isBlank()) {
            plugin.messages().send(sender, "cmd.hotfix.info-module-none");
        } else {
            plugin.messages().send(sender, "cmd.hotfix.info-module", "module", info.moduleName());
        }
        if (!info.fingerprint().isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.info-signature", "fingerprint", info.fingerprint());
        }
        if (info.rules().isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.info-rules-none");
            return;
        }
        plugin.messages().send(sender, "cmd.hotfix.info-rules-header");
        for (java.util.Map.Entry<String, Object> rule : info.rules().entrySet()) {
            if (info.warnedKeys().contains(rule.getKey())) {
                plugin.messages().send(sender, "cmd.hotfix.info-rule-warned",
                        "key", rule.getKey(),
                        "value", String.valueOf(rule.getValue()));
            } else {
                plugin.messages().send(sender, "cmd.hotfix.info-rule",
                        "key", rule.getKey(),
                        "value", String.valueOf(rule.getValue()));
            }
        }
    }

    private void hotfixCheck(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.hotfix.usage-sub", "command", "check <file>");
            return;
        }
        com.litebrawl.hotfix.HotfixLoader.CheckResult result = hotfixes.check(args[2]);
        plugin.messages().send(sender, "cmd.hotfix.check-header");
        switch (result.failure()) {
            case MISSING_FILE -> {
                plugin.messages().send(sender, "cmd.hotfix.check-missing-file", "file", args[2]);
                return;
            }
            case MISSING_MANIFEST -> {
                plugin.messages().send(sender, "cmd.hotfix.check-missing-manifest");
                return;
            }
            case UNREADABLE -> {
                plugin.messages().send(sender, "cmd.hotfix.check-unreadable", "detail", result.failureDetail());
                return;
            }
            default -> {
                // 继续往下逐项渲染
            }
        }
        if (result.apiOk()) {
            plugin.messages().send(sender, "cmd.hotfix.check-api-ok", "api", String.valueOf(result.api()));
        } else {
            plugin.messages().send(sender, "cmd.hotfix.check-api-bad", "api", String.valueOf(result.api()));
        }
        plugin.messages().send(sender, "cmd.hotfix.check-id", "id", result.id());
        if (result.requires().isBlank()) {
            plugin.messages().send(sender, "cmd.hotfix.check-requires-none");
        } else if (result.requiresOk()) {
            plugin.messages().send(sender, "cmd.hotfix.check-requires-ok", "requires", result.requires());
        } else {
            plugin.messages().send(sender, "cmd.hotfix.check-requires-bad", "requires", result.requires());
        }
        if (!result.signatureOk()) {
            plugin.messages().send(sender, "cmd.hotfix.check-signature-bad", "detail", result.signatureDetail());
        } else if (result.signatureChecked()) {
            plugin.messages().send(sender, "cmd.hotfix.check-signature-ok", "fingerprint", result.signatureDetail());
        } else {
            plugin.messages().send(sender, "cmd.hotfix.check-signature-skip", "detail", result.signatureDetail());
        }
        plugin.messages().send(sender, "cmd.hotfix.check-classes",
                "count", String.valueOf(result.classCount()),
                "bytes", String.valueOf(result.classBytes()));
        if (!result.codePatchAllowed()) {
            plugin.messages().send(sender, "cmd.hotfix.check-code-forbidden",
                    "level", plugin.hotfixPolicy().level().name().toLowerCase(Locale.ROOT));
        }
        plugin.messages().send(sender, "cmd.hotfix.check-rules", "count", String.valueOf(result.ruleCount()));
        if (!result.deniedKeys().isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.check-denied", "keys", String.join(", ", result.deniedKeys()));
        }
        if (!result.warnedKeys().isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.check-warned", "keys", String.join(", ", result.warnedKeys()));
        }
        plugin.messages().send(sender, "cmd.hotfix.check-actions", "count", String.valueOf(result.actionCount()));
        if (result.actionError() != null) {
            plugin.messages().send(sender, "cmd.hotfix.check-action-error", "detail", result.actionError());
        }
    }

    private void hotfixLoad(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.hotfix.usage-sub", "command", "load <file>");
            return;
        }
        String error = hotfixes.apply(args[2]);
        if (error == null) {
            plugin.messages().send(sender, "cmd.hotfix.load-ok", "id", args[2]);
        } else {
            plugin.messages().send(sender, "cmd.hotfix.load-failed", "reason", error);
        }
    }

    private void hotfixReload(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.hotfix.usage-sub", "command", "reload <id>");
            return;
        }
        String error = hotfixes.reload(args[2]);
        if (error == null) {
            plugin.messages().send(sender, "cmd.hotfix.reload-ok", "id", args[2]);
        } else {
            plugin.messages().send(sender, "cmd.hotfix.reload-failed", "reason", error);
        }
    }

    private void hotfixReloadAll(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes) {
        int count = hotfixes.reloadAll();
        plugin.messages().send(sender, "cmd.hotfix.reloadall-ok", "count", String.valueOf(count));
    }

    private void hotfixUnload(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.hotfix.usage-sub", "command", "unload <id>");
            return;
        }
        String error = hotfixes.unload(args[2]);
        if (error == null) {
            plugin.messages().send(sender, "cmd.hotfix.unload-ok", "id", args[2]);
        } else {
            plugin.messages().send(sender, "cmd.hotfix.unload-failed", "reason", error);
        }
    }

    private void hotfixExport(CommandSender sender, com.litebrawl.hotfix.HotfixLoader hotfixes, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "cmd.hotfix.usage-sub", "command", "export <id>");
            return;
        }
        String error = hotfixes.export(args[2]);
        if (error == null) {
            plugin.messages().send(sender, "cmd.hotfix.export-ok", "id", args[2]);
        } else {
            plugin.messages().send(sender, "cmd.hotfix.export-failed", "reason", error);
        }
    }

    /** {@code /lb hotfix policy}：把当前档位与全部生效的白名单摊开给服主自查。 */
    private void hotfixPolicy(CommandSender sender) {
        com.litebrawl.hotfix.HotfixPolicy policy = plugin.hotfixPolicy();
        if (policy == null) {
            plugin.messages().send(sender, "cmd.hotfix.disabled");
            return;
        }
        plugin.messages().send(sender, "cmd.hotfix.policy-header");
        plugin.messages().send(sender, "cmd.hotfix.policy.level",
                "value", policy.level().name().toLowerCase(Locale.ROOT));
        plugin.messages().send(sender, "cmd.hotfix.policy.enabled", "value", String.valueOf(policy.enabled()));
        plugin.messages().send(sender, "cmd.hotfix.policy.load-on-start", "value", String.valueOf(policy.loadOnStart()));
        plugin.messages().send(sender, "cmd.hotfix.policy.require-signature",
                "value", String.valueOf(policy.requireSignature()));
        plugin.messages().send(sender, "cmd.hotfix.policy.code-patches",
                "value", String.valueOf(policy.allowCodePatches()));
        plugin.messages().send(sender, "cmd.hotfix.policy.player-commands",
                "value", String.valueOf(policy.allowPlayerCommands()));
        plugin.messages().send(sender, "cmd.hotfix.policy.console-whitelist",
                "value", policy.consoleWhitelist().isEmpty()
                        ? plugin.messages().text(sender, "cmd.hotfix.value-none")
                        : String.join(" · ", policy.consoleWhitelist()));
        plugin.messages().send(sender, "cmd.hotfix.policy.player-command-whitelist",
                "value", policy.allowPlayerCommands()
                        ? String.join(" · ", policy.playerCommandWhitelist())
                        : plugin.messages().text(sender, "cmd.hotfix.value-none"));
        plugin.messages().send(sender, "cmd.hotfix.policy.deny-prefixes",
                "value", String.join(" · ", policy.denyPrefixes()));
        plugin.messages().send(sender, "cmd.hotfix.policy.warn-prefixes",
                "value", String.join(" · ", policy.warnPrefixes()));
        plugin.messages().send(sender, "cmd.hotfix.policy.limits",
                "bytes", String.valueOf(policy.maxPatchBytes()),
                "files", String.valueOf(policy.maxClassFiles()),
                "classbytes", String.valueOf(policy.maxClassBytes()));
        plugin.messages().send(sender, "cmd.hotfix.policy.keys",
                "value", policy.trustedKeyIds().isEmpty()
                        ? plugin.messages().text(sender, "cmd.hotfix.value-none")
                        : String.join(" · ", policy.trustedKeyIds()));
        if (policy.requireSignature() && policy.trustedKeyIds().isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.policy.no-keys");
        }
        plugin.messages().send(sender, "cmd.hotfix.policy.equivalence");
    }

    /** {@code /lb hotfix keys}：显示已配置的公钥指纹。 */
    private void hotfixKeys(CommandSender sender) {
        com.litebrawl.hotfix.HotfixPolicy policy = plugin.hotfixPolicy();
        plugin.messages().send(sender, "cmd.hotfix.keys-header");
        if (policy == null || policy.trustedKeyIds().isEmpty()) {
            plugin.messages().send(sender, "cmd.hotfix.keys-empty");
            return;
        }
        for (String fingerprint : policy.trustedKeyIds()) {
            plugin.messages().send(sender, "cmd.hotfix.keys-line", "fingerprint", fingerprint);
        }
    }

    private static String formatLoadedAt(long epochMillis) {
        return java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
                .format(java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(epochMillis), java.time.ZoneId.systemDefault()));
    }

    private void boost(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "<gray>/lb boost start <coins|exp|both> <秒> [倍率] [玩家,...]</gray>"
                    + "<newline><gray>/lb boost stop <coins|exp|both></gray>"
                    + "<newline><gray>/lb boost info</gray>"
                    + "<newline><gray>/lb boost schedule add <HH:mm> <coins|exp|both> <秒> [倍率]</gray>"
                    + "<newline><gray>/lb boost schedule list|remove <id></gray>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "start" -> {
                if (args.length < 4) {
                    msg(sender, "<red>用法: /lb boost start <coins|exp|both> <秒> [倍率] [玩家,...]</red>");
                    return;
                }
                var types = com.litebrawl.boost.BoostService.parseTypes(args[2]);
                if (types.isEmpty()) {
                    msg(sender, "<red>类型只能是 coins / exp / both</red>");
                    return;
                }
                int seconds;
                double multiplier = 2.0D;
                try {
                    seconds = Integer.parseInt(args[3]);
                    if (args.length > 4) {
                        multiplier = Double.parseDouble(args[4]);
                    }
                } catch (NumberFormatException ex) {
                    msg(sender, "<red>秒数/倍率必须是数字</red>");
                    return;
                }
                java.util.Set<String> targets = new java.util.LinkedHashSet<>();
                if (args.length > 5 && !args[5].equalsIgnoreCase("all")) {
                    for (String name : args[5].split(",")) {
                        if (!name.isBlank()) {
                            targets.add(name.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
                String error = plugin.boost().start(types, seconds, multiplier, targets);
                msg(sender, error == null
                                ? "<green>已开启加成</green> <dark_gray>·</dark_gray> <gray>%detail%</gray>"
                                : "<red>%error%</red>",
                        "detail", detailOf(types, seconds, multiplier, targets),
                        "error", error == null ? "" : error);
            }
            case "stop" -> {
                if (args.length < 3) {
                    msg(sender, "<red>用法: /lb boost stop <coins|exp|both></red>");
                    return;
                }
                var types = com.litebrawl.boost.BoostService.parseTypes(args[2]);
                String error = plugin.boost().stop(types);
                msg(sender, error == null ? "<green>已关闭加成</green>" : "<red>%error%</red>",
                        "error", error == null ? "" : error);
            }
            case "info" -> {
                var active = plugin.boost().activeBoosts();
                if (active.isEmpty()) {
                    msg(sender, "<gray>当前没有生效中的加成。</gray>");
                    return;
                }
                StringBuilder builder = new StringBuilder("<gray>—— 生效中的加成 ——</gray>");
                for (var entry : active.entrySet()) {
                    var boost = entry.getValue();
                    builder.append("<newline><white>").append(entry.getKey().label()).append("</white>")
                            .append(" <gold>x").append(boost.multiplier()).append("</gold>")
                            .append(" <gray>剩余 <white>").append(boost.remainingSeconds()).append("</white> 秒</gray>");
                }
                msg(sender, builder.toString());
            }
            case "schedule" -> boostSchedule(sender, args);
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    private void boostSchedule(CommandSender sender, String[] args) {
        if (args.length < 3) {
            msg(sender, "<gray>/lb boost schedule add <HH:mm> <coins|exp|both> <秒> [倍率]</gray>"
                    + "<newline><gray>/lb boost schedule list</gray>"
                    + "<newline><gray>/lb boost schedule remove <id></gray>");
            return;
        }
        switch (args[2].toLowerCase(Locale.ROOT)) {
            case "add" -> {
                if (args.length < 6) {
                    msg(sender, "<red>用法: /lb boost schedule add <HH:mm> <coins|exp|both> <秒> [倍率]</red>");
                    return;
                }
                String time = args[3];
                var types = com.litebrawl.boost.BoostService.parseTypes(args[4]);
                int seconds;
                double multiplier = 2.0D;
                try {
                    seconds = Integer.parseInt(args[5]);
                    if (args.length > 6) {
                        multiplier = Double.parseDouble(args[6]);
                    }
                } catch (NumberFormatException ex) {
                    msg(sender, "<red>秒数/倍率必须是数字</red>");
                    return;
                }
                String error = plugin.boost().addSchedule(time, seconds, multiplier, types,
                        java.util.Set.of());
                msg(sender, error == null
                                ? "<green>已添加定时加成：每天 <white>%time%</white> 开 %seconds% 秒</green>"
                                : "<red>%error%</red>",
                        "time", time, "seconds", String.valueOf(seconds),
                        "error", error == null ? "" : error);
            }
            case "list" -> {
                var schedules = plugin.boost().schedules();
                if (schedules.isEmpty()) {
                    msg(sender, "<gray>还没有定时加成。</gray>");
                    return;
                }
                StringBuilder builder = new StringBuilder("<gray>—— 定时加成 ——</gray>");
                for (var schedule : schedules) {
                    builder.append("<newline><white>").append(schedule.id()).append("</white>")
                            .append(" <gray>每天</gray> <yellow>").append(schedule.time()).append("</yellow>");
                }
                msg(sender, builder.toString());
            }
            case "remove" -> {
                if (args.length < 4) {
                    msg(sender, "<red>用法: /lb boost schedule remove <id></red>");
                    return;
                }
                String error = plugin.boost().removeSchedule(args[3]);
                msg(sender, error == null ? "<green>已删除定时加成 %id%</green>" : "<red>%error%</red>",
                        "id", args[3], "error", error == null ? "" : error);
            }
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    private String detailOf(java.util.Set<com.litebrawl.boost.BoostService.BoostType> types,
                            int seconds, double multiplier, java.util.Set<String> targets) {
        StringBuilder sb = new StringBuilder();
        for (var type : types) {
            if (sb.length() > 0) {
                sb.append(" + ");
            }
            sb.append(type.label());
        }
        sb.append(" x").append(multiplier).append(" · ").append(seconds).append(" 秒 · ");
        sb.append(targets.isEmpty() ? "全服" : String.join(",", targets));
        return sb.toString();
    }

    private void npc(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "<gray>/lb npc set <shop|cosmetic> <dark_gray>|</dark_gray> remove <dark_gray>|</dark_gray> skin <玩家> <dark_gray>|</dark_gray> list</gray>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "set" -> {
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                String raw = args.length > 2 ? args[2] : "shop";
                var type = com.litebrawl.npc.NpcService.NpcType.byId(raw);
                if (type == null) {
                    msg(sender, "<red>未知类型，可用 shop / cosmetic</red>");
                    return;
                }
                String id = plugin.npcs().create(type, player.getLocation(), player);
                msg(sender, "<green>已创建 NPC <white>%id%</white>（%type%）</green>",
                        "id", id, "type", type.id());
            }
            case "remove" -> {
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                int removed = plugin.npcs().removeNearest(player.getLocation(), 6.0D);
                msg(sender, removed > 0 ? "<green>已删除最近的 NPC</green>"
                        : "<red>附近 6 格内没有 NPC</red>");
            }
            case "move" -> {
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                boolean ok = plugin.npcs().moveNearest(player.getLocation(), 6.0D);
                msg(sender, ok ? "<green>已把最近的 NPC 移到这里</green>"
                        : "<red>附近 6 格内没有 NPC</red>");
            }
            case "name" -> {
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                if (args.length < 3) {
                    msg(sender, "<red>用法: /lb npc name <显示名></red>");
                    return;
                }
                String name = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                boolean ok = plugin.npcs().renameNearest(player.getLocation(), name, 6.0D);
                msg(sender, ok ? "<green>已把最近的 NPC 改名为 <white>%name%</white></green>"
                        : "<red>附近没有 NPC</red>", "name", name);
            }
            case "skin" -> {
                Player player = asPlayer(sender);
                if (player == null) {
                    return;
                }
                if (args.length < 3) {
                    msg(sender, "<red>用法: /lb npc skin <玩家名></red>");
                    return;
                }
                boolean ok = plugin.npcs().setSkinNearest(player.getLocation(), args[2], 6.0D);
                msg(sender, ok ? "<green>已把最近的 NPC 皮肤设为 <white>%name%</white></green>"
                        : "<red>附近没有 NPC（先 /lb npc set）</red>", "name", args[2]);
            }
            case "list" -> {
                var all = plugin.npcs().list();
                if (all.isEmpty()) {
                    msg(sender, "<gray>还没有 NPC。</gray>");
                    return;
                }
                StringBuilder builder = new StringBuilder("<gray>—— NPC 列表 ——</gray>");
                for (String line : all) {
                    builder.append("<newline><white>").append(line).append("</white>");
                }
                msg(sender, builder.toString());
            }
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    /** /litebrawl build：切换自己的建造模式（默认关闭，重启后回到关闭）。 */
    private void build(CommandSender sender) {
        Player player = asPlayer(sender);
        if (player == null) {
            return;
        }
        boolean on = plugin.buildMode().toggle(player);
        if (on) {
            msg(sender, "<green>建造模式已开启</green> <dark_gray>·</dark_gray> "
                    + "<gray>现在可以破坏/放置方块，改完记得再输一次</gray> <white>/lb build</white> <gray>关掉</gray>");
        } else {
            msg(sender, "<gray>建造模式已关闭</gray> <dark_gray>·</dark_gray> <gray>地图重新锁定</gray>");
        }
    }

    /** /litebrawl backup [now|list]：完整备份（配置 + 数据库）。 */
    private void backup(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "now";
        if (sub.equals("list")) {
            var list = plugin.backups().list();
            if (list.isEmpty()) {
                msg(sender, "<gray>还没有备份。用 <white>/lb backup now</white> 生成一份。</gray>");
                return;
            }
            StringBuilder builder = new StringBuilder("<gray>—— 备份列表（新→旧）——</gray>");
            for (String line : list) {
                builder.append("<newline><white>").append(line).append("</white>");
            }
            msg(sender, builder.toString());
            return;
        }
        if (!sub.equals("now")) {
            msg(sender, "<gray>/lb backup <now|list></gray>");
            return;
        }
        msg(sender, "<gray>正在备份…</gray>");
        // 备份是纯 IO，放异步；结果再切回主线程发给玩家
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            String result = plugin.backups().create("手动");
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> msg(sender, "<green>%result%</green>", "result", result));
        });
    }

    private void bot(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "<gray>/lb bot <spawn [数量]|clear|count></gray>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "spawn" -> {
                int amount = plugin.settings().botsCount();
                if (args.length > 2) {
                    try {
                        amount = Integer.parseInt(args[2]);
                    } catch (NumberFormatException ex) {
                        msg(sender, "<red>数量必须是整数。</red>");
                        return;
                    }
                }
                int created = plugin.bots().spawnBots(amount);
                if (created == 0) {
                    // 以前这里只报「已生成 0 个」，玩家不知道是地图没有出生点
                    var active = plugin.maps().active().orElse(null);
                    msg(sender, active == null
                            ? "<red>没有生成假人：还没有注册地图（/maps create）</red>"
                            : "<red>没有生成假人：地图没有可用出生点，先 /map scan 扫出绿宝石块</red>");
                    return;
                }
                msg(sender, "<green>已生成 %count% 个假人</green> <dark_gray>(当前 %total%)</dark_gray>",
                        "count", String.valueOf(created),
                        "total", String.valueOf(plugin.bots().count()));
            }
            case "clear" -> {
                plugin.bots().removeAll();
                msg(sender, "<gray>已清空所有假人。</gray>");
            }
            case "count" -> msg(sender, "<gray>当前假人数量：<white>%count%</white></gray>",
                    "count", String.valueOf(plugin.bots().count()));
            default -> msg(sender, "<red>未知子命令。</red>");
        }
    }

    private Player asPlayer(CommandSender sender) {        if (sender instanceof Player player) {
            return player;
        }
        msg(sender, "<red>该命令只能由玩家执行。</red>");
        return null;
    }

    // ---------------- tab ----------------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("maps")) {
            if (args.length == 1) {
                return filter(List.of("create", "list", "select", "delete"), args[0]);
            }
            if (args.length == 2 && !args[0].equalsIgnoreCase("create")) {
                return filter(mapIds(), args[1]);
            }
        }
        if (name.equals("map")) {
            if (args.length == 1) {
                return filter(List.of("setspawn", "scan", "info", "bar"), args[0]);
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("bar")) {
                return filter(List.of("set", "remove", "list"), args[1]);
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("setspawn")) {
                // 同一世界有多张图时，出生点要能指定写到哪张
                return filter(mapIds(), args[1]);
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("bar")) {
                return filter(boardIds(), args[2]);
            }
        }
        if (name.equals("litebrawl")) {
            if (args.length == 1) {
                return filter(List.of("reload", "coins", "exp", "help"), args[0]);
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("coins") || args[0].equalsIgnoreCase("exp"))) {
                return filter(List.of("give", "take", "set"), args[1]);
            }
        }
        if (name.equals("leaderboard")) {
            if (args.length == 1) {
                return filter(boardIds(), args[0]);
            }
            if (args.length == 2) {
                return filter(List.of("all", "day", "week", "month", "year"), args[1]);
            }
        }
        return List.of();
    }

    private List<String> mapIds() {
        return new ArrayList<>(plugin.maps().byIdView().keySet());
    }

    private List<String> boardIds() {
        List<String> ids = new ArrayList<>();
        for (BoardType type : BoardType.values()) {
            ids.add(type.id());
        }
        return ids;
    }

    private List<String> filter(List<String> options, String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return options;
        }
        String lower = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }
}
