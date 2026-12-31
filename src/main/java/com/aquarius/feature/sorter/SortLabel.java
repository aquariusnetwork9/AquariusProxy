package com.aquarius.feature.sorter;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What a chest is for, read from its sign, its item frame or a rule. */
public record SortLabel(Kind kind, List<Want> wants) {
    public enum Kind {
        ITEMS,
        /** Whatever has no other place. */
        REST,
        /** Unsorted things, to be put away. */
        INPUT,
        /** Not to be touched. */
        PRIVATE,
        /** A sign that names no item. */
        UNKNOWN
    }

    public record Want(String name, Set<String> items) {}

    private static final Set<String> REST = Set.of("rest", "misc", "miscellaneous", "other", "others", "everything else", "everything", "all", "any", "anything", "junk", "overflow", "random", "various", "stuff");
    private static final Set<String> INPUT = Set.of("input", "in", "unsorted", "to sort", "to be sorted", "sort", "sorting", "sort these", "please sort", "sort me", "sort this", "drop off", "dropoff", "drop", "dump", "incoming", "deposit", "needs sorting", "not sorted");
    private static final Set<String> PRIVATE = Set.of("private", "do not touch", "dont touch", "do not open", "keep out", "no bots", "no bot", "ignore", "hands off", "reserved");

    public static final SortLabel UNKNOWN = new SortLabel(Kind.UNKNOWN, List.of());

    /** Null for a blank sign. */
    public static @Nullable SortLabel parse(List<String> lines) {
        var parts = new ArrayList<String>();
        boolean list = false;
        for (var line : lines) {
            var split = line.split("[,/+&|;]| and ");
            list |= split.length > 1;
            for (var s : split) {
                var n = norm(s);
                if (!n.isEmpty()) parts.add(n);
            }
        }
        if (parts.isEmpty()) return null;
        var whole = String.join(" ", parts);
        if (PRIVATE.contains(whole)) return new SortLabel(Kind.PRIVATE, List.of());
        for (var p : parts) if (PRIVATE.contains(p)) return new SortLabel(Kind.PRIVATE, List.of());
        if (INPUT.contains(whole)) return new SortLabel(Kind.INPUT, List.of());
        if (REST.contains(whole)) return new SortLabel(Kind.REST, List.of());
        var wants = new ArrayList<Want>();
        for (int i = 0; i < parts.size(); ) {
            Want found = null;
            int to = list ? i + 1 : parts.size();
            for (; to > i && found == null; to--) found = want(String.join(" ", parts.subList(i, to)));
            if (found == null) i++;
            else { wants.add(found); i = to + 1; }
        }
        if (!wants.isEmpty()) return new SortLabel(Kind.ITEMS, List.copyOf(wants));
        for (var p : parts) {
            if (INPUT.contains(p) && p.length() > 3) return new SortLabel(Kind.INPUT, List.of());
            if (REST.contains(p)) return new SortLabel(Kind.REST, List.of());
        }
        return UNKNOWN;
    }

    public static @Nullable SortLabel parse(String text) {
        return parse(List.of(text));
    }

    public static SortLabel of(String item) {
        return new SortLabel(Kind.ITEMS, List.of(new Want(words(item), Set.of(item))));
    }

    static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replace("minecraft:", "").replace("'", "").replaceAll("[^a-z0-9]+", " ").strip();
    }

    private static @Nullable Want want(String words) {
        switch (words) {
            case "empty shulkers", "empty shulker", "empty shulker boxes", "empty boxes", "empties" -> { return new Want("empty shulkers", Set.of(ItemGroups.EMPTY_SHULKER)); }
            case "full shulkers", "filled shulkers", "full shulker", "full shulker boxes", "kits", "kit" -> { return new Want("full shulkers", Set.of(ItemGroups.FULL_SHULKER)); }
            default -> { }
        }
        // "redstone", "glass" and "terracotta" are items too, but on a chest they mean the whole group
        var group = ItemGroups.find(words);
        if (group != null) return new Want(group, ItemGroups.items(group));
        var item = ItemGroups.item(words);
        if (item != null) return new Want(words(item), Set.of(item));
        var some = ItemGroups.withWords(words);
        return some.isEmpty() ? null : new Want(words, some);
    }

    private static String words(String item) { return item.replace('_', ' '); }

    /** How closely this label names one of these: 1 = exactly, more = a wider group, 0 = not at all. The first name found counts. */
    public int fit(Collection<String> names) {
        if (kind != Kind.ITEMS) return 0;
        for (var n : names) {
            int best = 0;
            for (var w : wants) if (w.items.contains(n) && (best == 0 || w.items.size() < best)) best = w.items.size();
            if (best > 0) return best;
        }
        return 0;
    }

    public String text() {
        return switch (kind) {
            case ITEMS -> String.join(", ", wants.stream().map(Want::name).distinct().toList());
            case REST -> "everything else";
            case INPUT -> "to be sorted";
            case PRIVATE -> "left alone";
            case UNKNOWN -> "?";
        };
    }
}
