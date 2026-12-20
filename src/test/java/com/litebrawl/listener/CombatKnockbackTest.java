package com.litebrawl.listener;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class CombatKnockbackTest {

    @Test
    void horizontalAndVerticalKnockbackAreScaledIndependently() {
        assertArrayEquals(new double[]{0.6D, 0.4D, -0.3D},
                CombatListener.scaleKnockback(0.4D, 0.4D, -0.2D, 1.5D, 1.0D),
                1.0E-9D);
    }
}
