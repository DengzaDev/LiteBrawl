package com.litebrawl.chat;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 面向玩家的文本出口 —— 全插件只有这里读语言文件。
 *
 * <p><b>为什么从这里出</b>：原来文案分散在各处的 MiniMessage 字面量里，播报类文案单独放在
 * {@code messages.yml}。现在语言文件（{@code lang/<code>.yml}）是唯一的文案来源，
 * 这个类负责三件事：挑语言（按玩家 / 按服务器默认）、走回退链、替换 {@code %占位符%}。
 * 业务代码不再拼字符串，只给键和占位符。</p>
 *
 * <p><b>两级语言</b>：</p>
 * <ul>
 *   <li>{@code text(to, ...)} / {@code send(to, ...)} / {@code broadcast(...)}：按**收件人**
 *       自己的语言。全服广播用它，每个玩家看到的都是自己那门语言。</li>
 *   <li>{@code server(...)}：固定用 {@code language.default}。全息排行榜、NPC 名称用它
 *       —— 它们是一份实体，不按玩家切。</li>
 * </ul>
 *
 * <p><b>回退顺序</b>：玩家语言 → 服务器默认语言 → 插件内置 zh_CN → 键名。
 * 语言文件缺失、键缺失、YAML 写坏都不会抛异常，也不会让玩家看到空白。</p>
 */
public final class MessageService {

    private final LiteBrawlPlugin plugin;
    private final File file;
    /** messages.yml 现在只剩行为参数（开关 / 阈值 / 音效），文案已经搬到语言文件。 */
    private FileConfiguration behavior;

    public MessageService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "messages.yml");
        load();
    }

    /** 重读 messages.yml 的行为参数；语言文件由 {@link LanguageService#load()} 负责。 */
    public void load() {
        if (!file.exists()) {
            plugin.saveResource("messages.yml", false);
        }
        behavior = YamlConfiguration.loadConfiguration(file);
        try (InputStream in = plugin.getResource("messages.yml")) {
            if (in == null) {
                return;
            }
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                YamlConfiguration defaults = YamlConfiguration.loadConfiguration(reader);
                behavior.setDefaults(defaults);
                behavior.options().copyDefaults(true);
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("读取 messages.yml 默认值失败: " + ex.getMessage());
        }
    }

    // ---------------- 语言与取词 ----------------

    public LangCatalog catalog() {
        return plugin.languages().catalog();
    }

    /** 收件人使用的语言代码。 */
    public String code(CommandSender to) {
        return plugin.languages().code(to);
    }

    /** 按收件人语言取一条文本（MiniMessage，占位符已替换）。 */
    public String text(CommandSender to, String key, String... placeholders) {
        return Msg.replace(catalog().text(code(to), key), placeholders);
    }

    /** 按指定语言取文本（跨语言渲染时用，比如把 A 的动作播给 B 看）。 */
    public String textFor(String langCode, String key, String... placeholders) {
        return Msg.replace(catalog().text(langCode, key), placeholders);
    }

    /** 服务器默认语言——全息排行榜与 NPC 名称专用。 */
    public String server(String key, String... placeholders) {
        return Msg.replace(catalog().text(catalog().defaultCode(), key), placeholders);
    }

    /** 取列表（结算面板、物品 lore 等）；同样按收件人语言并替换占位符。 */
    public List<String> lines(CommandSender to, String key, String... placeholders) {
        List<String> lines = catalog().lines(code(to), key);
        List<String> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            out.add(Msg.replace(line, placeholders));
        }
        return out;
    }

    /** 服务器默认语言下的列表——全息榜用。 */
    public List<String> serverLines(String key, String... placeholders) {
        List<String> lines = catalog().lines(catalog().defaultCode(), key);
        List<String> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            out.add(Msg.replace(line, placeholders));
        }
        return out;
    }

    // ---------------- 发送 ----------------

    /** 带插件前缀发给一个人。 */
    public void send(CommandSender to, String key, String... placeholders) {
        if (to == null) {
            return;
        }
        Msg.send(to, prefix(to) + text(to, key, placeholders));
    }

    /** 不带前缀发给一个人。 */
    public void sendRaw(CommandSender to, String key, String... placeholders) {
        if (to == null) {
            return;
        }
        Msg.send(to, text(to, key, placeholders));
    }

    /**
     * 发一条**已经本地化好**的文本（带前缀）。
     *
     * <p>给「在业务层自己按玩家语言取好词」的场合用，比如组队失败原因带着
     * {@code %max%} 这类需要业务层才知道的占位符值。</p>
     */
    public void sendText(CommandSender to, String text) {
        if (to == null || text == null || text.isEmpty()) {
            return;
        }
        Msg.send(to, prefix(to) + text);
    }

    /** 逐行发一组文本（面板、列表）。 */
    public void sendLines(CommandSender to, String key, String... placeholders) {
        if (to == null) {
            return;
        }
        for (String line : lines(to, key, placeholders)) {
            Msg.send(to, line);
        }
    }

    /**
     * 全服广播：**每个在线玩家用自己的语言**各渲染一遍，控制台用服务器默认语言。
     *
     * <p>这是玩家已经定下的策略：开局 / 胜负 / 连杀这类全服通告按人本地化；
     * 全息榜与 NPC 名不在这里，它们走 {@link #server(String, String...)}。</p>
     */
    public void broadcast(String key, String... placeholders) {
        broadcastWith(key, lang -> placeholders);
    }

    /**
     * 广播，且**占位符的值随收件人语言变化**时用这个重载。
     *
     * <p>典型场景：加成播报里的 {@code %type%} 是「硬币 / 经验」这类词，
     * 中文玩家和英文玩家看到的必须不是一个词——所以这个值不能提前算死。</p>
     */
    public void broadcastWith(String key, Placeholders placeholders) {
        Map<String, String> langs = new LinkedHashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            langs.put(player.getName(), code(player));
        }
        Map<String, String> rendered = renderPerRecipient(catalog(), langs, key, placeholders);
        for (Player player : Bukkit.getOnlinePlayers()) {
            String body = rendered.get(player.getName());
            if (body != null) {
                Msg.send(player, prefix(player) + body);
            }
        }
        Bukkit.getConsoleSender().sendMessage(
                Msg.mini(prefix(null) + Msg.replace(catalog().text(catalog().defaultCode(), key),
                        placeholders.forLanguage(catalog().defaultCode()))));
    }

    /**
     * 把一条文案发给一组人，**每人按自己的语言**渲染。
     *
     * <p>组队播报用这个：队员里中英文混着，一条「XX 加入了队伍」必须每个人看到自己那门语言。</p>
     */
    public void sendEach(Collection<? extends CommandSender> recipients, String key, Placeholders placeholders) {
        if (recipients == null) {
            return;
        }
        for (CommandSender recipient : recipients) {
            if (recipient == null) {
                continue;
            }
            String lang = code(recipient);
            String body = Msg.replace(catalog().text(lang, key), placeholders.forLanguage(lang));
            Msg.send(recipient, prefix(recipient) + body);
        }
    }

    /** 占位符解析器：按收件人语言给出这一次的占位符值。 */
    @FunctionalInterface
    public interface Placeholders {
        String[] forLanguage(String langCode);
    }

    /**
     * 广播渲染的纯函数部分（便于单元测试）：给定「玩家名 → 语言代码」，返回
     * 「玩家名 → 已替换占位符的文本」。
     *
     * <p>生产代码里收件人来自 {@code Bukkit.getOnlinePlayers()}；测试里直接给两个不同语言的
     * 收件人，断言他们拿到的是各自语言的那一条。</p>
     */
    public static Map<String, String> renderPerRecipient(LangCatalog catalog,
                                                         Map<String, String> recipientLanguages,
                                                         String key, String... placeholders) {
        return renderPerRecipient(catalog, recipientLanguages, key, lang -> placeholders);
    }

    /** 同上，但占位符随收件人语言变化。 */
    public static Map<String, String> renderPerRecipient(LangCatalog catalog,
                                                         Map<String, String> recipientLanguages,
                                                         String key, Placeholders placeholders) {
        Map<String, String> out = new LinkedHashMap<>();
        if (catalog == null) {
            return out;
        }
        for (Map.Entry<String, String> entry : recipientLanguages.entrySet()) {
            out.put(entry.getKey(),
                    Msg.replace(catalog.text(entry.getValue(), key), placeholders.forLanguage(entry.getValue())));
        }
        return out;
    }

    /** 附在每条提示前面的插件前缀；语言文件里配了 {@code prefix} 就用它。 */
    public String prefix(CommandSender to) {
        String localized = catalog().text(code(to), "prefix");
        if (localized == null || localized.isBlank() || "prefix".equals(localized)) {
            return plugin.settings().prefix();
        }
        return localized;
    }

    public File file() {
        return file;
    }

    // ---------------- 播报行为参数（messages.yml，与语言无关） ----------------

    public boolean streakEnabled() {
        return behavior.getBoolean("streak.enabled", true);
    }

    public int streakEvery() {
        return Math.max(1, behavior.getInt("streak.every", 5));
    }

    /** 达到多少杀开始全服广播；低于它只发给击杀者本人（0 = 全部全服）。 */
    public int killstreakBroadcastFrom() {
        return Math.max(0, behavior.getInt("killstreak.broadcast-from", 5));
    }

    /** 达到多少杀开始给击杀者发 Title；0 = 关闭 Title。 */
    public int killstreakTitleFrom() {
        return Math.max(0, behavior.getInt("killstreak.title-from", 10));
    }

    /** 音效 key（如 entity.player.levelup）；空串 = 不播放。 */
    public String killstreakSound() {
        return behavior.getString("killstreak.sound", "entity.player.levelup");
    }

    /** 多杀从第几杀开始全服广播（默认 3：双杀只给自己看，避免混战刷屏）。 */
    public int multikillBroadcastFrom() {
        return Math.max(0, behavior.getInt("multikill.broadcast-from", 3));
    }

    public String multikillSound() {
        return behavior.getString("multikill.sound", "entity.player.attack.crit");
    }

    /** 这一杀数是否配了阶梯文案（按服务器默认语言判断，因为阶梯是对全服播的）。 */
    public boolean hasKillstreakTier(int streak) {
        return catalog().hasOwn(catalog().defaultCode(), "msg.killstreak.tier." + streak);
    }

    /** 多杀标签（双杀/三杀…）是否配了（同样按服务器默认语言判断）。 */
    public boolean hasMultikillLabel(int chain) {
        return catalog().hasOwn(catalog().defaultCode(), "msg.multikill.tier." + chain);
    }

    /** 材料 → 武器分类的语言键；击杀播报里按收件人语言再取一次词。 */
    public String weaponKey(Material material) {
        if (material == null) {
            return "weapon.other";
        }
        String name = material.name();
        if (name.endsWith("_SWORD") || name.equals("TRIDENT") || name.endsWith("_AXE")) {
            return "weapon.melee";
        }
        if (name.equals("BOW") || name.equals("CROSSBOW")) {
            return "weapon.bow";
        }
        if (name.endsWith("POTION") || name.endsWith("SPLASH_POTION")) {
            return "weapon.potion";
        }
        return "weapon.other";
    }

    /** 武器名（服务器默认语言）；需要按玩家语言时用 {@link #weaponKey(Material)}。 */
    public String weaponName(Material material) {
        return server(weaponKey(material));
    }
}
