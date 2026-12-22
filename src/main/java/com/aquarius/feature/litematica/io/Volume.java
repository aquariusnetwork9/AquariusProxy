package com.aquarius.feature.litematica.io;

import com.viaversion.nbt.tag.CompoundTag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public abstract class Volume {
    public static final String AIR = "minecraft:air";

    public record Tile(int x, int y, int z, CompoundTag nbt) {}

    public record Ent(double x, double y, double z, CompoundTag nbt) {}

    public final String name;
    public final int sizeX, sizeY, sizeZ;
    public final int dataVersion;
    public final List<String> palette;
    public final List<Tile> tiles = new ArrayList<>();
    public final List<Ent> entities = new ArrayList<>();

    protected Volume(String name, int sizeX, int sizeY, int sizeZ, int dataVersion, List<String> palette) {
        this.name = name;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.dataVersion = dataVersion;
        this.palette = palette;
    }

    public abstract int get(int x, int y, int z);

    public boolean isAirId(int id) {
        String s = palette.get(id);
        return isAir(s);
    }

    public static boolean isAir(String state) {
        String n = blockName(state);
        return n.equals("air") || n.equals("cave_air") || n.equals("void_air") || n.equals("structure_void");
    }

    public static String blockName(String state) {
        int b = state.indexOf('[');
        String n = b < 0 ? state : state.substring(0, b);
        int c = n.indexOf(':');
        return c < 0 ? n : n.substring(c + 1);
    }

    public static Map<String, String> props(String state) {
        int b = state.indexOf('[');
        if (b < 0 || !state.endsWith("]")) return Map.of();
        Map<String, String> out = new HashMap<>();
        for (String kv : state.substring(b + 1, state.length() - 1).split(",")) {
            int e = kv.indexOf('=');
            if (e > 0) out.put(kv.substring(0, e).trim(), kv.substring(e + 1).trim());
        }
        return out;
    }

    public static String state(String name, Map<String, String> props) {
        String n = name.indexOf(':') < 0 ? "minecraft:" + name : name;
        if (props.isEmpty()) return n;
        StringBuilder sb = new StringBuilder(n).append('[');
        props.entrySet().stream().sorted(Map.Entry.comparingByKey())
            .forEach(e -> sb.append(e.getKey()).append('=').append(e.getValue()).append(','));
        sb.setCharAt(sb.length() - 1, ']');
        return sb.toString();
    }

    public Volume excluding(Set<String> blockNames) {
        if (blockNames.isEmpty()) return this;
        boolean[] drop = new boolean[palette.size()];
        boolean any = false;
        for (int i = 0; i < drop.length; i++) {
            drop[i] = blockNames.contains(blockName(palette.get(i)));
            any |= drop[i];
        }
        if (!any) return this;
        int air = palette.indexOf(AIR);
        List<String> pal = palette;
        if (air < 0) {
            pal = new ArrayList<>(palette);
            pal.add(AIR);
            air = pal.size() - 1;
        }
        Volume src = this;
        int airId = air;
        Volume v = new Volume(name, sizeX, sizeY, sizeZ, dataVersion, pal) {
            @Override
            public int get(int x, int y, int z) {
                int id = src.get(x, y, z);
                return id < drop.length && drop[id] ? airId : id;
            }
        };
        for (Tile t : tiles) if (!v.isAirId(v.get(t.x(), t.y(), t.z()))) v.tiles.add(t);
        v.entities.addAll(entities);
        return v;
    }

    public long countNonAir(int x0, int y0, int z0, int x1, int y1, int z1) {
        boolean[] air = airMask();
        long n = 0;
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) if (!air[get(x, y, z)]) n++;
        return n;
    }

    public boolean[] airMask() {
        boolean[] air = new boolean[palette.size()];
        for (int i = 0; i < air.length; i++) air[i] = isAirId(i);
        return air;
    }
}
