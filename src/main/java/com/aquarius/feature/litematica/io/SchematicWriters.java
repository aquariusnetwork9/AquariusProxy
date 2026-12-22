package com.aquarius.feature.litematica.io;

import com.viaversion.nbt.io.NBTIO;
import com.viaversion.nbt.tag.ByteArrayTag;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.DoubleTag;
import com.viaversion.nbt.tag.IntArrayTag;
import com.viaversion.nbt.tag.IntTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.LongArrayTag;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

public final class SchematicWriters {
    private SchematicWriters() {}

    public record Box(int x0, int y0, int z0, int sx, int sy, int sz) {
        public static Box all(Volume v) { return new Box(0, 0, 0, v.sizeX, v.sizeY, v.sizeZ); }
        public boolean contains(double x, double y, double z) {
            return x >= x0 && y >= y0 && z >= z0 && x < x0 + sx && y < y0 + sy && z < z0 + sz;
        }
        public long volume() { return (long) sx * sy * sz; }
    }

    public enum Format {
        LITEMATIC(".litematic"), NBT(".nbt"), SCHEM(".schem");
        public final String ext;
        Format(String ext) { this.ext = ext; }
        public static Format of(String s) {
            String t = s.toLowerCase(Locale.ROOT).replace(".", "");
            return switch (t) {
                case "litematic", "lite" -> LITEMATIC;
                case "nbt", "structure" -> NBT;
                case "schem", "sponge", "worldedit" -> SCHEM;
                default -> throw new IllegalArgumentException("unknown format '" + s + "' (litematic, nbt, schem)");
            };
        }
    }

    public record Stats(long blocks, int paletteSize) {}

    public static Stats write(Volume v, Box b, Path out, String name, Format f) throws IOException {
        return switch (f) {
            case LITEMATIC -> litematic(v, b, out, name);
            case NBT -> structure(v, b, out);
            case SCHEM -> sponge(v, b, out, name);
        };
    }

    private static final class Local {
        final int[] map;
        final List<String> states = new ArrayList<>();
        long blocks;
        Local(Volume v, Box b) {
            map = new int[v.palette.size()];
            java.util.Arrays.fill(map, -1);
            int air = v.palette.indexOf(Volume.AIR);
            states.add(Volume.AIR);
            if (air >= 0) map[air] = 0;
            boolean[] isAir = v.airMask();
            for (int y = 0; y < b.sy; y++) for (int z = 0; z < b.sz; z++) for (int x = 0; x < b.sx; x++) {
                int id = v.get(b.x0 + x, b.y0 + y, b.z0 + z);
                if (isAir[id]) {
                    if (map[id] < 0) map[id] = 0;
                    continue;
                }
                blocks++;
                if (map[id] < 0) {
                    map[id] = states.size();
                    states.add(v.palette.get(id));
                }
            }
        }
        int at(Volume v, Box b, int x, int y, int z) {
            int m = map[v.get(b.x0 + x, b.y0 + y, b.z0 + z)];
            return Math.max(m, 0);
        }
    }

    private static CompoundTag paletteEntry(String state) {
        CompoundTag t = new CompoundTag();
        String n = state.indexOf('[') < 0 ? state : state.substring(0, state.indexOf('['));
        t.putString("Name", n.indexOf(':') < 0 ? "minecraft:" + n : n);
        Map<String, String> props = Volume.props(state);
        if (!props.isEmpty()) {
            CompoundTag p = new CompoundTag();
            props.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> p.putString(e.getKey(), e.getValue()));
            t.put("Properties", p);
        }
        return t;
    }

    private static CompoundTag xyz(int x, int y, int z) {
        CompoundTag t = new CompoundTag();
        t.putInt("x", x);
        t.putInt("y", y);
        t.putInt("z", z);
        return t;
    }

    private static ListTag<DoubleTag> dlist(double... d) {
        ListTag<DoubleTag> l = new ListTag<>(DoubleTag.class);
        for (double x : d) l.add(new DoubleTag(x));
        return l;
    }

    private static List<Volume.Tile> tilesIn(Volume v, Box b) {
        List<Volume.Tile> out = new ArrayList<>();
        for (Volume.Tile t : v.tiles) if (b.contains(t.x(), t.y(), t.z())) out.add(t);
        return out;
    }

    private static List<Volume.Ent> entsIn(Volume v, Box b) {
        List<Volume.Ent> out = new ArrayList<>();
        for (Volume.Ent e : v.entities) {
            CompoundTag n = e.nbt();
            double tx = n.contains("TileX") ? n.getInt("TileX") + 0.5 : e.x(), ty = n.contains("TileY") ? n.getInt("TileY") + 0.5 : e.y(),
                tz = n.contains("TileZ") ? n.getInt("TileZ") + 0.5 : e.z();
            if (b.contains(tx, ty, tz)) out.add(e);
        }
        return out;
    }

    private static CompoundTag shiftedEntity(Volume.Ent e, Box b) {
        CompoundTag n = e.nbt().copy();
        SchematicReaders.shiftTile(n, -b.x0, -b.y0, -b.z0);
        return n;
    }

    public static Stats litematic(Volume v, Box b, Path out, String name) throws IOException {
        Local loc = new Local(v, b);
        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, loc.states.size() - 1)));
        long vol = b.volume();
        long[] arr = new long[(int) ((vol * bits + 63) / 64)];
        long idx = 0;
        for (int y = 0; y < b.sy; y++) for (int z = 0; z < b.sz; z++) for (int x = 0; x < b.sx; x++, idx++) {
            long val = loc.at(v, b, x, y, z);
            if (val == 0) continue;
            long bit = idx * bits;
            int w = (int) (bit >>> 6), off = (int) (bit & 63);
            arr[w] |= val << off;
            if (off + bits > 64) arr[w + 1] |= val >>> (64 - off);
        }
        CompoundTag region = new CompoundTag();
        region.put("Position", xyz(0, 0, 0));
        region.put("Size", xyz(b.sx, b.sy, b.sz));
        ListTag<CompoundTag> pal = new ListTag<>(CompoundTag.class);
        for (String s : loc.states) pal.add(paletteEntry(s));
        region.put("BlockStatePalette", pal);
        region.put("BlockStates", new LongArrayTag(arr));
        ListTag<CompoundTag> tes = new ListTag<>(CompoundTag.class);
        for (Volume.Tile t : tilesIn(v, b)) {
            CompoundTag c = t.nbt().copy();
            c.putInt("x", t.x() - b.x0);
            c.putInt("y", t.y() - b.y0);
            c.putInt("z", t.z() - b.z0);
            tes.add(c);
        }
        region.put("TileEntities", tes);
        ListTag<CompoundTag> ents = new ListTag<>(CompoundTag.class);
        for (Volume.Ent e : entsIn(v, b)) {
            CompoundTag c = shiftedEntity(e, b);
            c.put("Pos", dlist(e.x() - b.x0, e.y() - b.y0, e.z() - b.z0));
            ents.add(c);
        }
        region.put("Entities", ents);
        region.put("PendingBlockTicks", new ListTag<>(CompoundTag.class));
        region.put("PendingFluidTicks", new ListTag<>(CompoundTag.class));
        CompoundTag regions = new CompoundTag();
        regions.put(name, region);
        long now = System.currentTimeMillis();
        CompoundTag meta = new CompoundTag();
        meta.putString("Name", name);
        meta.putString("Author", "AquariusProxy");
        meta.putString("Description", "");
        meta.putInt("RegionCount", 1);
        meta.putLong("TotalVolume", vol);
        meta.putLong("TotalBlocks", loc.blocks);
        meta.putLong("TimeCreated", now);
        meta.putLong("TimeModified", now);
        meta.put("EnclosingSize", xyz(b.sx, b.sy, b.sz));
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 7);
        root.putInt("SubVersion", 1);
        root.putInt("MinecraftDataVersion", v.dataVersion);
        root.put("Metadata", meta);
        root.put("Regions", regions);
        writeGz(out, root, "");
        return new Stats(loc.blocks, loc.states.size());
    }

    public static Stats structure(Volume v, Box b, Path out) throws IOException {
        Local loc = new Local(v, b);
        ListTag<CompoundTag> pal = new ListTag<>(CompoundTag.class);
        for (String s : loc.states) pal.add(paletteEntry(s));
        Map<Long, CompoundTag> tileAt = new java.util.HashMap<>();
        for (Volume.Tile t : tilesIn(v, b)) tileAt.put(key(t.x() - b.x0, t.y() - b.y0, t.z() - b.z0), t.nbt());
        ListTag<CompoundTag> blocks = new ListTag<>(CompoundTag.class);
        for (int y = 0; y < b.sy; y++) for (int z = 0; z < b.sz; z++) for (int x = 0; x < b.sx; x++) {
            int s = loc.at(v, b, x, y, z);
            if (s == 0) continue;
            CompoundTag c = new CompoundTag();
            c.putInt("state", s);
            ListTag<IntTag> pos = new ListTag<>(IntTag.class);
            pos.add(new IntTag(x));
            pos.add(new IntTag(y));
            pos.add(new IntTag(z));
            c.put("pos", pos);
            CompoundTag te = tileAt.get(key(x, y, z));
            if (te != null) c.put("nbt", te.copy());
            blocks.add(c);
        }
        ListTag<CompoundTag> ents = new ListTag<>(CompoundTag.class);
        for (Volume.Ent e : entsIn(v, b)) {
            CompoundTag c = new CompoundTag();
            double ex = e.x() - b.x0, ey = e.y() - b.y0, ez = e.z() - b.z0;
            c.put("pos", dlist(ex, ey, ez));
            ListTag<IntTag> bp = new ListTag<>(IntTag.class);
            bp.add(new IntTag((int) Math.floor(ex)));
            bp.add(new IntTag((int) Math.floor(ey)));
            bp.add(new IntTag((int) Math.floor(ez)));
            c.put("blockPos", bp);
            CompoundTag n = shiftedEntity(e, b);
            n.put("Pos", dlist(ex, ey, ez));
            c.put("nbt", n);
            ents.add(c);
        }
        ListTag<IntTag> size = new ListTag<>(IntTag.class);
        size.add(new IntTag(b.sx));
        size.add(new IntTag(b.sy));
        size.add(new IntTag(b.sz));
        CompoundTag root = new CompoundTag();
        root.put("size", size);
        root.put("palette", pal);
        root.put("blocks", blocks);
        root.put("entities", ents);
        root.putInt("DataVersion", v.dataVersion);
        writeGz(out, root, "");
        return new Stats(loc.blocks, loc.states.size());
    }

    public static Stats sponge(Volume v, Box b, Path out, String name) throws IOException {
        if (b.sx > 65535 || b.sy > 65535 || b.sz > 65535) throw new IOException("too large for .schem");
        Local loc = new Local(v, b);
        CompoundTag pal = new CompoundTag();
        for (int i = 0; i < loc.states.size(); i++) pal.putInt(loc.states.get(i), i);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int y = 0; y < b.sy; y++) for (int z = 0; z < b.sz; z++) for (int x = 0; x < b.sx; x++) {
            int val = loc.at(v, b, x, y, z);
            while ((val & ~0x7F) != 0) {
                data.write((val & 0x7F) | 0x80);
                val >>>= 7;
            }
            data.write(val);
        }
        ListTag<CompoundTag> bes = new ListTag<>(CompoundTag.class);
        for (Volume.Tile t : tilesIn(v, b)) {
            CompoundTag c = t.nbt().copy();
            String id = c.getString("id", "");
            c.remove("id");
            c.putString("Id", id);
            c.put("Pos", new IntArrayTag(new int[]{t.x() - b.x0, t.y() - b.y0, t.z() - b.z0}));
            bes.add(c);
        }
        ListTag<CompoundTag> ents = new ListTag<>(CompoundTag.class);
        for (Volume.Ent e : entsIn(v, b)) {
            CompoundTag c = shiftedEntity(e, b);
            String id = c.getString("id", "");
            c.remove("id");
            c.putString("Id", id);
            c.put("Pos", dlist(e.x() - b.x0, e.y() - b.y0, e.z() - b.z0));
            ents.add(c);
        }
        CompoundTag meta = new CompoundTag();
        meta.putString("Name", name);
        meta.putString("Author", "AquariusProxy");
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 2);
        root.putInt("DataVersion", v.dataVersion);
        root.putShort("Width", (short) b.sx);
        root.putShort("Height", (short) b.sy);
        root.putShort("Length", (short) b.sz);
        root.put("Offset", new IntArrayTag(new int[]{0, 0, 0}));
        root.put("Metadata", meta);
        root.putInt("PaletteMax", loc.states.size());
        root.put("Palette", pal);
        root.put("BlockData", new ByteArrayTag(data.toByteArray()));
        root.put("BlockEntities", bes);
        root.put("Entities", ents);
        writeGz(out, root, "Schematic");
        return new Stats(loc.blocks, loc.states.size());
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) << 42 | ((long) y & 0x1FFFFF) << 21 | ((long) z & 0x1FFFFF);
    }

    private static void writeGz(Path out, CompoundTag root, String rootName) throws IOException {
        if (out.getParent() != null) Files.createDirectories(out.getParent());
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        try (OutputStream fo = Files.newOutputStream(tmp);
             GZIPOutputStream gz = new GZIPOutputStream(fo, 1 << 16);
             DataOutputStream dos = new DataOutputStream(new java.io.BufferedOutputStream(gz, 1 << 16))) {
            NBTIO.writeTag(dos, root, rootName);
        }
        Files.move(tmp, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
