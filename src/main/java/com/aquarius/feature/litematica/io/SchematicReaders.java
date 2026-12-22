package com.aquarius.feature.litematica.io;

import com.aquarius.feature.litematica.LitematicaParseException;
import com.viaversion.nbt.io.NBTIO;
import com.viaversion.nbt.limiter.TagLimiter;
import com.viaversion.nbt.tag.ByteArrayTag;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.IntArrayTag;
import com.viaversion.nbt.tag.IntTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.LongArrayTag;
import com.viaversion.nbt.tag.NumberTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.nbt.tag.Tag;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SchematicReaders {
    private SchematicReaders() {}

    public static final List<String> EXTENSIONS = List.of(".litematic", ".nbt", ".schem", ".schematic");

    public static boolean isSupported(String fileName) {
        String fn = fileName.toLowerCase(Locale.ROOT);
        return EXTENSIONS.stream().anyMatch(fn::endsWith);
    }

    public static Volume read(Path path) throws IOException, LitematicaParseException {
        String fn = path.getFileName().toString().toLowerCase(Locale.ROOT);
        CompoundTag root = readRoot(path);
        String base = path.getFileName().toString().replaceFirst("\\.[^.]+$", "");
        if (fn.endsWith(".litematic")) return litematic(root, base);
        if (fn.endsWith(".nbt")) return structure(root, base);
        if (fn.endsWith(".schem")) return sponge(root, base);
        if (fn.endsWith(".schematic")) {
            if (root.contains("Palette") || root.contains("Schematic") || root.contains("BlockData")) return sponge(root, base);
            return LegacySchematic.read(root, base);
        }
        throw new LitematicaParseException("Unsupported file type: " + path.getFileName());
    }

    public static CompoundTag readRoot(Path path) throws IOException, LitematicaParseException {
        CompoundTag root;
        try {
            root = NBTIO.reader(CompoundTag.class).tagLimiter(TagLimiter.noop()).named().read(path, true);
        } catch (IOException io) {
            if (io.getMessage() != null && io.getMessage().toLowerCase(Locale.ROOT).contains("not in gzip")) {
                try {
                    root = NBTIO.reader(CompoundTag.class).tagLimiter(TagLimiter.noop()).named().read(path, false);
                } catch (Exception e) {
                    throw new LitematicaParseException("Not a valid NBT file: " + e.getMessage(), e);
                }
            } else throw io;
        } catch (Exception e) {
            throw new LitematicaParseException("Not a valid NBT file: " + e.getMessage(), e);
        }
        if (root == null) throw new LitematicaParseException("Empty file");
        return root;
    }

    static String stateOf(CompoundTag entry) {
        String name = entry.getString("Name");
        if (name == null) name = Volume.AIR;
        CompoundTag p = entry.getCompoundTag("Properties");
        if (p == null || p.size() == 0) return Volume.state(name, Map.of());
        Map<String, String> props = new java.util.HashMap<>();
        for (var e : p.entrySet()) if (e.getValue() instanceof StringTag st) props.put(e.getKey(), st.getValue());
        return Volume.state(name, props);
    }

    static CompoundTag without(CompoundTag t, String... keys) {
        CompoundTag c = t.copy();
        for (String k : keys) c.remove(k);
        return c;
    }

    static double[] doubles(Tag t) {
        double[] out = new double[3];
        if (t instanceof ListTag<?> l) for (int i = 0; i < 3 && i < l.size(); i++) if (l.get(i) instanceof NumberTag n) out[i] = n.asDouble();
        return out;
    }

    static void shiftTile(CompoundTag nbt, double dx, double dy, double dz) {
        if (nbt.get("TileX") instanceof NumberTag x) nbt.putInt("TileX", (int) Math.floor(x.asInt() + dx));
        if (nbt.get("TileY") instanceof NumberTag y) nbt.putInt("TileY", (int) Math.floor(y.asInt() + dy));
        if (nbt.get("TileZ") instanceof NumberTag z) nbt.putInt("TileZ", (int) Math.floor(z.asInt() + dz));
        if (nbt.get("block_pos") instanceof IntArrayTag bp && bp.length() >= 3) {
            int[] v = bp.getValue();
            nbt.put("block_pos", new IntArrayTag(new int[]{(int) (v[0] + dx), (int) (v[1] + dy), (int) (v[2] + dz)}));
        }
    }

    // ------------------------------------------------------------------ litematic (multi-region, zero-copy)

    private static final class Region {
        int minX, minY, minZ, sx, sy, sz, bits;
        long mask;
        long[] states;
        int[] toGlobal;
    }

    public static Volume litematic(CompoundTag root, String fallbackName) throws LitematicaParseException {
        CompoundTag regions = root.getCompoundTag("Regions");
        if (regions == null || regions.size() == 0) throw new LitematicaParseException("No Regions in schematic");
        String name = fallbackName;
        CompoundTag meta = root.getCompoundTag("Metadata");
        if (meta != null && meta.getString("Name") != null && !meta.getString("Name").isBlank()) name = meta.getString("Name");
        DenseVolume.PaletteBuilder pb = new DenseVolume.PaletteBuilder();
        List<Region> rs = new ArrayList<>();
        List<CompoundTag> tags = new ArrayList<>();
        List<int[]> posOf = new ArrayList<>();
        int gx = Integer.MAX_VALUE, gy = Integer.MAX_VALUE, gz = Integer.MAX_VALUE, hx = Integer.MIN_VALUE, hy = Integer.MIN_VALUE, hz = Integer.MIN_VALUE;
        for (String rn : regions.keySet()) {
            CompoundTag r = regions.getCompoundTag(rn);
            if (r == null) continue;
            CompoundTag pos = r.getCompoundTag("Position"), size = r.getCompoundTag("Size");
            if (pos == null || size == null) throw new LitematicaParseException("Region '" + rn + "' missing Position/Size");
            int px = pos.getInt("x"), py = pos.getInt("y"), pz = pos.getInt("z");
            int sx = size.getInt("x"), sy = size.getInt("y"), sz = size.getInt("z");
            Region g = new Region();
            g.sx = Math.abs(sx); g.sy = Math.abs(sy); g.sz = Math.abs(sz);
            if (g.sx == 0 || g.sy == 0 || g.sz == 0) continue;
            g.minX = sx < 0 ? px + sx + 1 : px;
            g.minY = sy < 0 ? py + sy + 1 : py;
            g.minZ = sz < 0 ? pz + sz + 1 : pz;
            ListTag<CompoundTag> pal = r.getListTag("BlockStatePalette", CompoundTag.class);
            if (pal == null || pal.size() == 0) throw new LitematicaParseException("Region '" + rn + "' missing BlockStatePalette");
            g.toGlobal = new int[pal.size()];
            for (int i = 0; i < pal.size(); i++) g.toGlobal[i] = pb.id(stateOf(pal.get(i)));
            g.bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
            g.mask = (1L << g.bits) - 1;
            LongArrayTag st = r.getLongArrayTag("BlockStates");
            g.states = st == null ? new long[0] : st.getValue();
            rs.add(g);
            tags.add(r);
            posOf.add(new int[]{px, py, pz});
            gx = Math.min(gx, g.minX); gy = Math.min(gy, g.minY); gz = Math.min(gz, g.minZ);
            hx = Math.max(hx, g.minX + g.sx - 1); hy = Math.max(hy, g.minY + g.sy - 1); hz = Math.max(hz, g.minZ + g.sz - 1);
        }
        if (rs.isEmpty()) throw new LitematicaParseException("No readable regions in schematic");
        for (Region g : rs) { g.minX -= gx; g.minY -= gy; g.minZ -= gz; }
        int airId = 0;
        Region[] arr = rs.toArray(new Region[0]);
        List<String> palette = pb.list;
        boolean[] air = new boolean[palette.size()];
        for (int i = 0; i < air.length; i++) air[i] = Volume.isAir(palette.get(i));
        Volume v = new Volume(name, hx - gx + 1, hy - gy + 1, hz - gz + 1, root.getInt("MinecraftDataVersion", 0), palette) {
            @Override
            public int get(int x, int y, int z) {
                for (int k = arr.length - 1; k >= 0; k--) {
                    Region g = arr[k];
                    int lx = x - g.minX, ly = y - g.minY, lz = z - g.minZ;
                    if (lx < 0 || ly < 0 || lz < 0 || lx >= g.sx || ly >= g.sy || lz >= g.sz) continue;
                    long idx = ((long) ly * g.sz + lz) * g.sx + lx;
                    long bit = idx * g.bits;
                    int w = (int) (bit >>> 6), off = (int) (bit & 63);
                    if (w >= g.states.length) continue;
                    long val = g.states[w] >>> off;
                    if (off + g.bits > 64 && w + 1 < g.states.length) val |= g.states[w + 1] << (64 - off);
                    int li = (int) (val & g.mask);
                    if (li >= g.toGlobal.length) continue;
                    int id = g.toGlobal[li];
                    if (!air[id] || arr.length == 1) return id;
                }
                return airId;
            }
        };
        for (int k = 0; k < arr.length; k++) {
            Region g = arr[k];
            CompoundTag r = tags.get(k);
            int[] p = posOf.get(k);
            ListTag<CompoundTag> tes = r.getListTag("TileEntities", CompoundTag.class);
            if (tes != null) for (CompoundTag te : tes) {
                v.tiles.add(new Volume.Tile(g.minX + te.getInt("x"), g.minY + te.getInt("y"), g.minZ + te.getInt("z"), without(te, "x", "y", "z")));
            }
            ListTag<CompoundTag> ents = r.getListTag("Entities", CompoundTag.class);
            if (ents != null) for (CompoundTag en : ents) {
                double[] d = doubles(en.get("Pos"));
                double ox = p[0] - gx, oy = p[1] - gy, oz = p[2] - gz;
                CompoundTag n = without(en, "Pos");
                shiftTile(n, ox, oy, oz);
                v.entities.add(new Volume.Ent(d[0] + ox, d[1] + oy, d[2] + oz, n));
            }
        }
        return v;
    }

    // ------------------------------------------------------------------ vanilla structure .nbt

    public static Volume structure(CompoundTag root, String name) throws LitematicaParseException {
        ListTag<IntTag> size = root.getListTag("size", IntTag.class);
        if (size == null || size.size() < 3) throw new LitematicaParseException("Structure has no size");
        ListTag<CompoundTag> pal = root.getListTag("palette", CompoundTag.class);
        if (pal == null) {
            ListTag<ListTag> pals = root.getListTag("palettes", ListTag.class);
            if (pals != null && pals.size() > 0) {
                @SuppressWarnings("unchecked") ListTag<CompoundTag> first = (ListTag<CompoundTag>) pals.get(0);
                pal = first;
            }
        }
        if (pal == null || pal.size() == 0) throw new LitematicaParseException("Structure has no palette");
        DenseVolume.PaletteBuilder pb = new DenseVolume.PaletteBuilder();
        int[] map = new int[pal.size()];
        for (int i = 0; i < map.length; i++) map[i] = pb.id(stateOf(pal.get(i)));
        DenseVolume v = new DenseVolume(name, size.get(0).asInt(), size.get(1).asInt(), size.get(2).asInt(), root.getInt("DataVersion", 0), pb.list);
        ListTag<CompoundTag> blocks = root.getListTag("blocks", CompoundTag.class);
        if (blocks != null) for (CompoundTag b : blocks) {
            int s = b.getInt("state");
            ListTag<IntTag> pos = b.getListTag("pos", IntTag.class);
            if (s < 0 || s >= map.length || pos == null || pos.size() < 3) continue;
            int x = pos.get(0).asInt(), y = pos.get(1).asInt(), z = pos.get(2).asInt();
            if (x < 0 || y < 0 || z < 0 || x >= v.sizeX || y >= v.sizeY || z >= v.sizeZ) continue;
            v.set(x, y, z, map[s]);
            CompoundTag nbt = b.getCompoundTag("nbt");
            if (nbt != null) v.tiles.add(new Volume.Tile(x, y, z, nbt.copy()));
        }
        ListTag<CompoundTag> ents = root.getListTag("entities", CompoundTag.class);
        if (ents != null) for (CompoundTag en : ents) {
            CompoundTag nbt = en.getCompoundTag("nbt");
            if (nbt == null) continue;
            double[] d = doubles(en.get("pos"));
            v.entities.add(new Volume.Ent(d[0], d[1], d[2], without(nbt, "Pos", "UUID")));
        }
        return v;
    }

    // ------------------------------------------------------------------ Sponge .schem v1/v2/v3

    public static Volume sponge(CompoundTag root, String name) throws LitematicaParseException {
        CompoundTag s = root.getCompoundTag("Schematic") != null ? root.getCompoundTag("Schematic") : root;
        int version = s.getInt("Version", 1);
        int w = s.getInt("Width"), h = s.getInt("Height"), l = s.getInt("Length");
        if (w <= 0 || h <= 0 || l <= 0) throw new LitematicaParseException("Sponge schematic has no size");
        w &= 0xFFFF; h &= 0xFFFF; l &= 0xFFFF;
        CompoundTag blocks = version >= 3 ? s.getCompoundTag("Blocks") : s;
        if (blocks == null) throw new LitematicaParseException("Sponge schematic has no Blocks");
        CompoundTag pal = blocks.getCompoundTag("Palette");
        byte[] data = blocks.get(version >= 3 ? "Data" : "BlockData") instanceof ByteArrayTag b ? b.getValue() : null;
        if (pal == null || data == null) throw new LitematicaParseException("Sponge schematic has no palette/block data");
        int max = 0;
        for (var e : pal.entrySet()) if (e.getValue() instanceof NumberTag n) max = Math.max(max, n.asInt());
        String[] byIdx = new String[max + 1];
        for (var e : pal.entrySet()) if (e.getValue() instanceof NumberTag n) byIdx[n.asInt()] = e.getKey();
        DenseVolume.PaletteBuilder pb = new DenseVolume.PaletteBuilder();
        int[] map = new int[byIdx.length];
        for (int i = 0; i < map.length; i++) map[i] = byIdx[i] == null ? 0 : pb.id(normalize(byIdx[i]));
        String meta = name;
        CompoundTag md = s.getCompoundTag("Metadata");
        if (md != null && md.getString("Name") != null && !md.getString("Name").isBlank()) meta = md.getString("Name");
        DenseVolume v = new DenseVolume(meta, w, h, l, s.getInt("DataVersion", 0), pb.list);
        int i = 0, idx = 0;
        long total = (long) w * h * l;
        while (i < data.length && idx < total) {
            int val = 0, shift = 0, b;
            do {
                b = data[i++];
                val |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0 && i < data.length);
            int y = (int) (idx / ((long) w * l)), rem = (int) (idx % ((long) w * l));
            int z = rem / w, x = rem % w;
            if (val < map.length) v.set(x, y, z, map[val]);
            idx++;
        }
        ListTag<CompoundTag> bes = blocks.getListTag(version == 1 ? "TileEntities" : "BlockEntities", CompoundTag.class);
        if (bes != null) for (CompoundTag be : bes) {
            if (!(be.get("Pos") instanceof IntArrayTag p) || p.length() < 3) continue;
            int[] pv = p.getValue();
            CompoundTag nbt = version >= 3 && be.getCompoundTag("Data") != null ? be.getCompoundTag("Data").copy() : without(be, "Pos", "Id", "ContentVersion");
            String id = be.getString("Id");
            if (id != null) nbt.putString("id", id);
            v.tiles.add(new Volume.Tile(pv[0], pv[1], pv[2], nbt));
        }
        ListTag<CompoundTag> ents = s.getListTag("Entities", CompoundTag.class);
        if (ents != null) for (CompoundTag en : ents) {
            double[] d = doubles(en.get("Pos"));
            CompoundTag nbt = version >= 3 && en.getCompoundTag("Data") != null ? en.getCompoundTag("Data").copy() : without(en, "Pos", "Id");
            nbt.remove("Pos");
            nbt.remove("UUID");
            String id = en.getString("Id");
            if (id != null) nbt.putString("id", id);
            v.entities.add(new Volume.Ent(d[0], d[1], d[2], nbt));
        }
        return v;
    }

    static String normalize(String state) {
        return Volume.state(state.indexOf('[') < 0 ? state : state.substring(0, state.indexOf('[')), Volume.props(state));
    }
}
