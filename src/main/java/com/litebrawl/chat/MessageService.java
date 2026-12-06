package com.litebrawl.chat;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.io.Reader;

/**
 * 播报文案（messages.yml）。
 *
 * <p>击杀 / 死亡 / 连杀 / 武器名的文案单独放一个文件，改完 /litebrawl reload 就生效，
 * 不需要碰主配置。</p>
 */
public final class MessageService {

    private final LiteBrawlPlugin plugin;
    private final File file;
    private FileConfiguration config;

    public MessageService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "messages.yml");
        load();
    }

    public void load() {
        if (!file.exists()) {
            plugin.saveResource("messages.yml", false);
        }
        config = YamlConfiguration.loadConfiguration(file);
        mergeDefaults();
    }

    /** 版本升级时补上新增的默认键，不覆盖用户已有的值。 */
    private void mergeDefaults() {
        try (InputStream in = plugin.getResource("messages.yml")) {
            if (in == null) {
                return;
            }
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                YamlConfiguration defaults = YamlConfiguration.loadConfiguration(reader);
                config.setDefaults(defaults);
                config.options().copyDefaults(true);
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("读取 messages.yml 默认值失败: " + ex.getMessage());
        }
    }

    public String killMessage() {
        return config.getString("kill.default", "<white>%killer%</white> <gray>击杀</gray> <white>%victim%</white>");
    }

    public String deathMessage() {
        return config.getString("death.default", "<gray>%victim% 阵亡了</gray>");
    }

    public boolean streakEnabled() {
        return config.getBoolean("streak.enabled", true);
    }

    public int streakEvery() {
        return Math.max(1, config.getInt("streak.every", 5));
    }

    public String streakMessage() {
        return config.getString("streak.message",
                "<gold>%player%</gold> <gray>已经连杀</gray> <red>%streak%</red> <gray>人！</gray>");
    }

    // ---------------- 连杀阶梯 / 多杀（S1） ----------------

    /**
     * 某一杀数对应的阶梯文案；没配这一级就返回 null（= 这一杀不播报）。
     *
     * <p>阶梯本身写在 messages.yml 的 {@code killstreak.tiers.<杀数>} 下，
     * 加一级只需要加一个键，不用改代码。</p>
     */
    public String killstreakTierText(int streak) {
        return config.getString("killstreak.tiers." + streak);
    }

    /** 这一杀数是否配了阶梯文案。 */
    public boolean hasKillstreakTier(int streak) {
        return killstreakTierText(streak) != null;
    }

    /** 达到多少杀开始全服广播；低于它只发给击杀者本人（0 = 全部全服）。 */
    public int killstreakBroadcastFrom() {
        return Math.max(0, config.getInt("killstreak.broadcast-from", 5));
    }

    /** 达到多少杀开始给击杀者发 Title；0 = 关闭 Title。 */
    public int killstreakTitleFrom() {
        return Math.max(0, config.getInt("killstreak.title-from", 10));
    }

    public String killstreakTitle() {
        return config.getString("killstreak.title", "<red><bold>%streak% 连杀</bold></red>");
    }

    public String killstreakSubtitle() {
        return config.getString("killstreak.subtitle", "<gray>%player%</gray>");
    }

    /** 音效 key（如 entity.player.levelup）；空串 = 不播放。 */
    public String killstreakSound() {
        return config.getString("killstreak.sound", "entity.player.levelup");
    }

    /** 多杀窗口里第 chain 次击杀的标签（双杀 / 三杀 / 四杀）；没配返回 null。 */
    public String multikillLabel(int chain) {
        return config.getString("multikill.tiers." + chain);
    }

    public String multikillMessage() {
        return config.getString("multikill.message",
                "<gold>%player%</gold> <gray>完成</gray> <red>%tier%</red> <dark_gray>·</dark_gray> <white>%streak% 连杀</white>");
    }

    /** 多杀从第几杀开始全服广播（默认 3：双杀只给自己看，避免混战刷屏）。 */
    public int multikillBroadcastFrom() {
        return Math.max(0, config.getInt("multikill.broadcast-from", 3));
    }

    public String multikillSound() {
        return config.getString("multikill.sound", "entity.player.attack.crit");
    }

    // ---------------- 死亡结算（M2） ----------------

    /** 结算正文：每行一条，占位符见 messages.yml 的注释。 */
    public java.util.List<String> settlementLines() {
        java.util.List<String> lines = config.getStringList("settlement.lines");
        if (lines == null || lines.isEmpty()) {
            return java.util.List.of(
                    "<gray>造成伤害 <white>%dealt%</white> <dark_gray>·</dark_gray> <gray>受到伤害 <white>%taken%</white>",
                    "<gray>击杀 <white>%kills%</white> <dark_gray>·</dark_gray> <gray>命中 <white>%hits%</white> <dark_gray>·</dark_gray> <gray>最长连击 <white>%combo%</white>",
                    "<gray>存活 <white>%survived%</white> <dark_gray>·</dark_gray> <gray>硬币 <green>+%earned%</green> <red>-%spent%</red>");
        }
        return java.util.List.copyOf(lines);
    }

    public String settlementTitle() {
        return config.getString("settlement.title", "<dark_gray>—— 本局结算 ——</dark_gray>");
    }

    // ---------------- 自动再进场 / 观战 ----------------

    public String respawnAutoScheduled() {
        return config.getString("respawn.auto-scheduled",
                "<gray>%seconds% 秒后自动再进场</gray> <dark_gray>·</dark_gray> <gray>输入 </gray><white>/spawn</white><gray> 回大厅可取消</gray>");
    }

    public String spectateEnteredFollow() {
        return config.getString("spectate.entered-follow",
                "<gray>正在观战 <white>%killer%</white> <dark_gray>·</dark_gray> <gray>输入 </gray><white>/spawn</white><gray> 返回大厅</gray>");
    }

    public String spectateEnteredFree() {
        return config.getString("spectate.entered-free",
                "<gray>自由观战进行中</gray> <dark_gray>·</dark_gray> <gray>输入 </gray><white>/spawn</white><gray> 返回大厅</gray>");
    }

    public String spectateTimeout() {
        return config.getString("spectate.timeout", "<gray>观战时间结束，已回到大厅。</gray>");
    }

    public String weaponName(Material material) {        if (material == null) {
            return config.getString("weapon.other", "空手");
        }
        String name = material.name();
        if (name.endsWith("_SWORD") || name.equals("TRIDENT") || name.endsWith("_AXE")) {
            return config.getString("weapon.melee", "近战");
        }
        if (name.equals("BOW") || name.equals("CROSSBOW")) {
            return config.getString("weapon.bow", "弓箭");
        }
        if (name.endsWith("POTION") || name.endsWith("SPLASH_POTION")) {
            return config.getString("weapon.potion", "药水");
        }
        return config.getString("weapon.other", "空手");
    }

    public File file() {
        return file;
    }
}
