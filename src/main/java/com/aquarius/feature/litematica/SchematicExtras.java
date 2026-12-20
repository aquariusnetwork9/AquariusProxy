package com.aquarius.feature.litematica;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.NumberTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.nbt.tag.Tag;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * What a schematic holds besides block states: sign text, item frames, water sources. Positions are relative to the
 * schematic's minimum corner, like {@link Schematic.BlockEntry}.
 */
public record SchematicExtras(List<Sign> signs, List<Frame> frames, List<Water> water, List<Water> others) {
    public static final SchematicExtras EMPTY = new SchematicExtras(List.of(), List.of(), List.of(), List.of());

    public record Side(List<String> lines, String color, boolean glow) {
        public static final Side BLANK = new Side(List.of("", "", "", ""), "black", false);
        public boolean hasText() { return lines.stream().anyMatch(l -> !l.isEmpty()); }
    }

    public record Sign(int x, int y, int z, Side front, Side back, boolean waxed) {}

    /** facing: 0 down, 1 up, 2 north, 3 south, 4 west, 5 east (the block it hangs on is the opposite way). */
    public record Frame(int x, int y, int z, int facing, @Nullable String item, int rotation, boolean glow) {}

    public record Water(int x, int y, int z) {}

    public boolean isEmpty() { return signs.isEmpty() && frames.isEmpty() && water.isEmpty(); }

    public static final class Builder {
        final List<Sign> signs = new ArrayList<>();
        final List<Frame> frames = new ArrayList<>();
        final List<Water> water = new ArrayList<>();
        final List<Water> others = new ArrayList<>();

        public void blockEntity(CompoundTag nbt, int x, int y, int z) {
            String id = nbt.get("id") instanceof StringTag s ? BlockItemMapping.strip(s.getValue()) : "";
            if (!id.equals("sign") && !id.equals("hanging_sign")) return;
            Side f = side(nbt.getCompoundTag("front_text")), b = side(nbt.getCompoundTag("back_text"));
            boolean waxed = num(nbt, "is_waxed") != 0;
            if (f.hasText() || b.hasText() || waxed) signs.add(new Sign(x, y, z, f, b, waxed));
        }

        public void entity(CompoundTag nbt, int tx, int ty, int tz) {
            String id = nbt.get("id") instanceof StringTag s ? BlockItemMapping.strip(s.getValue()) : "";
            if (!id.equals("item_frame") && !id.equals("glow_item_frame")) return;
            String item = null;
            CompoundTag it = nbt.getCompoundTag("Item");
            if (it != null && it.get("id") instanceof StringTag s) item = BlockItemMapping.strip(s.getValue());
            frames.add(new Frame(tx, ty, tz, num(nbt, "Facing"), item, num(nbt, "ItemRotation") & 7, id.startsWith("glow")));
        }

        public void block(PaletteEntry e, int x, int y, int z) {
            String n = e.blockName();
            if (!e.isAir()) others.add(new Water(x, y, z));
            if (n.equals("water") && "0".equals(e.props().getOrDefault("level", "0")) || n.equals("bubble_column")) {
                water.add(new Water(x, y, z));
            }
        }

        public SchematicExtras build() {
            if (signs.isEmpty() && frames.isEmpty() && water.isEmpty() && others.isEmpty()) return EMPTY;
            return new SchematicExtras(List.copyOf(signs), List.copyOf(frames), List.copyOf(water), List.copyOf(others));
        }
    }

    static int num(CompoundTag t, String k) {
        return t.get(k) instanceof NumberTag n ? n.asInt() : 0;
    }

    public static Side side(@Nullable CompoundTag t) {
        if (t == null) return Side.BLANK;
        List<String> lines = new ArrayList<>(4);
        if (t.get("messages") instanceof ListTag<?> l) {
            for (Object o : l.getValue()) {
                if (lines.size() >= 4) break;
                lines.add(o instanceof Tag tag ? text(tag) : "");
            }
        }
        while (lines.size() < 4) lines.add("");
        String color = t.get("color") instanceof StringTag s ? s.getValue() : "black";
        return new Side(List.copyOf(lines), color, num(t, "has_glowing_text") != 0);
    }

    /** Plain text of a stored text component: a JSON string, a plain string, or an NBT compound/list. */
    public static String text(Tag t) {
        if (t instanceof StringTag s) {
            String v = s.getValue();
            if (v.startsWith("\"") || v.startsWith("{") || v.startsWith("[")) {
                try {
                    return json(JsonParser.parseString(v));
                } catch (Exception e) {
                    return v;
                }
            }
            return v;
        }
        StringBuilder sb = new StringBuilder();
        if (t instanceof CompoundTag c) {
            if (c.get("text") instanceof StringTag s) sb.append(s.getValue());
            else if (c.get("") instanceof StringTag s) sb.append(s.getValue());
            if (c.get("extra") instanceof ListTag<?> l) for (Object o : l.getValue()) if (o instanceof Tag e) sb.append(text(e));
        } else if (t instanceof ListTag<?> l) {
            for (Object o : l.getValue()) if (o instanceof Tag e) sb.append(text(e));
        }
        return sb.toString();
    }

    private static String json(JsonElement e) {
        if (e == null || e.isJsonNull()) return "";
        if (e.isJsonPrimitive()) return e.getAsString();
        StringBuilder sb = new StringBuilder();
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) sb.append(json(x));
            return sb.toString();
        }
        var o = e.getAsJsonObject();
        if (o.has("text")) sb.append(o.get("text").getAsString());
        if (o.has("extra")) for (JsonElement x : o.getAsJsonArray("extra")) sb.append(json(x));
        return sb.toString();
    }
}
