package com.aquariusnetwork.sentry.watch;

import com.viaversion.nbt.io.MNBTIO;
import com.viaversion.nbt.mini.MNBT;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.nbt.tag.Tag;

import java.util.ArrayList;
import java.util.List;

/** Reading the few block entity fields we care about. Never throws. */
final class Nbt {
    private Nbt() {}

    static CompoundTag read(MNBT m) {
        if (m == null) return null;
        try {
            Tag t = MNBTIO.read(m);
            return t instanceof CompoundTag c ? c : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static Tag get(CompoundTag c, String key) {
        try {
            return c == null ? null : c.get(key);
        } catch (Throwable t) {
            return null;
        }
    }

    static CompoundTag compound(CompoundTag c, String key) {
        return get(c, key) instanceof CompoundTag t ? t : null;
    }

    static String string(CompoundTag c, String key) {
        return get(c, key) instanceof StringTag s ? s.getValue() : null;
    }

    static List<Tag> list(CompoundTag c, String key) {
        if (get(c, key) instanceof ListTag<?> l) {
            List<Tag> out = new ArrayList<>();
            for (Object o : l.getValue()) if (o instanceof Tag t) out.add(t);
            return out;
        }
        return List.of();
    }

    /** Plain text of a text component stored as NBT (string, JSON string, or compound with text/extra). */
    static String text(Tag t) {
        if (t == null) return "";
        if (t instanceof StringTag s) {
            String v = s.getValue();
            if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) return v.substring(1, v.length() - 1);
            if (v.startsWith("{") && v.contains("\"text\"")) return jsonText(v);
            return v;
        }
        if (t instanceof CompoundTag c) {
            StringBuilder sb = new StringBuilder();
            String txt = string(c, "text");
            if (txt == null) txt = string(c, "");
            if (txt != null) sb.append(txt);
            for (Tag e : list(c, "extra")) sb.append(text(e));
            return sb.toString();
        }
        if (t instanceof ListTag<?> l) {
            StringBuilder sb = new StringBuilder();
            for (Object o : l.getValue()) if (o instanceof Tag tt) sb.append(text(tt));
            return sb.toString();
        }
        return "";
    }

    /** Crude extraction of "text" values from a JSON component string. */
    private static String jsonText(String json) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while ((i = json.indexOf("\"text\":\"", i)) >= 0) {
            i += 8;
            int j = i;
            while (j < json.length() && !(json.charAt(j) == '"' && json.charAt(j - 1) != '\\')) j++;
            sb.append(json, i, Math.min(j, json.length()));
            i = j;
        }
        return sb.toString();
    }

    /** Sign lines: "front: a | b || back: c" (blank lines dropped); null when the sign is empty. */
    static String signText(CompoundTag c) {
        String front = side(compound(c, "front_text"));
        String back = side(compound(c, "back_text"));
        if (front.isEmpty() && back.isEmpty()) return null;
        if (back.isEmpty()) return front;
        if (front.isEmpty()) return "(back) " + back;
        return front + " || (back) " + back;
    }

    private static String side(CompoundTag side) {
        if (side == null) return "";
        List<String> lines = new ArrayList<>();
        for (Tag t : list(side, "messages")) {
            String s = text(t).trim();
            if (!s.isEmpty()) lines.add(s);
        }
        return String.join(" | ", lines);
    }
}
