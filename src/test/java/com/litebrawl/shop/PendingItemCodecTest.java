package com.litebrawl.shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingItemCodecTest {

    @Test
    @DisplayName("待发放物品：字节载荷经过 Base64 后顺序和内容不变")
    void roundTrip() {
        List<byte[]> input = List.of(
                "golden-apple".getBytes(StandardCharsets.UTF_8),
                new byte[]{0, 1, 2, 3, (byte) 255}
        );

        List<byte[]> output = PendingItemCodec.decodeBytes(PendingItemCodec.encodeBytes(input));

        assertEquals(2, output.size());
        assertTrue(java.util.Arrays.equals(input.get(0), output.get(0)));
        assertTrue(java.util.Arrays.equals(input.get(1), output.get(1)));
    }

    @Test
    @DisplayName("待发放物品：空值和损坏数据不会伪造物品")
    void emptyAndInvalidData() {
        assertTrue(PendingItemCodec.decodeBytes(null).isEmpty());
        assertTrue(PendingItemCodec.decodeBytes("").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> PendingItemCodec.decodeBytes("not-base64!"));
    }
}
