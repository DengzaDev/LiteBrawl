package com.litebrawl.board;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Period;
import com.litebrawl.data.Profile;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全息排行榜（可点击）。
 *
 * <p>每个「榜单家族」（击杀 / 死亡 / 等级 / 硬币）只有一块板：上面是 TextDisplay 显示文字，
 * 同位置放一个隐形盔甲架当命中判定——右键切下一个时间维度，左键切上一个。
 * 击杀/死亡家族会在 总榜→日→周→月→年 之间循环。</p>
 */
public final class BoardService implements Listener {

    private static final String DISPLAY_TAG = "litebrawl:board:";
    private static final String CLICK_TAG = "litebrawl:panel:";
    /** 保存去抖：连续多次保存只落一次盘（R2）。 */
    private static final long SAVE_DEBOUNCE_TICKS = 10L;
    /** 点击冷却：同一玩家 1 秒内只响应一次（R2）。 */
    private static final long CLICK_COOLDOWN_MS = 1_000L;

    private final LiteBrawlPlugin plugin;
    private final File file;
    /** 榜单面板：只在主线程访问（place/remove/load/cycle 都是主线程路径）。 */
    private final BoardRegistry<Panel> panels = new BoardRegistry<>();
    /** 点击冷却：同一玩家 1 秒内只响应一次（R2）。 */
    private final ClickCooldown clickCooldown = new ClickCooldown(CLICK_COOLDOWN_MS);

    private BukkitTask task;
    /** 去抖用的保存任务：连续多次保存只落一次盘（R2）。 */
    private BukkitTask saveTask;
    /** 待落盘的内容（去抖期间先存在内存里）。 */
    private String pendingSaveText;

    /** 一块榜单面板。 */
    private static final class Panel {
        private BoardType type;
        private Location location;

        private Panel(BoardType type, Location location) {
            this.type = type;
            this.location = location;
        }
    }

    public BoardService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "boards.yml");
    }

    // ---------------- 持久化 ----------------

    public void load() {
        panels.clear();
        if (!file.exists()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = yml.getConfigurationSection("boards");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            // 新格式：boards.<family>.{type,location}；老格式：boards.<type>: "world,x,y,z,..."
            String rawLocation;
            BoardType type;
            if (root.isConfigurationSection(key)) {
                ConfigurationSection section = root.getConfigurationSection(key);
                type = BoardType.byId(section.getString("type", key));
                rawLocation = section.getString("location");
            } else {
                type = BoardType.byId(key);
                rawLocation = root.getString(key);
            }
            if (type == null) {
                plugin.getLogger().warning("boards.yml 中存在未知榜单: " + key);
                continue;
            }
            Location location = parse(rawLocation);
            if (location == null) {
                continue;
            }
            panels.put(type.family(), new Panel(type, location));
        }
    }

    /**
     * 保存 boards.yml。
     *
     * <p><b>YAML 快照在主线程抓，写盘丢到后台线程</b>（R2）：原来这里是
     * 「主线程直接 {@code yml.save(file)}」——非原子写，而且每点一次榜单就写一次盘，
     * 狂点能把磁盘和主线程一起拖住。现在改成去抖 + 原子写。</p>
     *
     * <p>{@code panels} 只在主线程访问，所以快照必须在主线程抓。</p>
     */
    public void save() {
        String text = buildYamlText();
        pendingSaveText = text;
        if (!plugin.isEnabled()) {
            // 插件正在停服：调度器已经没了，直接同步落盘
            flushSave();
            return;
        }
        if (saveTask != null) {
            saveTask.cancel();
        }
        saveTask = Bukkit.getScheduler().runTaskLater(plugin, this::flushSave, SAVE_DEBOUNCE_TICKS);
    }

    /** 把当前榜单状态拼成 YAML 文本（必须在主线程调用）。 */
    private String buildYamlText() {
        YamlConfiguration yml = new YamlConfiguration();
        for (Map.Entry<String, Panel> entry : panels.snapshot().entrySet()) {
            String base = "boards." + entry.getKey() + ".";
            yml.set(base + "type", entry.getValue().type.id());
            yml.set(base + "location", serialize(entry.getValue().location));
        }
        return yml.saveToString();
    }

    /** 去抖结束：把待落盘的内容写到磁盘（原子写，写盘在后台线程）。 */
    private void flushSave() {
        saveTask = null;
        String text = pendingSaveText;
        pendingSaveText = null;
        if (text == null) {
            return;
        }
        if (!plugin.isEnabled()) {
            writeNow(text);
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> writeNow(text));
    }

    /** 真正写盘（原子写：先写 .tmp 再改名，断电不会留下半份文件）。 */
    private void writeNow(String text) {
        try {
            if (!file.getParentFile().exists() && !file.getParentFile().mkdirs()) {
                return;
            }
            com.litebrawl.util.AtomicFiles.writeAtomically(file, text);
        } catch (IOException ex) {
            plugin.getLogger().warning("保存 boards.yml 失败: " + ex.getMessage());
        }
    }

    private static String serialize(Location location) {
        return location.getWorld().getName() + "," + location.getX() + "," + location.getY()
                + "," + location.getZ() + "," + location.getYaw() + "," + location.getPitch();
    }

    private static Location parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.split(",");
        if (parts.length < 4) {
            return null;
        }
        World world = Bukkit.getWorld(parts[0].trim());
        if (world == null) {
            return null;
        }
        try {
            double x = Double.parseDouble(parts[1].trim());
            double y = Double.parseDouble(parts[2].trim());
            double z = Double.parseDouble(parts[3].trim());
            float yaw = parts.length > 4 ? Float.parseFloat(parts[4].trim()) : 0.0F;
            float pitch = parts.length > 5 ? Float.parseFloat(parts[5].trim()) : 0.0F;
            return new Location(world, x, y, z, yaw, pitch);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public void reload() {
        removeAllEntities();
        load();
        // 周期改了要重建定时器，否则 boards.update-seconds 改完不生效（D10）
        restartTimer();
    }

    // ---------------- 生命周期 ----------------

    public void start() {
        restartTimer();
    }

    private void restartTimer() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        // 先出一次内容，不用等第一个周期
        Bukkit.getScheduler().runTask(plugin, this::refreshAll);
        long ticks = plugin.settings().boardUpdateSeconds() * 20L;
        // 定时器本身在主线程跑，但它只负责「抓快照 → 丢后台查库 → 回主线程贴文本」：
        // 真正查库的是后台线程，主线程只碰实体（N7 / D2）。
        // 原来这个定时器是 runTaskTimerAsynchronously，它在异步线程遍历 panels
        // （LinkedHashMap），与主线程的 place/remove/load 撞上就是 CME。
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshAll, ticks, ticks);
    }

    public void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (saveTask != null) {
            saveTask.cancel();
            saveTask = null;
        }
        // 停服前把还没落盘的内容写掉
        if (pendingSaveText != null) {
            flushSave();
        }
        removeAllEntities();
    }

    // ---------------- 增删改 ----------------

    public boolean isPlaced(BoardType type) {
        return type != null && panels.containsKey(type.family());
    }

    /** 已放置的榜单（返回各自当前显示的类型）。 */
    public List<BoardType> placed() {
        List<BoardType> result = new ArrayList<>();
        for (Panel panel : panels.snapshot().values()) {
            result.add(panel.type);
        }
        return result;
    }

    /** 在玩家位置放置/移动榜单。 */
    public void place(BoardType type, Player player) {
        String family = type.family();
        Location location = player.getLocation().clone();
        Panel previous = panels.get(family);
        if (previous != null) {
            removeEntities(family, previous.location);
        }
        panels.put(family, new Panel(type, location));
        save();
        refreshAll();
    }

    public boolean remove(BoardType type) {
        if (type == null) {
            return false;
        }
        Panel panel = panels.remove(type.family());
        if (panel == null) {
            return false;
        }
        removeEntities(type.family(), panel.location);
        save();
        return true;
    }

    /** 点一下切换时间维度。 */
    private void cycle(String family, int direction) {
        Panel panel = panels.get(family);
        if (panel == null) {
            return;
        }
        List<BoardType> cycle = panel.type.cycle();
        if (cycle.size() <= 1) {
            return;
        }
        int index = cycle.indexOf(panel.type);
        int next = Math.floorMod(index + direction, cycle.size());
        panel.type = cycle.get(next);
        save();
        refreshAll();
    }

    // ---------------- 刷新 ----------------

    /**
     * 刷新全部榜单。
     *
     * <p>必须在主线程调用（{@code place}/{@code cycle}/定时器都在主线程）：
     * 这里只抓一份 family -&gt; type 快照（{@code panels} 只在主线程访问，N7），
     * 真正的查库与拼文本丢到异步线程，拼好的 Component 再回主线程贴到实体上。</p>
     */
    public void refreshAll() {
        pruneClickCooldown();
        Map<String, BoardType> types = new LinkedHashMap<>();
        for (Map.Entry<String, Panel> entry : panels.snapshot().entrySet()) {
            types.put(entry.getKey(), entry.getValue().type);
        }
        if (types.isEmpty()) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Map<String, Component> texts = new LinkedHashMap<>();
            for (Map.Entry<String, BoardType> entry : types.entrySet()) {
                texts.put(entry.getKey(), buildText(entry.getValue()));
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!plugin.isEnabled()) {
                    return;
                }
                for (Map.Entry<String, Component> entry : texts.entrySet()) {
                    apply(entry.getKey(), entry.getValue());
                }
            });
        });
    }

    /** 主线程：把文本贴到实体上（必要时生成实体）。 */
    private void apply(String family, Component text) {
        Panel panel = panels.get(family);
        if (panel == null || panel.location.getWorld() == null) {
            return;
        }
        TextDisplay display = findEntity(panel.location, DISPLAY_TAG + family, TextDisplay.class);
        if (display == null) {
            display = panel.location.getWorld().spawn(panel.location, TextDisplay.class);
            display.setBillboard(Display.Billboard.CENTER);
            display.setAlignment(TextDisplay.TextAlignment.CENTER);
            display.setShadowed(true);
            display.setSeeThrough(false);
            display.setDefaultBackground(false);
            display.setPersistent(true);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setSilent(true);
            display.addScoreboardTag(DISPLAY_TAG + family);
        }
        display.text(text);

        // 隐形盔甲架做点击命中（TextDisplay 本身收不到点击）
        ArmorStand stand = findEntity(panel.location, CLICK_TAG + family, ArmorStand.class);
        if (stand == null) {
            stand = panel.location.getWorld().spawn(panel.location, ArmorStand.class);
            stand.setInvisible(true);
            stand.setSmall(true);
            stand.setMarker(false);
            stand.setBasePlate(false);
            stand.setArms(false);
            stand.setGravity(false);
            // 不能设 invulnerable：那样左键不会触发伤害事件，就没法用左键切换了
            stand.setInvulnerable(false);
            stand.setSilent(true);
            stand.setCollidable(false);
            stand.setPersistent(true);
            stand.getEquipment().setHelmet(new ItemStack(Material.AIR));
            stand.addScoreboardTag(CLICK_TAG + family);
        }
    }

    private <T extends Entity> T findEntity(Location location, String tag, Class<T> type) {
        for (Entity entity : location.getWorld().getNearbyEntities(location, 1.5D, 1.5D, 1.5D)) {
            if (type.isInstance(entity) && entity.getScoreboardTags().contains(tag)) {
                return type.cast(entity);
            }
        }
        return null;
    }

    private Component buildText(BoardType type) {
        String label = label(type);
        List<Profile> top = plugin.profiles().topPeriod(type.period(), type.column(),
                plugin.settings().boardMaxLines());

        // 全息榜是实体：固定用服务器默认语言，不按玩家切（玩家级别的语言在聊天里）
        Component result = Msg.mini(Msg.replace(plugin.messages().server("board.holo.title"), "board", label));
        if (top.isEmpty()) {
            return result.append(Component.newline()).append(Msg.mini(plugin.messages().server("board.holo.empty")));
        }
        int rank = 1;
        for (Profile profile : top) {
            String value = switch (type.column()) {
                case "experience" -> String.valueOf(plugin.profiles().levelOf(profile.getExperience()));
                case "coins" -> String.valueOf(profile.getCoins());
                case "deaths" -> String.valueOf(profile.getDeaths());
                default -> String.valueOf(profile.getKills());
            };
            String line = Msg.replace(plugin.messages().server("board.holo.line"),
                    "rank", String.valueOf(rank++),
                    "player", profile.getName(),
                    "value", value);
            result = result.append(Component.newline()).append(Msg.mini(line));
        }
        if (type.cycle().size() > 1) {
            result = result.append(Component.newline())
                    .append(Msg.mini(plugin.messages().server("board.holo.hint")));
        }
        return result;
    }

    private String label(BoardType type) {
        ConfigurationSection section = plugin.settings().boardTypesSection();
        if (section != null) {
            String configured = section.getString(type.id());
            if (configured != null && !configured.isBlank()) {
                return configured;
            }
        }
        // 语言文件优先；缺键时退回内置文案（家族名 + 时间维度）
        if (plugin.messages().catalog().hasOwn(plugin.messages().catalog().defaultCode(), type.labelKey())) {
            return plugin.messages().server(type.labelKey());
        }
        Period period = type.period();
        return period == Period.ALL ? type.defaultLabel()
                : type.defaultLabel() + " · " + period.label();
    }

    private void removeEntities(String family, Location location) {
        if (location.getWorld() == null) {
            return;
        }
        String displayTag = DISPLAY_TAG + family;
        String clickTag = CLICK_TAG + family;
        for (Entity entity : location.getWorld().getNearbyEntities(location, 3.0D, 3.0D, 3.0D)) {
            if (entity.getScoreboardTags().contains(displayTag) || entity.getScoreboardTags().contains(clickTag)) {
                entity.remove();
            }
        }
    }

    private void removeAllEntities() {
        for (Map.Entry<String, Panel> entry : panels.snapshot().entrySet()) {
            removeEntities(entry.getKey(), entry.getValue().location);
        }
    }

    // ---------------- 点击 ----------------

    /** 右键：下一个时间维度。 */
    @EventHandler
    public void onRightClick(PlayerInteractAtEntityEvent event) {
        String family = familyOf(event.getRightClicked());
        if (family == null) {
            return;
        }
        event.setCancelled(true);
        if (!allowClick(event.getPlayer())) {
            return;
        }
        cycle(family, 1);
    }

    /** 左键：上一个时间维度。 */
    @EventHandler
    public void onLeftClick(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        String family = familyOf(event.getEntity());
        if (family == null) {
            return;
        }
        event.setCancelled(true);
        if (!allowClick(player)) {
            return;
        }
        cycle(family, -1);
    }

    /**
     * 点击冷却（R2）：同一玩家 1 秒内只放行一次点击。
     *
     * <p>原来点一下就 {@code save() + refreshAll()}：一次点击 = 一次主线程写盘
     * + 一次查库刷榜。狂点就能把磁盘、主线程和那条单连接一起压垮。</p>
     */
    private boolean allowClick(Player player) {
        if (player == null) {
            return false;
        }
        return clickCooldown.allow(player.getUniqueId(), System.currentTimeMillis());
    }

    /** 清理过期的点击冷却记录（免得长服上只增不减）。 */
    private void pruneClickCooldown() {
        clickCooldown.prune(System.currentTimeMillis());
    }

    /** 别的伤害来源（火、爆炸、箭）也别把点击用的盔甲架打掉。 */
    @EventHandler
    public void onAnyDamage(org.bukkit.event.entity.EntityDamageEvent event) {
        if (familyOf(event.getEntity()) != null) {
            event.setCancelled(true);
        }
    }

    private String familyOf(Entity entity) {
        for (String tag : entity.getScoreboardTags()) {
            if (tag.startsWith(CLICK_TAG)) {
                return tag.substring(CLICK_TAG.length());
            }
        }
        return null;
    }
}
