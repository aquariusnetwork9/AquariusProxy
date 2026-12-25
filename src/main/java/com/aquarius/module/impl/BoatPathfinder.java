package com.aquarius.module.impl;

import com.aquarius.feature.player.World;
import com.aquarius.util.math.MathHelper;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.PriorityQueue;

import static com.aquarius.Globals.BLOCK_DATA;

public final class BoatPathfinder {

    private BoatPathfinder() {}

    private static final double SQRT2 = Math.sqrt(2.0);
    private static final double COAST_PENALTY = 0.7;

    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};

    public static @Nullable LongList plan(double startXd, double startZd, int surfaceY,
                                          double goalXd, double goalZd, int radius) {
        return new Search(MathHelper.floorI(startXd), MathHelper.floorI(startZd), surfaceY, radius)
            .run(MathHelper.floorI(goalXd), MathHelper.floorI(goalZd));
    }

    public static boolean isNavigable(int x, int surfaceY, int z) {
        if (!World.isChunkLoadedBlockPos(x, z)) return true;
        if (hasCollision(x, surfaceY, z) || hasCollision(x, surfaceY + 1, z)) return false;
        return World.isWater(World.getBlock(x, surfaceY, z)) || World.isWater(World.getBlock(x, surfaceY - 1, z));
    }

    private static boolean hasCollision(int x, int y, int z) {
        final int stateId = World.getBlockStateId(x, y, z);
        if (stateId == 0) return false;
        return !BLOCK_DATA.getCollisionBoxesFromBlockStateId(stateId).isEmpty();
    }

    private static final class Search {
        private final int sx, sz, surfaceY, radius, side, minX, minZ;
        private final double[] g;
        private final int[] cameFrom;
        private final byte[] nav;
        private final boolean[] closed;

        Search(int sx, int sz, int surfaceY, int radius) {
            this.sx = sx;
            this.sz = sz;
            this.surfaceY = surfaceY;
            this.radius = radius;
            this.side = 2 * radius + 1;
            this.minX = sx - radius;
            this.minZ = sz - radius;
            int n = side * side;
            this.g = new double[n];
            Arrays.fill(g, Double.POSITIVE_INFINITY);
            this.cameFrom = new int[n];
            Arrays.fill(cameFrom, -1);
            this.nav = new byte[n];
            this.closed = new boolean[n];
        }

        @Nullable LongList run(int goalXw, int goalZw) {
            final int gx = clamp(goalXw, minX, sx + radius);
            final int gz = clamp(goalZw, minZ, sz + radius);
            final int startIdx = idx(sx, sz);
            final int goalIdx = idx(gx, gz);

            final PriorityQueue<long[]> open = new PriorityQueue<>((a, b) -> Double.compare(
                Double.longBitsToDouble(a[1]), Double.longBitsToDouble(b[1])));
            g[startIdx] = 0.0;
            open.add(node(startIdx, heuristic(sx, sz, gx, gz)));

            int bestIdx = startIdx;
            double bestH = heuristic(sx, sz, gx, gz);
            boolean reachedGoal = false;

            while (!open.isEmpty()) {
                final int cur = (int) open.poll()[0];
                if (closed[cur]) continue;
                closed[cur] = true;
                final int cx = wx(cur), cz = wz(cur);

                final double curH = heuristic(cx, cz, gx, gz);
                if (curH < bestH) { bestH = curH; bestIdx = cur; }
                if (cur == goalIdx) { reachedGoal = true; break; }

                final double cg = g[cur];
                for (int dir = 0; dir < 8; dir++) {
                    final int nx = cx + DX[dir], nz = cz + DZ[dir];
                    if (nx < minX || nx > sx + radius || nz < minZ || nz > sz + radius) continue;
                    final int ni = idx(nx, nz);
                    if (closed[ni] || !navigable(nx, nz)) continue;
                    final boolean diagonal = DX[dir] != 0 && DZ[dir] != 0;
                    if (diagonal && (!navigable(cx + DX[dir], cz) || !navigable(cx, cz + DZ[dir]))) continue;
                    double step = diagonal ? SQRT2 : 1.0;
                    if (nearLand(nx, nz)) step += COAST_PENALTY;
                    final double tentative = cg + step;
                    if (tentative < g[ni]) {
                        g[ni] = tentative;
                        cameFrom[ni] = cur;
                        open.add(node(ni, tentative + heuristic(nx, nz, gx, gz)));
                    }
                }
            }

            final int endIdx = reachedGoal ? goalIdx : bestIdx;
            if (endIdx == startIdx) return null;
            return simplify(reconstruct(startIdx, endIdx));
        }

        private LongList reconstruct(int startIdx, int endIdx) {
            final LongArrayList rev = new LongArrayList();
            int c = endIdx;
            while (c != -1) {
                rev.add(packWorld(c));
                if (c == startIdx) break;
                c = cameFrom[c];
            }
            final LongArrayList path = new LongArrayList(rev.size());
            for (int i = rev.size() - 1; i >= 0; i--) path.add(rev.getLong(i));
            return path;
        }

        private @Nullable LongList simplify(LongList cells) {
            if (cells.size() <= 1) return null;
            final LongArrayList kept = new LongArrayList();
            long anchor = cells.getLong(0);
            for (int i = 1; i < cells.size() - 1; i++) {
                if (!lineClear(anchor, cells.getLong(i + 1))) {
                    final long keep = cells.getLong(i);
                    kept.add(keep);
                    anchor = keep;
                }
            }
            kept.add(cells.getLong(cells.size() - 1));
            return kept.isEmpty() ? null : kept;
        }

        private boolean lineClear(long aKey, long bKey) {
            final double ax = unpackX(aKey) + 0.5, az = unpackZ(aKey) + 0.5;
            final double bx = unpackX(bKey) + 0.5, bz = unpackZ(bKey) + 0.5;
            final double dist = Math.hypot(bx - ax, bz - az);
            final int steps = Math.max(1, (int) Math.ceil(dist / 0.2));
            for (int s = 0; s <= steps; s++) {
                final double t = (double) s / steps;
                if (!navigable(MathHelper.floorI(ax + (bx - ax) * t), MathHelper.floorI(az + (bz - az) * t))) {
                    return false;
                }
            }
            return true;
        }

        private boolean navigable(int x, int z) {
            if (x == sx && z == sz) return true;
            if (x < minX || x > sx + radius || z < minZ || z > sz + radius) {
                return isNavigable(x, surfaceY, z);
            }
            final int i = idx(x, z);
            if (nav[i] != 0) return nav[i] == 1;
            final boolean ok = isNavigable(x, surfaceY, z);
            nav[i] = (byte) (ok ? 1 : 2);
            return ok;
        }

        private boolean nearLand(int x, int z) {
            return !navigable(x + 1, z) || !navigable(x - 1, z) || !navigable(x, z + 1) || !navigable(x, z - 1);
        }

        private int idx(int x, int z) {
            return (x - minX) * side + (z - minZ);
        }

        private int wx(int i) {
            return minX + i / side;
        }

        private int wz(int i) {
            return minZ + i % side;
        }

        private long packWorld(int i) {
            return key(wx(i), wz(i));
        }

        private static long[] node(int idx, double f) {
            return new long[] { idx, Double.doubleToRawLongBits(f) };
        }
    }

    private static double heuristic(int x, int z, int gx, int gz) {
        final double dx = gx - x, dz = gz - z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(long key) {
        return (int) (key >> 32);
    }

    private static int unpackZ(long key) {
        return (int) key;
    }
}
