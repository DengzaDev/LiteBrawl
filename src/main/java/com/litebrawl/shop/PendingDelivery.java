package com.litebrawl.shop;

import com.litebrawl.data.Profile;

import java.util.List;

/**
 * 待发放物品的交付顺序：「取出 → 同步落库成功 → 才允许发放」。
 *
 * <p>原来的顺序是 {@code drainPendingItems()} → {@code saveAsync()}（只是排队）→ 立刻 decode 发放。
 * 异步落库之前进程被杀（kill -9 / OOM / 断电），库里 {@code pending_items} 还在，
 * 下次进战场就重复发一遍；库里当时不可写则每一局都重复发（N13）。</p>
 *
 * <p>抽成不依赖 Bukkit 的独立类是为了能单测这个顺序：注入一个"会失败"的落库动作，
 * 就能断言队列被原样放回、且没有任何物品被交付。</p>
 */
final class PendingDelivery {

    /** 落库动作：true 表示整行（含 pending_items）真的写进库了。 */
    interface Persister {
        boolean save(Profile profile);
    }

    /**
     * @param items      可以发放的编码列表（落库失败时为空）
     * @param saveFailed true 表示队列非空但落库失败，物品已放回队列、不能发放
     */
    record Outcome(List<String> items, boolean saveFailed) {
    }

    private PendingDelivery() {
    }

    static Outcome take(Profile profile, Persister persister) {
        List<String> encoded = profile.pendingItems();
        if (encoded.isEmpty()) {
            return new Outcome(List.of(), false);
        }
        // 先在内存里清空 —— 落库写的就是"已清空"这一版
        profile.drainPendingItems();
        if (!persister.save(profile)) {
            // 没落库就不能发：把队列原样放回，等下次进战场再试
            profile.restorePendingItems(encoded);
            return new Outcome(List.of(), true);
        }
        return new Outcome(encoded, false);
    }
}
