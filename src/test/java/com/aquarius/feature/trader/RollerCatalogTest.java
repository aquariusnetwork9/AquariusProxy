package com.aquarius.feature.trader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RollerCatalogTest {
    @Test
    void priceRanges() {
        assertEquals(10, RollerCatalog.minPrice("mending", 1));
        assertEquals(38, RollerCatalog.maxPrice("mending", 1));
        assertEquals(17, RollerCatalog.minPrice("sharpness", 5));
        assertEquals(64, RollerCatalog.maxPrice("sharpness", 5));
        assertEquals(5, RollerCatalog.minPrice("silk_touch", 1));
        assertEquals(19, RollerCatalog.maxPrice("silk_touch", 1));
    }

    @Test
    void librariansNeverSellTreasureOnlyBooks() {
        assertEquals(39, RollerCatalog.books().size());
        assertNull(RollerCatalog.book("soul_speed"));
        assertNull(RollerCatalog.book("not_an_enchantment"));
        assertNotNull(RollerCatalog.book("mending"));
    }

    @Test
    void odds() {
        var mending = RollerCatalog.book("mending");
        double any = RollerCatalog.bookOdds(mending, 1, 64);
        assertEquals(2.0 / 3 / 39, any, 1e-9);
        assertEquals(any / 15, RollerCatalog.bookOdds(mending, 1, 10), 1e-9);   // one of 15 prices
        assertEquals(0, RollerCatalog.bookOdds(mending, 1, 9), 1e-9);
        assertEquals(any / 5, RollerCatalog.bookOdds(RollerCatalog.book("sharpness"), 5, 64), 1e-9);
        assertEquals(2.0 / 3, RollerCatalog.itemOdds("fletching_table", "stick"), 1e-9);
        assertEquals(0, RollerCatalog.itemOdds("fletching_table", "bow"), 1e-9);
        assertEquals(1, RollerCatalog.itemOdds("stonecutter", "clay_ball"), 1e-9);
    }
}
