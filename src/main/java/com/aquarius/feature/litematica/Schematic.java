package com.aquarius.feature.litematica;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record Schematic(
    String name,
    int sizeX,
    int sizeY,
    int sizeZ,
    int dataVersion,
    List<BlockEntry> blocks,
    int skipped,
    List<MaterialEntry> materials,
    SchematicExtras extras
) {
    public Schematic(String name, int sizeX, int sizeY, int sizeZ, int dataVersion, List<BlockEntry> blocks, int skipped,
                     List<MaterialEntry> materials) {
        this(name, sizeX, sizeY, sizeZ, dataVersion, blocks, skipped, materials, SchematicExtras.EMPTY);
    }

    public record BlockEntry(int x, int y, int z, PaletteEntry entry) {}

    public record MaterialEntry(String item, int count) {}

    public int totalBlocks() {
        return blocks.size();
    }

    public static List<MaterialEntry> tally(List<BlockEntry> blocks) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BlockEntry b : blocks) {
            var item = b.entry().placeItem();
            if (item == null) continue;
            counts.merge(item.name(), 1, Integer::sum);
        }
        List<MaterialEntry> out = new ArrayList<>(counts.size());
        for (var e : counts.entrySet()) out.add(new MaterialEntry(e.getKey(), e.getValue()));
        out.sort(Comparator.comparingInt(MaterialEntry::count).reversed());
        return out;
    }
}
