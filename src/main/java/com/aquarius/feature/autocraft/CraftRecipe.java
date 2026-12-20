package com.aquarius.feature.autocraft;

import java.util.List;

public record CraftRecipe(String id, boolean shaped, int w, int h, int[] cells, List<List<String>> ings,
                          String out, int count, int flight, String station) {

    public boolean fits2x2() {
        if (station != null) return true;
        if (shaped) return w <= 2 && h <= 2;
        return cells.length <= 4;
    }

    public int uses(int ing) {
        int n = 0;
        for (int c : cells) if (c == ing) n++;
        return n;
    }

    public int gridSlot(int cell, boolean table) {
        int gw = table ? 3 : 2;
        if (!shaped) return 1 + cell;
        int r = cell / w, c = cell % w;
        return 1 + r * gw + c;
    }
}
