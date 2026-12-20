package com.litebrawl.compat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;

/**
 * AuthMe 可选兼容。
 *
 * <p>AuthMe 是软依赖，不把它的 API 编译进插件；只有检测到 AuthMe 且能取到
 * API 时才启用登录检查。没有安装 AuthMe 时所有检查都放行，不改变原行为。</p>
 */
public final class AuthMeCompat {

    private static volatile boolean resolved;
    private static volatile boolean available;
    private static volatile Object api;
    private static volatile Method playerMethod;
    private static volatile Method nameMethod;
    private static volatile boolean failureLogged;

    private AuthMeCompat() {
    }

    public static boolean isAvailable() {
        resolve();
        return available;
    }

    public static boolean isAuthenticated(Player player) {
        if (player == null) {
            return false;
        }
        resolve();
        if (!available || api == null) {
            return true;
        }
        try {
            Object result;
            if (playerMethod != null) {
                result = playerMethod.invoke(api, player);
            } else if (nameMethod != null) {
                result = nameMethod.invoke(api, player.getName());
            } else {
                return true;
            }
            return !(result instanceof Boolean value) || value;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            if (!failureLogged) {
                failureLogged = true;
                Bukkit.getLogger().warning("AuthMe API 调用失败，已放行登录状态检查: "
                        + ex.getMessage());
            }
            return true;
        }
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        synchronized (AuthMeCompat.class) {
            if (resolved) {
                return;
            }
            resolved = true;
            if (Bukkit.getPluginManager().getPlugin("AuthMe") == null) {
                return;
            }
            try {
                Class<?> apiClass = Class.forName("fr.xephi.authme.api.v3.AuthMeApi");
                Method getInstance = apiClass.getMethod("getInstance");
                api = getInstance.invoke(null);
                if (api == null) {
                    return;
                }
                try {
                    playerMethod = apiClass.getMethod("isAuthenticated", Player.class);
                } catch (NoSuchMethodException ignored) {
                    nameMethod = apiClass.getMethod("isAuthenticated", String.class);
                }
                available = true;
            } catch (ReflectiveOperationException | LinkageError ex) {
                Bukkit.getLogger().warning("AuthMe 已安装但 API 不可用，已跳过登录检查: "
                        + ex.getMessage());
            }
        }
    }
}
