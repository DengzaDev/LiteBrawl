package com.litebrawl.shop;

import com.litebrawl.data.Profile;

import java.util.List;

/**
 * 待发放物品的交付顺序：「取出 → 登记批次 → 落库成功 → 才允许发放」。
 *
 * <p>原来的顺序是 {@code drainPendingItems()} → {@code saveAsync()}（只是排队）→ 立刻 decode 发放。
 * 异步落库之前进程被杀（kill -9 / OOM / 断电），库里 {@code pending_items} 还在，
 * 下次进战场就重复发一遍；库里当时不可写则每一局都重复发（N13）。</p>
 *
 * <p>R3：为了不占用主线程（原来进战场时主线程要等落库，最多 5 秒），
 * 「至多一次」的判据从「同步落库」换成了**批次号**：
 * 取件时先在内存里登记批次号，与清空队列在同一次落库里写进库；
 * 落库成功（可以放到后台线程做）之后才允许发放。
 * 重复批次直接丢弃：后来的批次一旦提交，早先那一批就不该再发。</p>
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

    /**
     * 取件并登记批次号。
     *
     * <p>调用方拿到 {@link Outcome} 里的物品之后，<b>还要**先确认落库成功**</b>才允许发放
     * （落库失败时物品已被放回队列，{@code items} 是空的）。</p>
     *
     * @param batch 本次的发放批次号（单调递增，重复批次会被丢弃）
     */
    static Outcome takeWithBatch(Profile profile, long batch, Persister persister) {
        List<String> encoded = profile.pendingItems();
        if (encoded.isEmpty()) {
            return new Outcome(List.of(), false);
        }
        long previousBatch = profile.deliveredBatch();
        // 先在内存里清空 —— 落库写的就是"已清空"这一版
        profile.drainPendingItems();
        // 批次号与队列在同一次落库里写进去：两者必须同时可见，否则会出现
        // 「东西发了但记录没写」（重复发放）或「记录写了但东西没发」（丢件）
        profile.setDeliveredBatch(batch);
        if (!persister.save(profile)) {
            // 没落库就不能发：把队列原样放回，等下次进战场再试
            profile.restorePendingItems(encoded);
            profile.setDeliveredBatch(previousBatch);
            return new Outcome(List.of(), true);
        }
        return new Outcome(encoded, false);
    }

    /**
     * 取件（不带批次号的老入口）。
     *
     * <p>内部照样分配一个批次号并登记，保证「批次 + 队列」在同一次落库里写进去；
     * 落库失败时批次号也一起回滚。</p>
     */
    static Outcome take(Profile profile, Persister persister) {
        return takeWithBatch(profile, profile.nextDeliveryBatch(), persister);
    }
}
