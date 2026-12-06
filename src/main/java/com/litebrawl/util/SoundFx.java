package com.litebrawl.util;

import org.bukkit.entity.Player;

/**
 * 按字符串 key 播音效。
 *
 * <p>用字符串重载而不是 {@code Sound} 枚举：枚举名在不同服务端版本里会改名/删项，
 * 编译期绑定会让升级 Paper 直接编译失败；用 key（如 {@code entity.player.levelup}）
 * 则写错最多是「没声音」，不会影响播报。</p>
 */
public final class SoundFx {

    private SoundFx() {
    }

    public static void play(Player player, String key) {
        if (player == null || key == null || key.isBlank()) {
            return;
        }
        try {
            player.playSound(player.getLocation(), key.trim(), 1.0F, 1.0F);
        } catch (RuntimeException ignored) {
            // key 不合法时客户端静默丢弃；这里吞掉异常，保证播报流程不中断
        }
    }
}
