package com.aquarius.feature.trader;

import org.jspecify.annotations.NullMarked;

@NullMarked
public final class VillagerPricing {
    private VillagerPricing() {}

    public static int surcharge(int base, int demand, float multiplier) {
        return Math.max(0, (int) Math.floor((float) (base * demand) * multiplier));
    }

    public static int tradesAtNormalPrice(int base, int demand, float multiplier, int maxUses, int uses) {
        if (surcharge(base, demand, multiplier) > 0) return 0;
        int harmless = 0;
        while (harmless < maxUses && surcharge(base, harmless + 1, multiplier) == 0) harmless++;
        int total = Math.floorDiv(maxUses + harmless - Math.max(0, demand), 2);
        return Math.clamp(total - uses, 0, Math.max(0, maxUses - uses));
    }
}
