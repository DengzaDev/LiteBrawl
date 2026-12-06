package com.litebrawl.web;

import com.litebrawl.data.FindResult;
import com.litebrawl.data.Profile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N1 的旁路：网页离线保存玩家档案。
 *
 * <p>{@code ProfileService.save} 有 {@code isHydrated} 守卫，但网页那条
 * {@code WebConfigServer.saveProfile} 原来对离线玩家直接 {@code storage().save(profile)}，
 * 完全绕过守卫 —— 只要上游给过一份占位档案（读库失败后的那个对象），网页保存就会把真实余额写成 0。</p>
 */
class WebProfileSaveGuardTest {

    @Test
    @DisplayName("未载入的占位档案不许写库（网页侧与 ProfileService 用同一条判据）")
    void placeholderIsNotSaveable() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        assertFalse(placeholder.isHydrated());
        assertFalse(WebConfigServer.saveableProfile(placeholder));
        assertFalse(WebConfigServer.saveableProfile(null));
    }

    @Test
    @DisplayName("从库里读到过的档案（Found）可以写")
    void hydratedProfileIsSaveable() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        profile.markHydrated();
        assertTrue(WebConfigServer.saveableProfile(profile));

        Profile stored = new Profile(UUID.randomUUID(), "玩家");
        stored.setCoins(500);
        stored.markHydrated();
        assertTrue(WebConfigServer.saveableProfile(
                ((FindResult.Found) FindResult.found(stored)).profile()));
    }
}
