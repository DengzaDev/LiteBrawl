package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 建造模式开关（{@code /lb build}）。
 *
 * <p>地图默认全锁：管理员也要先输入 {@code /lb build} 打开，改完再输入一次关掉。
 * 开关只在内存里，重启服务器自动回到关闭状态——避免留下一个"谁都能拆地图"的隐患。</p>
 */
public final class BuildModeService {

    private final LiteBrawlPlugin plugin;
    private final Set<UUID> enabled = ConcurrentHashMap.newKeySet();

    public BuildModeService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isActive(Player player) {
        return player != null && enabled.contains(player.getUniqueId());
    }

    /** 切换并返回切换后的状态（true = 已开启建造）。 */
    public boolean toggle(Player player) {
        UUID uuid = player.getUniqueId();
        if (enabled.remove(uuid)) {
            player.setGameMode(GameMode.ADVENTURE);
            player.setAllowFlight(false);
            player.setFlying(false);
            return false;
        }
        enabled.add(uuid);
        player.setGameMode(GameMode.CREATIVE);
        return true;
    }

    public void disable(UUID uuid) {
        if (uuid == null || !enabled.remove(uuid)) {
            return;
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player != null && player.isOnline()
                && player.getGameMode() == GameMode.CREATIVE) {
            player.setGameMode(GameMode.ADVENTURE);
            player.setAllowFlight(false);
            player.setFlying(false);
        }
    }

    public int count() {
        return enabled.size();
    }
}
