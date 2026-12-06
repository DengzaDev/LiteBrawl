package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N3：秒退不能留下「幽灵档案」。
 *
 * <p>原状：进服后异步读库还没回来就秒退，{@code unload} 的 {@code cache.remove} 先执行，
 * 读库回来 {@code computeIfAbsent} 又塞一条新对象进缓存 —— 下次进服命中的是陈旧值，
 * 它还可能被自动存档写回库里。</p>
 */
class ProfileCacheTest {

    @Test
    @DisplayName("N3：玩家下线后，那次还在飞的载入不得再把档案塞回缓存")
    void unloadedProfileIsNotAdopted() {
        ProfileCache cache = new ProfileCache();
        UUID uuid = UUID.randomUUID();

        // 玩家秒退：记下下线标记
        cache.markUnloading(uuid, 1_000L);

        // 异步读库这时才回来
        Profile loaded = new Profile(uuid, "玩家");
        loaded.setCoins(500L);
        loaded.markHydrated();

        assertFalse(cache.adoptLoaded(uuid, loaded, false),
                "玩家已经下线，这份档案不能进缓存");
        assertNull(cache.get(uuid), "缓存里不能留下幽灵档案");
    }

    @Test
    @DisplayName("N3：玩家还在线时，载入结果正常进缓存")
    void onlineProfileIsAdopted() {
        ProfileCache cache = new ProfileCache();
        UUID uuid = UUID.randomUUID();

        Profile loaded = new Profile(uuid, "玩家");
        loaded.markHydrated();

        assertTrue(cache.adoptLoaded(uuid, loaded, false));
        assertSame(loaded, cache.get(uuid));
    }

    @Test
    @DisplayName("N3：本来就在缓存里的档案照旧留在缓存里")
    void cachedProfileStays() {
        ProfileCache cache = new ProfileCache();
        UUID uuid = UUID.randomUUID();
        Profile placeholder = cache.computeIfAbsent(uuid, "玩家");

        // 载入时用的就是缓存里那个对象（ProfileService.load 的写法）
        placeholder.markHydrated();
        assertTrue(cache.adoptLoaded(uuid, placeholder, true));
        assertSame(placeholder, cache.get(uuid), "已经在缓存里的对象不会被换掉");
    }

    @Test
    @DisplayName("N3：玩家重连后不再是「下线中」，载入可以正常入缓存")
    void reconnectClearsUnloadingFlag() {
        ProfileCache cache = new ProfileCache();
        UUID uuid = UUID.randomUUID();

        cache.markUnloading(uuid, 1_000L);
        assertTrue(cache.isUnloading(uuid));

        cache.clearUnloading(uuid);
        assertFalse(cache.isUnloading(uuid));

        Profile loaded = new Profile(uuid, "玩家");
        loaded.markHydrated();
        assertTrue(cache.adoptLoaded(uuid, loaded, false));
    }

    @Test
    @DisplayName("N3：太久以前的下线标记会被清掉（免得只增不减）")
    void staleUnloadingFlagsArePruned() {
        ProfileCache cache = new ProfileCache();
        UUID uuid = UUID.randomUUID();

        cache.markUnloading(uuid, 1_000L);
        cache.pruneUnloading(1_000L + ProfileCache.UNLOADING_TTL_MS + 1L,
                ProfileCache.UNLOADING_TTL_MS);

        assertFalse(cache.isUnloading(uuid));
        assertEquals(0, cache.size());
    }
}
