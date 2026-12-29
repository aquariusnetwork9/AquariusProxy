package com.aquarius.feature.pathfinder.calc;

import com.aquarius.feature.pathfinder.goals.*;
import com.aquarius.feature.pathfinder.movement.ActionCosts;
import com.aquarius.feature.pathfinder.movement.CalculationContext;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.feature.pathfinder.calc.TerrainMap.*;

/**
 * How far it really is to the goal, roughly: a search over the cubes of {@link TerrainMap} from the goal back to the start.
 * The block by block search uses it as its estimate, so it follows the tunnel instead of pushing against the wall.
 * Beyond the terrain the bot has seen it falls back to the straight line.
 */
final class TerrainGuide {
    private static final int MAX_CUBES = 12000;
    private static final int MAX_CUBES_FAR = 60000;
    private static final float DIAGONAL = (float) Math.sqrt(2);
    private static final float CLIMB = 4, DROP = 2;

    private final TerrainMap map = TerrainMap.INSTANCE;
    private final Survey survey = new Survey();
    private final Goal goal;
    private final CalculationContext context;
    private final int startX, startZ;
    private final float walk;
    /** Extra ticks for a block of rock on the way, and for one without ground. */
    private final float dig, bridge;

    /** Hash table from cube to its number, plus one. */
    private int[] table = new int[4096];
    private long[] cube = new long[1024];
    private float[] cost = new float[1024];
    private int[] next = new int[1024];
    private boolean[] settled = new boolean[1024];
    private int count;

    private float[] heapKey = new float[1024];
    private long[] heapItem = new long[1024];
    private int heapSize;

    /** The goal is in terrain that is loaded now, so there is no reason to stop at the edge of it. */
    boolean goalLoaded;
    private float frontier;
    private int surveyed;

    /** The ways out of the cubes asked about lately, four numbers each: x, z, cost from there, cost per block to get there. */
    private static final int RECENT = 1024;
    private static final float[] NONE = {};
    private final long[] recentCube = new long[RECENT];
    private final float[][] recentExits = new float[RECENT][];
    private final float[] exit = new float[(DIRECTIONS + 1) * 4];
    private int exits;

    private TerrainGuide(Goal goal, CalculationContext context, int startX, int startZ) {
        this.goal = goal;
        this.context = context;
        this.startX = startX;
        this.startZ = startZ;
        this.walk = (float) (CONFIG.client.extra.pathfinder.allowSprint ? ActionCosts.SPRINT_ONE_BLOCK_COST : ActionCosts.WALK_ONE_BLOCK_COST);
        this.dig = digPerBlock();
        this.bridge = context.hasThrowaway ? (float) (CONFIG.client.extra.pathfinder.blockPlacementPenalty + ActionCosts.SNEAK_ONE_BLOCK_COST) - walk : (float) ActionCosts.COST_INF;
    }

    private float digPerBlock() {
        if (context.noEdits || !context.allowBreak) return (float) ActionCosts.COST_INF;
        var rock = World.getCurrentDimension().name().contains("nether") ? BlockRegistry.NETHERRACK : BlockRegistry.STONE;
        double speed = context.toolSet.getStrVsBlock(rock);
        return speed > 0 ? (float) (2 * (1 / speed + context.breakBlockAdditionalCost)) : (float) ActionCosts.COST_INF;
    }

    static @Nullable TerrainGuide to(Goal goal, CalculationContext context, int x, int y, int z) {
        var target = goal instanceof GoalSafeWalk safe ? safe.target() : goal;
        if (!(target instanceof PosGoal) && !(target instanceof GoalXZ)) return null;
        var guide = new TerrainGuide(goal, context, x, z);
        return guide.build(target, x, y, z) ? guide : null;
    }

    private boolean build(Goal target, int x, int y, int z) {
        int goalX = target instanceof GoalXZ xz ? xz.x() : ((PosGoal) target).getGoalPos().x();
        int goalZ = target instanceof GoalXZ xz ? xz.z() : ((PosGoal) target).getGoalPos().z();
        goalLoaded = World.isChunkLoadedBlockPos(goalX, goalZ);
        if (goalLoaded) {
            if (target instanceof PosGoal at) relax(goalX >> SHIFT, layer(at.getGoalPos().y()), goalZ >> SHIFT, 0, -1);
            else for (int cy = 0; cy < layers(); cy++) if ((map.links(goalX >> SHIFT, cy, goalZ >> SHIFT, survey) & HAS_FLOOR) != 0) relax(goalX >> SHIFT, cy, goalZ >> SHIFT, 0, -1);
        } else {
            addRim(y);
        }
        long start = key(x >> SHIFT, layer(y), z >> SHIFT);
        float enough = Float.MAX_VALUE;
        int limit = goalLoaded ? MAX_CUBES : MAX_CUBES_FAR;
        while (heapSize > 0 && surveyed < limit) {
            frontier = heapKey[1];
            if (frontier > enough) break;
            long item = pop();
            if (item < 0) {
                openRim(-item - 1);
                continue;
            }
            int i = (int) item;
            if (settled[i]) continue;
            settled[i] = true;
            surveyed++;
            if (cube[i] == start) enough = frontier + 4 * SIZE * walk;
            expand(i);
        }
        if (heapSize == 0) frontier = Float.MAX_VALUE;
        return enough != Float.MAX_VALUE;
    }

    private void expand(int i) {
        int cx = cubeX(cube[i]), cy = cubeY(cube[i]), cz = cubeZ(cube[i]);
        int own = map.links(cx, cy, cz, survey);
        for (int d = 0; d < DIRECTIONS; d++) {
            // the cube that would walk in this direction to get here
            int fx = cx - DX[d], fy = cy - DY[d], fz = cz - DZ[d];
            if (fy < 0 || fy >= layers()) continue;
            int links = map.links(fx, fy, fz, survey);
            if (links == 0) continue;
            boolean open = (links & HAS_FLOOR) != 0 && (links & 1 << d) != 0;
            if (!open && d >= 4 && d < UP) continue;
            float rate = open ? walk : force(links, own);
            if (rate >= ActionCosts.COST_INF) continue;
            float step = SIZE * rate + rise(d);
            int to = i;
            float total = cost[i] + step;
            int after = next[i];
            if (open && after >= 0 && d < UP) {
                int ax = cubeX(cube[after]) - fx, az = cubeZ(cube[after]) - fz;
                // two steps around a corner are really one diagonal
                if (Math.abs(ax) == 1 && Math.abs(az) == 1 && cost[i] - cost[after] < SIZE * walk + CLIMB + 1) {
                    total = Math.min(total, cost[after] + SIZE * walk * DIAGONAL + rise(d));
                    to = after;
                }
            }
            relax(fx, fy, fz, total, to);
        }
    }

    /** Cost per block where there is no way yet: between two cubes with room in them it is only a thin wall. */
    private float force(int from, int to) {
        return walk + (half(from) + half(to)) / SIZE;
    }

    private float half(int links) {
        if ((links & HAS_FLOOR) != 0) return Math.min(dig, bridge) / 2;
        if ((links & SEALED) != 0 || links == 0) return (float) ActionCosts.COST_INF * SIZE;
        // rock can be dug, or walked over once it is bridged; a gap can only be bridged
        return ((links & GAP) != 0 ? bridge : dig) * SIZE / 2;
    }

    private static float rise(int d) {
        return DY[d] > 0 ? CLIMB : DY[d] < 0 ? DROP : 0;
    }

    private void relax(int cx, int cy, int cz, float total, int to) {
        long key = key(cx, cy, cz);
        int i = find(key);
        if (i < 0) {
            i = count++;
            if (i == cube.length) {
                int size = i * 2;
                cube = Arrays.copyOf(cube, size);
                cost = Arrays.copyOf(cost, size);
                next = Arrays.copyOf(next, size);
                settled = Arrays.copyOf(settled, size);
            }
            cube[i] = key;
            if (count * 2 > table.length) {
                table = new int[table.length * 4];
                for (int k = 0; k < i; k++) store(k);
            }
            store(i);
        } else if (settled[i] || cost[i] <= total) {
            return;
        }
        cost[i] = total;
        next[i] = to;
        push(total + toStart((cx << SHIFT) + SIZE / 2, (cz << SHIFT) + SIZE / 2), i);
    }

    /** Where the seen terrain ends, the straight line takes over. Columns are only looked at when they are next in line. */
    private void addRim(int y) {
        for (int chunkX = (startX >> 4) - RIM_CHUNKS; chunkX <= (startX >> 4) + RIM_CHUNKS; chunkX++) {
            for (int chunkZ = (startZ >> 4) - RIM_CHUNKS; chunkZ <= (startZ >> 4) + RIM_CHUNKS; chunkZ++) {
                int per = 16 >> SHIFT;
                if (!map.seen(chunkX * per, chunkZ * per)) continue;
                for (int d = 0; d < 4; d++) {
                    if (map.seen((chunkX + DX[d]) * per, (chunkZ + DZ[d]) * per)) continue;
                    for (int k = 0; k < per; k++) {
                        int cx = chunkX * per + (DX[d] > 0 ? per - 1 : DX[d] < 0 ? 0 : k), cz = chunkZ * per + (DZ[d] > 0 ? per - 1 : DZ[d] < 0 ? 0 : k);
                        int bx = (cx << SHIFT) + SIZE / 2, bz = (cz << SHIFT) + SIZE / 2;
                        push((float) goal.heuristic(bx, y, bz) + toStart(bx, bz), -key(cx, 0, cz) - 1);
                    }
                }
            }
        }
    }

    private static final int RIM_CHUNKS = 48;

    private void openRim(long column) {
        int cx = cubeX(column), cz = cubeZ(column);
        for (int cy = 0; cy < layers(); cy++) {
            if ((map.links(cx, cy, cz, survey) & HAS_FLOOR) == 0) continue;
            relax(cx, cy, cz, (float) goal.heuristic((cx << SHIFT) + SIZE / 2, bottom(cy) + SIZE / 2, (cz << SHIFT) + SIZE / 2), -1);
        }
    }

    private float toStart(int x, int z) {
        return octile(x - startX, z - startZ) * walk;
    }

    private static float octile(float dx, float dz) {
        dx = Math.abs(dx);
        dz = Math.abs(dz);
        return Math.max(dx, dz) + (DIAGONAL - 1) * Math.min(dx, dz);
    }

    /** Never less than the straight line. */
    float estimate(int x, int y, int z, float straight) {
        int cx = x >> SHIFT, cy = layer(y), cz = z >> SHIFT;
        long key = key(cx, cy, cz);
        int slot = (cx * 31 + cz) * 31 + cy & RECENT - 1;
        var ways = recentExits[slot];
        if (ways == null || recentCube[slot] != key) {
            recentCube[slot] = key;
            recentExits[slot] = ways = lookAround(key, cx, cy, cz);
        }
        if (ways.length == 0) return straight;
        float least = Float.MAX_VALUE;
        for (int e = 0; e < ways.length; e += 4) least = Math.min(least, ways[e + 2] + octile(ways[e] - x, ways[e + 1] - z) * ways[e + 3]);
        return Math.max(straight, least);
    }

    private float[] lookAround(long key, int cx, int cy, int cz) {
        exits = 0;
        int own = find(key);
        if (own >= 0 && settled[own] && next[own] < 0) return NONE;
        int links = map.links(cx, cy, cz, survey);
        for (int d = 0; d < DIRECTIONS; d++) {
            boolean open = (links & HAS_FLOOR) != 0 && (links & 1 << d) != 0;
            if (!open && d >= 4 && d < UP) continue;
            float rate = open ? walk : force(links, map.links(cx + DX[d], cy + DY[d], cz + DZ[d], survey));
            if (rate >= ActionCosts.COST_INF) continue;
            addExit(cx + DX[d], cy + DY[d], cz + DZ[d], rate, rise(d) + (d < UP ? 0 : SIZE * rate));
        }
        if (own >= 0 && settled[own] && next[own] >= 0) {
            long to = cube[next[own]];
            addExit(cubeX(to), cubeY(to), cubeZ(to), walk, 0);
        }
        return Arrays.copyOf(exit, exits);
    }

    private void addExit(int cx, int cy, int cz, float rate, float extra) {
        if (cy < 0 || cy >= layers()) return;
        int bx = (cx << SHIFT) + SIZE / 2, bz = (cz << SHIFT) + SIZE / 2;
        int i = find(key(cx, cy, cz));
        float rest = i >= 0 && settled[i] ? cost[i] : frontier == Float.MAX_VALUE ? Float.MAX_VALUE : Math.max(0, frontier - toStart(bx, bz));
        if (rest == Float.MAX_VALUE) return;
        exit[exits++] = bx;
        exit[exits++] = bz;
        exit[exits++] = rest + extra;
        exit[exits++] = rate;
    }

    private static int spread(long key) {
        key *= 0x9E3779B97F4A7C15L;
        return (int) (key >>> 32);
    }

    private int find(long key) {
        for (int at = spread(key) & table.length - 1; table[at] != 0; at = at + 1 & table.length - 1) {
            if (cube[table[at] - 1] == key) return table[at] - 1;
        }
        return -1;
    }

    private void store(int i) {
        int at = spread(cube[i]) & table.length - 1;
        while (table[at] != 0) at = at + 1 & table.length - 1;
        table[at] = i + 1;
    }

    private static long key(int cx, int cy, int cz) {
        return BlockPos.asLong(cx, cy, cz) & Long.MAX_VALUE;
    }

    private static int cubeX(long key) {
        return BlockPos.getX(key << 1 >> 1);
    }

    private static int cubeY(long key) {
        return BlockPos.getY(key);
    }

    private static int cubeZ(long key) {
        return BlockPos.getZ(key);
    }

    private void push(float key, long item) {
        if (++heapSize == heapKey.length) {
            heapKey = Arrays.copyOf(heapKey, heapSize * 2);
            heapItem = Arrays.copyOf(heapItem, heapSize * 2);
        }
        int i = heapSize;
        for (; i > 1 && heapKey[i >> 1] > key; i >>= 1) {
            heapKey[i] = heapKey[i >> 1];
            heapItem[i] = heapItem[i >> 1];
        }
        heapKey[i] = key;
        heapItem[i] = item;
    }

    private long pop() {
        long top = heapItem[1];
        float key = heapKey[heapSize];
        long item = heapItem[heapSize--];
        int i = 1;
        while (i * 2 <= heapSize) {
            int child = i * 2;
            if (child < heapSize && heapKey[child + 1] < heapKey[child]) child++;
            if (heapKey[child] >= key) break;
            heapKey[i] = heapKey[child];
            heapItem[i] = heapItem[child];
            i = child;
        }
        heapKey[i] = key;
        heapItem[i] = item;
        return top;
    }
}
