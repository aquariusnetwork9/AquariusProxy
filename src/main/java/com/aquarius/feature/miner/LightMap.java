package com.aquarius.feature.miner;

import com.aquarius.mc.block.BlockPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Block light in a box, worked out from the blocks. The server only sends light for whole chunks as they load and leaves
 * later changes to the client, so what it sent is out of date as soon as something is mined or placed.
 * Sources that aren't listed count as dark, and everything that isn't a full block lets light through.
 */
public final class LightMap {
    private static final int MAX = 15;
    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    private static final Map<String, Integer> SOURCES = Map.ofEntries(
        Map.entry("torch", 14), Map.entry("wall_torch", 14), Map.entry("soul_torch", 10), Map.entry("soul_wall_torch", 10),
        Map.entry("lantern", 15), Map.entry("soul_lantern", 10), Map.entry("glowstone", 15), Map.entry("sea_lantern", 15),
        Map.entry("shroomlight", 15), Map.entry("jack_o_lantern", 15), Map.entry("end_rod", 14),
        Map.entry("ochre_froglight", 15), Map.entry("verdant_froglight", 15), Map.entry("pearlescent_froglight", 15),
        Map.entry("lava", 15), Map.entry("fire", 15), Map.entry("soul_fire", 10), Map.entry("crying_obsidian", 10));

    public enum Cell { OPEN, PASSES_LIGHT, FULL }

    public interface Blocks {
        Cell cell(int x, int y, int z);
        int light(int x, int y, int z);
    }

    /** x1, y1, z1, x2, y2, z2, both corners included */
    public record Box(int x1, int y1, int z1, int x2, int y2, int z2) {}

    public static int lightOf(String block) { return SOURCES.getOrDefault(block, 0); }

    private final Blocks blocks;
    private final Box box;
    private final int ox, oy, oz, sx, sy, sz;
    private final byte[] level;

    public LightMap(Blocks blocks, Box box) {
        this.blocks = blocks;
        this.box = box;
        int reach = MAX - 1;
        ox = box.x1 - reach; oy = box.y1 - reach; oz = box.z1 - reach;
        sx = box.x2 - box.x1 + 1 + 2 * reach;
        sy = box.y2 - box.y1 + 1 + 2 * reach;
        sz = box.z2 - box.z1 + 1 + 2 * reach;
        level = new byte[sx * sy * sz];
        spread();
    }

    private int index(int x, int y, int z) { return ((x - ox) * sz + (z - oz)) * sy + (y - oy); }

    private boolean inside(int x, int y, int z) {
        return x >= ox && x < ox + sx && y >= oy && y < oy + sy && z >= oz && z < oz + sz;
    }

    private void spread() {
        var byLevel = new ArrayList<ArrayDeque<int[]>>();
        for (int i = 0; i <= MAX; i++) byLevel.add(new ArrayDeque<>());
        for (int x = ox; x < ox + sx; x++)
            for (int z = oz; z < oz + sz; z++)
                for (int y = oy; y < oy + sy; y++) {
                    int light = blocks.light(x, y, z);
                    if (light <= 0) continue;
                    level[index(x, y, z)] = (byte) light;
                    byLevel.get(light).add(new int[]{x, y, z});
                }
        for (int l = MAX; l > 1; l--) {
            int[] p;
            while ((p = byLevel.get(l).poll()) != null) {
                if (level[index(p[0], p[1], p[2])] != l) continue;
                for (int[] s : SIDES) {
                    int x = p[0] + s[0], y = p[1] + s[1], z = p[2] + s[2];
                    if (!inside(x, y, z) || level[index(x, y, z)] >= l - 1 || blocks.cell(x, y, z) == Cell.FULL) continue;
                    level[index(x, y, z)] = (byte) (l - 1);
                    byLevel.get(l - 1).add(new int[]{x, y, z});
                }
            }
        }
    }

    public int at(int x, int y, int z) { return inside(x, y, z) ? level[index(x, y, z)] : 0; }

    /** Two open blocks on a full one: where a mob can spawn and a torch can stand. */
    private boolean standable(int x, int y, int z) {
        return blocks.cell(x, y, z) == Cell.OPEN && blocks.cell(x, y + 1, z) != Cell.FULL && blocks.cell(x, y - 1, z) == Cell.FULL;
    }

    public List<BlockPos> darkSpots(int minLight) {
        var out = new ArrayList<BlockPos>();
        for (int x = box.x1; x <= box.x2; x++)
            for (int z = box.z1; z <= box.z2; z++)
                for (int y = box.y1; y <= box.y2; y++)
                    if (at(x, y, z) < minLight && standable(x, y, z)) out.add(new BlockPos(x, y, z));
        return out;
    }

    /** The allowed dark spot closest to the middle of all dark ones, or null if nothing is dark or allowed. */
    public static BlockPos middle(List<BlockPos> dark, Predicate<BlockPos> allowed) {
        double mx = 0, my = 0, mz = 0;
        for (var p : dark) { mx += p.x(); my += p.y(); mz += p.z(); }
        mx /= dark.size(); my /= dark.size(); mz /= dark.size();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (var p : dark) {
            double dx = p.x() - mx, dy = p.y() - my, dz = p.z() - mz, d = dx * dx + dy * dy + dz * dz;
            if (d < bestD && allowed.test(p)) { bestD = d; best = p; }
        }
        return best;
    }
}
