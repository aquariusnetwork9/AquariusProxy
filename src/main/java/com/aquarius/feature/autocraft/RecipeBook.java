package com.aquarius.feature.autocraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RecipeBook {
    private static volatile Map<String, List<CraftRecipe>> byOutput;
    private static volatile List<CraftRecipe> all;

    private RecipeBook() {}

    public static List<CraftRecipe> forOutput(String item) {
        load();
        return byOutput.getOrDefault(item, Collections.emptyList());
    }

    public static List<CraftRecipe> all() {
        load();
        return all;
    }

    private static int countEmpty(CraftRecipe r) {
        int n = 0;
        for (int c : r.cells()) if (c < 0) n++;
        return n;
    }

    public static boolean craftable(String item) { return !forOutput(item).isEmpty(); }

    /** True if the item's recipe uses the item itself: trim and upgrade template copies (1 template in, 2 out). */
    public static boolean copiesItself(String item) {
        for (CraftRecipe r : forOutput(item))
            for (List<String> opts : r.ings()) if (opts.size() == 1 && opts.get(0).equals(item)) return true;
        return false;
    }

    private static synchronized void load() {
        if (byOutput != null) return;
        Map<String, List<CraftRecipe>> map = new LinkedHashMap<>();
        List<CraftRecipe> list = new ArrayList<>();
        try (InputStream in = RecipeBook.class.getClassLoader().getResourceAsStream("autocrafter/recipes.json")) {
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement e : root.getAsJsonArray("recipes")) {
                JsonObject o = e.getAsJsonObject();
                boolean shaped = o.get("type").getAsString().equals("shaped");
                var ca = o.getAsJsonArray("cells");
                int[] cells = new int[ca.size()];
                for (int i = 0; i < cells.length; i++) cells[i] = ca.get(i).getAsInt();
                List<List<String>> ings = new ArrayList<>();
                for (JsonElement ie : o.getAsJsonArray("ings")) {
                    List<String> opts = new ArrayList<>();
                    for (JsonElement s : ie.getAsJsonArray()) opts.add(s.getAsString());
                    if (o.has("keep") && o.get("keep").getAsBoolean() && opts.size() > 1) opts.remove(o.get("out").getAsString());
                    ings.add(List.copyOf(opts));
                }
                CraftRecipe r = new CraftRecipe(o.get("id").getAsString(), shaped,
                    shaped ? o.get("w").getAsInt() : 0, shaped ? o.get("h").getAsInt() : 0,
                    cells, List.copyOf(ings), o.get("out").getAsString(), o.get("n").getAsInt(),
                    o.has("flight") ? o.get("flight").getAsInt() : 0,
                    o.has("station") ? o.get("station").getAsString() : null);
                list.add(r);
                map.computeIfAbsent(r.out(), k -> new ArrayList<>()).add(r);
            }
        } catch (Exception ex) {
            throw new IllegalStateException("failed to load autocrafter/recipes.json", ex);
        }
        for (List<CraftRecipe> l : map.values()) {
            double best = 0;
            for (CraftRecipe r : l) if (r.station() == null) best = Math.max(best, (double) r.count() / Math.max(1, r.cells().length - countEmpty(r)));
            final double craftBest = best;
            l.sort(java.util.Comparator.comparingInt(r -> {
                if (r.station() == null) return 1;
                if ("stonecutter".equals(r.station()) && r.count() > craftBest) return 0;
                return 2;
            }));
        }
        all = List.copyOf(list);
        byOutput = map;
    }
}
