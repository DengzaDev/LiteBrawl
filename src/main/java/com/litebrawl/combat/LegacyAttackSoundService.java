package com.litebrawl.combat;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;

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

    /** 只给攻击者发包，避免每次命中都向附近无关玩家重复广播音效包。 */
    public static void play(LiteBrawlPlugin plugin, Player attacker, Location where) {
        if (!plugin.settings().legacyAttackSound() || attacker == null
                || !attacker.isOnline() || where == null || where.getWorld() == null) {
            return;
        }
        double volume = plugin.settings().legacyAttackSoundVolume();
        if (volume <= 0.0D) {
            return;
        }
        float pitch = (float) plugin.settings().legacyAttackSoundPitch();
        Runnable play = () -> {
            if (attacker.isOnline()) {
                attacker.playSound(where, Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                        SoundCategory.PLAYERS, (float) volume, pitch);
            }
        };
        if (PlatformScheduler.isFolia()) {
            PlatformScheduler.runEntity(plugin, attacker, play);
        } else {
            play.run();
        }
    }
}
