package com.aquarius.feature.pathfinder.goals;

import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.util.math.MathHelper;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/** Any spot with nothing overhead for a few blocks around: out of the building, with room to take off. */
public final class GoalOpenSky implements Goal {
    private static final int CLEAR_RADIUS = 2;
    private static final int UNLOADED = Integer.MAX_VALUE;
    private static final int RUNWAY = 16;
    private final Long2ObjectOpenHashMap<Integer> tops = new Long2ObjectOpenHashMap<>();
    private final double runwayX;
    private final double runwayZ;

    public GoalOpenSky() {
        this(0, 0);
    }

    /** Also wants nothing in the way for a take-off in the given direction (unit vector). */
    public GoalOpenSky(double runwayX, double runwayZ) {
        this.runwayX = runwayX;
        this.runwayZ = runwayZ;
    }

    public static boolean isRoofed(int x, int y, int z) {
        return BlockStateInterface.worldContainsLoadedChunk(x, z) && highestBlock(x, z) > y;
    }

    @Override
    public synchronized boolean isInGoal(int x, int y, int z) {
        if (top(x, z) >= y) return false;
        for (int dx = -CLEAR_RADIUS; dx <= CLEAR_RADIUS; dx++) {
            for (int dz = -CLEAR_RADIUS; dz <= CLEAR_RADIUS; dz++) {
                if (top(x + dx, z + dz) > y) return false;
            }
        }
        if (runwayX == 0 && runwayZ == 0) return true;
        for (int d = CLEAR_RADIUS + 1; d <= RUNWAY; d++) {
            if (top(MathHelper.floorI(x + 0.5 + runwayX * d), MathHelper.floorI(z + 0.5 + runwayZ * d)) > y + 1) return false;
        }
        return true;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return 0;
    }

    private int top(int x, int z) {
        long key = BlockPos.longHash(x, 0, z);
        Integer known = tops.get(key);
        if (known != null) return known;
        if (!BlockStateInterface.worldContainsLoadedChunk(x, z)) return UNLOADED;
        int top = highestBlock(x, z);
        tops.put(key, Integer.valueOf(top));
        return top;
    }

    private static int highestBlock(int x, int z) {
        var dim = World.getCurrentDimension();
        int top = dim.minY() + dim.height() - 1;
        while (top >= dim.minY() && World.getBlock(x, top, z).isAir()) top--;
        return top;
    }

    @Override
    public String toString() {
        return "GoalOpenSky";
    }
}
