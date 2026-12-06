package com.litebrawl.proxy;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * 跨服跳转。
 *
 * <p>用 BungeeCord 插件消息通道（{@code bungee:BungeeCord} 的 {@code Connect} 子通道）。
 * Velocity 侧需要在 {@code velocity.toml} 打开：</p>
 *
 * <pre>
 * [advanced]
 * bungee-plugin-message-channel = true
 * </pre>
 *
 * <p>玩家信息怎么转发（modern / legacy）是服务端配置的事，和这里的跳转无关。</p>
 */
public final class ProxyService {

    private final LiteBrawlPlugin plugin;

    public ProxyService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return "BUNGEE".equals(plugin.settings().proxyMode());
    }

    public List<String> servers() {
        return plugin.settings().proxyServers();
    }

    public String defaultServer() {
        return plugin.settings().proxyDefaultServer();
    }

    /** @return null 表示已发送，否则是失败原因 */
    public String connect(Player player, String server) {
        if (!enabled()) {
            return "跨服没开启（config.yml 的 proxy.mode 设为 BUNGEE）";
        }
        if (server == null || server.isBlank()) {
            return "服务器名不能为空";
        }
        String target = server.trim().toLowerCase(Locale.ROOT);
        // 必须走白名单：原来直接把玩家输入交给 BungeeCord，
        // 任何人都能 /play <代理上任意服务器> 绕过白名单进隐藏服/管理服。
        java.util.Set<String> allowed = new java.util.LinkedHashSet<>();
        for (String name : plugin.settings().proxyServers()) {
            if (name != null && !name.isBlank()) {
                allowed.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }
        String def = plugin.settings().proxyDefaultServer();
        if (def != null && !def.isBlank()) {
            allowed.add(def.trim().toLowerCase(Locale.ROOT));
        }
        if (allowed.isEmpty()) {
            return "没有配置可用的服务器（proxy.servers）";
        }
        if (!allowed.contains(target)) {
            return "不在允许的服务器列表里: " + target;
        }
        // 名字只允许字母数字和少量分隔符，避免注入 BungeeCord 协议字段
        if (!target.matches("[a-z0-9_\\-]{1,32}")) {
            return "服务器名不合法";
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeUTF("Connect");
            out.writeUTF(target);
            player.sendPluginMessage(plugin, "bungee:BungeeCord", buffer.toByteArray());
            // 这里不把玩家输入拼进 MiniMessage，避免 <click:run_command:...> 之类的注入
            Msg.info(player, plugin.settings().prefix(),
                    "<gray>正在前往</gray> <white>" + target + "</white><gray>…</gray>");
            return null;
        } catch (IOException | IllegalArgumentException ex) {
            plugin.getLogger().warning("发送跨服消息失败: " + ex.getMessage());
            return "发送失败：" + ex.getMessage();
        }
    }
}
