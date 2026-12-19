package com.litebrawl.combat;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Location;
import org.bukkit.Sound;

/**
 * 1.8 命中音效近似层。
 *
 * <p>1.8 的 {@code random.successful_hit} 与现版经验球声音使用同一份素材。
 * 1.9+ 客户端会在攻击包发出时本地预测 strong/weak/sweep 声音，Bukkit 无法静默
 * 这个本地预测音；因此这里按配置额外播放经典命中声，作为低版本听感补偿。</p>
 */
public final class LegacyAttackSoundService {

    private LegacyAttackSoundService() {
    }

    public static void play(LiteBrawlPlugin plugin, Location where) {
        if (!plugin.settings().legacyAttackSound() || where == null || where.getWorld() == null) {
            return;
        }
        double volume = plugin.settings().legacyAttackSoundVolume();
        if (volume <= 0.0D) {
            return;
        }
        where.getWorld().playSound(where, Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                (float) volume, (float) plugin.settings().legacyAttackSoundPitch());
    }
}
