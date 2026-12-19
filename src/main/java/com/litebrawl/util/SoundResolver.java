package com.litebrawl.util;

import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 跨 Paper 版本解析配置里的音效名。
 *
 * <p>Paper 1.21.1 的 Sound 是枚举，1.21.11 改成了接口，直接生成
 * {@code Sound.valueOf} 调用会产生不可跨版本复用的字节码。这里统一通过
 * {@link Registry#SOUNDS} 查找，同时接受 {@code ENTITY_PLAYER_LEVELUP}、
 * {@code entity.player.levelup} 和 {@code minecraft:entity.player.levelup}。</p>
 */
public final class SoundResolver {

    private static volatile Map<String, Sound> index;

    private SoundResolver() {
    }

    public static Sound resolve(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Map<String, Sound> sounds = index();
        for (String key : candidateKeys(raw)) {
            Sound sound = sounds.get(key);
            if (sound != null) {
                return sound;
            }
        }
        return null;
    }

    static java.util.Set<String> candidateKeys(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
        keys.add(lower);
        String normalized = lower.replace('.', '_');
        keys.add(normalized);
        if (!lower.contains(":")) {
            keys.add("minecraft:" + lower);
            keys.add("minecraft:" + normalized);
        } else {
            keys.add(lower.substring(lower.indexOf(':') + 1));
            keys.add(lower.substring(lower.indexOf(':') + 1).replace('.', '_'));
        }
        return keys;
    }

    private static Map<String, Sound> index() {
        Map<String, Sound> current = index;
        if (current != null) {
            return current;
        }
        synchronized (SoundResolver.class) {
            current = index;
            if (current != null) {
                return current;
            }
            Map<String, Sound> built = new LinkedHashMap<>();
            for (Sound sound : Registry.SOUNDS) {
                NamespacedKey key = sound.getKey();
                String full = key.toString().toLowerCase(Locale.ROOT);
                String path = key.getKey().toLowerCase(Locale.ROOT);
                String enumName = path.replace('.', '_');
                built.putIfAbsent(full, sound);
                built.putIfAbsent(path, sound);
                built.putIfAbsent(enumName, sound);
                built.putIfAbsent("minecraft:" + enumName, sound);
            }
            index = Map.copyOf(built);
            return index;
        }
    }
}
