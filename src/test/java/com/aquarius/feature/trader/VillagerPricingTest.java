package com.aquarius.feature.trader;

import org.junit.jupiter.api.Test;

import static com.aquarius.feature.trader.VillagerPricing.surcharge;
import static com.aquarius.feature.trader.VillagerPricing.tradesAtNormalPrice;
import static org.junit.jupiter.api.Assertions.*;

class VillagerPricingTest {
    private static int nextDemand(int demand, int uses, int max) { return Math.max(0, demand + uses - (max - uses)); }

    @Test
    void buyingOutABookCostsAStackNextTime() {
        assertTrue(20 + surcharge(20, nextDemand(0, 12, 12), 0.2f) >= 64);
    }

    @Test
    void halfOfABookOffer() {
        assertEquals(6, tradesAtNormalPrice(20, 0, 0.2f, 12, 0));
        assertEquals(2, tradesAtNormalPrice(20, 0, 0.2f, 12, 4));
        assertEquals(0, tradesAtNormalPrice(20, 0, 0.2f, 12, 9));   // someone else bought more already
        assertEquals(0, tradesAtNormalPrice(20, 12, 0.2f, 12, 0));  // dearer now: wait
    }

    /** Buying what it allows at every restock never raises the price, for any offer, and never stalls. */
    @Test
    void priceNeverRises() {
        for (float mult : new float[] {0.05f, 0.2f}) for (int max : new int[] {1, 2, 3, 4, 8, 12, 16}) for (int base = 1; base <= 64; base++) {
            int demand = 0, bought = 0;
            for (int restock = 0; restock < 50; restock++) {
                assertEquals(0, surcharge(base, demand, mult));
                int n = tradesAtNormalPrice(base, demand, mult, max, 0);
                assertTrue(n <= max);
                bought += n;
                demand = nextDemand(demand, n, max);
            }
            if (max > 1) assertTrue(bought >= 50 * (max / 2), base + "/" + max + "/" + mult);
        }
    }

    @Test
    void recoversAfterABuyout() {
        int demand = nextDemand(0, 12, 12), waits = 0;
        while (tradesAtNormalPrice(24, demand, 0.2f, 12, 0) == 0) { demand = nextDemand(demand, 0, 12); waits++; }
        assertEquals(1, waits);
    }
}
