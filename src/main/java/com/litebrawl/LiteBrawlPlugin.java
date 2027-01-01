package com.litebrawl;

import com.litebrawl.board.BoardPanelGui;
import com.litebrawl.board.BoardService;
import com.litebrawl.boost.BoostService;
import com.litebrawl.backup.BackupService;
import com.litebrawl.bot.BotService;
import com.litebrawl.chat.MessageService;
import com.litebrawl.cosmetic.CosmeticGui;
import com.litebrawl.display.DisplayService;
import com.litebrawl.cosmetic.CosmeticService;
import com.litebrawl.hotfix.HotfixLoader;
import com.litebrawl.combat.CombatService;
import com.litebrawl.combat.AntiFarmService;
import com.litebrawl.combat.CombatTagService;
import com.litebrawl.command.RootCommand;
import com.litebrawl.compat.NoCheatPlusCompat;
import com.litebrawl.compat.GrimCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.config.ConfigMerger;
import com.litebrawl.config.FeatureService;
import com.litebrawl.data.ProfileService;
import com.litebrawl.data.SqlStorage;
import com.litebrawl.data.Storage;
import com.litebrawl.extension.ExtensionManager;
import com.litebrawl.game.BountyService;
import com.litebrawl.game.GameService;
import com.litebrawl.game.InvisibilityArmorService;
import com.litebrawl.game.KitService;
import com.litebrawl.game.LethalBlockService;
import com.litebrawl.game.WorldBorderPearlService;
import com.litebrawl.game.ArrowService;
import com.litebrawl.game.LobbyService;
import com.litebrawl.game.MobCleanupService;
import com.litebrawl.game.ProtectionService;
import com.litebrawl.game.QuiverService;
import com.litebrawl.game.WeaponNameService;
import com.litebrawl.listener.ChatListener;
import com.litebrawl.listener.CombatListener;
import com.litebrawl.listener.PlayerListener;
import com.litebrawl.listener.ProtectionListener;
import com.litebrawl.listener.ShopListener;
import com.litebrawl.map.MapService;
import com.litebrawl.map.MapWizardGui;
import com.litebrawl.map.RegionSnapshotService;
import com.litebrawl.map.RotationService;
import com.litebrawl.npc.NpcService;
import com.litebrawl.proxy.ProxyService;
import com.litebrawl.vote.VoteService;
import com.litebrawl.web.WebConfigServer;
import com.litebrawl.shop.ShopService;
import com.litebrawl.rules.BottleService;
import com.litebrawl.room.PrivateRoomService;
import com.litebrawl.room.PrivateRoomGui;
import com.litebrawl.room.RoomMessageService;
import com.litebrawl.replay.ReplayService;
import com.litebrawl.progress.ProgressionGui;
import com.litebrawl.progress.ProgressionService;
import com.litebrawl.duel.DuelService;
import com.litebrawl.duel.DuelSpectateGui;
import com.litebrawl.scoreboard.ScoreboardService;
import com.litebrawl.settings.PersonalGui;
import com.litebrawl.settings.PlayerSettingsService;
import com.litebrawl.settings.SettingsGui;
import com.litebrawl.team.TeamService;
import com.litebrawl.ui.TabService;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

public final class LiteBrawlPlugin extends JavaPlugin {

    private Settings settings;
    private FeatureService features;
    private ExtensionManager extensions;
    private Storage storage;

    private ProfileService profiles;
    private ProgressionService progression;
    private MapService maps;
    private RegionSnapshotService regions;
    private MapWizardGui mapWizard;
    private KitService kits;
    private WeaponNameService weaponNames;
    private QuiverService quivers;
    private CombatService combat;
    private GameService game;
    private WorldBorderPearlService worldBorderPearls;
    private com.litebrawl.game.BuildModeService buildMode;
    private com.litebrawl.filter.ChatFilterService chatFilter;
    private com.litebrawl.game.MatchSummaryService matchSummary;
    private com.litebrawl.progress.SeasonArchiveService seasonArchive;
    private com.litebrawl.moderation.ModerationService moderation;
    private LethalBlockService lethalBlocks;
    private BountyService bounty;
    private RotationService rotation;
    private TeamService teams;
    private PrivateRoomService privateRooms;
    private DuelService duels;
    private DuelSpectateGui duelSpectateGui;
    private RoomMessageService roomMessages;
    private ReplayService replays;
    private ProtectionService protection;
    private MessageService messages;
    private CosmeticService cosmetics;
    private HotfixLoader hotfixes;
    private TabService tab;
    private LobbyService lobby;
    private CosmeticGui cosmeticGui;
    private NpcService npcs;
    private BotService bots;
    private MobCleanupService mobCleanup;
    private CombatTagService combatTag;
    private AntiFarmService antiFarm;
    private ProxyService proxy;
    private VoteService votes;
    private WebConfigServer web;
    private boolean firstRun;
    private ArrowService arrows;
    private BoostService boost;
    private BottleService bottles;
    private DisplayService display;
    private PlayerSettingsService playerSettings;
    private SettingsGui settingsGui;
    private PersonalGui personalGui;
    private PrivateRoomGui privateRoomGui;
    private ProgressionGui progressionGui;
    private ShopService shop;
    private com.litebrawl.shop.CosmeticShopService cosmeticShop;
    private BoardService boards;
    private BackupService backups;
    private BoardPanelGui boardPanel;
    private ScoreboardService sidebar;
    private boolean placeholderStarted;

    @Override
    public void onEnable() {
        boolean firstInstall = !new java.io.File(getDataFolder(), "config.yml").exists();
        this.firstRun = firstInstall;
        saveDefaultConfig();
        migrateHotfixSafety();
        mergeDefaultConfig();
        this.settings = new Settings(this);
        this.features = new FeatureService(this);
        this.extensions = new ExtensionManager(this);

        this.storage = new SqlStorage(this, settings);
        try {
            storage.init();
        } catch (Exception ex) {
            getLogger().severe("数据库初始化失败，LiteBrawl 将被禁用: " + ex.getMessage());
            ex.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        this.profiles = new ProfileService(this);
        this.progression = new ProgressionService(this);
        this.maps = new MapService(this);
        this.regions = new RegionSnapshotService(this);
        this.mapWizard = new MapWizardGui(this);
        this.kits = new KitService(this);
        this.weaponNames = new WeaponNameService(this);
        this.quivers = new QuiverService(this);
        this.combat = new CombatService(this);
        this.game = new GameService(this);
        this.worldBorderPearls = new WorldBorderPearlService(this);
        this.buildMode = new com.litebrawl.game.BuildModeService(this);
        this.chatFilter = new com.litebrawl.filter.ChatFilterService(this);
        this.matchSummary = new com.litebrawl.game.MatchSummaryService(this);
        this.seasonArchive = new com.litebrawl.progress.SeasonArchiveService(this);
        this.moderation = new com.litebrawl.moderation.ModerationService(this);
        this.lethalBlocks = new LethalBlockService(this);
        this.bounty = new BountyService(this);
        this.rotation = new RotationService(this);
        this.teams = new TeamService(this);
        this.privateRooms = new PrivateRoomService(this);
        this.duels = new DuelService(this);
        this.duelSpectateGui = new DuelSpectateGui(this);
        this.roomMessages = new RoomMessageService(this);
        this.replays = new ReplayService(this);
        this.protection = new ProtectionService(this);
        this.messages = new MessageService(this);
        this.cosmetics = new CosmeticService(this);
        this.hotfixes = new HotfixLoader(this);
        this.tab = new TabService(this);
        this.lobby = new LobbyService(this);
        this.cosmeticGui = new CosmeticGui(this);
        this.npcs = new NpcService(this);
        this.bots = new BotService(this);
        this.mobCleanup = new MobCleanupService(this);
        this.combatTag = new CombatTagService(this);
        this.antiFarm = new AntiFarmService(this);
        this.proxy = new ProxyService(this);
        this.votes = new VoteService(this);
        this.web = new WebConfigServer(this);
        this.arrows = new ArrowService(this);
        this.boost = new BoostService(this);
        this.bottles = new BottleService(this);
        this.display = new DisplayService(this);
        this.playerSettings = new PlayerSettingsService(this);
        this.settingsGui = new SettingsGui(this);
        this.personalGui = new PersonalGui(this);
        this.privateRoomGui = new PrivateRoomGui(this);
        this.progressionGui = new ProgressionGui(this);
        this.shop = new ShopService(this);
        this.cosmeticShop = new com.litebrawl.shop.CosmeticShopService(this);
        this.boards = new BoardService(this);
        this.boardPanel = new BoardPanelGui(this);
        this.backups = new BackupService(this);
        this.sidebar = new ScoreboardService(this);

        maps.load();
        maps.restoreWorlds();
        // 外观必须先于商店加载：商店里引用了 cosmetics.items 的 id
        cosmetics.load();
        shop.load();
        cosmeticShop.load();
        boards.load();
        npcs.load();
        npcs.start();
        profiles.startAutoSave();

        registerListeners();
        registerCommands();
        extensions.start();

        quivers.start();
        boards.start();
        sidebar.start();
        lethalBlocks.start();
        rotation.start();
        tab.start();
        display.start();
        arrows.start();
        startWeb();
        startPeriodCleanup();
        backups.start();
        boost.start();
        bottles.start();
        mobCleanup.start();
        bots.start();
        privateRooms.start();
        duels.start();
        replays.start();
        hotfixes.autoLoad();
        applyWorldRules();
        reloadChatFilter();
        startPlaceholderApi();

        printBanner();
        if (maps.active().isEmpty()) {
            getLogger().warning("还没有配置任何地图。使用 /maps create <目录名> <显示名> 开始。");
        }
        if (firstInstall) {
            printFirstRunGuide();
        }
    }

    /**
     * 周期榜数据定期清理：日 / 周 / 月 / 年榜每期每个玩家一行，不清理就会无限膨胀。
     *
     * <p>启动时先异步清一次，之后每 6 小时一次。保留天数每次现读配置，
     * 所以 {@code /litebrawl reload} 改完立即生效；设为 0 表示不清理。</p>
     */
    private void startPeriodCleanup() {
        Runnable purge = () -> {
            int keepDays = settings.periodRetentionDays();
            if (keepDays <= 0) {
                return;
            }
            int removed = storage.purgeOldPeriods(keepDays);
            if (removed > 0) {
                getLogger().info("已清理 " + removed + " 条过期的周期榜数据（保留最近 " + keepDays + " 天）");
            }
        };
        PlatformScheduler.runAsync(this, purge);
        long ticks = 6L * 60 * 60 * 20;
        PlatformScheduler.runAsyncTimer(this, ticks, ticks, purge);
    }

    /** 网页配置服务：首次启动自动生成 token，并在本机尝试打开浏览器。 */
    private void startWeb() {
        if (!settings.webEnabled()) {
            return;
        }
        String token = settings.webToken();
        if (token == null || token.isBlank()) {
            getConfig().set("web.token", java.util.UUID.randomUUID().toString().replace("-", ""));
            saveConfig();
            settings.reload();
        }
        web.start();
        // 不把 token 打进日志：贴日志求助、传控制台截图都会外泄。
        // 要用的人自己从 config.yml 的 web.token 取。
        getLogger().info("配置管理页面: " + web.baseUrl() + "/#token=<见 config.yml 的 web.token>");
        if (firstRun && settings.webOpenBrowser()) {
            try {
                // 首次自动打开浏览器时仍然带 token（否则页面打不开），
                // 代价是进浏览器历史；想避免就把 web.open-browser 关掉。
                java.awt.Desktop.getDesktop().browse(java.net.URI.create(web.url()));
            } catch (Throwable ignored) {
                // 服务器没有图形界面时打开浏览器会失败，忽略即可
            }
        }
    }

    /**
     * 启动横幅：一眼看清版本、存储、地图、网页、备份状态。
     *
     * <p>用制表线而不是 ASCII art——中文字符宽度不好对齐，字符画在日志里容易歪。
     * 每行都以键名开头，grep「存储」「地图」仍能命中。</p>
     */
    private void printBanner() {
        var activeMap = maps.active().orElse(null);
        String mapLine = activeMap == null
                ? "未配置（/maps create）"
                : maps.all().size() + " 张 · 当前「" + activeMap.displayName() + "」";
        String webLine;
        if (!settings.webEnabled()) {
            webLine = "已关闭";
        } else {
            webLine = (settings.webSslEnabled() ? "https" : "http") + "://"
                    + settings.webBind() + ":" + settings.webPort()
                    + (settings.webSslEnabled() ? "  [加密]" : "");
        }
        String backupLine = settings.backupEnabled() && settings.backupIntervalHours() > 0
                ? "每 " + settings.backupIntervalHours() + " 小时 · 保留 " + settings.backupKeep() + " 份"
                : "仅手动";
        String filterLine = settings.chatFilterEnabled()
                ? chatFilter.wordCount() + " 条词条 · " + settings.chatFilterAction()
                : "未开启";

        String line = "  ══════════════════════════════════════════════════════";
        getLogger().info(line);
        getLogger().info("   LiteBrawl " + getPluginMeta().getVersion() + "   已启用");
        getLogger().info(line);
        getLogger().info("   存储     " + shortStorage());
        getLogger().info("   地图     " + mapLine);
        getLogger().info("   网页     " + webLine);
        getLogger().info("   备份     " + backupLine);
        getLogger().info("   违禁词   " + filterLine);
        getLogger().info(line);
    }

    /** 把 "SQLite D:\\...\\litebrawl.db" 缩成 "SQLite · litebrawl.db"，横幅才对得齐。 */
    private String shortStorage() {
        String describe = storage.describe();
        int space = describe.indexOf(' ');
        if (space <= 0) {
            return describe;
        }
        String type = describe.substring(0, space);
        String path = describe.substring(space + 1).trim();
        int slash = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return type + " · " + name;
    }

    /** 首次安装时打印一份上手清单，顺便写一份 txt 到插件目录。 */
    private void printFirstRunGuide() {
        String[] lines = {
                "",
                "  ┌─ 首次安装 · 三步开玩 ──────────────────────────────",
                "  │  ① 把地图世界文件夹放进服务端根目录",
                "  │  ② /maps create <文件夹名> <显示名>",
                "  │  ③ /map setspawn   然后   /map scan",
                "  └────────────────────────────────────────────────────",
                "",
                "  ┌─ 可选 ─────────────────────────────────────────────",
                "  │  /map bar set <榜单>          脚下生成全息榜（左右键切时间）",
                "  │  /lb npc set shop             脚下生成商店 NPC",
                "  │  /lb boost start coins 600 2  开 10 分钟双倍硬币",
                "  │  /lb status                   随时查看运行状态",
                "  └────────────────────────────────────────────────────",
                "",
                "  ┌─ 配置文件 plugins/LiteBrawl/ ───────────────────────",
                "  │  config.yml      主配置（装备/经济/地图/假人/外观…）",
                "  │  messages.yml    播报文案",
                "  │  快速上手.txt     同一份清单",
                "  └────────────────────────────────────────────────────",
                "",
        };
        for (String line : lines) {
            getLogger().info(line);
        }
        writeQuickStartFile();
    }

    private void writeQuickStartFile() {
        java.io.File target = new java.io.File(getDataFolder(), "快速上手.txt");
        if (target.exists()) {
            return;
        }
        try {
            java.nio.file.Files.writeString(target.toPath(), String.join(System.lineSeparator(),
                    "LiteBrawl 快速上手",
                    "",
                    "1. 把地图世界文件夹放进服务端根目录（和 world 同级）",
                    "2. /maps create <文件夹名> <显示名>",
                    "3. /map setspawn        站到出生点执行",
                    "4. /map scan            扫描地图里已有的绿宝石块作为出生点",
                    "5. 玩家进服点大厅的下界之星开始",
                    "",
                    "常用命令：",
                    "  /lb status                      运行状态",
                    "  /map bar set kills_week         生成击杀周榜（左键/右键切维度）",
                    "  /lb npc set shop                生成商店 NPC",
                    "  /lb boost start coins 600 2     双倍硬币 10 分钟",
                    "  /lb hotfix <文件名>             热更新（放 HotFix 目录）",
                    "",
                    "详细配置项见 config.yml 里的中文注释。"
            ), java.nio.charset.StandardCharsets.UTF_8);
            getLogger().info("已生成 " + target.getName());
        } catch (java.io.IOException ex) {
            getLogger().warning("写快速上手文件失败: " + ex.getMessage());
        }
    }

    @Override
    public void onDisable() {
        NoCheatPlusCompat.clearAll();
        stopPlaceholderApi();
        if (extensions != null) {
            extensions.stop();
        }
        if (backups != null) {
            backups.stop();
        }
        if (tab != null) {
            tab.stop();
        }
        if (web != null) {
            web.stop();
        }
        if (bottles != null) {
            bottles.stop();
        }
        if (arrows != null) {
            arrows.stop();
        }
        if (boost != null) {
            boost.stop();
        }
        if (display != null) {
            display.stop();
        }
        if (mobCleanup != null) {
            mobCleanup.stop();
        }
        if (bots != null) {
            bots.stop();
        }
        if (duels != null) {
            duels.stop();
        }
        if (privateRooms != null) {
            privateRooms.stop();
        }
        if (replays != null) {
            replays.stop();
        }
        if (combatTag != null) {
            combatTag.clearAll();
        }
        if (npcs != null) {
            npcs.stop();
            npcs.removeAll();
        }
        if (hotfixes != null) {
            hotfixes.unloadAllQuietly();
        }
        if (teams != null) {
            teams.clearAll();
        }
        if (protection != null) {
            protection.clearAll();
        }
        if (rotation != null) {
            rotation.stop();
        }
        if (bounty != null) {
            bounty.clearAll();
        }
        if (lethalBlocks != null) {
            lethalBlocks.stop();
        }
        if (quivers != null) {
            quivers.stop();
        }
        if (boards != null) {
            boards.shutdown();
        }
        if (sidebar != null) {
            sidebar.stop();
        }
        if (combat != null) {
            combat.clearAll();
        }
        if (profiles != null) {
            profiles.shutdown();
        }
        if (storage != null) {
            try {
                storage.close();
            } catch (Exception ex) {
                getLogger().warning("关闭数据库连接失败: " + ex.getMessage());
            }
        }
    }

    /** /litebrawl reload：重读磁盘配置 + 重建运行时组件。 */
    public void reload() {
        reloadConfig();
        mergeDefaultConfig();
        if (hotfixes != null) {
            hotfixes.reapplyLoadedRules();
        }
        reloadRuntime();
    }

    /** 只重建运行时组件，不重读磁盘（热更新覆盖内存配置后走这条）。 */
    public void reloadRuntime() {
        settings.reload();
        features.load();
        if (extensions != null && !features.extensionsEnabled()) {
            extensions.stop();
        }
        messages.load();
        cosmetics.load();
        shop.load();
        cosmeticShop.load();
        boards.reload();
        sidebar.restart();
        rotation.restart();
        tab.restart();
        display.restart();
        boost.restart();
        bottles.restart();
        arrows.restart();
        mobCleanup.restart();
        bots.restart();
        applyWorldRules();
        reloadChatFilter();
        // 端口 / HTTPS 证书改了要重建监听。延迟半秒再重启：
        // 否则会把正在处理的 /api/reload 请求连接直接掐断，前端看到"响应中断"。
        if (web != null) {
            PlatformScheduler.runLater(this, 10L, () -> web.restart());
        }
    }

    /**
     * 切换当前地图后的收尾：应用世界规则，并把所有在线玩家送回新地图的大厅。
     *
     * <p>手动 {@code /maps select} 原来只改了 activeId、不传送任何人，
     * 玩家会留在旧世界，看起来就像"切图没生效"。这条统一由这里处理。</p>
     */
    public void afterMapSwitch() {
        afterMapSwitch(null, maps.activeId());
    }

    public void afterMapSwitch(String previousMapId, String currentMapId) {
        // 换图前先结算上一局（在 prepareLobby 清空战场状态之前）
        if (matchSummary != null) {
            matchSummary.finish();
        }
        applyWorldRules();
        bots.onMapSwitch();
        // 目标图没有同类 NPC 时，把上一张图的布局按出生点相对位置带过去
        npcs.onMapSwitch(previousMapId, currentMapId);
        // 跨世界切图会同时发送出生点周围大量区块包。每 4 人一批、隔 2 tick 传送，
        // 避免几十名玩家在同一 tick 触发网络突发，降低客户端 Connection reset。
        java.util.List<org.bukkit.entity.Player> online =
                new java.util.ArrayList<>(getServer().getOnlinePlayers());
        online.removeIf(player -> privateRooms != null
                && (privateRooms.isInRoom(player)
                || privateRooms.isWatchingDuel(player)));
        int batchSize = GrimCompat.teleportBatchSize();
        long lastDelay = 0L;
        for (int i = 0; i < online.size(); i++) {
            org.bukkit.entity.Player player = online.get(i);
            long delay = mapSwitchTeleportDelay(i, batchSize);
            lastDelay = Math.max(lastDelay, delay);
            PlatformScheduler.runEntityLater(this, player, Math.max(1L, delay), () -> {
                if (player.isOnline() && java.util.Objects.equals(maps.activeId(), currentMapId)
                        && !privateRooms.isInRoom(player) && !privateRooms.isWatchingDuel(player)) {
                    game.prepareLobby(player);
                }
            });
        }
        long resetDelay = 20L;
        if (online.isEmpty()) {
            game.startQueued();
        } else {
            long queuedDelay = Math.max(1L, lastDelay) + 2L;
            PlatformScheduler.runLater(this, queuedDelay, game::startQueued);
            resetDelay = queuedDelay + 12L;
        }
        scheduleRegionReset(previousMapId, resetDelay);
    }

    /** 切图跨世界传送的分批延迟：默认每 4 人一批，批次间隔 2 tick。 */
    static long mapSwitchTeleportDelay(int playerIndex) {
        return mapSwitchTeleportDelay(playerIndex, 4);
    }

    static long mapSwitchTeleportDelay(int playerIndex, int batchSize) {
        return (Math.max(0, playerIndex) / (long) Math.max(1, batchSize)) * 2L;
    }

    private void scheduleRegionReset(String mapId, long delayTicks) {
        if (mapId == null || mapId.isBlank()) {
            return;
        }
        var map = maps.byId(mapId).orElse(null);
        if (map == null || !map.regionResetEnabled() || !regions.hasSnapshot(map.id())) {
            return;
        }
        PlatformScheduler.runLater(this, Math.max(20L, delayTicks), () -> {
            if (maps.active().map(active -> active.worldName().equalsIgnoreCase(map.worldName())).orElse(false)
                    || maps.byId(mapId).orElse(null) != map) {
                return;
            }
            regions.resetMapAsync(map, result -> {
                if (!result.success()) {
                    getLogger().warning("旧地图 " + map.id()
                            + " 自动区域重置失败: " + result.message());
                }
            });
        });
    }

    /**
     * 把 {@code world.*} 配置只应用到已注册地图世界。
     *
     * <p>昼夜更替 = {@code doDaylightCycle}，天气轮换 = {@code doWeatherCycle}；
     * 两个都默认关闭，让地图保持静态（时间不走、天气不变），保证每局环境一致。</p>
     */
    public void applyWorldRules() {
        getServer().setDefaultGameMode(org.bukkit.GameMode.ADVENTURE);
        boolean dayNight = settings.dayNightCycle();
        boolean weather = settings.weatherCycle();
        java.util.Set<org.bukkit.World> managed = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        for (var map : maps.all()) {
            org.bukkit.World world = map.world();
            if (world != null) {
                managed.add(world);
            }
        }
        for (org.bukkit.World world : managed) {
            world.setDifficulty(org.bukkit.Difficulty.EASY);
            world.setGameRule(org.bukkit.GameRule.DO_DAYLIGHT_CYCLE, dayNight);
            world.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, weather);
            worldBorderPearls.apply(world);
        }
    }

    /** 热更新用：把规则写进内存 config，然后立刻生效。 */
    public void applyRuntimeOverrides(Map<String, Object> overrides) {
        for (Map.Entry<String, Object> entry : overrides.entrySet()) {
            getConfig().set(entry.getKey(), entry.getValue());
        }
        reloadRuntime();
    }

    /** 第三方监听器异常不能把 LiteBrawl 的主流程一起打断。 */
    public void callApiEvent(org.bukkit.event.Event event) {
        try {
            getServer().getPluginManager().callEvent(event);
        } catch (Throwable ex) {
            getLogger().warning("附属插件处理 " + event.getClass().getSimpleName()
                    + " 时抛出异常: " + ex.getMessage());
        }
    }

    private void registerListeners() {
        var manager = getServer().getPluginManager();
        manager.registerEvents(new ProtectionListener(this), this);
        manager.registerEvents(new PlayerListener(this), this);
        manager.registerEvents(new CombatListener(this), this);
        manager.registerEvents(new InvisibilityArmorService(this), this);
        manager.registerEvents(worldBorderPearls, this);
        manager.registerEvents(new ChatListener(this), this);
        manager.registerEvents(new ShopListener(this), this);
        manager.registerEvents(mapWizard, this);
        manager.registerEvents(cosmeticShop, this);
        manager.registerEvents(teams, this);
        manager.registerEvents(cosmeticGui, this);
        manager.registerEvents(npcs, this);
        manager.registerEvents(bots, this);
        manager.registerEvents(mobCleanup, this);
        manager.registerEvents(arrows, this);
        manager.registerEvents(boardPanel, this);
        manager.registerEvents(boards, this);
        manager.registerEvents(display, this);
        manager.registerEvents(bottles, this);
        manager.registerEvents(settingsGui, this);
        manager.registerEvents(personalGui, this);
        manager.registerEvents(privateRoomGui, this);
        manager.registerEvents(progressionGui, this);
        manager.registerEvents(duelSpectateGui, this);
    }

    private void registerCommands() {
        RootCommand root = new RootCommand(this);
        for (String name : getDescription().getCommands().keySet()) {
            PluginCommand command = getCommand(name);
            if (command == null) {
                getLogger().warning("plugin.yml 中缺少命令注册: " + name);
                continue;
            }
            command.setExecutor(root);
            command.setTabCompleter(root);
        }
    }

    private void startPlaceholderApi() {
        if (getServer().getPluginManager().getPlugin("PlaceholderAPI") == null) {
            return;
        }
        try {
            Class.forName("com.litebrawl.integration.PlaceholderHook")
                    .getMethod("start", LiteBrawlPlugin.class)
                    .invoke(null, this);
            placeholderStarted = true;
            getLogger().info("PlaceholderAPI 占位符已注册: %litebrawl_<key>%");
        } catch (Throwable ex) {
            getLogger().warning("PlaceholderAPI 接入失败: " + ex.getMessage());
        }
    }

    /**
     * 旧版模板默认 auto-load=true。升级到安全版本时自动关闭一次，
     * 用户确认后仍可手动改回 true。
     */
    private void migrateHotfixSafety() {
        if (getConfig().getBoolean("hotfix.security-reviewed", false)) {
            return;
        }
        if (getConfig().getBoolean("hotfix.auto-load", false)) {
            getConfig().set("hotfix.auto-load", false);
            getLogger().warning("检测到旧版热更新自动加载配置，出于安全考虑已自动关闭；"
                    + "确认文件可信后可手动改回 hotfix.auto-load: true");
        }
        getConfig().set("hotfix.security-reviewed", true);
        saveConfig();
    }

    /** 版本升级时把发行包中新增的配置键补进现有文件，不覆盖用户值。 */
    private void mergeDefaultConfig() {
        java.io.File file = new java.io.File(getDataFolder(), "config.yml");
        try (InputStream defaults = getResource("config.yml")) {
            ConfigMerger.Result result = ConfigMerger.mergeMissing(file, defaults, getConfig());
            if (result.added() > 0) {
                getLogger().info("config.yml 已自动合并 " + result.added()
                        + " 个新增配置项，原文件备份为 " + result.backup().getFileName());
            }
        } catch (IOException ex) {
            getLogger().warning("自动合并 config.yml 失败: " + ex.getMessage());
        }
    }

    private void stopPlaceholderApi() {
        if (!placeholderStarted) {
            return;
        }
        try {
            Class.forName("com.litebrawl.integration.PlaceholderHook")
                    .getMethod("stop")
                    .invoke(null);
        } catch (Throwable ex) {
            getLogger().warning("注销 PlaceholderAPI 扩展失败: " + ex.getMessage());
        }
        placeholderStarted = false;
    }

    public Settings settings() {
        return settings;
    }

    public FeatureService features() {
        return features;
    }

    public ExtensionManager extensions() {
        return extensions;
    }

    public Storage storage() {
        return storage;
    }

    public ProfileService profiles() {
        return profiles;
    }

    public ProgressionService progression() {
        return progression;
    }

    public MapService maps() {
        return maps;
    }

    public RegionSnapshotService regions() {
        return regions;
    }

    public MapWizardGui mapWizard() {
        return mapWizard;
    }

    public KitService kits() {
        return kits;
    }

    public WeaponNameService weaponNames() {
        return weaponNames;
    }

    public QuiverService quivers() {
        return quivers;
    }

    public CombatService combat() {
        return combat;
    }

    public GameService game() {
        return game;
    }

    public WorldBorderPearlService worldBorderPearls() {
        return worldBorderPearls;
    }

    public com.litebrawl.game.BuildModeService buildMode() {
        return buildMode;
    }

    public com.litebrawl.filter.ChatFilterService chatFilter() {
        return chatFilter;
    }

    public com.litebrawl.game.MatchSummaryService matchSummary() {
        return matchSummary;
    }

    public com.litebrawl.progress.SeasonArchiveService seasonArchive() {
        return seasonArchive;
    }

    public com.litebrawl.moderation.ModerationService moderation() {
        return moderation;
    }

    /** 重新读取违禁词表（reload 或网页改完词表后调用）。 */
    public void reloadChatFilter() {
        if (chatFilter == null) {
            return;
        }
        java.io.File file = new java.io.File(getDataFolder(), settings.chatFilterFile());
        // 首次启动把模板词表复制出来，省得用户自己找格式
        if (!file.exists()) {
            try {
                saveResource(file.getName(), false);
            } catch (IllegalArgumentException ignored) {
                // jar 里没有这个资源就跳过，用空词表启动
            }
        }
        int count = chatFilter.load(file);
        if (!settings.chatFilterEnabled()) {
            return;
        }
        if (count == 0) {
            getLogger().info("违禁词过滤已开启，但 " + file.getName() + " 里没有词条");
        } else {
            getLogger().info("违禁词过滤已加载 " + count + " 条");
        }
    }

    public ShopService shop() {
        return shop;
    }

    public com.litebrawl.shop.CosmeticShopService cosmeticShop() {
        return cosmeticShop;
    }

    public BoardService boards() {
        return boards;
    }

    public BoardPanelGui boardPanel() {
        return boardPanel;
    }

    public ScoreboardService sidebar() {
        return sidebar;
    }

    public BountyService bounty() {
        return bounty;
    }

    public RotationService rotation() {
        return rotation;
    }

    public TeamService teams() {
        return teams;
    }

    public PrivateRoomService privateRooms() {
        return privateRooms;
    }

    public DuelService duels() {
        return duels;
    }

    public DuelSpectateGui duelSpectateGui() {
        return duelSpectateGui;
    }

    public RoomMessageService roomMessages() {
        return roomMessages;
    }

    public ReplayService replays() {
        return replays;
    }

    public ProtectionService protection() {
        return protection;
    }

    public MessageService messages() {
        return messages;
    }

    public CosmeticService cosmetics() {
        return cosmetics;
    }

    public HotfixLoader hotfixes() {
        return hotfixes;
    }

    public TabService tab() {
        return tab;
    }

    public LobbyService lobby() {
        return lobby;
    }

    public CosmeticGui cosmeticGui() {
        return cosmeticGui;
    }

    public NpcService npcs() {
        return npcs;
    }

    public BotService bots() {
        return bots;
    }

    public CombatTagService combatTag() {
        return combatTag;
    }

    public AntiFarmService antiFarm() {
        return antiFarm;
    }

    public ProxyService proxy() {
        return proxy;
    }

    public VoteService votes() {
        return votes;
    }

    public WebConfigServer web() {
        return web;
    }

    public ArrowService arrows() {
        return arrows;
    }

    public DisplayService display() {
        return display;
    }

    public BackupService backups() {
        return backups;
    }

    public BoostService boost() {
        return boost;
    }

    public PlayerSettingsService playerSettings() {
        return playerSettings;
    }

    public SettingsGui settingsGui() {
        return settingsGui;
    }

    public PersonalGui personalGui() {
        return personalGui;
    }

    public PrivateRoomGui privateRoomGui() {
        return privateRoomGui;
    }

    public ProgressionGui progressionGui() {
        return progressionGui;
    }
}
