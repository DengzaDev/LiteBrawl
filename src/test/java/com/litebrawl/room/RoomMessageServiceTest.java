package com.litebrawl.room;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class RoomMessageServiceTest {

    @Test
    void publicAndPrivateRoomsUseIndependentChannelKeys() {
        PrivateRoomService.Room first = new PrivateRoomService.Room(
                "room-a", UUID.randomUUID(), "OwnerA", "map", "world-a");
        PrivateRoomService.Room second = new PrivateRoomService.Room(
                "room-b", UUID.randomUUID(), "OwnerB", "map", "world-b");

        String publicKey = RoomMessageService.channelKeyFromRoom(null);
        String firstKey = RoomMessageService.channelKeyFromRoom(first);
        String secondKey = RoomMessageService.channelKeyFromRoom(second);

        assertEquals("public", publicKey);
        assertEquals("room:room-a", firstKey);
        assertEquals(firstKey, RoomMessageService.channelKeyFromRoom(first));
        assertNotEquals(publicKey, firstKey);
        assertNotEquals(firstKey, secondKey);
    }
}
