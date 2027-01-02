package com.aquarius.feature.miner;

import org.junit.jupiter.api.Test;

import static com.aquarius.feature.miner.Weapon.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class WeaponTest {
    @Test
    public void bowFarSwordClose() {
        assertEquals(BOW, Weapon.pick(NONE, 18, true, true));
        assertEquals(MELEE, Weapon.pick(NONE, 2, true, true));
    }

    @Test
    public void usesWhatThereIs() {
        assertEquals(BOW, Weapon.pick(NONE, 2, true, false));
        assertEquals(MELEE, Weapon.pick(NONE, 18, false, true));
        assertEquals(NONE, Weapon.pick(BOW, 10, false, false));
    }

    @Test
    public void doesNotFlipBackAndForth() {
        assertEquals(MELEE, Weapon.pick(MELEE, 4.5, true, true));
        assertEquals(BOW, Weapon.pick(BOW, 4.5, true, true));
        assertEquals(BOW, Weapon.pick(MELEE, 6, true, true));
    }
}
