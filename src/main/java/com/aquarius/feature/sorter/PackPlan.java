package com.aquarius.feature.sorter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Which loose items are worth a shulker. */
public final class PackPlan {
    private PackPlan() {}

    public static final int SLOTS = 27;

    public record Loose(String item, int stackSize, int amount) {}

    /** @param started how many are already in the shulker to go on with, 0 for an empty one */
    public record Choice(String item, int stackSize, int started, int need) {
        public int stacks() { return Math.ceilDiv(need, stackSize); }
    }

    /**
     * The most stacks first.
     * @param started what the fullest unfinished shulker of an item holds
     * @param min     stacks that make a shulker worth it, 27 = only full ones
     * @param leave   stacks of each item that stay loose
     */
    public static List<Choice> choices(Collection<Loose> loose, Map<String, Integer> started, int min, int leave, Set<String> skip) {
        var out = new ArrayList<Choice>();
        for (var l : loose) {
            int size = l.stackSize, free = l.amount - leave * size, got = started.getOrDefault(l.item, 0);
            if (skip.contains(l.item) || free < size || got + free < Math.clamp(min, 1, SLOTS) * size) continue;
            out.add(new Choice(l.item, size, got, Math.min(free, SLOTS * size - got)));
        }
        out.sort(Comparator.comparingInt(Choice::stacks).reversed().thenComparing(Choice::item));
        return out;
    }
}
