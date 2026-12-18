package net.aquariusnetwork.worldsaver;

import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.nbt.tag.Tag;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;

public final class GameData {
    public final String mc;
    public final String versionName;
    public final int dataVersion;
    public final boolean modern;
    private final String[] states;
    private final String[] items;
    private final Set<String> blockEntityTypes;
    private final Tag[] paletteCache;
    private final int airId;

    private GameData(String mc, String[] states, String[] items, Set<String> blockEntityTypes) {
        this.mc = mc;
        switch (mc) {
            case "1.21.4" -> { versionName = "1.21.4"; dataVersion = 4189; modern = false; }
            case "26.3.0" -> { versionName = "26.3"; dataVersion = 5023; modern = true; }
            default -> throw new IllegalStateException("Unsupported Minecraft version " + mc);
        }
        this.states = states;
        this.items = items;
        this.blockEntityTypes = blockEntityTypes;
        this.paletteCache = new Tag[states.length];
        int air = 0;
        for (int i = 0; i < states.length; i++) {
            if (states[i].equals("minecraft:air")) { air = i; break; }
        }
        this.airId = air;
    }

    public static GameData load() throws IOException {
        String mc;
        try (InputStream in = open("worldsaver/target.txt")) {
            mc = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        return load(mc);
    }

    public static GameData load(String mc) throws IOException {
        String[] states = lines("worldsaver/" + mc + "/blocks.txt.gz").toArray(String[]::new);
        String[] items = lines("worldsaver/" + mc + "/items.txt.gz").toArray(String[]::new);
        Set<String> be = new HashSet<>(lines("worldsaver/" + mc + "/block_entities.txt.gz"));
        return new GameData(mc, states, items, be);
    }

    private static InputStream open(String path) throws IOException {
        InputStream in = GameData.class.getClassLoader().getResourceAsStream(path);
        if (in == null) throw new IOException("Missing resource " + path);
        return in;
    }

    private static List<String> lines(String path) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(open(path)), StandardCharsets.UTF_8))) {
            return reader.lines().toList();
        }
    }

    public int stateCount() {
        return states.length;
    }

    public int sanitizeState(int id) {
        return id >= 0 && id < states.length ? id : airId;
    }

    public String blockName(int id) {
        String s = states[sanitizeState(id)];
        int b = s.indexOf('[');
        return b < 0 ? s : s.substring(0, b);
    }

    public String stateProperty(int id, String key) {
        String s = states[sanitizeState(id)];
        int b = s.indexOf('[');
        if (b < 0) return null;
        for (String kv : s.substring(b + 1, s.length() - 1).split(",")) {
            int eq = kv.indexOf('=');
            if (kv.substring(0, eq).equals(key)) return kv.substring(eq + 1);
        }
        return null;
    }

    public boolean hasProperties(int id) {
        return states[sanitizeState(id)].indexOf('[') >= 0;
    }

    public Tag paletteEntry(int id) {
        id = sanitizeState(id);
        Tag cached = paletteCache[id];
        if (cached != null) return cached;
        String s = states[id];
        int b = s.indexOf('[');
        String name = b < 0 ? s : s.substring(0, b);
        CompoundTag props = null;
        if (b >= 0) {
            props = new CompoundTag();
            for (String kv : s.substring(b + 1, s.length() - 1).split(",")) {
                int eq = kv.indexOf('=');
                props.putString(kv.substring(0, eq), kv.substring(eq + 1));
            }
        }
        Tag entry;
        if (modern) {
            if (props == null) {
                entry = new StringTag(name);
            } else {
                CompoundTag c = new CompoundTag();
                c.putString("id", name);
                c.put("properties", props);
                entry = c;
            }
        } else {
            CompoundTag c = new CompoundTag();
            c.putString("Name", name);
            if (props != null) c.put("Properties", props);
            entry = c;
        }
        paletteCache[id] = entry;
        return entry;
    }

    public String itemName(int id) {
        return id >= 0 && id < items.length ? items[id] : null;
    }

    public boolean isBlockEntityType(String id) {
        return blockEntityTypes.contains(id);
    }
}
