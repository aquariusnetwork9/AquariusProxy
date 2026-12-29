package com.aquarius.feature.pathfinder.movement.movements;

import com.aquarius.feature.pathfinder.PathInput;
import com.aquarius.feature.pathfinder.movement.*;
import com.aquarius.feature.player.Rotation;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import com.google.common.collect.ImmutableSet;
import lombok.ToString;

import java.util.Set;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BOT;
import static com.aquarius.feature.pathfinder.movement.ActionCosts.COST_INF;

/** Swims below the surface, one block in any direction. */
@ToString(callSuper = true)
public class MovementSwim extends Movement {
    private static final double SINK_COST = 6, RISE_COST = 7;
    // height gained per tick when looking straight up, lost when looking straight down
    private static final double RISE_SPEED = 0.24, SINK_SPEED = 0.31;
    private static final double BODY_HEIGHT = 0.3;

    private boolean ready;

    public MovementSwim(BlockPos src, BlockPos dest) {
        super(src, dest, new BlockPos[0]);
    }

    @Override
    public double calculateCost(CalculationContext context) {
        return cost(context, src.x(), src.y(), src.z(), dest.x(), dest.y(), dest.z());
    }

    /** Water to swim in with the head below the surface. */
    public static boolean isDeep(CalculationContext context, int x, int y, int z) {
        return isStill(context, x, y, z) && isStill(context, x, y + 1, z);
    }

    private static boolean isStill(CalculationContext context, int x, int y, int z) {
        int state = context.getId(x, y, z);
        return MovementHelper.isWater(state) && MovementHelper.isLiquid(state) && context.getBlock(x, y, z) != BlockRegistry.BUBBLE_COLUMN;
    }

    public static double cost(CalculationContext context, int x, int y, int z, int destX, int destY, int destZ) {
        if (!context.endurance.canSwim || !isStill(context, x, y, z) || !isStill(context, destX, destY, destZ)) return COST_INF;
        boolean fromDeep = isStill(context, x, y + 1, z), toDeep = isStill(context, destX, destY + 1, destZ);
        if (!fromDeep && !toDeep) return COST_INF;
        if (!toDeep && !MovementHelper.canWalkThrough(destX, destY + 1, destZ)) return COST_INF;
        boolean flat = destY == y;
        if (x == destX && z == destZ) return destY > y ? RISE_COST : SINK_COST;
        if (x != destX && z != destZ && (!isStill(context, x, y, destZ) || !isStill(context, destX, y, z))) return COST_INF;
        double step = context.endurance.swimCost;
        if (x != destX && z != destZ) step *= Math.sqrt(2);
        if (!flat) step = Math.max(step, 1 / (destY > y ? RISE_SPEED : SINK_SPEED));
        return fromDeep ? step : step + SINK_COST;
    }

    @Override
    protected Set<BlockPos> calculateValidPositions() {
        return ImmutableSet.of(src, dest, new BlockPos(src.x(), dest.y(), src.z()), new BlockPos(dest.x(), src.y(), dest.z()));
    }

    @Override
    protected boolean autoJumpInLiquid() {
        return false;
    }

    @Override
    public MovementState updateState(MovementState state) {
        super.updateState(state);
        if (state.getStatus() != MovementStatus.RUNNING) return state;
        if (ctx.playerFeet().equals(dest)) return state.setStatus(MovementStatus.SUCCESS);
        if (!ready) {
            if (MovementHelper.isWater(src.above()) || Endurance.air() >= Math.min(Endurance.FULL_AIR - 10, airNeeded())) ready = true;
            else {
                // a deep breath before going down
                state.setInput(PathInput.JUMP, true);
                return state;
            }
        }

        double toX = dest.x() + 0.5 - BOT.getX(), toY = dest.y() + BODY_HEIGHT - BOT.getY(), toZ = dest.z() + 0.5 - BOT.getZ();
        double flat = Math.sqrt(toX * toX + toZ * toZ);
        var velocity = BOT.getVelocity();
        if (src.x() == dest.x() && src.z() == dest.z()) {
            // forward would carry it off to the side
            if (flat > 0.35) {
                look(state, toX - velocity.getX() * 5, toZ - velocity.getZ() * 5, 0);
                state.setInput(PathInput.MOVE_FORWARD, true);
            }
            state.setInput(dest.y() > src.y() ? PathInput.JUMP : PathInput.SNEAK, true);
            return state;
        }
        double speed = 1 / Endurance.swimTicks();
        double ticks = Math.max(1, flat / speed);
        double climb = toY / ticks;
        double up = Math.clamp(climb / (climb > 0 ? RISE_SPEED : SINK_SPEED), -0.95, 0.95);
        // water keeps most of the old speed, so steer against what is off course
        double wishX = toX / Math.max(flat, 0.01) * speed - velocity.getX() * 0.9, wishZ = toZ / Math.max(flat, 0.01) * speed - velocity.getZ() * 0.9;
        look(state, wishX, wishZ, up);
        state.setInput(PathInput.MOVE_FORWARD, true);
        if (BOT.isSwimming() || BOT.isEyeInWater()) state.setInput(PathInput.SPRINT, true);
        else state.setInput(PathInput.SNEAK, true);
        return state;
    }


    /** Air for the dive that starts here, up to the next spot with the head out of the water. */
    private double airNeeded() {
        var executor = BARITONE.getPathingBehavior().getCurrent();
        if (executor == null) return Endurance.FULL_AIR;
        var moves = executor.getPath().movements();
        double ticks = 0;
        for (int i = Math.max(0, executor.getPosition()); i < moves.size(); i++) {
            ticks += moves.get(i).getCost();
            if (!MovementHelper.isWater(moves.get(i).getDest().above())) return Endurance.airFor(ticks);
        }
        return Endurance.FULL_AIR;
    }

    private static void look(MovementState state, double x, double z, double up) {
        float yaw = (float) Math.toDegrees(Math.atan2(-x, z));
        float pitch = (float) -Math.toDegrees(Math.asin(up));
        state.setTarget(new MovementState.MovementTarget(new Rotation(yaw, pitch), true));
    }
}
