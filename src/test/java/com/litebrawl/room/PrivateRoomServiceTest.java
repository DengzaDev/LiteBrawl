package com.litebrawl.room;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrivateRoomServiceTest {

    @TempDir
    Path temp;

    @Test
    void copiesWorldAndSkipsLockFiles() throws Exception {
        Path source = temp.resolve("source");
        Path target = temp.resolve("target");
        Files.createDirectories(source.resolve("region"));
        Files.writeString(source.resolve("level.dat"), "level");
        Files.writeString(source.resolve("region/r.0.0.mca"), "chunk");
        Files.writeString(source.resolve("session.lock"), "lock");
        Files.writeString(source.resolve("uid.dat"), "uid");

        PrivateRoomService.copyWorld(source, target, 1024L * 1024L);

        assertTrue(Files.isRegularFile(target.resolve("level.dat")));
        assertEquals("chunk", Files.readString(target.resolve("region/r.0.0.mca")));
        assertFalse(Files.exists(target.resolve("session.lock")));
        assertFalse(Files.exists(target.resolve("uid.dat")));
    }

    @Test
    void enforcesCopyLimitAndSafeDeletionRoot() throws Exception {
        Path source = temp.resolve("source");
        Path target = temp.resolve("target");
        Files.createDirectories(source);
        Files.writeString(source.resolve("level.dat"), "1234567890");
        assertThrows(IOException.class,
                () -> PrivateRoomService.copyWorld(source, target, 2L));

        Path outside = temp.getParent().resolve("outside-litebrawl-test");
        assertThrows(IOException.class,
                () -> PrivateRoomService.deleteDirectory(outside, temp));
    }

    @Test
    void deletesOnlyInsideAllowedRoot() throws Exception {
        Path root = temp.resolve("worlds");
        Path room = root.resolve("room1");
        Files.createDirectories(room);
        Files.writeString(room.resolve("level.dat"), "x");

        PrivateRoomService.deleteDirectory(room, root);
        assertFalse(Files.exists(room));
    }

    @Test
    void roomRulesDefaultToFriendlyFireAndCanBeChanged() {
        UUID owner = UUID.randomUUID();
        var room = new PrivateRoomService.Room(
                "room1", owner, "房主", "arena", "room_world");

        assertTrue(room.friendlyFire());
        assertTrue(room.immediateRespawn());
        assertTrue(room.fallDamage());

        room.setFriendlyFire(false);
        room.setImmediateRespawn(false);
        room.setFallDamage(false);

        assertFalse(room.friendlyFire());
        assertFalse(room.immediateRespawn());
        assertFalse(room.fallDamage());
    }

    @Test
    void roomFreeShopAndQuiverStateAreTemporaryAndBounded() {
        UUID owner = UUID.randomUUID();
        var room = new PrivateRoomService.Room(
                "room2", owner, "房主", "arena", "room_world");

        assertTrue(room.freeShop());
        room.setFreeShop(false);
        assertFalse(room.freeShop());

        assertEquals(0, room.freeQuiverBonus(owner));
        assertEquals(11, room.upgradeFreeQuiver(owner, 0, 10, 12));
        assertEquals(12, room.upgradeFreeQuiver(owner, 0, 10, 12));
        assertEquals(-1, room.upgradeFreeQuiver(owner, 0, 10, 12));
        assertEquals(2, room.freeQuiverBonus(owner));

        room.clearPlayer(owner);
        assertEquals(0, room.freeQuiverBonus(owner));
        assertTrue(room.drainFreeItems(owner).isEmpty());
    }

    @Test
    void roomJoinCodeAndRuleControlsAreBounded() {
        UUID owner = UUID.randomUUID();
        var room = new PrivateRoomService.Room(
                "room3", owner, "房主", "arena", "room_world");

        assertTrue(room.codeJoin());
        assertTrue(room.joinCode().matches("[0-9A-F]{6}"));
        assertTrue(room.regenerateJoinCode().matches("[0-9A-F]{6}"));
        room.setCodeJoin(false);
        assertFalse(room.codeJoin());

        room.setPvpDamageMultiplier(0.5D);
        assertEquals(0.5D, room.pvpDamageMultiplier());
        room.setPvpDamageMultiplier(99D);
        assertEquals(5.0D, room.pvpDamageMultiplier());
        room.setPvpDamageMultiplier(0.01D);
        assertEquals(0.1D, room.pvpDamageMultiplier());
    }
}
