package com.aquarius.feature.tps;

import com.aquarius.util.struct.CircularFifoQueue;
import lombok.Locked;

import java.util.concurrent.locks.ReentrantReadWriteLock;

public abstract class BaseTPSCalculator {
    private record Sample(double ticks, long ns) {}

    private final CircularFifoQueue<Sample> samples;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();

    public BaseTPSCalculator(int tpsBufferSize) {
        samples = new CircularFifoQueue<>(tpsBufferSize);
    }

    /**
     * record a tick event
     * @param expectedTicksBetween expected number of ticks between recorded ticks
     */
    @Locked
    public void recordTick(long nsElapsed, double expectedTicksBetween) {
        samples.add(new Sample(expectedTicksBetween, nsElapsed));
    }

    @Locked
    public void reset() {
        samples.clear();
    }

    @Locked
    private double getTickRateAverage() {
        // all ticks over all the time: the average of the rates jumps when two updates arrive shortly after each other
        double ticks = 0;
        double ns = 0;
        for (var sample : samples) {
            ticks += sample.ticks();
            ns += sample.ns();
        }
        if (ns <= 0) return 20.0;
        return ticks / (ns / (1000.0 * 1000.0 * 1000.0));
    }

    public String getTPS() {
        return String.format("%.2f", getTickRateAverage());
    }

    /**
     * Returns the current average server TPS as a double value
     * Falls back to 20.0 when insufficient data has been collected yet.
     */
    public double getTPSValue() {
        return getTickRateAverage();
    }
}
