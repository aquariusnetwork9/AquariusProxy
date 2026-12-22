package com.aquarius.feature.litematica;

import com.aquarius.feature.litematica.io.BuildSeries;
import com.aquarius.feature.litematica.io.DenseVolume;
import com.aquarius.feature.litematica.io.SchematicReaders;
import com.aquarius.feature.litematica.io.SchematicSplitter;
import com.aquarius.feature.litematica.io.SchematicWriters;
import com.aquarius.feature.litematica.io.Volume;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchematicIoTest {

    static DenseVolume sample() {
        DenseVolume.PaletteBuilder pb = new DenseVolume.PaletteBuilder();
        int stone = pb.id("minecraft:stone");
        int stairs = pb.id("minecraft:oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]");
        int log = pb.id("minecraft:oak_log[axis=x]");
        DenseVolume v = new DenseVolume("sample", 37, 9, 21, 4189, pb.list);
        for (int y = 0; y < 9; y++) for (int z = 0; z < 21; z++) for (int x = 0; x < 37; x++) {
            int k = (x * 7 + y * 3 + z * 5) % 5;
            v.set(x, y, z, k == 0 ? stone : k == 1 ? stairs : k == 2 ? log : 0);
        }
        return v;
    }

    static void assertSame(Volume a, Volume b, int ox, int oy, int oz) {
        for (int y = 0; y < b.sizeY; y++) for (int z = 0; z < b.sizeZ; z++) for (int x = 0; x < b.sizeX; x++) {
            String sa = a.palette.get(a.get(ox + x, oy + y, oz + z)), sb = b.palette.get(b.get(x, y, z));
            if (Volume.isAir(sa) && Volume.isAir(sb)) continue;
            assertEquals(sa, sb, "at " + x + "," + y + "," + z);
        }
    }

    @Test
    void roundTripAllFormats(@TempDir Path dir) throws Exception {
        DenseVolume v = sample();
        for (SchematicWriters.Format f : SchematicWriters.Format.values()) {
            Path p = dir.resolve("s" + f.ext);
            SchematicWriters.write(v, SchematicWriters.Box.all(v), p, "sample", f);
            Volume r = SchematicReaders.read(p);
            assertEquals(v.sizeX, r.sizeX, f.name());
            assertEquals(v.sizeY, r.sizeY);
            assertEquals(v.sizeZ, r.sizeZ);
            assertSame(v, r, 0, 0, 0);
        }
    }

    @Test
    void splitReassembles(@TempDir Path dir) throws Exception {
        DenseVolume v = sample();
        BuildSeries.Manifest m = SchematicSplitter.split(v, "sample", new SchematicSplitter.Options(1500, 0, null, Set.of(), SchematicWriters.Format.LITEMATIC), dir, null);
        long sum = 0;
        for (BuildSeries.Part p : m.parts) {
            Volume part = SchematicReaders.read(dir.resolve(p.file()));
            assertSame(v, part, p.x(), p.y(), p.z());
            sum += p.blocks();
        }
        assertEquals(m.totalBlocks, sum);
        assertTrue(m.parts.size() > 3);
        int a = BuildSeries.claim(dir, m, "botA", 0, 0);
        int b = BuildSeries.claim(dir, m, "botB", 0, 0);
        assertTrue(a >= 0 && b >= 0 && a != b);
        assertEquals(a, BuildSeries.claim(dir, m, "botA", 0, 0));
    }

    @Test
    void excludeTerrain(@TempDir Path dir) throws Exception {
        DenseVolume v = sample();
        Volume f = v.excluding(Set.of("stone"));
        for (int y = 0; y < v.sizeY; y++) for (int z = 0; z < v.sizeZ; z++) for (int x = 0; x < v.sizeX; x++)
            assertTrue(!Volume.blockName(f.palette.get(f.get(x, y, z))).equals("stone"));
    }

    @Test
    void userFilesIfPresent(@TempDir Path dir) throws Exception {
        Path docs = Path.of(System.getProperty("user.home"), "Documents");
        for (String n : List.of("basic-mine-o-schematic.schem", "cherrywoodjapanesebuild-scrumpymcdoo-converted.schem", "feryoncastle3.schem",
            "victorianmansion.schematic", "Medieval-Clock-Tower-Base-byZenstii-from-abfielder.litematic")) {
            Path p = docs.resolve(n);
            if (!Files.exists(p)) continue;
            Volume v = SchematicReaders.read(p);
            long blocks = v.countNonAir(0, 0, 0, v.sizeX - 1, v.sizeY - 1, v.sizeZ - 1);
            System.out.println(n + ": " + v.sizeX + "x" + v.sizeY + "x" + v.sizeZ + " palette " + v.palette.size() + " blocks " + blocks
                + " tiles " + v.tiles.size() + " entities " + v.entities.size() + " dv " + v.dataVersion);
            for (SchematicWriters.Format f : SchematicWriters.Format.values()) {
                Path out = dir.resolve("c" + f.ext);
                SchematicWriters.write(v, SchematicWriters.Box.all(v), out, v.name, f);
                Volume r = SchematicReaders.read(out);
                assertSame(v, r, 0, 0, 0);
                assertEquals(v.tiles.size(), r.tiles.size(), n + " tiles via " + f);
            }
        }
    }
}
