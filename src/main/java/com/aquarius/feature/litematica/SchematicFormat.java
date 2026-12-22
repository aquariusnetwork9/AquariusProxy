package com.aquarius.feature.litematica;

import com.aquarius.feature.litematica.io.SchematicReaders;
import com.aquarius.feature.litematica.io.Volume;
import com.viaversion.nbt.tag.CompoundTag;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class SchematicFormat {
    private SchematicFormat() {}

    public static final long MAX_BUILD_BLOCKS = 1_500_000L;

    public static boolean isSupported(String fileName) {
        return SchematicReaders.isSupported(fileName);
    }

    public static Schematic load(Path path) throws IOException, LitematicaParseException {
        String fn = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (fn.endsWith(".litematic") || fn.endsWith(".nbt")) {
            Volume v = SchematicReaders.read(path);
            long n = v.countNonAir(0, 0, 0, v.sizeX - 1, v.sizeY - 1, v.sizeZ - 1);
            if (n > MAX_BUILD_BLOCKS) throw tooBig(n);
            v = null;
            return fn.endsWith(".litematic") ? LitematicParser.parse(path) : NbtStructureParser.parse(path);
        }
        if (isSupported(fn)) return fromVolume(SchematicReaders.read(path));
        throw new LitematicaParseException("Unsupported file type (expected .litematic, .nbt, .schem or .schematic): " + path.getFileName());
    }

    static LitematicaParseException tooBig(long n) {
        return new LitematicaParseException(n + " blocks is too many to build in one go (limit " + MAX_BUILD_BLOCKS
            + "). Split it with `litematica split <file>` and build the series.");
    }

    public static Schematic fromVolume(Volume v) throws LitematicaParseException {
        long n = v.countNonAir(0, 0, 0, v.sizeX - 1, v.sizeY - 1, v.sizeZ - 1);
        if (n > MAX_BUILD_BLOCKS) throw tooBig(n);
        PaletteEntry[] pal = new PaletteEntry[v.palette.size()];
        for (int i = 0; i < pal.length; i++) {
            String s = v.palette.get(i);
            pal[i] = new PaletteEntry(Volume.blockName(s), Volume.props(s));
        }
        List<Schematic.BlockEntry> blocks = new ArrayList<>();
        SchematicExtras.Builder extras = new SchematicExtras.Builder();
        int skipped = 0;
        for (int y = 0; y < v.sizeY; y++) for (int z = 0; z < v.sizeZ; z++) for (int x = 0; x < v.sizeX; x++) {
            PaletteEntry e = pal[v.get(x, y, z)];
            if (e.isAir()) continue;
            if (e.placeable()) blocks.add(new Schematic.BlockEntry(x, y, z, e));
            else { skipped++; extras.block(e, x, y, z); }
        }
        for (Volume.Tile t : v.tiles) extras.blockEntity(t.nbt(), t.x(), t.y(), t.z());
        for (Volume.Ent e : v.entities) {
            CompoundTag nb = e.nbt();
            int tx = nb.contains("TileX") ? nb.getInt("TileX") : (int) Math.floor(e.x());
            int ty = nb.contains("TileY") ? nb.getInt("TileY") : (int) Math.floor(e.y());
            int tz = nb.contains("TileZ") ? nb.getInt("TileZ") : (int) Math.floor(e.z());
            extras.entity(nb, tx, ty, tz);
        }
        return new Schematic(v.name, v.sizeX, v.sizeY, v.sizeZ, v.dataVersion, blocks, skipped, Schematic.tally(blocks), extras.build());
    }
}
