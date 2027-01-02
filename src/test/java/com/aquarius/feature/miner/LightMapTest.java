package com.aquarius.feature.miner;

import com.aquarius.feature.miner.LightMap.Box;
import com.aquarius.feature.miner.LightMap.Cell;
import com.aquarius.mc.block.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class LightMapTest {
    /** Full blocks everywhere except for what was dug. */
    private static final class Rock implements LightMap.Blocks {
        final Set<BlockPos> open = new HashSet<>();
        final Map<BlockPos, String> lights = new HashMap<>();

        Rock dig(int x1, int y1, int z1, int x2, int y2, int z2) {
            for (int x = x1; x <= x2; x++) for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) open.add(new BlockPos(x, y, z));
            return this;
        }

        @Override public Cell cell(int x, int y, int z) {
            var p = new BlockPos(x, y, z);
            if (!open.contains(p)) return Cell.FULL;
            return lights.containsKey(p) ? Cell.PASSES_LIGHT : Cell.OPEN;
        }

        @Override public int light(int x, int y, int z) {
            var name = lights.get(new BlockPos(x, y, z));
            return name == null ? 0 : LightMap.lightOf(name);
        }
    }

    @Test
    public void lightFadesByOnePerBlock() {
        var rock = new Rock().dig(0, 0, 0, 20, 1, 0);
        rock.lights.put(new BlockPos(0, 0, 0), "torch");
        var map = new LightMap(rock, new Box(0, 0, 0, 20, 1, 0));
        assertEquals(14, map.at(0, 0, 0));
        assertEquals(13, map.at(1, 0, 0));
        assertEquals(1, map.at(13, 0, 0));
        assertEquals(0, map.at(14, 0, 0));
        assertEquals(new BlockPos(14, 0, 0), map.darkSpots(1).getFirst());
        assertEquals(new BlockPos(7, 0, 0), map.darkSpots(8).getFirst());
    }

    @Test
    public void lightGoesAroundWallsNotThrough() {
        // two tunnels side by side with a wall between them, joined at the far end
        var rock = new Rock().dig(0, 0, 0, 5, 1, 0).dig(0, 0, 2, 5, 1, 2).dig(5, 0, 1, 5, 1, 1);
        rock.lights.put(new BlockPos(0, 0, 0), "torch");
        var map = new LightMap(rock, new Box(0, 0, 0, 5, 1, 2));
        assertEquals(7, map.at(5, 0, 2));
        assertEquals(2, map.at(0, 0, 2));
    }

    @Test
    public void lightFromOutsideTheBoxCounts() {
        var rock = new Rock().dig(0, 0, 0, 20, 1, 0);
        rock.lights.put(new BlockPos(0, 0, 0), "torch");
        assertTrue(new LightMap(rock, new Box(8, 0, 0, 13, 0, 0)).darkSpots(1).isEmpty());
    }

    @Test
    public void onlyWhereAMobFits() {
        var low = new Rock().dig(0, 0, 0, 7, 0, 7);
        assertTrue(new LightMap(low, new Box(0, 0, 0, 7, 0, 7)).darkSpots(1).isEmpty());
        var high = new Rock().dig(0, 0, 0, 7, 3, 7);
        assertEquals(64, new LightMap(high, new Box(0, 0, 0, 7, 3, 7)).darkSpots(1).size());
    }

    @Test
    public void oneTorchLightsAClearBox() {
        for (int top : new int[]{1, 9}) {
            var rock = new Rock().dig(0, 0, 0, 7, top, 7);
            var box = new Box(0, 0, 0, 7, top, 7);
            var spot = LightMap.middle(new LightMap(rock, box).darkSpots(1), p -> true);
            rock.lights.put(spot, "torch");
            assertTrue(new LightMap(rock, box).darkSpots(1).isEmpty());
        }
    }

    @Test
    public void wholeChunkEndsUpLit() {
        var rock = new Rock().dig(0, 0, 0, 15, 1, 15);
        var box = new Box(0, 0, 0, 15, 1, 15);
        int placed = 0;
        for (var dark = new LightMap(rock, box).darkSpots(1); !dark.isEmpty(); dark = new LightMap(rock, box).darkSpots(1)) {
            rock.lights.put(LightMap.middle(dark, p -> true), "torch");
            assertTrue(++placed <= 8, "needs too many torches");
        }
    }

    @Test
    public void skipsSpotsThatAreNotAllowed() {
        var dark = List.of(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), new BlockPos(2, 0, 0));
        assertEquals(new BlockPos(1, 0, 0), LightMap.middle(dark, p -> true));
        assertNotEquals(new BlockPos(1, 0, 0), LightMap.middle(dark, p -> p.x() != 1));
        assertNull(LightMap.middle(dark, p -> false));
    }
}
