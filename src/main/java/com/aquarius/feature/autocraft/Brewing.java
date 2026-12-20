package com.aquarius.feature.autocraft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Brewing {
    private Brewing() {}

    public static final List<String> POTIONS = List.of("water", "mundane", "thick", "awkward", "night_vision", "long_night_vision",
        "invisibility", "long_invisibility", "leaping", "long_leaping", "strong_leaping", "fire_resistance", "long_fire_resistance",
        "swiftness", "long_swiftness", "strong_swiftness", "slowness", "long_slowness", "strong_slowness", "turtle_master",
        "long_turtle_master", "strong_turtle_master", "water_breathing", "long_water_breathing", "healing", "strong_healing",
        "harming", "strong_harming", "poison", "long_poison", "strong_poison", "regeneration", "long_regeneration",
        "strong_regeneration", "strength", "long_strength", "strong_strength", "weakness", "long_weakness", "luck",
        "slow_falling", "long_slow_falling", "wind_charged", "weaving", "oozing", "infested");

    public static final List<String> FORMS = List.of("potion", "splash", "lingering");

    public static final Map<String, String> ALIAS = Map.ofEntries(
        Map.entry("speed", "swiftness"), Map.entry("jump", "leaping"), Map.entry("jump_boost", "leaping"),
        Map.entry("fire_res", "fire_resistance"), Map.entry("fireres", "fire_resistance"), Map.entry("nv", "night_vision"),
        Map.entry("invis", "invisibility"), Map.entry("instant_health", "healing"), Map.entry("heal", "healing"),
        Map.entry("instant_damage", "harming"), Map.entry("damage", "harming"), Map.entry("regen", "regeneration"),
        Map.entry("slow_fall", "slow_falling"), Map.entry("turtle", "turtle_master"), Map.entry("water_breath", "water_breathing"));

    public record Mix(String from, String ingredient, String to) {}

    public static final List<Mix> MIXES = new ArrayList<>();

    private static void mix(String a, String i, String b) { MIXES.add(new Mix(a, i, b)); }

    private static void start(String i, String b) { mix("water", i, "mundane"); mix("awkward", i, b); }

    static {
        mix("water", "nether_wart", "awkward");
        mix("water", "glowstone_dust", "thick");
        mix("water", "redstone", "mundane");
        start("golden_carrot", "night_vision");
        mix("night_vision", "redstone", "long_night_vision");
        mix("night_vision", "fermented_spider_eye", "invisibility");
        mix("long_night_vision", "fermented_spider_eye", "long_invisibility");
        mix("invisibility", "redstone", "long_invisibility");
        start("magma_cream", "fire_resistance");
        mix("fire_resistance", "redstone", "long_fire_resistance");
        start("rabbit_foot", "leaping");
        mix("leaping", "redstone", "long_leaping");
        mix("leaping", "glowstone_dust", "strong_leaping");
        mix("leaping", "fermented_spider_eye", "slowness");
        mix("long_leaping", "fermented_spider_eye", "long_slowness");
        mix("slowness", "redstone", "long_slowness");
        mix("slowness", "glowstone_dust", "strong_slowness");
        mix("awkward", "turtle_helmet", "turtle_master");
        mix("turtle_master", "redstone", "long_turtle_master");
        mix("turtle_master", "glowstone_dust", "strong_turtle_master");
        mix("swiftness", "fermented_spider_eye", "slowness");
        mix("long_swiftness", "fermented_spider_eye", "long_slowness");
        start("sugar", "swiftness");
        mix("swiftness", "redstone", "long_swiftness");
        mix("swiftness", "glowstone_dust", "strong_swiftness");
        start("pufferfish", "water_breathing");
        mix("water_breathing", "redstone", "long_water_breathing");
        start("glistering_melon_slice", "healing");
        mix("healing", "glowstone_dust", "strong_healing");
        mix("healing", "fermented_spider_eye", "harming");
        mix("strong_healing", "fermented_spider_eye", "strong_harming");
        mix("harming", "glowstone_dust", "strong_harming");
        mix("poison", "fermented_spider_eye", "harming");
        mix("long_poison", "fermented_spider_eye", "harming");
        mix("strong_poison", "fermented_spider_eye", "strong_harming");
        start("spider_eye", "poison");
        mix("poison", "redstone", "long_poison");
        mix("poison", "glowstone_dust", "strong_poison");
        start("ghast_tear", "regeneration");
        mix("regeneration", "redstone", "long_regeneration");
        mix("regeneration", "glowstone_dust", "strong_regeneration");
        start("blaze_powder", "strength");
        mix("strength", "redstone", "long_strength");
        mix("strength", "glowstone_dust", "strong_strength");
        mix("water", "fermented_spider_eye", "weakness");
        mix("weakness", "redstone", "long_weakness");
        start("phantom_membrane", "slow_falling");
        mix("slow_falling", "redstone", "long_slow_falling");
        start("breeze_rod", "wind_charged");
        start("slime_block", "oozing");
        start("stone", "infested");
        start("cobweb", "weaving");
    }

    public static int id(String name) { return POTIONS.indexOf(name); }

    public static String name(int id) { return id >= 0 && id < POTIONS.size() ? POTIONS.get(id) : "?"; }

    public static String normalize(String s) {
        String n = s.toLowerCase().replace("minecraft:", "").replace(' ', '_');
        if (n.startsWith("potion_of_")) n = n.substring(10);
        if (n.startsWith("long_") && ALIAS.containsKey(n.substring(5))) return "long_" + ALIAS.get(n.substring(5));
        if (n.startsWith("strong_") && ALIAS.containsKey(n.substring(7))) return "strong_" + ALIAS.get(n.substring(7));
        return ALIAS.getOrDefault(n, n);
    }

    public static boolean brewable(String potion) { return !paths(potion).isEmpty(); }

    public static String itemFor(String form) {
        return switch (form) { case "splash" -> "splash_potion"; case "lingering" -> "lingering_potion"; default -> "potion"; };
    }

    public static String formOf(String item) {
        return switch (item) { case "splash_potion" -> "splash"; case "lingering_potion" -> "lingering"; case "potion" -> "potion"; default -> null; };
    }

    /** Every ingredient sequence from water to {@code potion}, shortest first. */
    public static List<List<String>> paths(String potion) {
        List<List<String>> out = new ArrayList<>();
        if (potion.equals("water")) { out.add(List.of()); return out; }
        walk("water", potion, new ArrayList<>(), new LinkedHashSet<>(List.of("water")), out);
        out.sort((a, b) -> Integer.compare(a.size(), b.size()));
        return out;
    }

    private static void walk(String cur, String goal, List<String> ing, Set<String> seen, List<List<String>> out) {
        if (ing.size() > 5) return;
        for (Mix m : MIXES) {
            if (!m.from().equals(cur) || seen.contains(m.to())) continue;
            ing.add(m.ingredient());
            if (m.to().equals(goal)) out.add(List.copyOf(ing));
            else if (!m.to().equals("mundane") && !m.to().equals("thick")) { seen.add(m.to()); walk(m.to(), goal, ing, seen, out); seen.remove(m.to()); }
            ing.remove(ing.size() - 1);
        }
    }

    /** Stage names ("form/potion") a bottle passes through for the given ingredient path and final form. */
    public static List<String> stages(List<String> path, String form) {
        List<String> st = new ArrayList<>();
        String cur = "water";
        st.add("potion/" + cur);
        for (String i : path) {
            for (Mix m : MIXES) if (m.from().equals(cur) && m.ingredient().equals(i)) { cur = m.to(); break; }
            st.add("potion/" + cur);
        }
        if (!form.equals("potion")) st.add("splash/" + cur);
        if (form.equals("lingering")) st.add("lingering/" + cur);
        return st;
    }

    public static List<String> ingredients(List<String> path, String form) {
        List<String> l = new ArrayList<>(path);
        if (!form.equals("potion")) l.add("gunpowder");
        if (form.equals("lingering")) l.add("dragon_breath");
        return l;
    }

    public static Map<String, String> brewableList() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String p : POTIONS) {
            List<List<String>> ps = paths(p);
            if (!ps.isEmpty() && !p.equals("water")) m.put(p, String.join(" > ", ps.get(0)));
        }
        return m;
    }
}
