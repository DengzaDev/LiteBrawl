package com.litebrawl;

import com.litebrawl.board.BoardPanelGui;
import com.litebrawl.board.BoardService;
import com.litebrawl.boost.BoostService;
import com.litebrawl.backup.BackupService;
import com.litebrawl.bot.BotService;
import com.litebrawl.chat.LanguageService;
import com.litebrawl.chat.MessageService;
import com.litebrawl.cosmetic.CosmeticGui;
import com.litebrawl.display.DisplayService;
import com.litebrawl.cosmetic.CosmeticService;
import com.litebrawl.combat.CombatService;
import com.litebrawl.combat.AntiFarmService;
import com.litebrawl.combat.CombatTagService;
import com.litebrawl.command.RootCommand;
import com.litebrawl.data.ProfileService;
import com.litebrawl.data.SqlStorage;
import com.litebrawl.data.Storage;
import com.litebrawl.game.BountyService;
import com.litebrawl.game.GameService;
import com.litebrawl.game.KitService;
import com.litebrawl.game.LethalBlockService;
import com.litebrawl.game.ArrowService;
import com.litebrawl.game.AutoRespawnService;
import com.litebrawl.game.KillstreakService;
import com.litebrawl.game.LobbyService;
import com.litebrawl.game.MobCleanupService;
import com.litebrawl.game.ProtectionService;
import com.litebrawl.game.QuiverService;
import com.litebrawl.game.SettlementService;
import com.litebrawl.game.SpectateService;
import com.litebrawl.hotfix.HotfixLoader;
import com.litebrawl.hotfix.HotfixPolicy;
import com.litebrawl.listener.ChatListener;
import com.litebrawl.listener.CombatListener;
import com.litebrawl.listener.PlayerListener;
import com.litebrawl.listener.ProtectionListener;
import com.litebrawl.listener.ShopListener;
import com.litebrawl.map.MapService;
import com.litebrawl.map.RotationService;
import com.litebrawl.npc.NpcService;
import com.litebrawl.proxy.ProxyService;
import com.litebrawl.vote.VoteService;
import com.litebrawl.web.WebConfigServer;
import com.litebrawl.shop.ShopService;
import com.litebrawl.rules.BottleService;
import com.litebrawl.scoreboard.ScoreboardService;
import com.litebrawl.settings.PersonalGui;
import com.litebrawl.settings.PlayerSettingsService;
import com.litebrawl.settings.SettingsGui;
import com.litebrawl.team.TeamService;
import com.litebrawl.ui.TabService;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class LiteBrawlPlugin extends JavaPlugin {

    private static final String[] COMMANDS = {
            "litebrawl", "maps", "map", "shop", "start", "stats", "leaderboard", "sidebar", "board", "play", "vote", "link",
            "team", "cosmetic", "spawn"
    };

    private Settings settings;
    private Storage storage;

    private ProfileService profiles;
    private MapService maps;
    private KitService kits;
    private QuiverService quivers;
    private CombatService combat;
    private GameService game;
    private com.litebrawl.game.BuildModeService buildMode;
    private LethalBlockService lethalBlocks;
    private BountyService bounty;
    private RotationService rotation;
    private TeamService teams;
    private ProtectionService protection;
    private MessageService messages;
    /** 语言中枢：语言文件、玩家语言、旧配置文案迁移。 */
    private LanguageService languages;
    private CosmeticService cosmetics;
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
    private ShopService shop;
    private BoardService boards;
    private BackupService backups;
    private BoardPanelGui boardPanel;
    private ScoreboardService sidebar;
    /** 一局闭环：连杀阶梯 / 自动再进场 / 战斗结算 / 观战。 */
    private KillstreakService killstreak;
    private AutoRespawnService autoRespawn;
    private SettlementService settlement;
    private SpectateService spectate;
    /** 热更新加载器（默认关闭，配置开关在 config.yml 的 hotfix 段）。 */
    private HotfixLoader hotfixes;
    /** 当前的热更新策略快照（档位、白名单、公钥）。 */
    private HotfixPolicy hotfixPolicy;

    @Override
    public void onEnable() {
        boolean firstInstall = !new java.io.File(getDataFolder(), "config.yml").exists();
        this.firstRun = firstInstall;
        saveDefaultConfig();
        this.settings = new Settings(this);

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
        this.maps = new MapService(this);
        this.kits = new KitService(this);
        this.quivers = new QuiverService(this);
        this.combat = new CombatService(this);
        // 一局闭环的四个服务先于 GameService 建好：GameService 的死亡/重生回调会用到它们
        this.killstreak = new KillstreakService(this);
        this.autoRespawn = new AutoRespawnService(this);
        this.settlement = new SettlementService(this);
        this.spectate = new SpectateService(this);
        this.game = new GameService(this);
        this.buildMode = new com.litebrawl.game.BuildModeService(this);
        this.lethalBlocks = new LethalBlockService(this);
        this.bounty = new BountyService(this);
        this.rotation = new RotationService(this);
        this.teams = new TeamService(this);
        this.protection = new ProtectionService(this);
        this.languages = new LanguageService(this);
        this.messages = new MessageService(this);
        // 文案在后面的 load() 里就会被用到（NPC 名牌、排行榜标题），先把语言装好
        this.languages.load();
        this.cosmetics = new CosmeticService(this);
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
        this.shop = new ShopService(this);
        this.boards = new BoardService(this);
        this.boardPanel = new BoardPanelGui(this);
        this.backups = new BackupService(this);
        this.sidebar = new ScoreboardService(this);

        maps.load();
        // 外观必须先于商店加载：商店里引用了 cosmetics.items 的 id
        cosmetics.load();
        shop.load();
        boards.load();
        npcs.load();
        npcs.start();
        profiles.startAutoSave();

        registerListeners();
        registerCommands();

        quivers.start();
        boards.start();
        sidebar.start();
        lethalBlocks.start();
        rotation.start();
        tab.start();
        display.start();
        startWeb();
        startPeriodCleanup();
        backups.start();
        boost.start();
        bottles.start();
        mobCleanup.start();
        bots.start();
        // 赏金内存治理：5 分钟扫一次，清掉 30 分钟没人动的赏金（N5）
        bounty.start();
        // 热更新：策略先建好，再按开关决定要不要扫 HotFix/ 目录（默认关，目录都不建）
        this.hotfixPolicy = HotfixPolicy.from(this);
        this.hotfixes = new HotfixLoader(this, hotfixPolicy);
        hotfixes.autoLoad();
        applyWorldRules();

        getLogger().info("LiteBrawl 已启用 · 存储=" + storage.describe());
        getLogger().info("更新方式：停服 → 换 jar → 起服（常规更新）；"
                + "热更新默认关闭，放好公钥后用 /lb hotfix load <文件> 手动加载"
                + "（加载热更新 ≈ 给服务器装插件，先看 /lb hotfix policy）");
        warnLegacyHotFixFolder();
        if (maps.active().isEmpty()) {
            getLogger().warning("还没有配置任何地图。使用 /maps create <目录名> <显示名> 开始。");
        }
        if (firstInstall) {
            printFirstRunGuide();
        }
    }

    /**
     * 旧版本留下的 {@code HotFix/} 目录：<b>只提示，不删</b>。
     *
     * <p>目录还在说明这台服务器升级前用过热更新。1.1.1 起热更新要求签名，
     * 里面的旧补丁没有 {@code hotfix.sig}，strict / balanced 档会被拒绝；
     * 但目录是服主的文件，插件不替他删。</p>
     */
    private void warnLegacyHotFixFolder() {
        java.io.File legacy = new java.io.File(getDataFolder(), "HotFix");
        if (!legacy.isDirectory()) {
            return;
        }
        java.io.File[] patches = legacy.listFiles((dir, name) ->
                name.toLowerCase(java.util.Locale.ROOT).endsWith(".hotfix"));
        int count = patches == null ? 0 : patches.length;
        if (count <= 0) {
            return;
        }
        getLogger().warning("检测到 " + count + " 个旧热更新补丁（" + legacy.getAbsolutePath()
                + "）：1.1.1 起热更新默认要求签名，这些补丁不会被加载。"
                + "如仍要使用，请用 HotfixSigner 重新签名；否则可以自己删掉整个目录。");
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
        getServer().getScheduler().runTaskAsynchronously(this, purge);
        long ticks = 6L * 60 * 60 * 20;
        getServer().getScheduler().runTaskTimerAsynchronously(this, purge, ticks, ticks);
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
        // 要用的人自己从 config.yml / web.token 文件里取。
        getLogger().info("配置管理页面: " + web.baseUrl() + "/?token=<见 config.yml 的 web.token>");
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

    /** 首次安装时打印一份上手清单，顺便写一份 txt 到插件目录。 */
    private void printFirstRunGuide() {
        String[] lines = {
                "",
                "========================================",
                " LiteBrawl 首次安装 · 三步开玩",
                "========================================",
                " 1) 把地图世界文件夹放进服务端根目录",
                " 2) /maps create <文件夹名> <显示名>",
                " 3) /map setspawn   然后   /map scan",
                "",
                " 可选：",
                "   /map bar set <榜单>   在脚下生成全息榜（左键/右键切时间维度）",
                "   /lb npc set shop      在脚下生成商店 NPC",
                "   /lb boost start coins 600 2   开 10 分钟双倍硬币",
                "   /lb status            随时查看运行状态",
                "",
                " 更新方式（本版本不支持热更新）：",
                "   停服 → 换 jar → 起服",
                "   /lb reload 只重读 config.yml / messages.yml，不重载已加载的类",
                "",
                " 配置都在 plugins/LiteBrawl/ 下：",
                "   config.yml    主配置（装备/经济/地图/假人/外观…）",
                "   messages.yml  播报文案",
                "   详细说明见插件目录的 README.md",
                "========================================",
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
                    "",
                    "更新方式（本版本不支持热更新）：停服 → 换 jar → 起服",
                    "  /lb reload 只重读 config.yml / messages.yml，不重载已加载的类",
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
        // 延迟任务与观战状态先清：插件卸载后调度器就没了，留下的定时任务会变成「幽灵传送」
        if (autoRespawn != null) {
            autoRespawn.cancelAll();
        }
        if (spectate != null) {
            spectate.cancelAll();
        }
        if (settlement != null) {
            settlement.clearAll();
        }
        if (killstreak != null) {
            killstreak.clearAll();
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
        if (combatTag != null) {
            combatTag.clearAll();
        }
        if (npcs != null) {
            npcs.stop();
            npcs.removeAll();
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
            bounty.stop();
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
        if (hotfixes != null) {
            // 停服前把热更新撤掉：只还原内存配置，绝不重建运行时——
            // 这一步会重启八个已经 stop() 掉的调度器，服务端还会拒绝给已禁用的插件注册任务（H2）。
            // 单独 try：无论这里出什么事，都不能拦住下面的 storage.close()
            try {
                hotfixes.shutdown();
            } catch (Exception ex) {
                getLogger().warning("撤销热更新失败（继续关闭数据库）: " + ex.getMessage());
            }
        }
        if (storage != null) {
            try {
                storage.close();
            } catch (Exception ex) {
                getLogger().warning("关闭数据库连接失败: " + ex.getMessage());
            }
        }
    }

    /**
     * /litebrawl reload：重读磁盘配置 + 重建运行时组件。
     *
     * <p>{@code reloadConfig()} 会把配置对象换成从磁盘重读的<b>新实例</b>，热更新写进旧实例的
     * 覆盖会全部消失，而加载器里还记着那些补丁（界面上仍显示「已加载、覆盖 N 项」）。
     * 所以重读之后、重建运行时之前先让加载器把覆盖重放一遍，保证「说生效的就是真生效的」（H1）。</p>
     *
     * @return 重放的配置键数（0 表示没有热更新覆盖配置）
     */
    public int reload() {
        reloadConfig();
        // 必须在 reloadRuntime() 之前：运行时组件重建时读的是内存配置，覆盖得已经就位
        int replayed = hotfixes == null ? 0 : hotfixes.reapplyAfterConfigReload();
        reloadRuntime();
        // 档位与白名单是运行时配置项：reload 之后立刻按新配置重新判定
        refreshHotfixPolicy();
        if (replayed > 0) {
            getLogger().info("[热更新] 重读配置后已重放 " + replayed + " 项补丁覆盖（"
                    + hotfixes.loadedIds().size() + " 个补丁仍在加载中）");
        }
        return replayed;
    }

    /**
     * 重新读一次热更新策略（档位、开关、白名单、公钥）。
     *
     * <p>服主改完 config.yml 执行 {@code /lb reload} 就切换档位，不用发新 jar。</p>
     */
    public void refreshHotfixPolicy() {
        if (hotfixes == null) {
            return;
        }
        this.hotfixPolicy = HotfixPolicy.from(this);
        hotfixes.setPolicy(hotfixPolicy);
    }

    /**
     * 只把覆盖写进内存配置，<b>不</b>重建运行时。
     *
     * <p>热更新加载器分两步走：写配置（{@code writeConfigOverrides}）和重建运行时
     * （{@link #reloadRuntime()}）分开，这样「撤销补丁」和「重读配置后重放覆盖」可以只动内存。
     * 停服路径上重建运行时会重启已停止的调度器，那是必须避免的（H2）。</p>
     *
     * <p>值写 {@code null} 表示删掉这个键（{@code ConfigurationSection#set(path, null)} 即移除）。</p>
     *
     * <p><b>只给热更新加载器用</b>：它自己记账（哪个键被哪个补丁压着）。绕开加载器直接调这里，
     * 账本会对不上，卸载补丁时就会还原错值。</p>
     */
    public void writeConfigOverrides(java.util.Map<String, Object> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return;
        }
        for (java.util.Map.Entry<String, Object> entry : overrides.entrySet()) {
            getConfig().set(entry.getKey(), entry.getValue());
        }
    }

    /** 只重建运行时组件，不重读磁盘（网页保存后 / reload 走这条）。 */
    public void reloadRuntime() {
        settings.reload();
        // 语言先加载：后面的组件重建时会立刻开始发消息，文本要已经就位
        languages.load();
        messages.load();
        cosmetics.load();
        shop.load();
        // 直接改 maps.yml 后 /lb reload 原来不生效（只有网页保存那条路会额外 load），
        // 同一个文件两条路径行为不同（D10）
        maps.load();
        boards.reload();
        sidebar.restart();
        rotation.restart();
        tab.restart();
        display.restart();
        boost.restart();
        bottles.restart();
        mobCleanup.restart();
        bots.restart();
        applyWorldRules();
    }

    /**
     * 切换当前地图后的收尾：应用世界规则，并把所有在线玩家送回新地图的大厅。
     *
     * <p>手动 {@code /maps select} 原来只改了 activeId、不传送任何人，
     * 玩家会留在旧世界，看起来就像"切图没生效"。这条统一由这里处理。</p>
     */
    public void afterMapSwitch() {
        applyWorldRules();
        // 切图会把人全部送回大厅：所有按玩家维度的一局状态在这里一并作废
        autoRespawn.cancelAll();
        spectate.cancelAll();
        settlement.clearAll();
        for (org.bukkit.entity.Player player : getServer().getOnlinePlayers()) {
            game.prepareLobby(player);
        }
    }

    /**
     * 把 {@code world.*} 配置应用到**插件注册的地图世界**。
     *
     * <p>昼夜更替 = {@code doDaylightCycle}，天气轮换 = {@code doWeatherCycle}；
     * 两个都默认关闭，让地图保持静态（时间不走、天气不变），保证每局环境一致。
     * 只作用于 {@link MapService#all()} 里登记过的世界：原来遍历 {@code getWorlds()}
     * 会把同一台服务器上的生存世界一起冻住时间（D3）。</p>
     */
    public void applyWorldRules() {
        boolean dayNight = settings.dayNightCycle();
        boolean weather = settings.weatherCycle();
        for (org.bukkit.World world : getServer().getWorlds()) {
            if (!maps.isMapWorld(world)) {
                continue;
            }
            world.setGameRule(org.bukkit.GameRule.DO_DAYLIGHT_CYCLE, dayNight);
            world.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, weather);
        }
    }

    private void registerListeners() {
        var manager = getServer().getPluginManager();
        manager.registerEvents(new ProtectionListener(this), this);
        manager.registerEvents(new PlayerListener(this), this);
        manager.registerEvents(new CombatListener(this), this);
        manager.registerEvents(new ChatListener(this), this);
        manager.registerEvents(new ShopListener(this), this);
        // 即死方块换回原游戏模式要听重生事件（D14）
        manager.registerEvents(lethalBlocks, this);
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
        // 结算面板（settlement.mode = GUI 时才有界面，点击一律取消）
        manager.registerEvents(settlement.gui(), this);
    }

    private void registerCommands() {
        RootCommand root = new RootCommand(this);
        for (String name : COMMANDS) {
            PluginCommand command = getCommand(name);
            if (command == null) {
                getLogger().warning("plugin.yml 中缺少命令注册: " + name);
                continue;
            }
            command.setExecutor(root);
            command.setTabCompleter(root);
        }
    }

    public Settings settings() {
        return settings;
    }

    public Storage storage() {
        return storage;
    }

    /** 热更新加载器（默认关闭；用法见 {@code /lb hotfix policy}）。 */
    public HotfixLoader hotfixes() {
        return hotfixes;
    }

    /** 当前的热更新策略快照（档位、白名单、公钥指纹）。 */
    public HotfixPolicy hotfixPolicy() {
        return hotfixPolicy;
    }

    public ProfileService profiles() {
        return profiles;
    }

    public MapService maps() {
        return maps;
    }

    public KitService kits() {
        return kits;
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

    public com.litebrawl.game.BuildModeService buildMode() {
        return buildMode;
    }

    public ShopService shop() {
        return shop;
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

    public KillstreakService killstreak() {
        return killstreak;
    }

    public AutoRespawnService autoRespawn() {
        return autoRespawn;
    }

    public SettlementService settlement() {
        return settlement;
    }

    public SpectateService spectate() {
        return spectate;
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

    public ProtectionService protection() {
        return protection;
    }

    public MessageService messages() {
        return messages;
    }

    public LanguageService languages() {
        return languages;
    }

    /** 插件 jar 本身（语言文件要从 jar 里枚举并释放，getFile() 是 protected 的）。 */
    public java.io.File pluginJar() {
        return getFile();
    }

    public CosmeticService cosmetics() {
        return cosmetics;
    }

    /** 即死方块服务（玩家退出时要清掉临时切换的游戏模式，N11）。 */
    public LethalBlockService lethalBlocks() {
        return lethalBlocks;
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
}
