package com.litebrawl.extensions.fullbag;

import com.litebrawl.data.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AutoBuySettingsCodecTest {

    @Test
    void roundTripsPlayerSelectedItemKeysInOrder() {
        String encoded = AutoBuyService.encodeKeys(
                List.of("Golden_Apple", "healing", "golden_apple"));

        assertEquals("golden_apple,healing", encoded);
        assertEquals(List.of("golden_apple", "healing"),
                AutoBuyService.decodeKeys(encoded));
    }

    @Test
    void emptySelectionRoundTripsAsExplicitEmptyList() {
        assertEquals("", AutoBuyService.encodeKeys(List.of()));
        assertEquals(List.of(), AutoBuyService.decodeKeys(""));
    }

    @Test
    void explicitEmptyPlayerSelectionSurvivesProfileSerialization() {
        UUID uuid = UUID.randomUUID();
        Profile profile = new Profile(uuid, "Player");
        profile.setSetting(AutoBuyService.PLAYER_CUSTOM_SETTING, "true");
        profile.setSetting(AutoBuyService.PLAYER_ENABLED_SETTING, "false");
        profile.setSetting(AutoBuyService.PLAYER_ITEMS_SETTING, "");

        Profile restored = new Profile(uuid, "Player");
        restored.loadSettings(profile.serializeSettings());

        assertEquals("true",
                restored.setting(AutoBuyService.PLAYER_CUSTOM_SETTING, null));
        assertEquals("false",
                restored.setting(AutoBuyService.PLAYER_ENABLED_SETTING, null));
        assertEquals("", restored.setting(AutoBuyService.PLAYER_ITEMS_SETTING, ""));
    }

    @Test
    void deliveryQueuePreservesDuplicatePurchasesAcrossMultipleDeaths() {
        String encoded = AutoBuyService.encodeDeliveryQueue(
                List.of("golden_apple", "healing", "golden_apple"));

        assertEquals("golden_apple,healing,golden_apple", encoded);
        assertEquals(List.of("golden_apple", "healing", "golden_apple"),
                AutoBuyService.decodeDeliveryQueue(encoded));
    }

    @Test
    void parsesAndCyclesPurchaseTimingModes() {
        assertEquals(AutoBuyService.Timing.AFTER_DEATH,
                AutoBuyService.Timing.parse("after-death"));
        assertEquals(AutoBuyService.Timing.AFTER_DEATH,
                AutoBuyService.Timing.parse("respawn"));
        assertEquals(AutoBuyService.Timing.ALWAYS,
                AutoBuyService.Timing.parse("always"));
        assertEquals(AutoBuyService.Timing.ALWAYS,
                AutoBuyService.Timing.AFTER_DEATH.next());
        assertEquals(AutoBuyService.Timing.AFTER_DEATH,
                AutoBuyService.Timing.ALWAYS.next());
    }
}
