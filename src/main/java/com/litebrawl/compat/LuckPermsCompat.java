package com.litebrawl.compat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;

/**
 * 可选 LuckPerms 接入。
 *
 * <p>权限判断仍走 Bukkit 的 {@code hasPermission}，LuckPerms 会自然接管；这里额外读取
 * 已缓存的聊天前缀和主权限组，供聊天格式的 {@code %luckperms%} / {@code %luckperms_group%}
 * 占位符使用。未安装 LuckPerms 或反射失败时静默返回空值。</p>
 */
public final class LuckPermsCompat {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder().character('&').hexColors().build();

    private static Boolean available;
    private static Object playerAdapter;
    private static Method getMetaData;
    private static Method getUser;
    private static Method getPrefix;
    private static Method getPrimaryGroup;

    private LuckPermsCompat() {
    }

    public static boolean isAvailable() {
        return initialize();
    }

    public static Component prefix(Player player) {
        String prefix = prefixString(player);
        if (prefix == null || prefix.isEmpty()) {
            return Component.empty();
        }
        return LEGACY.deserialize(prefix);
    }

    public static String prefixString(Player player) {
        if (player == null || !initialize()) {
            return "";
        }
        try {
            Object meta = getMetaData.invoke(playerAdapter, player);
            String prefix = meta == null ? null : (String) getPrefix.invoke(meta);
            return prefix == null ? "" : prefix;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "";
        }
    }

    public static String primaryGroup(Player player) {
        if (player == null || !initialize()) {
            return "";
        }
        try {
            Object user = getUser.invoke(playerAdapter, player);
            String group = user == null ? null : (String) getPrimaryGroup.invoke(user);
            return group == null ? "" : group;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "";
        }
    }

    private static synchronized boolean initialize() {
        if (available != null) {
            return available;
        }
        available = false;
        try {
            if (Bukkit.getPluginManager().getPlugin("LuckPerms") == null) {
                return false;
            }
            Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider");
            Object luckPerms = provider.getMethod("get").invoke(null);
            Class<?> luckPermsType = Class.forName("net.luckperms.api.LuckPerms");
            Object adapter = luckPermsType.getMethod("getPlayerAdapter", Class.class)
                    .invoke(luckPerms, Player.class);
            Class<?> adapterType = Class.forName("net.luckperms.api.platform.PlayerAdapter");
            Class<?> metadataType = Class.forName("net.luckperms.api.cacheddata.CachedMetaData");
            Class<?> userType = Class.forName("net.luckperms.api.model.user.User");

            playerAdapter = adapter;
            getMetaData = adapterType.getMethod("getMetaData", Object.class);
            getUser = adapterType.getMethod("getUser", Object.class);
            getPrefix = metadataType.getMethod("getPrefix");
            getPrimaryGroup = userType.getMethod("getPrimaryGroup");
            available = true;
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            playerAdapter = null;
            return false;
        }
    }
}
