package com.litebrawl.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N2：待发放队列必须有上限、序列化必须按字节截断。
 *
 * <p>原状：{@code addPendingItem} 无上限，一列 {@code VARCHAR(4096)}；约 100 件就超列长，
 * MySQL 严格模式下**整行**保存失败（硬币/经验/击杀一起不落库），且 dirty 永真会一直重试。</p>
 */
class PendingItemsLimitTest {

    private static String item(int index) {
        return "item" + index + "|STONE|1|-|0|0";
    }

    @Test
    @DisplayName("队列有硬上限：第 65 件的 addPendingItem 返回 false，队列不增长")
    void queueStopsAtHardLimit() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        for (int i = 0; i < Profile.MAX_PENDING_ITEMS; i++) {
            assertTrue(profile.addPendingItem(item(i)), "第 " + (i + 1) + " 件应该收下");
        }
        assertEquals(Profile.MAX_PENDING_ITEMS, profile.pendingItems().size());
        assertTrue(profile.pendingItemsFull());

        assertFalse(profile.addPendingItem(item(999)), "超过上限必须拒绝，调用方据此退款/拒绝购买");
        assertEquals(Profile.MAX_PENDING_ITEMS, profile.pendingItems().size(), "拒绝时不能悄悄塞进去");
        assertFalse(profile.addPendingItem(item(1000)));
        assertEquals(Profile.MAX_PENDING_ITEMS, profile.pendingItems().size());
    }

    @Test
    @DisplayName("上限内的序列化永远是完整件，不会被切半")
    void serializationKeepsWholeItems() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        for (int i = 0; i < Profile.MAX_PENDING_ITEMS; i++) {
            profile.addPendingItem(item(i));
        }
        String raw = profile.serializePendingItems();
        assertTrue(raw.getBytes(StandardCharsets.UTF_8).length <= Profile.MAX_PENDING_ITEMS_BYTES);

        String[] parts = raw.split(";", -1);
        assertEquals(Profile.MAX_PENDING_ITEMS, parts.length);
        for (String part : parts) {
            assertEquals(6, part.split("\\|", -1).length,
                    "每件编码必须是 6 段；被切半的编码在 decodePending 里会被当成非法跳过，等于付钱没货");
        }
        assertEquals(0, profile.snapshot().droppedPendingItems);
    }

    @Test
    @DisplayName("旧库里超长的历史数据：按整件丢弃最末几件，并报出丢弃数量")
    void oversizedHistoryIsTruncatedByWholeItems() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        // 绕过 addPendingItem 的上限，模拟"旧版本写进去的 3000 件"
        List<String> legacy = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            legacy.add(item(i));
        }
        profile.loadPendingItems(String.join(";", legacy));
        assertEquals(3000, profile.pendingItems().size(), "载入时不能擅自丢件（那是玩家已付费的东西）");

        Profile.Snapshot snapshot = profile.snapshot();

        int bytes = snapshot.pendingItems.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(bytes <= Profile.MAX_PENDING_ITEMS_BYTES,
                "序列化结果必须落在列容量内，实际 " + bytes + " 字节");
        assertTrue(snapshot.droppedPendingItems > 0, "超长必须报出丢弃件数，供保存方 warn");
        assertTrue(snapshot.pendingItems.startsWith(item(0) + ";"), "保留的必须是队首那些件，顺序不能乱");

        String[] kept = snapshot.pendingItems.split(";", -1);
        assertEquals(3000 - snapshot.droppedPendingItems, kept.length);
        for (String part : kept) {
            assertEquals(6, part.split("\\|", -1).length, "截断只能发生在件的边界上");
        }
    }

    @Test
    @DisplayName("取走再放回：内容与顺序原样恢复（落库失败的回滚路径）")
    void restorePutsBackExactlyWhatWasDrained() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        profile.addPendingItem(item(1));
        profile.addPendingItem(item(2));

        List<String> drained = profile.drainPendingItems();
        assertTrue(profile.pendingItems().isEmpty());

        profile.restorePendingItems(drained);

        assertEquals(List.of(item(1), item(2)), profile.pendingItems());
        assertTrue(profile.isDirty(), "回滚本身是一次修改，必须让下一轮存档再试");
    }

    @Test
    @DisplayName("回滚不受上限截断影响：已经收下的批次必须全部放回")
    void restoreIgnoresLimitForRolledBackBatch() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        List<String> legacy = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            legacy.add(item(i));
        }
        profile.loadPendingItems(String.join(";", legacy));

        List<String> drained = profile.drainPendingItems();
        profile.restorePendingItems(drained);

        assertEquals(200, profile.pendingItems().size(), "回滚不能变成真的丢件");
    }

    @Test
    @DisplayName("空白/null 不会被当成一件物品收下")
    void blankEntriesAreRejected() {
        Profile profile = new Profile(UUID.randomUUID(), "玩家");
        assertFalse(profile.addPendingItem(null));
        assertFalse(profile.addPendingItem("   "));
        assertTrue(profile.pendingItems().isEmpty());
        assertNotNull(profile.serializePendingItems());
    }
}
