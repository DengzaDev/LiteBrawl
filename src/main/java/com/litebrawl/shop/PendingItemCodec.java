package com.litebrawl.shop;

import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** 商店待发放物品在 Profile 字符串列中的稳定编码。 */
final class PendingItemCodec {

    private PendingItemCodec() {
    }

    static String encode(List<ItemStack> items) {
        List<byte[]> payloads = new ArrayList<>(items.size());
        for (ItemStack item : items) {
            payloads.add(item.serializeAsBytes());
        }
        return encodeBytes(payloads);
    }

    static String encodeBytes(List<byte[]> payloads) {
        List<String> parts = new ArrayList<>(payloads.size());
        for (byte[] payload : payloads) {
            parts.add(Base64.getUrlEncoder().withoutPadding().encodeToString(payload));
        }
        return String.join(",", parts);
    }

    static List<ItemStack> decode(String encoded) {
        List<ItemStack> items = new ArrayList<>();
        for (byte[] payload : decodeBytes(encoded)) {
            items.add(ItemStack.deserializeBytes(payload));
        }
        return items;
    }

    static List<byte[]> decodeBytes(String encoded) {
        List<byte[]> payloads = new ArrayList<>();
        if (encoded == null || encoded.isBlank()) {
            return payloads;
        }
        try {
            for (String part : encoded.split(",")) {
                if (!part.isBlank()) {
                    payloads.add(Base64.getUrlDecoder().decode(part));
                }
            }
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("待发放物品编码无效", ex);
        }
        return payloads;
    }
}
