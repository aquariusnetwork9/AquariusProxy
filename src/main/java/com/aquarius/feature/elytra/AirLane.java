package com.aquarius.feature.elytra;

import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.player.World;
import com.aquarius.util.math.MathHelper;
import org.jspecify.annotations.Nullable;

/** A straight sloped way through the air between a floor under a roof and the open sky next to it. */
public record AirLane(int x, int y, int z, double ux, double uz, double slope, int length) {
    private static final double[] SLOPES = {0.5, 0.7, 0.9};
    private static final double[] SIDEWAYS = {0, -0.7, 0.7, -1.4, 1.4};
    private static final int DIRECTIONS = 16;
    private static final int MAX_LENGTH = 48;
    private static final int GATE_RADIUS = 3;
    private static final int RUN_UP = 12;
    private static final double START = 1.5;
    private static final double BELOW = 2.2;
    private static final double ABOVE = 2.6;

    public static @Nullable AirLane in(int x, int y, int z) {
        return shortest(x, y, z, 0, 2);
    }

    public static @Nullable AirLane out(int x, int y, int z) {
        return shortest(x, y, z, RUN_UP, 1);
    }

    private static @Nullable AirLane shortest(int x, int y, int z, int runUp, int behind) {
        AirLane best = null;
        for (int i = 0; i < DIRECTIONS; i++) {
            double angle = Math.PI * 2 * i / DIRECTIONS, ux = Math.cos(angle), uz = Math.sin(angle);
            for (double slope : SLOPES) {
                var lane = new AirLane(x, y, z, ux, uz, slope, 0);
                int length = lane.reach(best != null ? best.length : MAX_LENGTH, runUp, behind);
                if (length > 0 && (best == null || length < best.length)) best = new AirLane(x, y, z, ux, uz, slope, length);
            }
        }
        return best;
    }

    private int reach(int limit, int runUp, int behind) {
        int open = -1;
        for (int d = -behind; d < limit; d++) {
            if (!clearAt(d)) return 0;
            if (d < 1 || !skyAt(d)) open = -1;
            else if (open < 0) open = d;
            if (open > 0 && d >= open + runUp) return d;
        }
        return 0;
    }

    public boolean isClear() {
        for (int d = 0; d <= length; d++) if (!clearAt(d)) return false;
        return skyAt(length);
    }

    private boolean clearAt(int d) {
        double height = heightAt(d);
        int from = Math.max(y, MathHelper.floorI(height - BELOW)), to = MathHelper.floorI(height + ABOVE);
        for (double side : SIDEWAYS) {
            int bx = MathHelper.floorI(x + 0.5 + ux * d - uz * side), bz = MathHelper.floorI(z + 0.5 + uz * d + ux * side);
            if (!BlockStateInterface.isLoaded(bx, bz)) return false;
            for (int by = from; by <= to; by++) if (!World.getBlock(bx, by, bz).isAir()) return false;
        }
        return true;
    }

    private boolean skyAt(int d) {
        int cx = MathHelper.floorI(x + 0.5 + ux * d), cz = MathHelper.floorI(z + 0.5 + uz * d);
        double lowest = heightAt(d) - BELOW;
        for (int dx = -GATE_RADIUS; dx <= GATE_RADIUS; dx++) {
            for (int dz = -GATE_RADIUS; dz <= GATE_RADIUS; dz++) {
                if (!BlockStateInterface.isLoaded(cx + dx, cz + dz) || LandingSpots.top(cx + dx, cz + dz) >= lowest) return false;
            }
        }
        return true;
    }

    public double heightAt(double along) {
        return y + START + slope * Math.max(0, along);
    }

    public double along(double px, double pz) {
        return (px - x - 0.5) * ux + (pz - z - 0.5) * uz;
    }

    public double aside(double px, double pz) {
        return Math.abs((pz - z - 0.5) * ux - (px - x - 0.5) * uz);
    }

    public double pointX(double along) {
        return x + 0.5 + ux * along;
    }

    public double pointZ(double along) {
        return z + 0.5 + uz * along;
    }
}
