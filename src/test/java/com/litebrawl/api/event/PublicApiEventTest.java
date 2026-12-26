package com.litebrawl.api.event;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicApiEventTest {

    @Test
    @DisplayName("公开事件具备 Bukkit HandlerList，并可控制取消状态")
    void cancellableEvents() {
        LiteBrawlJoinEvent join = new LiteBrawlJoinEvent(null, null, null);
        LiteBrawlPurchaseEvent purchase = new LiteBrawlPurchaseEvent(null, null, null);

        assertNotNull(LiteBrawlJoinEvent.getHandlerList());
        assertNotNull(LiteBrawlPurchaseEvent.getHandlerList());
        assertNotNull(LiteBrawlRespawnEvent.getHandlerList());
        assertNotNull(LiteBrawlQuestCompleteEvent.getHandlerList());
        assertNotNull(LiteBrawlRoomCreateEvent.getHandlerList());
        assertNotNull(LiteBrawlRoomCloseEvent.getHandlerList());
        assertFalse(join.isCancelled());
        join.setCancelled(true);
        assertTrue(join.isCancelled());
        purchase.setCancelled(true);
        assertTrue(purchase.isCancelled());
    }

    @Test
    @DisplayName("击杀事件复制助杀列表，外部修改不影响事件快照")
    void killEventCopiesAssistants() {
        List<UUID> assistants = new ArrayList<>();
        assistants.add(UUID.randomUUID());
        LiteBrawlKillEvent event = new LiteBrawlKillEvent(
                null, null, null, 5L, 8L, 20L, assistants);

        assistants.clear();
        assertEquals(1, event.getAssistants().size());
        assertEquals(5L, event.getCoins());
        assertEquals(8L, event.getExperience());
        assertEquals(20L, event.getBounty());
        assertThrows(UnsupportedOperationException.class, () -> event.getAssistants().clear());
    }

    @Test
    @DisplayName("新增的重生与任务完成事件携带正确快照")
    void newEventsCarryPayload() {
        LiteBrawlQuestCompleteEvent quest = new LiteBrawlQuestCompleteEvent(
                null, null, "daily_kills", 120L, 60L);
        assertEquals("daily_kills", quest.getQuestId());
        assertEquals(120L, quest.getCoins());
        assertEquals(60L, quest.getExperience());

        LiteBrawlRespawnEvent respawn = new LiteBrawlRespawnEvent(null, null);
        assertEquals(null, respawn.getPlayer());

        LiteBrawlRoomCreateEvent created = new LiteBrawlRoomCreateEvent(null, "r1", "Steve", true);
        assertEquals("r1", created.getRoomId());
        assertEquals("Steve", created.getOwnerName());
        assertTrue(created.isDuelRoom());

        LiteBrawlRoomCloseEvent closed = new LiteBrawlRoomCloseEvent(null, "r1", "Steve");
        assertEquals("r1", closed.getRoomId());
        assertEquals("Steve", closed.getOwnerName());
    }
}
