package com.aquarius.feature.pathfinder.calc;

import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.pathfinder.goals.*;
import com.aquarius.feature.pathfinder.movement.CalculationContext;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.function.LongPredicate;

import static com.aquarius.Globals.BLOCK_DATA;

/**
 * Spreads out from the goal over every spot a bot could possibly come from. It allows more than the real moves do,
 * so running out of spots before meeting the search from the other side proves that there is no way.
 */
final class GoalFlood {
    private static final int GOAL_RADIUS = 6;
    private static final byte[] FULL = new byte[BLOCK_DATA.blockStateRegistrySize()];

    enum Verdict { OPEN, NO_WAY, UNDECIDED }

    private final CalculationContext context;
    private final LongArrayList queue = new LongArrayList(256);
    private int head;
    private final LongOpenHashSet seen = new LongOpenHashSet(256);
    private final boolean canDig;
    private final boolean unloadedIsWall;
    private final int maxDrop;
    private final int minY, maxY;
    private Verdict verdict = Verdict.OPEN;

    private GoalFlood(CalculationContext context, boolean unloadedIsWall) {
        this.context = context;
        this.unloadedIsWall = unloadedIsWall;
        this.canDig = !context.noEdits && (context.allowBreak || !context.allowBreakAnyway.isEmpty());
        var dimension = World.getCurrentDimension();
        this.minY = dimension.minY();
        this.maxY = minY + dimension.height();
        this.maxDrop = context.allowLongFall ? dimension.height() : Math.max(context.maxFallHeightNoWater, context.endurance.longestFall()) + 1;
    }

    /** Null when the goal or the settings leave too much open to ever prove anything. */
    static @Nullable GoalFlood from(Goal goal, CalculationContext context) {
        if (context.hasThrowaway || context.allowParkour) return null;
        boolean safe = goal instanceof GoalSafeWalk walk && walk.isFullSearch();
        var flood = new GoalFlood(context, safe);
        return flood.addGoal(goal instanceof GoalSafeWalk walk ? walk.target() : goal) ? flood : null;
    }

    private boolean addGoal(Goal goal) {
        switch (goal) {
            case GoalComposite composite -> {
                for (var part : composite.goals()) if (!addGoal(part)) return false;
                return composite.goals().length > 0;
            }
            case GoalXZ xz -> {
                if (!context.isLoaded(xz.x(), xz.z())) return false;
                for (int y = minY; y < maxY; y++) add(xz.x(), y, xz.z());
                return true;
            }
            case GoalNear near when near.rangeSq() > (GOAL_RADIUS - 1) * (GOAL_RADIUS - 1) -> {
                return false;
            }
            case PosGoal at -> {
                var pos = at.getGoalPos();
                for (int x = pos.x() - GOAL_RADIUS; x <= pos.x() + GOAL_RADIUS; x++) {
                    for (int z = pos.z() - GOAL_RADIUS; z <= pos.z() + GOAL_RADIUS; z++) {
                        for (int y = pos.y() - GOAL_RADIUS; y <= pos.y() + GOAL_RADIUS; y++) {
                            if (!goal.isInGoal(x, y, z)) continue;
                            if (!context.isLoaded(x, z)) return false;
                            add(x, y, z);
                        }
                    }
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void add(int x, int y, int z) {
        long pos = BlockPos.asLong(x, y, z);
        if (seen.add(pos) && canBeAt(x, y, z)) queue.add(pos);
    }

    /** Looks at up to this many more spots. */
    Verdict spread(int spots, LongPredicate reached) {
        while (spots-- > 0 && verdict == Verdict.OPEN) {
            if (head == queue.size()) {
                verdict = Verdict.NO_WAY;
                break;
            }
            long pos = queue.getLong(head++);
            int x = BlockPos.getX(pos), y = BlockPos.getY(pos), z = BlockPos.getZ(pos);
            if (reached.test(BlockPos.longHash(x, y, z))) {
                verdict = Verdict.UNDECIDED;
                break;
            }
            boolean atEdge = (x & 15) == 0 || (x & 15) == 15 || (z & 15) == 0 || (z & 15) == 15;
            boolean softLanding = MovementHelper.isLiquid(context.getId(x, y, z));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (atEdge && !context.isLoaded(x + dx, z + dz)) {
                        if (unloadedIsWall) continue;
                        verdict = Verdict.UNDECIDED;
                        return verdict;
                    }
                    for (int dy = -1; dy <= 1; dy++) if (come(x + dx, y + dy, z + dz, reached)) return verdict;
                    if (dx == 0 == (dz == 0)) continue;
                    // dropping down onto this spot
                    for (int drop = 2; y + drop < maxY && !full(x, y + drop - 2, z); drop++) {
                        softLanding |= MovementHelper.isClimbable(x, y + drop - 2, z);
                        if (drop > maxDrop && !softLanding) break;
                        if (come(x + dx, y + drop, z + dz, reached)) return verdict;
                    }
                }
            }
        }
        return verdict;
    }

    private boolean come(int x, int y, int z, LongPredicate reached) {
        if (y < minY || y >= maxY) return false;
        long pos = BlockPos.asLong(x, y, z);
        if (!seen.add(pos)) return false;
        if (reached.test(BlockPos.longHash(x, y, z))) {
            verdict = Verdict.UNDECIDED;
            return true;
        }
        if (canBeAt(x, y, z)) queue.add(pos);
        return false;
    }

    private boolean canBeAt(int x, int y, int z) {
        int at = context.getId(x, y, z), below = context.getId(x, y - 1, z);
        if (!canDig && (full(at) || full(x, y + 1, z))) return false;
        return MovementHelper.canWalkOn(context, x, y - 1, z, below)
            || MovementHelper.isLiquid(at) || MovementHelper.isLiquid(below)
            || MovementHelper.isClimbable(x, y, z) || MovementHelper.isClimbable(x, y - 1, z);
    }

    private boolean full(int x, int y, int z) {
        return full(BlockStateInterface.getId(x, y, z));
    }

    private static boolean full(int state) {
        if (FULL[state] == 0) FULL[state] = (byte) (BLOCK_DATA.isShapeFullBlock(state) ? 2 : 1);
        return FULL[state] == 2;
    }
}
