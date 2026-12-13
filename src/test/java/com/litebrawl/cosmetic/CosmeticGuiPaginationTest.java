package com.litebrawl.cosmetic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CosmeticGuiPaginationTest {

    @Test
    void pageCountHandlesEmptyAndFullPages() {
        assertEquals(1, CosmeticGui.pageCount(0));
        assertEquals(1, CosmeticGui.pageCount(36));
        assertEquals(2, CosmeticGui.pageCount(37));
        assertEquals(2, CosmeticGui.pageCount(72));
        assertEquals(3, CosmeticGui.pageCount(73));
    }
}
