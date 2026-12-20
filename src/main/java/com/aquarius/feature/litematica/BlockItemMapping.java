package com.aquarius.feature.litematica;

import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * Maps a schematic block name to the {@link ItemData} the builder must hold to place it. Mostly the item shares the
 * block's name; wall-mounted variants, crops and a few others use a differently named item. Blocks with no placeable
 * item (fluids, fire, portals, technical blocks) map to {@code null} so the builder skips them.
 */
public final class BlockItemMapping {
    private BlockItemMapping() {}

    private static final Set<String> UNPLACEABLE = Set.of(
        "air", "cave_air", "void_air",
        "water", "lava", "bubble_column",
        "fire", "soul_fire",
        "nether_portal", "end_portal", "end_gateway",
        "moving_piston", "piston_head",
        "frosted_ice", "barrier", "light", "structure_void");

    /** Blocks whose item has another name. */
    private static final Map<String, String> ITEM_OF = Map.ofEntries(
        Map.entry("redstone_wire", "redstone"),
        Map.entry("tripwire", "string"),
        Map.entry("cocoa", "cocoa_beans"),
        Map.entry("sweet_berry_bush", "sweet_berries"),
        Map.entry("carrots", "carrot"),
        Map.entry("potatoes", "potato"),
        Map.entry("beetroots", "beetroot_seeds"),
        Map.entry("wheat", "wheat_seeds"),
        Map.entry("melon_stem", "melon_seeds"),
        Map.entry("pumpkin_stem", "pumpkin_seeds"),
        Map.entry("kelp_plant", "kelp"),
        Map.entry("cave_vines", "glow_berries"),
        Map.entry("cave_vines_plant", "glow_berries"),
        Map.entry("bamboo_sapling", "bamboo"),
        Map.entry("twisting_vines_plant", "twisting_vines"),
        Map.entry("weeping_vines_plant", "weeping_vines"),
        Map.entry("tall_seagrass", "seagrass"),
        Map.entry("pitcher_crop", "pitcher_pod"),
        Map.entry("torchflower_crop", "torchflower_seeds"),
        Map.entry("powder_snow", "powder_snow_bucket"));

    private static final Map<String, String> RENAMED = Map.of("iron_chain", "chain");

    public static String canonical(String name) {
        String n = strip(name);
        return RENAMED.getOrDefault(n, n);
    }

    /** Strip a {@code minecraft:} (or any) namespace prefix from a resource id. */
    public static String strip(String name) {
        int i = name.indexOf(':');
        return i < 0 ? name : name.substring(i + 1);
    }

    /** The item to place for {@code blockName}, or {@code null} if the block is not placeable. */
    public static @Nullable ItemData itemFor(String blockName) {
        String n = canonical(blockName);
        if (UNPLACEABLE.contains(n) || n.startsWith("potted_") || n.endsWith("_candle_cake") || n.startsWith("attached_")) return null;
        String item = ITEM_OF.get(n);
        if (item == null) {
            // wall variants share the floor item: oak_wall_sign -> oak_sign, wall_torch -> torch, skeleton_wall_skull ...
            if (n.contains("_wall_")) item = n.replace("_wall_", "_");
            else if (n.startsWith("wall_")) item = n.substring(5);
            else item = n;
        }
        ItemData d = ItemRegistry.REGISTRY.get(item);
        return d != null ? d : ItemRegistry.REGISTRY.get(n);
    }
}
