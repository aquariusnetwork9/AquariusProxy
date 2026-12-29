package com.aquarius.feature.elytra;

import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.pathfinder.calc.AStarPathFinder;
import com.aquarius.feature.pathfinder.goals.Goal;
import com.aquarius.feature.pathfinder.goals.GoalBlock;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.goals.GoalOpenSky;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.pathfinder.goals.GoalXZ;
import com.aquarius.feature.pathfinder.movement.CalculationContext;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.pathfinder.movement.Openables;
import com.aquarius.feature.pathfinder.util.Favoring;
import com.aquarius.feature.pathfinder.util.PathCalculationResult;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Finds open ground to land on that the target can be walked to from, without breaking blocks. */
public final class LandingSpots {
    private static final int RADIUS = 80;
    private static final int MAX_CELLS = 400_000;
    private static final int MAX_CHECKED = 4;
    private static final int BESIDE_SQ = 4;
    private static final int SAVED_ABOVE = 3;
    private static final int RUNWAY_DETOUR = 100;
    private static final int LONG_WALK = 300;
    private static final int MAX_ROOFED = 1500;
    private static final int MORE_ROOFED = 200;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** The feet position, whether the bot can walk in from there, and the way in through the side when there is a roof above. */
    public record Spot(int x, int y, int z, boolean reachesTarget, @Nullable AirLane lane) {
        public Spot(int x, int y, int z, boolean reachesTarget) {
            this(x, y, z, reachesTarget, null);
        }
    }

    private record Candidate(int x, int y, int z, int score) {}

    private final int targetX;
    private final @Nullable Integer targetY;
    private final int targetZ;
    private final Goal goal;
    private final Long2ObjectOpenHashMap<Integer> tops = new Long2ObjectOpenHashMap<>();
    private final List<BlockPos> roofed = new ArrayList<>();
    private final int minY = World.getCurrentDimension().minY();
    private final int maxY = minY + World.getCurrentDimension().height() - 1;

    private LandingSpots(int targetX, @Nullable Integer targetY, int targetZ) {
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
        this.goal = goalFor(targetX, targetY, targetZ);
    }

    public static @Nullable Spot find(int targetX, @Nullable Integer targetY, int targetZ, boolean underRoofs) {
        return new LandingSpots(targetX, targetY, targetZ).find(underRoofs);
    }

    /** On foot to the open sky, or else to a floor with an open side to fly out of. */
    public record WayOut(@Nullable GoalOpenSky sky, @Nullable AirLane lane) {}

    /** The runway points at where the bot wants to go, and is not worth a long detour. Flying out saves a long walk. */
    public static WayOut wayOut(int x, int y, int z, double runwayX, double runwayZ, boolean walkFirst) {
        var start = new BlockPos(x, y, z);
        double near = ticks(start, new GoalSafeWalk(new GoalOpenSky(), null));
        if (near < 0 || near > LONG_WALK && !walkFirst) {
            var here = new LandingSpots(x, y, z);
            here.waysOut();
            var lane = here.lane(false);
            if (near < 0 || lane != null) return new WayOut(null, lane);
        }
        double runway = ticks(start, new GoalSafeWalk(new GoalOpenSky(runwayX, runwayZ), null));
        return new WayOut(runway >= 0 && runway <= near + RUNWAY_DETOUR ? new GoalOpenSky(runwayX, runwayZ) : new GoalOpenSky(), null);
    }

    private static double ticks(BlockPos from, GoalSafeWalk goal) {
        var context = new CalculationContext(goal);
        var result = new AStarPathFinder(from, from.x(), from.y(), from.z(), goal, new Favoring(null, context), context).calculate(5000, 5000);
        return result.getType() == PathCalculationResult.Type.SUCCESS_TO_GOAL ? result.getPath().map(path -> path.ticksRemainingFrom(0)).orElse(-1.0) : -1;
    }

    public static boolean isOpen(int x, int y, int z) {
        return new LandingSpots(x, y, z).open(x, y, z);
    }

    public static int top(int x, int z) {
        var dim = World.getCurrentDimension();
        int y = dim.minY() + dim.height() - 1;
        while (y >= dim.minY() && World.getBlock(x, y, z).isAir()) y--;
        return y;
    }

    /** The place itself. Saved at head height, in mid-air or as the block stood on, it means the floor right there. */
    public static Goal goalFor(int x, @Nullable Integer y, int z) {
        if (y == null) return new GoalXZ(x, z);
        if (!BlockStateInterface.isLoaded(x, z)) return new GoalBlock(x, y, z);
        if (!through(x, y, z) && stand(x, y + 1, z) && !stand(x, y - 1, z)) return new GoalBlock(x, y + 1, z);
        for (int down = 0; down <= SAVED_ABOVE && (down < 2 || through(x, y - down + 1, z)); down++) {
            if (stand(x, y - down, z)) return new GoalBlock(x, y - down, z);
        }
        return new GoalNear(x, y, z, BESIDE_SQ);
    }

    private @Nullable Spot find(boolean underRoofs) {
        var candidates = waysIn();
        candidates.sort(Comparator.comparingInt(Candidate::score));
        var checked = new ArrayList<Candidate>();
        for (var c : candidates) {
            if (checked.size() >= MAX_CHECKED) break;
            if (checked.stream().anyMatch(o -> Math.abs(o.x - c.x) + Math.abs(o.z - c.z) < 12)) continue;
            checked.add(c);
            if (canWalkIn(c)) return new Spot(c.x, c.y, c.z, true);
        }
        var lane = underRoofs && targetY != null ? lane(true) : null;
        if (lane != null) return new Spot(lane.x(), lane.y(), lane.z(), true, lane);
        Spot onTheGround = targetY != null ? nearestOpen(targetY + 2) : null;
        return onTheGround != null ? onTheGround : nearestOpen(maxY);
    }

    private @Nullable AirLane lane(boolean in) {
        AirLane best = null;
        int bestScore = Integer.MAX_VALUE, left = Math.min(roofed.size(), MAX_ROOFED);
        for (int i = 0; i < left; i++) {
            var cell = roofed.get(i);
            var lane = in ? AirLane.in(cell.x(), cell.y(), cell.z()) : AirLane.out(cell.x(), cell.y(), cell.z());
            if (lane == null) continue;
            if (best == null) left = Math.min(left, i + MORE_ROOFED);
            int score = i / 20 + lane.length() + bumps(cell.x(), cell.y(), cell.z()) * 4;
            if (score >= bestScore) continue;
            if (in ? !canWalkIn(new Candidate(cell.x(), cell.y(), cell.z(), 0))
                : ticks(new BlockPos(targetX, targetY, targetZ), new GoalSafeWalk(new GoalBlock(cell.x(), cell.y(), cell.z()), null)) < 0) continue;
            best = lane;
            bestScore = score;
        }
        return best;
    }

    private @Nullable Spot nearestOpen(int highest) {
        for (int r = 0; r <= RADIUS; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz += Math.abs(dx) == r || r == 0 ? 1 : 2 * r) {
                    int x = targetX + dx, z = targetZ + dz;
                    if (!BlockStateInterface.isLoaded(x, z)) continue;
                    int y = walkTop(x, z) + 1;
                    if (y <= highest && stand(x, y, z) && open(x, y, z) && bumps(x, y, z) == 0) return new Spot(x, y, z, false);
                }
            }
        }
        return null;
    }

    /** Walks backwards from the target to every spot it can be reached from. */
    private List<Candidate> waysIn() {
        var steps = new Long2ObjectOpenHashMap<Integer>();
        var queue = new ArrayDeque<BlockPos>();
        if (!BlockStateInterface.isLoaded(targetX, targetZ)) return new ArrayList<>();
        int around = targetY != null ? 2 : 0;
        for (int x = targetX - around; x <= targetX + around; x++) {
            for (int z = targetZ - around; z <= targetZ + around; z++) {
                for (int y = targetY != null ? targetY - SAVED_ABOVE : minY + 1; y <= (targetY != null ? targetY + 2 : maxY); y++) {
                    if (goal.isInGoal(x, y, z) && BlockStateInterface.isLoaded(x, z) && stand(x, y, z)) visit(steps, queue, x, y, z, 0);
                }
            }
        }
        var found = new ArrayList<Candidate>();
        while (!queue.isEmpty() && steps.size() < MAX_CELLS) {
            var cell = queue.poll();
            int x = cell.x(), y = cell.y(), z = cell.z(), walk = steps.get(BlockPos.asLong(x, y, z));
            if (roofed.size() < MAX_ROOFED && walkTop(x, z) >= y) roofed.add(cell);
            if (walkTop(x, z) < y && open(x, y, z)) {
                found.add(new Candidate(x, y, z, walk + 12 * bumps(x, y, z) + (roomy(x, y, z) ? 0 : 30)));
            }
            boolean tall = through(x, y + 1, z);
            if (climbable(x, y - 1, z) && stand(x, y - 1, z)) visit(steps, queue, x, y - 1, z, walk + 1);
            if (climbable(x, y, z) && stand(x, y + 1, z)) visit(steps, queue, x, y + 1, z, walk + 1);
            for (int[] side : SIDES) {
                int nx = x + side[0], nz = z + side[1];
                if (Math.abs(nx - targetX) > RADIUS || Math.abs(nz - targetZ) > RADIUS || !BlockStateInterface.isLoaded(nx, nz)) continue;
                if (stand(nx, y, nz)) visit(steps, queue, nx, y, nz, walk + 1);
                if (tall && stand(nx, y - 1, nz) && through(nx, y, nz) && through(nx, y + 1, nz)) visit(steps, queue, nx, y - 1, nz, walk + 2);
                for (int drop = 1; drop <= 3 && tall && through(x, y + drop + 1, z); drop++) {
                    if (stand(nx, y + drop, nz)) visit(steps, queue, nx, y + drop, nz, walk + 1);
                }
            }
        }
        return found;
    }

    /** Walks from the bot to every spot under a roof that it can reach. */
    private void waysOut() {
        var steps = new Long2ObjectOpenHashMap<Integer>();
        var queue = new ArrayDeque<BlockPos>();
        visit(steps, queue, targetX, targetY, targetZ, 0);
        while (!queue.isEmpty() && roofed.size() < MAX_ROOFED && steps.size() < MAX_CELLS) {
            var cell = queue.poll();
            int x = cell.x(), y = cell.y(), z = cell.z(), walk = steps.get(BlockPos.asLong(x, y, z)) + 1;
            if (walkTop(x, z) >= y && stand(x, y, z)) roofed.add(cell);
            if (climbable(x, y - 1, z) && stand(x, y - 1, z)) visit(steps, queue, x, y - 1, z, walk);
            if (climbable(x, y, z) && stand(x, y + 1, z)) visit(steps, queue, x, y + 1, z, walk);
            for (int[] side : SIDES) {
                int nx = x + side[0], nz = z + side[1];
                if (Math.abs(nx - targetX) > RADIUS || Math.abs(nz - targetZ) > RADIUS || !BlockStateInterface.isLoaded(nx, nz)) continue;
                if (stand(nx, y, nz)) visit(steps, queue, nx, y, nz, walk);
                if (stand(nx, y + 1, nz) && through(x, y + 1, z) && through(x, y + 2, z) && through(nx, y + 2, nz)) visit(steps, queue, nx, y + 1, nz, walk);
                for (int drop = 0; drop <= 3 && through(nx, y + 1 - drop, nz); drop++) {
                    if (stand(nx, y - drop, nz)) visit(steps, queue, nx, y - drop, nz, walk);
                }
            }
        }
    }

    private static void visit(Long2ObjectOpenHashMap<Integer> steps, ArrayDeque<BlockPos> queue, int x, int y, int z, int walk) {
        long cell = BlockPos.asLong(x, y, z);
        if (steps.containsKey(cell)) return;
        steps.put(cell, Integer.valueOf(walk));
        queue.add(new BlockPos(x, y, z));
    }

    private boolean canWalkIn(Candidate from) {
        var goal = new GoalSafeWalk(this.goal, new BlockPos(targetX, targetY != null ? targetY : 0, targetZ));
        return ticks(new BlockPos(from.x, from.y, from.z), goal) >= 0;
    }

    private boolean open(int x, int y, int z) {
        Block floor = World.getBlock(x, y - 1, z);
        if (floor == BlockRegistry.FARMLAND || floor == BlockRegistry.CAMPFIRE || floor == BlockRegistry.SOUL_CAMPFIRE) return false;
        return clear(x, y, z, 1);
    }

    private boolean roomy(int x, int y, int z) {
        return clear(x, y, z, 3);
    }

    private boolean clear(int x, int y, int z, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (!BlockStateInterface.isLoaded(x + dx, z + dz) || walkTop(x + dx, z + dz) >= y) return false;
            }
        }
        return true;
    }

    private int bumps(int x, int y, int z) {
        int n = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (!stand(x + dx, y, z + dz)) n++;
        }
        return n;
    }

    /** Highest block that is in the way, so not grass or flowers. */
    private int walkTop(int x, int z) {
        long key = BlockPos.asLong(x, 0, z);
        Integer known = tops.get(key);
        if (known != null) return known;
        int y = maxY;
        while (y >= minY && (World.getBlock(x, y, z).isAir() || (through(x, y, z) && !World.isFluid(World.getBlock(x, y, z))))) y--;
        tops.put(key, Integer.valueOf(y));
        return y;
    }

    private static boolean stand(int x, int y, int z) {
        return through(x, y, z) && (through(x, y + 1, z) || MovementHelper.fitsUnder(x, y, z))
            && !World.isFluid(World.getBlock(x, y, z))
            && (climbable(x, y, z) || MovementHelper.canWalkOn(x, y - 1, z, BlockStateInterface.getId(x, y - 1, z)));
    }

    private static boolean through(int x, int y, int z) {
        return MovementHelper.canWalkThrough(x, y, z) || Openables.isHatch(x, y, z)
            || Openables.isIronDoor(x, y, z) && Openables.hasOpener(x, y, z);
    }

    private static boolean climbable(int x, int y, int z) {
        Block b = World.getBlock(x, y, z);
        return b == BlockRegistry.LADDER || b == BlockRegistry.VINE || Openables.isHatch(x, y, z);
    }
}
