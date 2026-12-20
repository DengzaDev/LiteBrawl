package com.litebrawl.map;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapRegionSnapshotTest {

    @Test
    void regionNormalizesCornersAndRoundTripsText() {
        MapRegion region = MapRegion.between(10, 20, 30, -5, 40, 15);
        assertEquals(-5, region.minX());
        assertEquals(10, region.maxX());
        assertEquals(20, region.minY());
        assertEquals(40, region.maxY());
        assertEquals(15, region.minZ());
        assertEquals(30, region.maxZ());
        assertEquals(region, MapRegion.parse(region.serialize()));
        assertTrue(region.contains(0, 30, 20));
    }

    @Test
    void snapshotPayloadRoundTripsBlocks() throws Exception {
        MapRegion region = new MapRegion(100, 64, 200, 110, 70, 210);
        ByteArrayOutputStream recordBytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(recordBytes)) {
            out.writeInt(2);
            out.writeInt(3);
            out.writeInt(4);
            out.writeUTF("minecraft:stone");
        }
        byte[] payload = RegionSnapshotService.encodePayload(region, recordBytes.toByteArray(), 1);
        RegionSnapshotService.SnapshotData decoded = RegionSnapshotService.decodePayload(payload);
        assertEquals(region, decoded.region());
        assertEquals(1, decoded.blocks().size());
        assertEquals(new RegionSnapshotService.BlockRecord(
                102, 67, 204, "minecraft:stone"), decoded.blocks().get(0));
    }

    @Test
    void rejectsSnapshotBlocksOutsideRegion() throws Exception {
        MapRegion region = new MapRegion(100, 64, 200, 110, 70, 210);
        ByteArrayOutputStream recordBytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(recordBytes)) {
            out.writeInt(99);
            out.writeInt(0);
            out.writeInt(0);
            out.writeUTF("minecraft:stone");
        }
        byte[] payload = RegionSnapshotService.encodePayload(
                region, recordBytes.toByteArray(), 1);

        assertThrows(IOException.class, () -> RegionSnapshotService.decodePayload(payload));
    }

    @Test
    void extremeRegionVolumeSaturatesInsteadOfOverflowing() {
        MapRegion region = MapRegion.between(
                Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, region.volume());
    }
}
