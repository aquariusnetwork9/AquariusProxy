package com.aquarius.feature.miner;

/** What the miner fights with. Close up the sword, further away the bow, and whichever there is if the other is missing. */
public enum Weapon {
    NONE, BOW, MELEE;

    private static final double TOO_CLOSE_FOR_BOW = 3.5;
    private static final double FAR_ENOUGH_FOR_BOW = 5.5;

    public static Weapon pick(Weapon now, double distance, boolean bow, boolean sword) {
        if (!bow) return sword ? MELEE : NONE;
        if (!sword) return BOW;
        return distance < (now == MELEE ? FAR_ENOUGH_FOR_BOW : TOO_CLOSE_FOR_BOW) ? MELEE : BOW;
    }
}
