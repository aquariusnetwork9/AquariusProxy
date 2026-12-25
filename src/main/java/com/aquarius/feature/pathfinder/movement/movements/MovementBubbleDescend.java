package com.aquarius.feature.pathfinder.movement.movements;

import com.google.common.collect.ImmutableSet;
import com.aquarius.feature.pathfinder.movement.*;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import lombok.ToString;

import java.util.Set;

import static com.aquarius.feature.pathfinder.movement.ActionCosts.*;

@ToString(callSuper = true)
public class MovementBubbleDescend extends Movement {

    public MovementBubbleDescend(BlockPos start, BlockPos end) {
        super(start, end, new BlockPos[]{end});
    }

    @Override
    protected boolean autoJumpInLiquid() {
        return false;
    }

    @Override
    public double calculateCost(CalculationContext context) {
        return cost(context, src.x(), src.y(), src.z());
    }

    @Override
    protected Set<BlockPos> calculateValidPositions() {
        return ImmutableSet.of(src, dest);
    }

    public static double cost(CalculationContext context, int x, int y, int z) {
        if (!MovementHelper.isBubbleColumnDown(context.getId(x, y, z))) {
            return COST_INF;
        }
        if (!MovementHelper.isBubbleColumnDown(context.getId(x, y - 1, z))) {
            return COST_INF;
        }
        if (context.getBlock(x, y - 2, z) == BlockRegistry.MAGMA_BLOCK) {
            return COST_INF;
        }
        return BUBBLE_COLUMN_DOWN_ONE_COST;
    }

    @Override
    public MovementState updateState(MovementState state) {
        super.updateState(state);
        if (state.getStatus() != MovementStatus.RUNNING) {
            return state;
        }
        if (ctx.playerFeet().y() <= dest.y()) {
            return state.setStatus(MovementStatus.SUCCESS);
        }
        if (ctx.playerFeet().y() > src.y()) {
            return state.setStatus(MovementStatus.UNREACHABLE);
        }
        MovementHelper.moveToBlockCenter(state, ctx, src);
        return state;
    }
}
