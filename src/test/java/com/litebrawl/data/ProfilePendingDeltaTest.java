package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N4：载入期间发生的改动不能被库里读出来的数据覆盖。
 *
 * <p>原状：{@code Profile.hydrateFrom} 是整体赋值。玩家数据还在异步载入时，
 * 管理员 {@code /lb coins give}、击杀收益、改设置都作用在占位对象上，
 * 库里的数据一进来就把这些改动全冲掉了 —— 而管理员看到的是「已发放」。</p>
 */
class ProfilePendingDeltaTest {

    @Test
    @DisplayName("N4：载入期间发放的硬币不会被库里的余额覆盖")
    void pendingCoinsAreMerged() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        // 管理员在载入完成前发了 100 硬币
        placeholder.addCoins(100L);
        assertEquals(100L, placeholder.getCoins(), "内存里管理员看到的是 100");

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setCoins(500L);
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals(600L, placeholder.getCoins(), "500（库里）+ 100（管理员发放）= 600");
        assertTrue(placeholder.needsResave(), "叠加过改动必须再落一次库");
        assertTrue(placeholder.isDirty());
    }

    @Test
    @DisplayName("N4：载入期间扣掉的硬币同样不会被覆盖回去")
    void pendingCoinDeductionIsMerged() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.addCoins(100L);
        assertTrue(placeholder.takeCoins(40L));

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setCoins(500L);
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals(560L, placeholder.getCoins(), "500（库里）+ 60（净发放）= 560");
    }

    @Test
    @DisplayName("N4：载入期间把余额「设定」成具体值时，设定值优先（不加库里的余额）")
    void pendingAbsoluteValueWins() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.setCoins(500L);

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setCoins(300L);
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals(500L, placeholder.getCoins(), "「设定为 500」不能变成 300 + 500");
    }

    @Test
    @DisplayName("N4：载入期间的经验同样支持「设定为具体值」")
    void pendingAbsoluteExperienceWins() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.setExperience(80L);

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setExperience(10L);
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals(80L, placeholder.getExperience());
    }

    @Test
    @DisplayName("N4：载入期间发的经验不会被覆盖")
    void pendingExperienceIsMerged() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.addExperience(30L);

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setExperience(120L);
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals(150L, placeholder.getExperience());
        assertEquals(0L, placeholder.pendingExperience(), "增量在合并后清零");
        assertEquals(0L, placeholder.pendingCoins());
    }

    @Test
    @DisplayName("N4：载入期间改过的个人设置盖在库里的值上面")
    void pendingSettingsWin() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.setSetting("sidebar", "false");
        placeholder.setSetting("layout", "archer");

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setSetting("sidebar", "true");
        stored.setSetting("tab", "true");
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals("false", placeholder.setting("sidebar", null), "玩家改过的值要保留");
        assertEquals("archer", placeholder.setting("layout", null), "新加的项也要在");
        assertEquals("true", placeholder.setting("tab", null), "没改过的项照旧");
    }

    @Test
    @DisplayName("N4：载入期间删掉的设置项不会被库里的值顶回来")
    void pendingSettingRemovalWins() {
        Profile placeholder = new Profile(UUID.randomUUID(), "玩家");
        placeholder.setSetting("sidebar", null);

        Profile stored = new Profile(placeholder.getUuid(), "玩家");
        stored.setSetting("sidebar", "true");
        stored.markHydrated();

        placeholder.hydrateFrom(stored);

        assertEquals("fallback", placeholder.setting("sidebar", "fallback"),
                "玩家删掉的项不能被库里的旧值顶回来");
    }

    @Test
    @DisplayName("N4：新玩家（库里没有这行）载入后仍要保留发放的硬币并落库")
    void newPlayerKeepsPendingCoins() {
        Profile placeholder = new Profile(UUID.randomUUID(), "新玩家");
        placeholder.addCoins(100L);

        // 库里没有这行 → markHydrated
        placeholder.markHydrated();

        assertEquals(100L, placeholder.getCoins());
        assertTrue(placeholder.isDirty(), "有发放就必须落库，不能因为「确认了数据有效」就当干净");
        assertTrue(placeholder.needsResave());
    }

    @Test
    @DisplayName("N4：已载入的档案正常改钱不算增量（不会再被叠加一次）")
    void hydratedProfileModifiesNormally() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        // 从库里读出来的档案就是这样：先确认已载入，再填字段
        profile.markHydrated();
        profile.setCoins(500L);
        profile.addCoins(100L);

        assertEquals(600L, profile.getCoins());
        assertEquals(0L, profile.pendingCoins(), "已载入后不该再记增量");
        assertFalse(profile.needsResave());
    }
}
