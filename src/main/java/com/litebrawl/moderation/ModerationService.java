package com.litebrawl.moderation;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 封禁 / 禁言 / 可疑行为记录。
 *
 * <p>封禁与禁言直接走 Bukkit 原版接口（{@code banned-players.json}），
 * 与服务器原有封禁互通，不另建一套私有名单。禁言用标记存在 Profile.settings 里，
 * 由 {@link com.litebrawl.listener.ChatListener} 检查。</p>
 */
public final class ModerationService {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final LiteBrawlPlugin plugin;

    public ModerationService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 封禁玩家（可带原因）。 */
    public String ban(String name, String reason) {
        OfflinePlayer target = find(name);
        if (target == null) {
            return "找不到玩家: " + name;
        }
        String r = reason == null || reason.isBlank() ? "由网页控制台封禁" : reason.trim();
        Bukkit.getBanList(org.bukkit.BanList.Type.NAME).addBan(
                target.getName() == null ? name : target.getName(), r, null, "LiteBrawl-Web");
        Player online = target.getPlayer();
        if (online != null) {
            PlatformScheduler.runEntity(plugin, online,
                    () -> online.kickPlayer(Msg.plain(Msg.mini("<red>你已被封禁</red> <gray>·</gray> " + r))));
        }
        audit("BAN", target.getName() == null ? name : target.getName(), r);
        return "已封禁 " + name;
    }

    /** 解封。 */
    public String unban(String name) {
        Bukkit.getBanList(org.bukkit.BanList.Type.NAME).pardon(name);
        audit("UNBAN", name, "");
        return "已解封 " + name;
    }

    /** 禁言（阻止游戏内聊天与_player面板发言）。 */
    public String mute(String name, String reason) {
        OfflinePlayer target = find(name);
        if (target == null) {
            return "找不到玩家: " + name;
        }
        var result = plugin.storage().find(target.getUniqueId());
        var profile = result.profile();
        if (profile == null) {
            return "该玩家还没有存档数据: " + name;
        }
        profile.setSetting("moderation.muted", true);
        profile.setSetting("moderation.mute-reason",
                reason == null || reason.isBlank() ? "由网页控制台禁言" : reason.trim());
        plugin.storage().save(profile);
        audit("MUTE", name, profile.setting("moderation.mute-reason", ""));
        return "已禁言 " + name;
    }

    public String unmute(String name) {
        OfflinePlayer target = find(name);
        if (target == null) {
            return "找不到玩家: " + name;
        }
        var result = plugin.storage().find(target.getUniqueId());
        var profile = result.profile();
        if (profile == null) {
            return "该玩家还没有存档数据: " + name;
        }
        profile.setSetting("moderation.muted", null);
        profile.setSetting("moderation.mute-reason", null);
        plugin.storage().save(profile);
        audit("UNMUTE", name, "");
        return "已解除禁言 " + name;
    }

    public boolean isMuted(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        var profile = plugin.profiles().getIfLoaded(uuid);
        if (profile != null) {
            return profile.settingBool("moderation.muted", false);
        }
        var loaded = plugin.storage().find(uuid).profile();
        return loaded != null && loaded.settingBool("moderation.muted", false);
    }

    /** 踢出在线玩家。 */
    public String kick(String name, String reason) {
        Player player = Bukkit.getPlayerExact(name);
        if (player == null) {
            return "玩家不在线: " + name;
        }
        String r = reason == null || reason.isBlank() ? "由网页控制台踢出" : reason.trim();
        PlatformScheduler.runEntity(plugin, player,
                () -> player.kickPlayer(Msg.plain(Msg.mini("<red>你已被踢出</red> <gray>·</gray> " + r))));
        audit("KICK", name, r);
        return "已踢出 " + name;
    }

    /** 记录一条可疑行为（不自动处罚，只留日志供复核）。 */
    public void flag(String type, String player, String detail) {
        audit("FLAG:" + type, player, detail);
    }

    /** 读取最近的审计日志（最新在前）。 */
    public List<String> auditLog(int limit) {
        File file = new File(plugin.getDataFolder(), "moderation.log");
        if (!file.isFile()) {
            return List.of();
        }
        try {
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            List<String> out = new ArrayList<>(Math.min(limit, lines.size()));
            for (int i = lines.size() - 1; i >= 0 && out.size() < limit; i--) {
                out.add(lines.get(i));
            }
            return out;
        } catch (IOException ex) {
            return List.of();
        }
    }

    /** JSON 列表，供网页 /api/moderation 使用。 */
    public String auditLogJson(int limit) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String line : auditLog(limit)) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(line)).append('"');
        }
        return sb.append(']').toString();
    }

    private OfflinePlayer find(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online;
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
        return cached != null ? cached : Bukkit.getOfflinePlayer(name);
    }

    private synchronized void audit(String action, String player, String detail) {
        File file = new File(plugin.getDataFolder(), "moderation.log");
        String line = "[" + LocalDateTime.now().format(STAMP) + "] " + action
                + " " + player + (detail == null || detail.isBlank() ? "" : " | " + detail);
        try {
            if (!file.getParentFile().exists()) {
                file.getParentFile().mkdirs();
            }
            Files.writeString(file.toPath(), line + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            plugin.getLogger().warning("写入管理日志失败: " + ex.getMessage());
        }
    }

    private static String escape(String raw) {
        return raw == null ? "" : raw.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }
}
