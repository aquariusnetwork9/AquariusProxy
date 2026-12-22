package com.aquarius.feature.litematica.io;

import com.aquarius.feature.litematica.LitematicaParseException;
import com.viaversion.nbt.tag.ByteArrayTag;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.NumberTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.viaversion.api.data.MappingDataLoader;
import com.viaversion.viaversion.api.data.Mappings;
import com.viaversion.viaversion.protocols.v1_12_2to1_13.data.BlockStates1_13;

import java.util.HashMap;
import java.util.Map;

public final class LegacySchematic {
    private LegacySchematic() {}

    private static volatile String[] legacyToModern;

    static final Map<String, String> RENAMES = Map.ofEntries(
        Map.entry("grass", "short_grass"),
        Map.entry("grass_path", "dirt_path"),
        Map.entry("sign", "oak_sign"),
        Map.entry("wall_sign", "oak_wall_sign"),
        Map.entry("stone_slab", "smooth_stone_slab")
    );

    static synchronized String[] table() {
        if (legacyToModern != null) return legacyToModern;
        CompoundTag mappings = MappingDataLoader.INSTANCE.loadNBT("mappings-1.12to1.13.nbt");
        Mappings blocks = MappingDataLoader.INSTANCE.loadMappings(mappings, "blockstates");
        CompoundTag states = MappingDataLoader.INSTANCE.loadNBT("blockstates-1.13.nbt");
        Map<Integer, String> byId = new HashMap<>();
        BlockStates1_13.forEach(states, (s, id) -> byId.put(id, s));
        String[] out = new String[blocks.size()];
        for (int legacy = 0; legacy < out.length; legacy++) {
            int m = blocks.getNewId(legacy);
            String s = m < 0 ? null : byId.get(m);
            out[legacy] = s == null ? null : modernize(s);
        }
        legacyToModern = out;
        return out;
    }

    static String modernize(String state) {
        String name = Volume.blockName(state);
        Map<String, String> props = new HashMap<>(Volume.props(state));
        String n = RENAMES.getOrDefault(name, name);
        if (n.endsWith("_wall") || n.endsWith("_fence") || n.endsWith("glass_pane") || n.equals("iron_bars")) props.clear();
        return Volume.state(n, props);
    }

    public static Volume read(CompoundTag root, String name) throws LitematicaParseException {
        int w = root.getShort("Width") & 0xFFFF, h = root.getShort("Height") & 0xFFFF, l = root.getShort("Length") & 0xFFFF;
        byte[] ids = root.get("Blocks") instanceof ByteArrayTag b ? b.getValue() : null;
        byte[] data = root.get("Data") instanceof ByteArrayTag d ? d.getValue() : new byte[0];
        byte[] add = root.get("AddBlocks") instanceof ByteArrayTag a ? a.getValue() : null;
        if (w == 0 || h == 0 || l == 0 || ids == null) throw new LitematicaParseException("Not an MCEdit .schematic (no Width/Height/Length/Blocks)");
        String[] table;
        try {
            table = table();
        } catch (Throwable t) {
            throw new LitematicaParseException("Legacy block table unavailable: " + t.getMessage(), t);
        }
        int n = w * h * l;
        int[] legacy = new int[n];
        DenseVolume.PaletteBuilder pb = new DenseVolume.PaletteBuilder();
        Map<Integer, Integer> seen = new HashMap<>();
        for (int i = 0; i < n && i < ids.length; i++) {
            int id = ids[i] & 0xFF;
            if (add != null && (i >> 1) < add.length) id |= ((i & 1) == 0 ? (add[i >> 1] & 0x0F) << 8 : (add[i >> 1] & 0xF0) << 4);
            int meta = i < data.length ? data[i] & 0x0F : 0;
            int key = id << 4 | meta;
            legacy[i] = seen.computeIfAbsent(key, k -> {
                String s = k < table.length ? table[k] : null;
                if (s == null) s = (k >> 4) == 0 ? Volume.AIR : (k & 15) != 0 && (k & ~15) < table.length && table[k & ~15] != null ? table[k & ~15] : Volume.AIR;
                return pb.id(s);
            });
        }
        DenseVolume v = new DenseVolume(name, w, h, l, 1343, pb.list);
        for (int i = 0; i < n; i++) {
            int y = i / (w * l), rem = i % (w * l);
            v.set(rem % w, y, rem / w, legacy[i]);
        }
        ListTag<CompoundTag> tes = root.getListTag("TileEntities", CompoundTag.class);
        if (tes != null) for (CompoundTag te : tes) {
            CompoundTag nbt = SchematicReaders.without(te, "x", "y", "z");
            String id = nbt.getString("id", "");
            if (id.equalsIgnoreCase("Sign") || id.equals("minecraft:sign")) nbt = sign(nbt);
            v.tiles.add(new Volume.Tile(te.getInt("x"), te.getInt("y"), te.getInt("z"), nbt));
        }
        ListTag<CompoundTag> ents = root.getListTag("Entities", CompoundTag.class);
        if (ents != null) for (CompoundTag en : ents) {
            double[] d = SchematicReaders.doubles(en.get("Pos"));
            CompoundTag nbt = SchematicReaders.without(en, "Pos", "UUIDMost", "UUIDLeast");
            String id = nbt.getString("id", "");
            if (id.equals("ItemFrame") || id.equals("minecraft:item_frame")) {
                nbt.putString("id", "minecraft:item_frame");
                int f = nbt.get("Facing") instanceof NumberTag t ? t.asInt() : (nbt.get("Direction") instanceof NumberTag t2 ? t2.asInt() : 2);
                nbt.putByte("Facing", (byte) switch (f & 3) { case 0 -> 3; case 1 -> 4; case 2 -> 2; default -> 5; });
            }
            v.entities.add(new Volume.Ent(d[0], d[1], d[2], nbt));
        }
        return v;
    }

    private static CompoundTag sign(CompoundTag legacy) {
        CompoundTag front = new CompoundTag();
        ListTag<StringTag> msgs = new ListTag<>(StringTag.class);
        for (int i = 1; i <= 4; i++) {
            String t = legacy.getString("Text" + i, "");
            msgs.add(new StringTag(t.isEmpty() ? "\"\"" : t));
        }
        front.put("messages", msgs);
        front.putString("color", "black");
        CompoundTag out = new CompoundTag();
        out.putString("id", "minecraft:sign");
        out.put("front_text", front);
        return out;
    }
}
