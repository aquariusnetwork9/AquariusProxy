package com.aquarius.feature.litematica;

import com.aquarius.feature.player.World;
import java.util.ArrayDeque;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import static com.aquarius.Globals.BLOCK_DATA;

/**
 * "Can the bot still walk out?" — a flood fill over the space it can stand in, from its feet, to anywhere outside the
 * build's footprint or above its top. Moves: walk to a neighbour, step up one, drop down up to 4, and pillar straight
 * up where there's headroom (the pathfinder scaffolds). Used to refuse a placement that would close the bot in (the
 * last gap in a wall it's standing behind, the roof over it), and to tell when it already is boxed in.
 */
public final class EscapeCheck {
    private EscapeCheck() {}

    private static final int MAX_NODES = 40_000;
    /** Longest drop counted as a way out (the pathfinder's maxFallHeight default; a scaffold pillar under a
     *  roof-like build is often taller than 4). */
    private static final int MAX_DROP = 8;

    /** True if, with an extra solid block at (bx,by,bz) (none if {@code withBlock} is false), the bot is closed in. */
    public static boolean trapped(BuildPlan p, int fx, int fy, int fz, boolean withBlock, int bx, int by, int bz) {
        int minX = p.minX() - 1, maxX = p.maxX() + 1, minZ = p.minZ() - 1, maxZ = p.maxZ() + 1, topY = p.maxY() + 1;
        if (fx < minX || fx > maxX || fz < minZ || fz > maxZ || fy > topY) return false;     // already outside
        LongOpenHashSet seen = new LongOpenHashSet();
        ArrayDeque<Long> q = new ArrayDeque<>();
        long start = BuildPlan.key(fx, fy, fz);
        seen.add(start);
        q.add(start);
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!q.isEmpty()) {
            if (seen.size() > MAX_NODES) return false;                                      // big open space
            long k = q.poll();
            int x = (int) (k >> 38), z = (int) ((k << 26) >> 38), y = (int) ((k << 52) >> 52);
            if (x < minX || x > maxX || z < minZ || z > maxZ || y > topY) return false;     // out
            boolean head2 = !solid(x, y + 2, z, withBlock, bx, by, bz);
            for (int[] d : dirs) {
                int nx = x + d[0], nz = z + d[1];
                if (standable(nx, y, nz, withBlock, bx, by, bz)) {
                    int ly = y;                                                             // drop down
                    for (int i = 0; i < MAX_DROP && !solid(nx, ly - 1, nz, withBlock, bx, by, bz); i++) ly--;
                    if (!solid(nx, ly - 1, nz, withBlock, bx, by, bz)) continue;                 // too far down
                    visit(nx, ly, nz, seen, q);
                } else if (head2 && standable(nx, y + 1, nz, withBlock, bx, by, bz)) {
                    visit(nx, y + 1, nz, seen, q);                                          // step up
                }
            }
            if (head2) visit(x, y + 1, z, seen, q);                                         // pillar up
        }
        return true;
    }

    private static void visit(int x, int y, int z, LongOpenHashSet seen, ArrayDeque<Long> q) {
        long k = BuildPlan.key(x, y, z);
        if (seen.add(k)) q.add(k);
    }

    private static boolean standable(int x, int y, int z, boolean wb, int bx, int by, int bz) {
        return !solid(x, y, z, wb, bx, by, bz) && !solid(x, y + 1, z, wb, bx, by, bz);
    }

    private static boolean solid(int x, int y, int z, boolean wb, int bx, int by, int bz) {
        if (wb && x == bx && y == by && z == bz) return true;
        int id = World.getBlockStateId(x, y, z);
        if (id == 0 || BLOCK_DATA.isReplaceable(id)) return false;
        String n = World.getBlock(x, y, z).name();
        if (n.endsWith("_door") && !n.startsWith("iron") || n.endsWith("_fence_gate")) return false;
        var boxes = BLOCK_DATA.getCollisionBoxesFromBlockStateId(id);
        return boxes != null && !boxes.isEmpty();
    }
}
