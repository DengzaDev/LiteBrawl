package com.litebrawl.shop;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CosmeticShopPriceTest {

    @Test
    void formatsCoinPriceAndFreePrice() {
        assertEquals("<gray>价格：<gold>60</gold> <gray>硬币</gray>",
                CosmeticShopService.priceLine(60L));
        assertEquals("<gray>价格：<green>免费</green></gray>",
                CosmeticShopService.priceLine(0L));
    }

    @Test
    void detectsExistingPriceLoreToAvoidDuplicates() {
        assertTrue(CosmeticShopService.hasConfiguredPrice(
                List.of("<gray>描述</gray>", "<gray>价格：<gold>%price%</gold> 硬币</gray>")));
        assertTrue(CosmeticShopService.hasConfiguredPrice(
                List.of("<gray>价格：60 硬币</gray>")));
        assertFalse(CosmeticShopService.hasConfiguredPrice(
                List.of("<gray>只有外观说明</gray>")));
        assertFalse(CosmeticShopService.hasConfiguredPrice(List.of()));
    }
}
