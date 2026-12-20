package com.litebrawl.replay;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReplayServiceTest {

    @Test
    void replayPayloadRoundTripsTracksAndFrames() throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000001");
        ReplayService.ReplayData data = new ReplayService.ReplayData(
                "world", "arena", 2,
                List.of(new ReplayService.Track(0, player, "Alice")),
                List.of(new ReplayService.Frame(0, 0, 1.5, 64.0, -3.5, 90.0F, 10.0F, 20.0F)));
        ReplayService.ReplayData decoded =
                ReplayService.decodePayload(ReplayService.encodeReplayData(data));
        assertEquals(data, decoded);
    }

    @Test
    void replayIdsAreSafeFileNames() {
        assertEquals("my-replay_1", ReplayService.sanitizeId("  My Replay_1  "));
        assertEquals("a-b", ReplayService.sanitizeId("../a//b"));
    }

    @Test
    void rejectsNonFiniteReplayFrames() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x4C425250);
            out.writeInt(1);
            out.writeUTF("world");
            out.writeUTF("arena");
            out.writeInt(2);
            out.writeInt(1);
            out.writeUTF("00000000-0000-0000-0000-000000000001");
            out.writeUTF("Alice");
            out.writeInt(1);
            out.writeInt(0);
            out.writeInt(0);
            out.writeDouble(Double.NaN);
            out.writeDouble(64.0D);
            out.writeDouble(0.0D);
            out.writeFloat(0.0F);
            out.writeFloat(0.0F);
            out.writeFloat(20.0F);
        }

        assertThrows(IOException.class,
                () -> ReplayService.decodePayload(bytes.toByteArray()));
    }
}
