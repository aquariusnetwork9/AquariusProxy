package com.aquarius.feature.pathfinder.calc;

import com.aquarius.feature.pathfinder.MutableMoveResult;
import com.aquarius.feature.pathfinder.calc.openset.BinaryHeapOpenSet;
import com.aquarius.feature.pathfinder.goals.Goal;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.pathfinder.movement.ActionCosts;
import com.aquarius.feature.pathfinder.movement.CalculationContext;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.pathfinder.movement.Moves;
import com.aquarius.feature.pathfinder.util.Favoring;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;

import java.util.Arrays;
import java.util.Optional;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.PATH_LOG;

public class AStarPathFinder extends AbstractNodeCostSearch {
    private static final int MAX_MAP_SIZE = 1_000_000;
    private static final long SAFE_WALK_TIMEOUT_MS = 5000;
    private static final int GUIDE_AFTER = Integer.getInteger("aquarius.pathfinder.guideAfter", 1500);
    private static final int FLOOD_AFTER = Integer.getInteger("aquarius.pathfinder.floodAfter", 256);
    private static final int FLOOD_EVERY = 32;
    private static final int FLOOD_SPOTS = 12;
    private static final int FLOOD_EASE = Integer.getInteger("aquarius.pathfinder.floodEase", 2000);
    private static final int FLOOD_UNTIL = Integer.getInteger("aquarius.pathfinder.floodUntil", 40000);
    public static long floods, noWays, wrongNoWays, guides, guideMicros, guideCubes;
    private static final boolean CHECK_SKIPS = Boolean.getBoolean("aquarius.pathfinder.checkSkips");
    public static long skipped, wrongSkips;
    private final Favoring favoring;
    private final CalculationContext calcContext;

    public AStarPathFinder(BlockPos realStart, int startX, int startY, int startZ, Goal goal, Favoring favoring, CalculationContext context) {
        super(realStart, startX, startY, startZ, goal, context);
        this.favoring = favoring;
        this.calcContext = context;
    }

    private static final int AIR_LEVELS = 4;

    private boolean isDeep(int x, int y, int z) {
        return MovementHelper.isWater(calcContext.getId(x, y, z)) && MovementHelper.isWater(calcContext.getId(x, y + 1, z));
    }

    private int airLevel(float held) {
        return (int) Math.min(AIR_LEVELS, held / calcContext.endurance.dive * AIR_LEVELS);
    }

    private static long atLevel(long hash, int level) {
        return hash ^ level * 0x9E3779B97F4A7C15L;
    }

    /** Whether some other way gets there no later and with at least as much air. */
    private boolean isBeaten(long hash, int level, float cost) {
        for (; level >= 0; level--) {
            var other = nodeIfPresent(atLevel(hash, level));
            if (other != null && other.cost <= cost) return true;
        }
        return false;
    }

    /** Air used up by the time the bot gets to the start, which may be the end of the path it is still on. */
    private float heldAtStart() {
        if (!calcContext.endurance.canSwim || !MovementHelper.isWater(calcContext.getId(startX, startY + 1, startZ))) return 0;
        float held = calcContext.endurance.held();
        var executor = BARITONE.getPathingBehavior().getCurrent();
        if (executor == null || !executor.getPath().getDest().equals(new BlockPos(startX, startY, startZ))) return held;
        var ahead = executor.getPath().movements();
        for (int i = Math.max(0, executor.getPosition()); i < ahead.size(); i++) {
            var dest = ahead.get(i).getDest();
            held = MovementHelper.isWater(calcContext.getId(dest.x(), dest.y() + 1, dest.z())) ? held + (float) ahead.get(i).getCost() : 0;
        }
        return held;
    }

    @Override
    protected Optional<IPath> calculate0(long primaryTimeout, long failureTimeout) {
        int minY = World.getCurrentDimension().minY();
        int height = World.getCurrentDimension().height();
        startNode = getNodeAtPosition(startX, startY, startZ, BlockPos.longHash(startX, startY, startZ));
        startNode.cost = 0;
        startNode.held = heldAtStart();
        // already short of air: getting out matters more than the damage
        float drowningBudget = startNode.held > calcContext.endurance.dive / 2 ? Float.MAX_VALUE : calcContext.endurance.budget;
        BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();
        openSet.insert(startNode);
        float[] bestHeuristicSoFar = new float[COEFFICIENTS.length];//keep track of the best node by the metric of (estimatedCostToGoal + cost / COEFFICIENTS[i])
        for (int i = 0; i < bestHeuristicSoFar.length; i++) {
            bestHeuristicSoFar[i] = startNode.estimatedCostToGoal;
            bestSoFar[i] = startNode;
        }
        MutableMoveResult res = new MutableMoveResult();
//        BetterWorldBorder worldBorder = new BetterWorldBorder(calcContext.world.getWorldBorder());
        long startTime = System.currentTimeMillis();
//        boolean slowPath = Baritone.settings().slowPath.value;
//        if (slowPath) {
//            logDebug("slowPath is on, path timeout will be " + Baritone.settings().slowPathTimeoutMS.value + "ms instead of " + primaryTimeout + "ms");
//        }
        // a safe walk to a loaded spot is all or nothing: search everything reachable, never head off on a partial path
        GoalSafeWalk fullSearch = goal instanceof GoalSafeWalk safe && safe.isFullSearch() ? safe : null;
        PathNode closest = startNode;
        long primaryTimeoutTime = startTime + (fullSearch != null ? SAFE_WALK_TIMEOUT_MS : primaryTimeout);
        long failureTimeoutTime = startTime + (fullSearch != null ? SAFE_WALK_TIMEOUT_MS : failureTimeout);
        boolean failing = true;
        int numNodes = 0;
        int numMovementsConsidered = 0;
        int numEmptyChunk = 0;
        boolean isFavoring = !favoring.isEmpty();
        int timeCheckInterval = 1 << 6;
        int pathingMaxChunkBorderFetch = 50;
        float minimumImprovement = MIN_IMPROVEMENT;
        Moves[] allMoves = Moves.values();
        GoalFlood flood = null;
        boolean noWay = false;
        while (!openSet.isEmpty() && numEmptyChunk < pathingMaxChunkBorderFetch && !cancelRequested && mapSize() < MAX_MAP_SIZE) {
            if ((numNodes & (timeCheckInterval - 1)) == 0) { // only call this once every 64 nodes (about half a millisecond)
                long now = System.currentTimeMillis(); // since nanoTime is slow on windows (takes many microseconds)
                if (now - failureTimeoutTime >= 0 || (!failing && now - primaryTimeoutTime >= 0)) {
                    break;
                }
            }
//            if (slowPath) {
//                try {
//                    Thread.sleep(Baritone.settings().slowPathTimeDelayMS.value);
//                } catch (InterruptedException ignored) {}
//            }
            if (numNodes == FLOOD_AFTER) {
                flood = GoalFlood.from(goal, calcContext);
                if (flood != null) floods++;
            }
            if (flood != null && numNodes % FLOOD_EVERY == 0) {
                var verdict = flood.spread(numNodes < FLOOD_EASE ? FLOOD_SPOTS : FLOOD_SPOTS / 6, pos -> nodeIfPresent(pos) != null);
                if (verdict != GoalFlood.Verdict.OPEN || numNodes >= FLOOD_UNTIL) flood = null;
                if (verdict == GoalFlood.Verdict.NO_WAY) {
                    noWay = true;
                    noWays++;
                    if (!CHECK_SKIPS) break;
                }
            }
            if (numNodes == GUIDE_AFTER && !calcContext.noEdits) {
                long t = System.nanoTime();
                var guide = TerrainGuide.to(goal, calcContext, startX, startY, startZ);
                guides++;
                guideMicros += (System.nanoTime() - t) / 1000;
                if (guide != null) {
                    guideCubes += guide.cubes();
                    if (guide.goalLoaded) pathingMaxChunkBorderFetch = Integer.MAX_VALUE;
                    restartWith(guide);
                    startNode.held = heldAtStart();
                    openSet = new BinaryHeapOpenSet();
                    openSet.insert(startNode);
                    closest = startNode;
                    failing = true;
                    Arrays.fill(bestHeuristicSoFar, startNode.estimatedCostToGoal);
                    Arrays.fill(bestSoFar, startNode);
                }
            }
            PathNode currentNode = openSet.removeLowest();
            mostRecentConsidered = currentNode;
            numNodes++;
            if (currentNode.estimatedCostToGoal < closest.estimatedCostToGoal) closest = currentNode;
            if (goal.isInGoal(currentNode.x(), currentNode.y(), currentNode.z())) {
                if (noWay) wrongNoWays++;
                PATH_LOG.info("Calculated path to goal in {}ms, {} movements considered", System.currentTimeMillis() - startTime, numMovementsConsidered);
                return Optional.of(new Path(realStart, startNode, currentNode, numNodes, goal, calcContext));
            }
            boolean canSwim = calcContext.endurance.canSwim && MovementHelper.isWater(calcContext.getId(currentNode.x(), currentNode.y(), currentNode.z()));
            for (int j = 0; j < allMoves.length; j++) {
                final Moves moves = allMoves[j];
                if (moves.swim && !canSwim) continue;
                int newX = currentNode.x() + moves.xOffset;
                int newZ = currentNode.z() + moves.zOffset;
                if ((newX >> 4 != currentNode.x() >> 4 || newZ >> 4 != currentNode.z() >> 4)
                    && !calcContext.isLoaded(newX, newZ)) {
                    // only need to check if the destination is a loaded chunk if it's in a different chunk than the start of the movement
                    if (!moves.dynamicXZ && fullSearch == null) { // only increment the counter if the movement would have gone out of bounds guaranteed
                        numEmptyChunk++;
                    }
                    continue;
                }
//                if (!moves.dynamicXZ && !worldBorder.entirelyContains(newX, newZ)) {
//                    continue;
//                }
                if (currentNode.y() + moves.yOffset > height || currentNode.y() + moves.yOffset < minY) {
                    continue;
                }
                boolean skip = false;
                if (moves.leastCost > 0) {
                    float least = isFavoring ? moves.leastCost * (float) calcContext.backtrackCostFavoringCoefficient : moves.leastCost;
                    int newY = currentNode.y() + moves.yOffset;
                    long there = BlockPos.longHash(newX, newY, newZ);
                    if (canSwim && isDeep(newX, newY, newZ)) {
                        if (isBeaten(there, airLevel(currentNode.held + least), currentNode.cost + least)) continue;
                        there = 0;
                    }
                    PathNode known = there == 0 ? null : nodeIfPresent(there);
                    skip = known != null && known.cost - (currentNode.cost + least) <= minimumImprovement;
                    if (skip) {
                        if (!CHECK_SKIPS) continue;
                        skipped++;
                    }
                }
                res.reset();
                moves.apply(calcContext, currentNode.x(), currentNode.y(), currentNode.z(), res);
                numMovementsConsidered++;
                float actionCost = (float) res.cost;
                if (actionCost >= ActionCosts.COST_INF) {
                    continue;
                }
                if (actionCost <= 0 || Float.isNaN(actionCost)) {
                    throw new IllegalStateException(moves + " calculated implausible cost " + actionCost);
                }
                // check destination after verifying it's not COST_INF -- some movements return a static IMPOSSIBLE object with COST_INF and destination being 0,0,0 to avoid allocating a new result for every failed calculation
//                if (moves.dynamicXZ && !worldBorder.entirelyContains(res.x, res.z)) { // see issue #218
//                    continue;
//                }
                float harm = currentNode.harm + res.harm;
                boolean deep = false;
                float held = 0;
                if (calcContext.endurance.canSwim && MovementHelper.isWater(calcContext.getId(res.x, res.y, res.z))) {
                    held = currentNode.held + actionCost;
                    deep = isDeep(res.x, res.y, res.z);
                    if (deep) {
                        float drowning = calcContext.endurance.drown(held) - calcContext.endurance.drown(currentNode.held);
                        if (drowning > 0) {
                            if (harm + drowning > drowningBudget) continue;
                            harm += drowning;
                            actionCost += (float) calcContext.endurance.cost(drowning);
                        }
                    } else {
                        if (held > calcContext.endurance.dive / 2) actionCost += calcContext.endurance.breathe(held);
                        held = 0;
                    }
                }
                if (res.harm > 0 && harm > calcContext.endurance.budget) {
                    continue;
                }
                if (!moves.dynamicXZ && (res.x != newX || res.z != newZ)) {
                    throw new IllegalStateException(moves + " " + res.x + " " + newX + " " + res.z + " " + newZ);
                }
                if (!moves.dynamicY && res.y != currentNode.y() + moves.yOffset) {
                    throw new IllegalStateException(moves + " " + res.y + " " + (currentNode.y() + moves.yOffset));
                }
                // landing on farmland tramples it
                if (calcContext.noEdits && res.y < currentNode.y() && calcContext.getBlock(res.x, res.y - 1, res.z) == BlockRegistry.FARMLAND) {
                    continue;
                }
                long hashCode = BlockPos.longHash(res.x, res.y, res.z);
                if (isFavoring) {
                    // see issue #18
                    actionCost = (float) (actionCost * favoring.calculate(hashCode));
                }
                // the quickest way down here may leave no air to go on, so keep a slower one with more air as well
                if (deep) {
                    int level = airLevel(held);
                    if (level > 0 && isBeaten(hashCode, level - 1, currentNode.cost + actionCost)) continue;
                    hashCode = atLevel(hashCode, level);
                }
                PathNode neighbor = getNodeAtPosition(res.x, res.y, res.z, hashCode);
                var tentativeCost = currentNode.cost + actionCost;
                if (skip) {
                    if (neighbor.cost - tentativeCost > minimumImprovement) wrongSkips++;
                    continue;
                }
                if (neighbor.cost - tentativeCost > minimumImprovement) {
                    neighbor.previous = currentNode;
                    neighbor.cost = tentativeCost;
                    neighbor.harm = harm;
                    neighbor.held = held;
                    if (neighbor.isOpen()) {
                        openSet.update(neighbor);
                    } else {
                        openSet.insert(neighbor);
                    }
                    // never stop half way with the head under water
                    if (!deep) for (int i = 0; i < COEFFICIENTS.length; i++) {
                        float heuristic = neighbor.estimatedCostToGoal + neighbor.cost / COEFFICIENTS[i];
                        if (bestHeuristicSoFar[i] - heuristic > minimumImprovement) {
                            bestHeuristicSoFar[i] = heuristic;
                            bestSoFar[i] = neighbor;
                            if (failing && getDistFromStartSq(neighbor) > MIN_DIST_PATH * MIN_DIST_PATH) {
                                failing = false;
                            }
                        }
                    }
                }
            }
        }
        if (mapSize() > MAX_MAP_SIZE) {
            PATH_LOG.info("Path node map too large: {}", mapSize());
        }
        if (cancelRequested) {
            return Optional.empty();
        }
        if (noWay) PATH_LOG.info("There is no way to {}, {} spots checked in {}ms", goal, numNodes, System.currentTimeMillis() - startTime);
        if (fullSearch != null) {
            PATH_LOG.info("No way without breaking blocks, {} spots checked in {}ms", numNodes, System.currentTimeMillis() - startTime);
            fullSearch.noWay(fullSearch.targetPos() == null ? null : new BlockPos(closest.x(), closest.y(), closest.z()));
            return Optional.empty();
        }
        PATH_LOG.debug("{} movements considered", numMovementsConsidered);
        PATH_LOG.debug("Open set size: {}", openSet.size());
        PATH_LOG.debug("PathNode map size: {}", mapSize());
        PATH_LOG.debug("{} nodes per second", (int) (numNodes * 1.0 / ((System.currentTimeMillis() - startTime) / 1000F)));
        Optional<IPath> result = bestSoFar(numNodes);
        if (result.isPresent()) {
            PATH_LOG.info("Calculated path in {}ms, goes for: {} blocks, {} movements considered",
                          System.currentTimeMillis() - startTime,
                          String.format("%.2f", result.map(p -> p.getSrc().distance(p.getDest())).orElse(0.0)),
                          numMovementsConsidered);
        } else {
            PATH_LOG.info("No path found in {}ms, {} movements considered", System.currentTimeMillis() - startTime, numMovementsConsidered);
        }

        return result;
    }
}
