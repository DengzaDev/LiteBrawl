package com.litebrawl.util;

import org.bukkit.attribute.Attribute;

/** Resolves attribute names across Paper 1.21.x renames. */
public final class AttributeCompat {

    private static final Attribute ATTACK_SPEED = find("GENERIC_ATTACK_SPEED", "ATTACK_SPEED");
    private static final Attribute ATTACK_DAMAGE = find("GENERIC_ATTACK_DAMAGE", "ATTACK_DAMAGE");
    private static final Attribute MOVEMENT_SPEED = find("GENERIC_MOVEMENT_SPEED", "MOVEMENT_SPEED");

    private AttributeCompat() {
    }

    public static Attribute attackSpeed() {
        return ATTACK_SPEED;
    }

    public static Attribute attackDamage() {
        return ATTACK_DAMAGE;
    }

    public static Attribute movementSpeed() {
        return MOVEMENT_SPEED;
    }

    private static Attribute find(String... names) {
        for (String name : names) {
            try {
                return Attribute.valueOf(name);
            } catch (IllegalArgumentException ignored) {
                // 1.21.1 与 1.21.3+ 的属性名不同
            }
        }
        return null;
    }
}
