package com.aquarius.feature.litematica.io;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public final class SchematicSplitter {
    private SchematicSplitter() {}

    public static final Set<String> TERRAIN = Set.of(
        "stone", "deepslate", "blackstone", "dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol", "mycelium",
        "sand", "red_sand", "gravel", "clay", "netherrack", "basalt", "end_stone", "tuff", "granite", "diorite", "andesite",
        "calcite", "bedrock", "short_grass", "tall_grass", "fern", "large_fern", "water", "lava", "soul_sand", "soul_soil",
        "crimson_nylium", "warped_nylium", "snow", "snow_block", "ice", "packed_ice", "mud", "dirt_path", "farmland",
        "coal_ore", "iron_ore", "copper_ore", "gold_ore", "redstone_ore", "lapis_ore", "diamond_ore", "emerald_ore",
        "deepslate_coal_ore", "deepslate_iron_ore", "deepslate_copper_ore", "deepslate_gold_ore", "deepslate_redstone_ore",
        "deepslate_lapis_ore", "deepslate_diamond_ore", "deepslate_emerald_ore", "nether_gold_ore", "nether_quartz_ore",
        "magma_block", "seagrass", "tall_seagrass", "kelp", "kelp_plant", "dead_bush", "infested_stone", "infested_deepslate");

    public record Options(int targetBlocks, int sectionSize, int[] area, Set<String> exclude, SchematicWriters.Format format) {
        public static Options defaults() {
            return new Options(20000, 0, null, Set.of(), SchematicWriters.Format.LITEMATIC);
        }
    }

    public static BuildSeries.Manifest split(Volume source, String sourceFile, Options o, Path outDir, Consumer<String> progress) throws IOException {
        Volume v = source.excluding(o.exclude());
        int ax0 = 0, az0 = 0, ax1 = v.sizeX - 1, az1 = v.sizeZ - 1;
        if (o.area() != null) {
            ax0 = Math.max(0, Math.min(o.area()[0], o.area()[2]));
            az0 = Math.max(0, Math.min(o.area()[1], o.area()[3]));
            ax1 = Math.min(v.sizeX - 1, Math.max(o.area()[0], o.area()[2]));
            az1 = Math.min(v.sizeZ - 1, Math.max(o.area()[1], o.area()[3]));
            if (ax0 > ax1 || az0 > az1) throw new IOException("area is outside the schematic");
        }
        int w = ax1 - ax0 + 1, l = az1 - az0 + 1;
        boolean[] air = v.airMask();
        int[] col = new int[w * l];
        int[] layer = new int[v.sizeY];
        long total = 0;
        for (int y = 0; y < v.sizeY; y++) {
            for (int z = 0; z < l; z++) for (int x = 0; x < w; x++) {
                if (!air[v.get(ax0 + x, y, az0 + z)]) { col[z * w + x]++; layer[y]++; total++; }
            }
            if (progress != null && (y & 31) == 31) progress.accept("counted " + (y + 1) + "/" + v.sizeY + " layers");
        }
        int target = Math.max(500, o.targetBlocks());
        long[] ps = new long[(w + 1) * (l + 1)];
        for (int z = 0; z < l; z++) for (int x = 0; x < w; x++)
            ps[(z + 1) * (w + 1) + x + 1] = col[z * w + x] + ps[z * (w + 1) + x + 1] + ps[(z + 1) * (w + 1) + x] - ps[z * (w + 1) + x];
        List<int[]> rects = new ArrayList<>();
        if (o.sectionSize() > 0) {
            int s = o.sectionSize();
            for (int z = 0; z < l; z += s) for (int x = 0; x < w; x += s) rects.add(new int[]{x, z, Math.min(s, w - x), Math.min(s, l - z)});
        } else quad(ps, w, 0, 0, w, l, target, rects);
        rects.removeIf(r -> sum(ps, w, r[0], r[1], r[2], r[3]) == 0);
        int row = 64;
        rects.sort((a, b2) -> {
            int ra = a[1] / row, rb = b2[1] / row;
            if (ra != rb) return Integer.compare(ra, rb);
            return (ra & 1) == 0 ? Integer.compare(a[0], b2[0]) : Integer.compare(b2[0], a[0]);
        });
        int size = 0;
        for (int[] r : rects) size = Math.max(size, Math.max(r[2], r[3]));
        List<BuildSeries.Part> parts = new ArrayList<>();
        String base = sanitize(sourceFile.replaceFirst("\\.[^.]+$", ""));
        int index = 0;
        for (int[] r : rects) {
            {
                int x0 = ax0 + r[0], z0 = az0 + r[1], sx = r[2], sz = r[3], gx = x0, gz = z0;
                int[] perY = new int[v.sizeY];
                int minY = Integer.MAX_VALUE, maxY = -1;
                for (int y = 0; y < v.sizeY; y++) {
                    for (int z = 0; z < sz; z++) for (int x = 0; x < sx; x++) if (!air[v.get(x0 + x, y, z0 + z)]) perY[y]++;
                    if (perY[y] > 0) { minY = Math.min(minY, y); maxY = y; }
                }
                int band = 0, y0 = minY;
                while (y0 <= maxY) {
                    int y1 = y0;
                    long n = perY[y0];
                    while (y1 + 1 <= maxY && n + perY[y1 + 1] <= target * 1.25) n += perY[++y1];
                    String file = String.format("%s-%03d.%s", base, index + 1, o.format().ext.substring(1));
                    SchematicWriters.Box box = new SchematicWriters.Box(x0, y0, z0, sx, y1 - y0 + 1, sz);
                    String pname = String.format("%s part %d (%d,%d band %d)", v.name, index + 1, gx, gz, band);
                    SchematicWriters.Stats st = SchematicWriters.write(v, box, outDir.resolve(file), pname, o.format());
                    parts.add(new BuildSeries.Part(index, file, gx, gz, band, box.x0(), box.y0(), box.z0(), box.sx(), box.sy(), box.sz(), st.blocks()));
                    if (progress != null) progress.accept("wrote " + file + " (" + st.blocks() + " blocks)");
                    index++;
                    band++;
                    y0 = y1 + 1;
                    while (y0 <= maxY && perY[y0] == 0) y0++;
                }
            }
        }
        BuildSeries.Manifest m = new BuildSeries.Manifest();
        m.source = sourceFile;
        m.name = v.name;
        m.sizeX = v.sizeX;
        m.sizeY = v.sizeY;
        m.sizeZ = v.sizeZ;
        m.sectionSize = size;
        m.targetBlocks = target;
        m.excluded = new ArrayList<>(o.exclude());
        m.area = o.area();
        m.totalBlocks = total;
        m.parts = parts;
        BuildSeries.writeManifest(outDir, m);
        return m;
    }

    static long sum(long[] ps, int w, int x, int z, int sx, int sz) {
        int W = w + 1;
        return ps[(z + sz) * W + x + sx] - ps[z * W + x + sx] - ps[(z + sz) * W + x] + ps[z * W + x];
    }

    static void quad(long[] ps, int w, int x, int z, int sx, int sz, int target, List<int[]> out) {
        long n = sum(ps, w, x, z, sx, sz);
        if (n == 0) return;
        if (n <= target * 1.25 && sx <= 128 && sz <= 128 || sx <= 16 && sz <= 16) {
            out.add(new int[]{x, z, sx, sz});
            return;
        }
        if (sx >= 2 * sz) {
            int h = sx / 2;
            quad(ps, w, x, z, h, sz, target, out);
            quad(ps, w, x + h, z, sx - h, sz, target, out);
        } else if (sz >= 2 * sx) {
            int h = sz / 2;
            quad(ps, w, x, z, sx, h, target, out);
            quad(ps, w, x, z + h, sx, sz - h, target, out);
        } else {
            int hx = sx / 2, hz = sz / 2;
            quad(ps, w, x, z, hx, hz, target, out);
            quad(ps, w, x + hx, z, sx - hx, hz, target, out);
            quad(ps, w, x, z + hz, hx, sz - hz, target, out);
            quad(ps, w, x + hx, z + hz, sx - hx, sz - hz, target, out);
        }
    }

    public static String sanitize(String s) {
        String t = s.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("_+", "_");
        if (t.length() > 40) t = t.substring(0, 40);
        return t.isEmpty() ? "schematic" : t;
    }
}
