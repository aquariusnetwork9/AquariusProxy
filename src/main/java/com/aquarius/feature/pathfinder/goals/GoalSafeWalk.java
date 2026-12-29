package com.aquarius.feature.pathfinder.goals;

import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.mc.block.BlockPos;
import org.jspecify.annotations.Nullable;

/** Reaches the wrapped goal without breaking or placing a single block. */
public final class GoalSafeWalk implements Goal {
    private final Goal target;
    private final @Nullable BlockPos targetPos;
    private volatile @Nullable BlockPos closest;
    private volatile boolean noWay;
    private volatile boolean stuck;

    public GoalSafeWalk(Goal target, @Nullable BlockPos targetPos) {
        this.target = target;
        this.targetPos = targetPos;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return target.isInGoal(x, y, z);
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return target.heuristic(x, y, z);
    }

    public Goal target() {
        return target;
    }

    public @Nullable BlockPos targetPos() {
        return targetPos;
    }

    public boolean isFullSearch() {
        return targetPos == null || BlockStateInterface.worldContainsLoadedChunk(targetPos.x(), targetPos.z());
    }

    public void noWay(@Nullable BlockPos closest) {
        this.closest = closest;
        this.noWay = true;
    }

    public boolean isNoWay() {
        return noWay;
    }

    public void stuck() {
        this.stuck = true;
    }

    public boolean isStuck() {
        return stuck;
    }

    public @Nullable BlockPos closest() {
        return closest;
    }

    @Override
    public String toString() {
        return "GoalSafeWalk[" + target + "]";
    }
}
