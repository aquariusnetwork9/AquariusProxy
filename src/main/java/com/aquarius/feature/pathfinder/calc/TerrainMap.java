package com.aquarius.feature.pathfinder.calc;

import com.aquarius.feature.pathfinder.Ternary;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockTags;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.ChunkSection;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

import static com.aquarius.Globals.BLOCK_DATA;

/**
 * A rough picture of the terrain this bot has seen, kept after the chunks are gone: for every small cube, which of
 * the cubes around it can be walked into. Worked out only where a search asks for it. Never leaves memory.
 */
public final class TerrainMap {
    public static final TerrainMap INSTANCE = new TerrainMap();

    static final int SHIFT = 2;
    static final int SIZE = 1 << SHIFT;
    private static final int PER_CHUNK = 16 >> SHIFT;
    private static final int MAX_CHUNKS = 1024;
    private static final int MAX_DROP = 3;

    static final int KNOWN = 1 << 15;
    static final int HAS_FLOOR = 1 << 14;
    /** What a cube without a place to stand is made of, instead of the directions; plain rock has neither. */
    static final int GAP = 1, SEALED = 2;
    static final int UP = 12, DOWN = 13, DIRECTIONS = 14;
    /** First four level, next four one cube up, next four one cube down, then straight up and down. */
    static final int[] DX = {1, -1, 0, 0, 1, -1, 0, 0, 1, -1, 0, 0, 0, 0};
    static final int[] DY = {0, 0, 0, 0, 1, 1, 1, 1, -1, -1, -1, -1, 1, -1};
    static final int[] DZ = {0, 0, 1, -1, 0, 0, 1, -1, 0, 0, 1, -1, 0, 0};

    private static final byte DONE = 1, THROUGH = 2, FLOOR = 4, HOLDS = 8;
    private static final byte[] KINDS = new byte[BLOCK_DATA.blockStateRegistrySize()];

    private final ConcurrentHashMap<Long, short[]> chunks = new ConcurrentHashMap<>();

    private TerrainMap() {}

    private static byte kind(int state) {
        if (state >= KINDS.length) return DONE;
        byte kind = KINDS[state];
        if (kind != 0) return kind;
        kind = DONE;
        boolean water = MovementHelper.isWater(state);
        var through = MovementHelper.canWalkThroughBlockState(state);
        if (through == Ternary.YES || through == Ternary.MAYBE && !MovementHelper.isLava(state)) kind |= THROUGH;
        if (MovementHelper.canWalkOnBlockState(state) == Ternary.YES || water) kind |= FLOOR;
        if (water || World.getBlock(state).blockTags().contains(BlockTags.CLIMBABLE)) kind |= HOLDS;
        return KINDS[state] = kind;
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        // spread out, the plain key makes neighbouring chunks collide
        return ((long) chunkX << 32 | chunkZ & 0xffffffffL) * 0x9E3779B97F4A7C15L;
    }

    private static int slot(int cx, int cy, int cz) {
        return cy * PER_CHUNK * PER_CHUNK + (cx & PER_CHUNK - 1) * PER_CHUNK + (cz & PER_CHUNK - 1);
    }

    static int layer(int y) {
        return y - World.getCurrentDimension().minY() >> SHIFT;
    }

    static int bottom(int cy) {
        return (cy << SHIFT) + World.getCurrentDimension().minY();
    }

    static int layers() {
        return World.getCurrentDimension().height() >> SHIFT;
    }

    /** One bit per direction that can be walked, plus the flags; zero when nothing is known about the cube. */
    int links(int cx, int cy, int cz, Survey survey) {
        if (cy < 0 || cy >= layers()) return KNOWN;
        int chunkX = cx >> 4 - SHIFT, chunkZ = cz >> 4 - SHIFT;
        long key = chunkKey(chunkX, chunkZ);
        var cells = key == survey.lastChunk ? survey.lastCells : chunks.get(key);
        int slot = slot(cx, cy, cz);
        if (cells != null) {
            survey.lastChunk = key;
            survey.lastCells = cells;
            if (cells[slot] != 0) return cells[slot] & 0xffff;
        }
        if (!World.isChunkLoadedChunkPos(chunkX, chunkZ)) return 0;
        int links = survey.links(cx << SHIFT, bottom(cy), cz << SHIFT);
        if ((links & HAS_FLOOR) != 0) for (int d = 0; d < 4; d++) {
            // half a view of the cube, not worth remembering
            if (!World.isChunkLoadedChunkPos(cx + DX[d] >> 4 - SHIFT, cz + DZ[d] >> 4 - SHIFT)) return links;
        }
        if (cells == null) {
            if (chunks.size() >= MAX_CHUNKS) chunks.keySet().stream().limit(MAX_CHUNKS / 8).toList().forEach(chunks::remove);
            cells = chunks.computeIfAbsent(key, k -> new short[layers() * PER_CHUNK * PER_CHUNK]);
        }
        cells[slot] = (short) links;
        return links;
    }

    /** Reads chunk sections once and keeps them as bits, for one search. */
    static final class Survey {
        private static final short[] NOTHING = new short[768];
        private static final int WALK = 0, STAND = 256, HOLD = 512;
        static {
            Arrays.fill(NOTHING, WALK, WALK + 256, (short) -1);
        }

        private final Long2ObjectOpenHashMap<short[]> sections = new Long2ObjectOpenHashMap<>();

        private short[] section(int sx, int sy, int sz) {
            long key = BlockPos.asLong(sx, sy, sz);
            var bits = sections.get(key);
            if (bits == null) sections.put(key, bits = read(World.getChunkSection(sx << 4, sy << 4, sz << 4)));
            return bits;
        }

        private static short[] read(@Nullable ChunkSection section) {
            if (section == null || section.isBlockCountEmpty()) return NOTHING;
            var blocks = section.getChunkData();
            var storage = blocks.getStorage();
            var palette = blocks.getPalette();
            if (storage == null) return same(kind(palette.idToState(0)));
            int width = storage.getBitsPerEntry(), perLong = 64 / width, mask = (1 << width) - 1;
            byte[] kinds = null;
            if (width <= 8) {
                kinds = new byte[mask + 1];
                byte any = 0, all = -1;
                int size = Math.min(palette.size(), kinds.length);
                for (int id = 0; id < size; id++) {
                    kinds[id] = kind(palette.idToState(id));
                    any |= kinds[id];
                    all &= kinds[id];
                }
                if (size > 0 && any == all) return same(any);
            }
            var bits = new short[768];
            long[] data = storage.getData();
            int at = 0;
            for (int l = 0; l < data.length; l++) {
                long word = data[l];
                for (int k = 0; k < perLong && at < 4096; k++, at++, word >>>= width) {
                    int id = (int) word & mask;
                    int kind = kinds != null ? kinds[id] : kind(id);
                    int column = at & 255, y = at >> 8;
                    bits[WALK + column] |= (short) ((kind >> 1 & 1) << y);
                    bits[STAND + column] |= (short) ((kind >> 2 & 1) << y);
                    bits[HOLD + column] |= (short) ((kind >> 3 & 1) << y);
                }
            }
            return bits;
        }

        private static final short[][] SAME = new short[16][];

        private static short[] same(byte kind) {
            var bits = SAME[kind];
            if (bits != null) return bits;
            bits = new short[768];
            if ((kind & THROUGH) != 0) Arrays.fill(bits, WALK, WALK + 256, (short) -1);
            if ((kind & FLOOR) != 0) Arrays.fill(bits, STAND, STAND + 256, (short) -1);
            if ((kind & HOLDS) != 0) Arrays.fill(bits, HOLD, HOLD + 256, (short) -1);
            return SAME[kind] = bits;
        }

        private long lastChunk;
        private short @Nullable [] lastCells;
        private long lastTower = Long.MIN_VALUE;
        private short[] low, middle, high;

        /** The heights in three sections, from the given one up, at which a bot can stand, float or hang. */
        private long spots(int x, int z, int sy) {
            long tower = BlockPos.asLong(x >> 4, sy, z >> 4);
            if (tower != lastTower) {
                low = section(x >> 4, sy, z >> 4);
                middle = section(x >> 4, sy + 1, z >> 4);
                high = section(x >> 4, sy + 2, z >> 4);
                lastTower = tower;
            }
            int column = (z & 15) << 4 | x & 15;
            long walk = join(WALK + column);
            walk &= walk >>> 1;
            return walk == 0 ? 0 : walk & (join(HOLD + column) | join(STAND + column) << 1);
        }

        private long join(int at) {
            return low[at] & 0xffffL | (middle[at] & 0xffffL) << 16 | (high[at] & 0xffffL) << 32;
        }

        private final long[] columns = new long[(SIZE + 2) * (SIZE + 2)];

        /** Air and lava have to be bridged, bedrock cannot be passed at all. */
        private static int filling(int x0, int y0, int z0) {
            int open = 0;
            for (int i = 0; i < SIZE; i++) {
                int state = World.getBlockStateId(x0 + (i * 2 + 1) % SIZE, y0 + i, z0 + i);
                if (World.getBlock(state).destroySpeed() < 0) return SEALED;
                if (MovementHelper.isLava(state) || (kind(state) & THROUGH) != 0) open++;
            }
            return open >= SIZE / 2 ? GAP : 0;
        }

        private int links(int x0, int y0, int z0) {
            int links = KNOWN;
            int sy = y0 - MAX_DROP - 2 >> 4, low = y0 - (sy << 4);
            long inside = (1L << SIZE) - 1 << low, above = -1L << low + SIZE, below = (1L << low) - 1;
            long any = 0;
            for (int x = 1; x <= SIZE; x++) {
                for (int z = 1; z <= SIZE; z++) any |= columns[x * (SIZE + 2) + z] = spots(x0 + x - 1, z0 + z - 1, sy);
            }
            // solid rock or thin air
            if ((any & inside) == 0) return KNOWN | filling(x0, y0, z0);
            for (int i = 1; i <= SIZE; i++) {
                columns[i] = spots(x0 - 1, z0 + i - 1, sy);
                columns[(SIZE + 1) * (SIZE + 2) + i] = spots(x0 + SIZE, z0 + i - 1, sy);
                columns[i * (SIZE + 2)] = spots(x0 + i - 1, z0 - 1, sy);
                columns[i * (SIZE + 2) + SIZE + 1] = spots(x0 + i - 1, z0 + SIZE, sy);
            }
            for (int x = x0; x < x0 + SIZE; x++) {
                for (int z = z0; z < z0 + SIZE; z++) {
                    int own = (x - x0 + 1) * (SIZE + 2) + z - z0 + 1;
                    long all = columns[own], here = all & inside;
                    if (here == 0) continue;
                    links |= HAS_FLOOR;
                    if ((here << 1 & all & above) != 0) links |= 1 << UP;
                    if ((here >>> 1 & all & below) != 0) links |= 1 << DOWN;
                    long reach = here << 1 | here | here >>> 1 | here >>> 2 | here >>> 3 | here >>> 4;
                    for (int d = 0; d < 4; d++) {
                        int nx = x + DX[d], nz = z + DZ[d];
                        boolean in = nx >= x0 && nz >= z0 && nx < x0 + SIZE && nz < z0 + SIZE;
                        if (in && (links & (1 << UP | 1 << DOWN)) == (1 << UP | 1 << DOWN)) continue;
                        long to = reach & columns[own + DX[d] * (SIZE + 2) + DZ[d]];
                        if ((to & above) != 0) links |= 1 << (in ? UP : d + 4);
                        if ((to & below) != 0) links |= 1 << (in ? DOWN : d + 8);
                        if (!in && (to & inside) != 0) links |= 1 << d;
                    }
                }
            }
            return links;
        }
    }

    /** Whether anything at all is remembered or loaded there. */
    boolean seen(int cx, int cz) {
        int chunkX = cx >> 4 - SHIFT, chunkZ = cz >> 4 - SHIFT;
        return chunks.containsKey(chunkKey(chunkX, chunkZ)) || World.isChunkLoadedChunkPos(chunkX, chunkZ);
    }

    public void blockChanged(int x, int y, int z) {
        if (chunks.isEmpty()) return;
        for (int cx = x - 1 >> SHIFT; cx <= x + 1 >> SHIFT; cx++) {
            for (int cz = z - 1 >> SHIFT; cz <= z + 1 >> SHIFT; cz++) {
                var cells = chunks.get(chunkKey(cx >> 4 - SHIFT, cz >> 4 - SHIFT));
                if (cells == null) continue;
                for (int cy = Math.max(0, layer(y - 2)); cy <= Math.min(layers() - 1, layer(y + MAX_DROP + 2)); cy++) cells[slot(cx, cy, cz)] = 0;
            }
        }
    }

    public void chunkLoaded(int chunkX, int chunkZ) {
        chunks.remove(chunkKey(chunkX, chunkZ));
    }

    public void clear() {
        chunks.clear();
    }

    int size() {
        return chunks.size();
    }
}
