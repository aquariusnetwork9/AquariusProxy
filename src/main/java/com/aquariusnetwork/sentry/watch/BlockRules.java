package com.aquariusnetwork.sentry.watch;

import java.util.Set;

/** Name-based rules for block changes. Names are registry names without the namespace. */
public final class BlockRules {
    private BlockRules() {}

    private static final Set<String> NATURAL = Set.of(
        "fire", "soul_fire", "water", "lava", "bubble_column", "moving_piston", "piston_head", "snow", "frosted_ice",
        "redstone_wire", "scaffolding", "vine", "cave_vines", "cave_vines_plant", "kelp", "kelp_plant", "seagrass",
        "tall_seagrass", "sugar_cane", "cactus", "bamboo", "bamboo_sapling", "wheat", "carrots", "potatoes", "beetroots",
        "nether_wart", "sweet_berry_bush", "cocoa", "chorus_plant", "chorus_flower", "twisting_vines",
        "twisting_vines_plant", "weeping_vines", "weeping_vines_plant", "pointed_dripstone", "small_amethyst_bud",
        "medium_amethyst_bud", "large_amethyst_bud", "amethyst_cluster", "turtle_egg", "sniffer_egg", "frogspawn",
        "farmland", "grass_block", "dirt", "mycelium", "big_dripleaf", "big_dripleaf_stem", "torchflower_crop",
        "pitcher_crop", "mangrove_propagule", "water_cauldron", "powder_snow_cauldron", "cauldron", "light",
        "nether_portal", "end_gateway", "sculk", "sculk_vein", "sculk_catalyst", "glow_lichen", "ice", "melon", "pumpkin",
        "tripwire", "short_grass", "tall_grass", "fern", "large_fern", "dead_bush", "budding_amethyst", "hanging_roots",
        "pale_hanging_moss", "creaking_heart", "resin_clump", "leaf_litter", "firefly_bush"
    );

    /** Blocks that fall: they vanish and reappear without anyone doing anything. */
    private static final Set<String> FALLING = Set.of(
        "sand", "red_sand", "gravel", "anvil", "chipped_anvil", "damaged_anvil", "dragon_egg",
        "suspicious_sand", "suspicious_gravel"
    );

    private static final Set<String> PLANTS = Set.of(
        "wheat", "carrots", "potatoes", "beetroots", "melon_stem", "pumpkin_stem", "nether_wart", "sweet_berry_bush",
        "cocoa", "bamboo_sapling", "torchflower_crop", "pitcher_crop", "sugar_cane", "cactus", "kelp", "sea_pickle",
        "crimson_fungus", "warped_fungus", "brown_mushroom", "red_mushroom", "chorus_flower", "mangrove_propagule"
    );

    /** State changes on these mean "something touched it"; with nobody in sight they become sensor events. */
    private static final Set<String> SENSOR_EXACT = Set.of(
        "tripwire", "tripwire_hook", "sculk_sensor", "calibrated_sculk_sensor", "sculk_shrieker", "lever", "target",
        "lectern", "bell", "jukebox", "cake", "respawn_anchor", "composter", "chiseled_bookshelf", "end_portal_frame"
    );

    /** Blocks that change on their own all the time (fluids, fire, crops, leaves...). */
    public static boolean noise(String n) {
        return NATURAL.contains(n) && !MAYBE_NATURAL.contains(n) || n.endsWith("_leaves") || n.startsWith("attached_")
            || n.equals("melon_stem") || n.equals("pumpkin_stem");
    }

    private static final Set<String> MAYBE_NATURAL = Set.of(
        "grass_block", "dirt", "mycelium", "farmland", "melon", "pumpkin", "ice", "glow_lichen", "cauldron");

    /**
     * Blocks that the world can create by itself (lava+water, grass spreading, concrete hardening, copper ageing,
     * melons growing) but that players also place and break. Without evidence, only breaks of these are kept,
     * and only inside zones.
     */
    public static boolean maybeNatural(String n) {
        return MAYBE_NATURAL.contains(n) || n.endsWith("_concrete")
            || n.contains("copper") && (n.startsWith("exposed_") || n.startsWith("weathered_") || n.startsWith("oxidized_"))
            || n.equals("cobblestone") || n.equals("stone") || n.equals("obsidian") || n.equals("basalt");
    }

    public static boolean falling(String n) {
        return FALLING.contains(n) || n.endsWith("_concrete_powder");
    }

    public static boolean plant(String n) {
        return PLANTS.contains(n) || n.endsWith("_sapling") || n.equals("azalea") || n.equals("flowering_azalea");
    }

    public static boolean fluid(String n) {
        return n.equals("water") || n.equals("lava");
    }

    /** Blocks whose state change is worth reporting as an interaction or sensor trigger. */
    public static boolean sensor(String n) {
        return SENSOR_EXACT.contains(n) || n.endsWith("_door") || n.endsWith("_trapdoor") || n.endsWith("_fence_gate")
            || n.endsWith("_pressure_plate") || n.endsWith("_button") || n.endsWith("_candle") || n.equals("candle")
            || n.endsWith("candle_cake") || n.endsWith("_bed") || n.equals("barrel") || n.equals("note_block")
            || n.equals("repeater") || n.equals("comparator") || n.equals("daylight_detector") || n.endsWith("campfire")
            || n.equals("beehive") || n.equals("bee_nest") || n.equals("crafter") || n.equals("vault");
    }

    /** Sensors that matter even with nobody around (things that need a body or a hand). */
    public static boolean presenceSensor(String n) {
        return n.equals("tripwire") || n.equals("tripwire_hook") || n.endsWith("_pressure_plate") || n.contains("sculk_sensor")
            || n.equals("sculk_shrieker") || n.endsWith("_door") || n.endsWith("_trapdoor") || n.endsWith("_fence_gate")
            || n.equals("lever") || n.endsWith("_button") || n.equals("barrel") || n.equals("lectern");
    }

    public static boolean containerBlockEvent(String n) {
        return n.equals("chest") || n.equals("trapped_chest") || n.equals("ender_chest") || n.endsWith("shulker_box");
    }

    public static boolean log(String n) {
        return n.endsWith("_log") || n.endsWith("_wood") || n.endsWith("_stem") || n.endsWith("_hyphae") || n.equals("bamboo_block");
    }
}
