package com.aquarius.feature.pathfinder;

import com.aquarius.feature.elytra.LandingSpots;
import com.aquarius.feature.pathfinder.goals.GoalOpenSky;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.pathfinder.goals.GoalXZ;
import com.aquarius.mc.block.BlockPos;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

import static com.aquarius.Globals.BARITONE;

/** Walks that never break or place blocks, and how the last one went. */
public final class SafeWalk {
    public enum State { WALKING, ARRIVED, NO_WAY, STUCK, STOPPED }

    private record Walk(GoalSafeWalk goal, PathingRequestFuture future) {}

    private static volatile @Nullable Walk last;

    private SafeWalk() {}

    public static void to(int x, int z, BiConsumer<GoalSafeWalk, Boolean> onEnd) {
        start(new GoalSafeWalk(new GoalXZ(x, z), new BlockPos(x, 0, z)), onEnd);
    }

    public static void to(int x, int y, int z, BiConsumer<GoalSafeWalk, Boolean> onEnd) {
        start(new GoalSafeWalk(LandingSpots.goalFor(x, y, z), new BlockPos(x, y, z)), onEnd);
    }

    public static void outside(BiConsumer<GoalSafeWalk, Boolean> onEnd) {
        start(new GoalSafeWalk(new GoalOpenSky(), null), onEnd);
    }

    private static void start(GoalSafeWalk goal, BiConsumer<GoalSafeWalk, Boolean> onEnd) {
        var future = BARITONE.pathTo(goal);
        last = new Walk(goal, future);
        future.addExecutedListener(f -> onEnd.accept(goal, f.isAccepted()));
    }

    public static Map<String, Object> viewerState() {
        var walk = last;
        if (walk == null) return Map.of("state", "none");
        var m = new LinkedHashMap<String, Object>();
        m.put("state", state(walk).name().toLowerCase());
        var target = walk.goal.targetPos();
        if (target != null) m.put("target", new int[]{target.x(), target.z()});
        var closest = walk.goal.closest();
        if (closest != null) m.put("closest", new int[]{closest.x(), closest.y(), closest.z()});
        return m;
    }

    private static State state(Walk walk) {
        if (!walk.future.isCompleted()) return State.WALKING;
        if (walk.future.isAccepted()) return State.ARRIVED;
        if (walk.goal.isStuck()) return State.STUCK;
        return walk.goal.isNoWay() ? State.NO_WAY : State.STOPPED;
    }
}
