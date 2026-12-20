package com.litebrawl.compat;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;

/**
 * GrimAC 兼容辅助。
 *
 * <p>LiteBrawl 不绕过 Grim 的检测，而是集中使用异步传送、分批传送和原版安全速度；
 * 检测到 GrimAC 时进一步减小批量传送密度，避免瞬间跨世界传送被误判。</p>
 */
public final class GrimCompat {

    private static Boolean available;

    private GrimCompat() {
    }

    public static boolean isAvailable() {
        if (available == null) {
            available = Bukkit.getPluginManager().getPlugin("GrimAC") != null;
        }
        return available;
    }

    /** 同一 tick 批量传送玩家时使用的批次大小。 */
    public static int teleportBatchSize() {
        return isAvailable() ? 2 : 4;
    }

    /** 跨世界/跨区域传送统一走 Paper 异步传送，并在实体所属区域执行回调。 */
    public static void teleport(Plugin plugin, Entity entity, Location target,
                                Consumer<Boolean> callback) {
        if (entity == null || target == null) {
            if (callback != null) {
                callback.accept(false);
            }
            return;
        }
        entity.teleportAsync(target).whenComplete((success, error) -> {
            boolean result = error == null && Boolean.TRUE.equals(success);
            if (callback != null) {
                PlatformScheduler.runEntity(plugin, entity, () -> callback.accept(result));
            }
        });
    }
}
