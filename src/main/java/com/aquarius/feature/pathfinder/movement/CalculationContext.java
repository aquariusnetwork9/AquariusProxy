package com.aquarius.feature.pathfinder.movement;

import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.pathfinder.PrecomputedData;
import com.aquarius.feature.pathfinder.goals.Goal;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.pathfinder.util.ToolSet;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

import static com.aquarius.Globals.*;
import static com.aquarius.feature.pathfinder.movement.ActionCosts.COST_INF;

public class CalculationContext {

    public final ToolSet toolSet = new ToolSet();
    public final boolean noEdits;
    public final boolean hasThrowaway;
//    public final boolean hasWaterBucket = Baritone.settings().allowWaterBucketFall.value && Inventory.isHotbarSlot(player.getInventory().findSlotMatchingItem(STACK_BUCKET_WATER)) && world.dimension() != Level.NETHER;
    public final boolean canSprint = CONFIG.client.extra.pathfinder.allowSprint && CACHE.getPlayerCache().getThePlayer().getFood() > 6;
    protected final double placeBlockCost = CONFIG.client.extra.pathfinder.blockPlacementPenalty; // protected because you should call the function instead
    public final boolean allowBreak;
    public final List<Block> allowBreakAnyway = CONFIG.client.extra.pathfinder.allowBreakAnyway.stream()
        .map(BlockRegistry.REGISTRY::get)
        .filter(Objects::nonNull)
        .toList();
    public final boolean allowParkour = CONFIG.client.extra.pathfinder.allowParkour;
    public final boolean allowParkourPlace = CONFIG.client.extra.pathfinder.allowParkourPlace;
//    public final boolean allowJumpAt256;
    public final boolean allowParkourAscend = CONFIG.client.extra.pathfinder.allowParkourAscend;
    public final boolean assumeWalkOnWater = false; // Baritone.settings().assumeWalkOnWater.value;
//    public boolean allowFallIntoLava;
    public final int frostWalker = 0;
    public final boolean allowDiagonalDescend = CONFIG.client.extra.pathfinder.allowDiagonalDescend;
    public final boolean allowDiagonalAscend = CONFIG.client.extra.pathfinder.allowDiagonalAscend;
    public final boolean allowDownward = CONFIG.client.extra.pathfinder.allowDownward;
    public final int minFallHeight = 3;
    public final int maxFallHeightNoWater;
    public final boolean allowLongFall;
    public final Endurance endurance;
    public final double longFallCostLogMultiplier = CONFIG.client.extra.pathfinder.longFallCostLogMultiplier;
    public final double longFallCostAddCost = CONFIG.client.extra.pathfinder.longFallCostAddCost;
//    public final int maxFallHeightBucket;
    public final double waterWalkSpeed = ActionCosts.WALK_ONE_IN_WATER_COST + ActionCosts.WALK_ONE_BLOCK_COST;
    public final double lavaWalkSpeed = CONFIG.client.extra.pathfinder.lavaWalkCost + ActionCosts.WALK_ONE_BLOCK_COST;
    public final double breakBlockAdditionalCost = CONFIG.client.extra.pathfinder.blockBreakAdditionalCost;
    public final double backtrackCostFavoringCoefficient = 0.5;
    public final double jumpPenalty = CONFIG.client.extra.pathfinder.jumpPenalty;
    public final double walkOnWaterOnePenalty = 3;

    public final PrecomputedData precomputedData = PrecomputedData.INSTANCE;
    @Nullable public final Goal goal;

    public CalculationContext(Goal goal) {
        this.goal = goal;
        this.noEdits = goal instanceof GoalSafeWalk;
        this.maxFallHeightNoWater = noEdits ? minFallHeight : CONFIG.client.extra.pathfinder.maxFallHeightNoWater;
        this.allowLongFall = !noEdits && CONFIG.client.extra.pathfinder.allowLongFall;
        this.endurance = new Endurance(!noEdits);
        this.allowBreak = !noEdits && CONFIG.client.extra.pathfinder.allowBreak;
        this.hasThrowaway = !noEdits && CONFIG.client.extra.pathfinder.allowPlace && BARITONE.getInventoryBehavior().hasGenericThrowaway();
    }
    public CalculationContext() {
        this(null);
    }

    public double costOfPlacingAt(CalculationContext context, int x, int y, int z, int current) {
        if (!hasThrowaway) { // only true if allowPlace is true, see constructor
            return COST_INF;
        }
        var pv = MovementHelper.PLACE_VETO;
        if (pv != null && pv.veto(x, y, z)) return COST_INF;
        if (context.goal != null && context.goal.isInGoal(x, y, z)) {
            return 0;
        }
        return placeBlockCost;
    }

    /** Between two blocks that do not break at once the game waits five ticks, one more goes into starting; two are in the setting. */
    private static final double DIG_PAUSE = 4;

    /** Ticks for one block. What breaks at once is gone while the bot walks on. */
    public double digTicks(double speed) {
        return (speed >= 1 ? 0 : Math.ceil(1 / speed) + DIG_PAUSE) + breakBlockAdditionalCost;
    }

    public double breakCostMultiplierAt(int x, int y, int z, int current) {
        if (noEdits) return COST_INF;
        if (!allowBreak && !allowBreakAnyway.contains(BlockStateInterface.getBlock(current))) {
            return COST_INF;
        }
        return 1;
    }

    public boolean isLoaded(final int x, final int z) {
        return BlockStateInterface.isLoaded(x, z);
    }

    public int getId(final BlockPos pos) {
        return getId(pos.x(), pos.y(), pos.z());
    }

    public Block getBlock(int x, int y, int z) {
        return World.getBlock(x, y, z);
    }

    public int getId(int x, int y, int z) {
        return World.getBlockStateId(x, y, z);
    }
}
