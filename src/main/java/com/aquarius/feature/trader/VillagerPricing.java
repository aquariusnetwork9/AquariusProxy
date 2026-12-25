package com.aquarius.feature.trader;

import org.jspecify.annotations.NullMarked;

/**
 * How Minecraft prices a villager offer, and how much can be bought without making it dearer.
 *
 * <p>At every restock {@code demand = max(0, demand + uses - (maxUses - uses))}, and the first input then costs
 * {@code floor(base * demand * priceMultiplier)} extra. Buying out a 12-use, 20 emerald book makes it cost 64 at the
 * next restock; buying six keeps it at 20 for good. Demand sinks again while nobody buys, by {@code maxUses} per
 * restock, and twice a Minecraft day even if the villager had nothing to restock.
 */
@NullMarked
public final class VillagerPricing {
    private VillagerPricing() {}

    /** What demand adds to the first input. The second input never gets dearer. */
    public static int surcharge(int base, int demand, float multiplier) {
        return Math.max(0, (int) Math.floor((float) (base * demand) * multiplier));
    }

    /**
     * Trades that can still be made before the next restock without raising the price after it. 0 while the offer is
     * already dearer than normal.
     */
    public static int tradesAtNormalPrice(int base, int demand, float multiplier, int maxUses, int uses) {
        if (surcharge(base, demand, multiplier) > 0) return 0;
        int harmless = 0;   // highest demand that still costs nothing extra (cheap items round down)
        while (harmless < maxUses && surcharge(base, harmless + 1, multiplier) == 0) harmless++;
        int total = Math.floorDiv(maxUses + harmless - Math.max(0, demand), 2);
        return Math.clamp(total - uses, 0, Math.max(0, maxUses - uses));
    }
}
