package com.aquarius.util.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.aquarius.Globals.GSON;

/**
 * Settings a module has changed for as long as it runs. While they are lent out the config file is written with
 * the user's own values, so a restart in between doesn't leave the module's values behind.
 */
public final class ConfigLoans {
    private static final Map<String, Map<String, JsonElement>> LOANS = new LinkedHashMap<>();

    private ConfigLoans() {}

    /** Call before changing the settings. {@code section} is the config object at {@code path}. */
    public static synchronized void take(String owner, String path, Object section, String... settings) {
        JsonObject now = GSON.toJsonTree(section).getAsJsonObject();
        var loan = LOANS.computeIfAbsent(owner, k -> new LinkedHashMap<>());
        for (String setting : settings) {
            String key = path + '.' + setting;
            JsonElement own = lent(key);
            loan.putIfAbsent(key, own != null ? own : now.get(setting));
        }
    }

    /** Call after the settings are back to what they were. */
    public static synchronized void giveBack(String owner) {
        LOANS.remove(owner);
    }

    private static JsonElement lent(String key) {
        for (var loan : LOANS.values()) {
            if (loan.containsKey(key)) return loan.get(key);
        }
        return null;
    }

    /** What to write to the config file. */
    public static synchronized Object toSave(Object config) {
        if (LOANS.isEmpty()) return config;
        JsonObject root = GSON.toJsonTree(config).getAsJsonObject();
        for (var loan : LOANS.values()) {
            loan.forEach((key, own) -> {
                String[] path = key.split("\\.");
                JsonObject o = root;
                for (int i = 0; i < path.length - 1; i++) o = o.getAsJsonObject(path[i]);
                o.add(path[path.length - 1], own);
            });
        }
        return root;
    }
}
