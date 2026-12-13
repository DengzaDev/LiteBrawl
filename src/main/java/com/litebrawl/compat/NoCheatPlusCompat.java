package com.litebrawl.compat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Optional NoCheatPlus bridge.
 *
 * <p>LiteBrawl intentionally removes the 1.9 attack cooldown. Exempting only
 * FIGHT_SPEED and NET_ATTACKFREQUENCY prevents false positives without turning
 * off reach, aim or movement checks.</p>
 */
public final class NoCheatPlusCompat {

    private static Boolean available;
    private static Method exempt;
    private static Method unexempt;
    private static Object[] checkTypes = new Object[0];
    private static boolean warned;

    private NoCheatPlusCompat() {
    }

    public static void setCombat(Player player, boolean inCombat) {
        if (player == null || !initialize()) {
            return;
        }
        try {
            Method method = inCombat ? exempt : unexempt;
            for (Object checkType : checkTypes) {
                method.invoke(null, player, checkType);
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            warnOnce(ex);
        }
    }

    public static void clearAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            setCombat(player, false);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static synchronized boolean initialize() {
        if (available != null) {
            return available;
        }
        available = false;
        try {
            if (Bukkit.getPluginManager().getPlugin("NoCheatPlus") == null) {
                return false;
            }
            Class<?> manager = Class.forName("fr.neatmonster.nocheatplus.hooks.NCPExemptionManager");
            Class<?> checkTypeClass = Class.forName("fr.neatmonster.nocheatplus.checks.CheckType");
            exempt = manager.getMethod("exemptPermanently", Player.class, checkTypeClass);
            unexempt = manager.getMethod("unexempt", Player.class, checkTypeClass);
            List<Object> supported = new ArrayList<>();
            for (String name : new String[]{"FIGHT_SPEED", "NET_ATTACKFREQUENCY"}) {
                try {
                    supported.add(Enum.valueOf((Class<? extends Enum>) checkTypeClass, name));
                } catch (IllegalArgumentException ignored) {
                    // Older/newer NCP versions may not expose every check type.
                }
            }
            checkTypes = supported.toArray();
            available = !supported.isEmpty();
            return available;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            warnOnce(ex);
            return false;
        }
    }

    private static void warnOnce(Exception ex) {
        if (warned) {
            return;
        }
        warned = true;
        Bukkit.getLogger().warning("NoCheatPlus 兼容接入失败，将使用常规模式: " + ex.getMessage());
    }
}
