package com.aquarius.feature.tps;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class TPSCalculatorTest {

    @Test
    public void countsTheTicksThatReallyPassed() {
        assertEquals(20, TPSCalculator.ticksBetween(69037, 69057));
        assertEquals(5, TPSCalculator.ticksBetween(69032, 69037));
    }

    @Test
    public void assumesTheUsualIntervalWhenTheGameTimeIsNoHelp() {
        assertEquals(20, TPSCalculator.ticksBetween(500, 500));
        assertEquals(20, TPSCalculator.ticksBetween(500, 100));
        assertEquals(20, TPSCalculator.ticksBetween(0, 1_000_000));
    }

    @Test
    public void oneShortIntervalDoesNotRaiseTheAverage() {
        var tps = new BaseTPSCalculator(20) {};
        for (int i = 0; i < 9; i++) tps.recordTick(2_000_000_000L, 20);
        tps.recordTick(5_000_000L, 1);
        assertEquals(10, tps.getTPSValue(), 0.1);
    }

    @Test
    public void isTwentyWithoutData() {
        assertEquals(20, new BaseTPSCalculator(20) {}.getTPSValue());
    }
}
