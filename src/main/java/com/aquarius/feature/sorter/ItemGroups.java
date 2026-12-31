package com.aquarius.feature.sorter;

import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.mc.item.ItemTags;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** What people write on chests: "ores", "food", "mob drops". */
public final class ItemGroups {
    private ItemGroups() {}

    /** Not items: a chest can be for shulkers with or without something in them. */
    public static final String FULL_SHULKER = "full_shulker", EMPTY_SHULKER = "empty_shulker";

    private static final Map<String, Predicate<ItemData>> RULES = new LinkedHashMap<>();
    private static final Map<String, String> ALIASES = new LinkedHashMap<>();
    private static final Map<String, Set<String>> ITEMS = new LinkedHashMap<>();

    static {
        group("ores", re("(raw_)?(iron|gold|copper)(_ingot|_nugget)?|raw_.*|.*_ore|.*_ingot|.*_nugget|ancient_debris|netherite_scrap|diamond|emerald|lapis_lazuli|redstone|coal|quartz|amethyst_shard|(raw_)?(iron|gold|copper|diamond|emerald|lapis|redstone|coal|netherite)_block"),
            "minerals", "ingots", "metals", "valuables", "ores and ingots");
        group("wood", tag(ItemTags.LOGS).or(tag(ItemTags.PLANKS)).or(re("stick|.*_(boat|raft|sign|fence|fence_gate)|(?!iron|copper|stone|heavy|light|polished|exposed|weathered|oxidized|waxed).*_(door|trapdoor|button|pressure_plate)|(oak|spruce|birch|jungle|acacia|dark_oak|pale_oak|mangrove|cherry|bamboo|crimson|warped)_(stairs|slab)|bamboo_mosaic.*")), "wooden");
        group("logs", tag(ItemTags.LOGS), "log");
        group("planks", tag(ItemTags.PLANKS), "plank");
        group("stone", re("(?!.*(redstone|glowstone|sandstone|grindstone|lodestone|cutter|sword|pickaxe|axe|shovel|hoe)).*(stone|deepslate|andesite|diorite|granite|tuff|basalt|calcite|dripstone)(_(bricks?|tiles?|slab|stairs|wall))?|cobbled_deepslate.*|flint"), "stones", "rock", "rocks");
        group("dirt", re("dirt|coarse_dirt|rooted_dirt|grass_block|podzol|mycelium|mud"));
        group("earth", re("dirt|coarse_dirt|rooted_dirt|grass_block|podzol|mycelium|mud|packed_mud|sand|red_sand|gravel|clay|clay_ball|snowball|snow_block"), "soil");
        group("nether", re("netherrack|soul_(sand|soil)|magma_(block|cream)|glowstone(_dust)?|nether_wart|nether_brick.*|.*blackstone.*|basalt|smooth_basalt|crimson_.*|warped_.*|shroomlight|blaze_.*|ghast_tear|crying_obsidian|quartz"));
        group("end", re("end_stone.*|purpur_.*|chorus_.*|popped_chorus_fruit|end_rod|dragon_.*|shulker_shell|ender_.*"));
        group("food", i -> i.components().get(DataComponentTypes.FOOD) != null, "foods", "eat");
        group("farming", re("wheat|.*_seeds|carrot|potato|beetroot|melon|melon_slice|pumpkin|carved_pumpkin|sugar_cane|cactus|bamboo|kelp|dried_kelp(_block)?|cocoa_beans|nether_wart|bone_meal|hay_block|sweet_berries|glow_berries|.*_sapling|sugar|composter"), "farm", "crops", "crop", "harvest");
        group("mob drops", re("rotten_flesh|bone|string|gunpowder|spider_eye|ender_pearl|blaze_rod|breeze_rod|slime_ball|ghast_tear|leather|feather|phantom_membrane|magma_cream|ink_sac|glow_ink_sac|rabbit_(hide|foot)|prismarine_(shard|crystals)|nautilus_shell|.*_head|.*_skull|arrow|egg|shulker_shell|nether_star"), "mob loot", "drops", "mobs");
        group("redstone", re("redstone.*|repeater|comparator|.*piston|observer|hopper|dropper|dispenser|lever|tripwire_hook|target|daylight_detector|.*_pressure_plate|.*_button|note_block|slime_block|honey_block|lightning_rod|sculk_sensor|calibrated_sculk_sensor|crafter|tnt|.*rail"), "redstone stuff", "circuits");
        group("tools", re(".*_(pickaxe|axe|shovel|hoe)|shears|flint_and_steel|fishing_rod|.*bucket|compass|recovery_compass|clock|spyglass|brush|lead|name_tag|saddle"), "tool");
        group("weapons", re(".*_sword|bow|crossbow|trident|mace|shield|.*arrow|wind_charge"), "weapon", "swords");
        group("armor", re(".*_(helmet|chestplate|leggings|boots)|elytra|.*_horse_armor|wolf_armor"), "armour", "gear");
        group("potions", re(".*potion|glass_bottle|dragon_breath|fermented_spider_eye|brewing_stand|glistering_melon_slice"), "potion", "brewing");
        group("books", re("book|enchanted_book|writable_book|written_book|bookshelf|chiseled_bookshelf|lectern|paper"), "book");
        group("dyes", re(".*_dye"), "dye", "colors", "colours");
        group("wool", re(".*_(wool|carpet)"), "carpets");
        group("glass", re("(.*_)?glass(_pane)?"));
        group("concrete", re(".*_concrete(_powder)?"));
        group("terracotta", re("(.*_)?terracotta"), "clay blocks");
        group("plants", tag(ItemTags.SMALL_FLOWERS).or(tag(ItemTags.LEAVES)).or(tag(ItemTags.SAPLINGS)).or(re("sunflower|lilac|rose_bush|peony|vine|lily_pad|.*moss.*|.*grass|fern|large_fern|.*mushroom|dead_bush|seagrass|sea_pickle|.*azalea|cactus|sugar_cane|.*petals|spore_blossom|.*_roots|.*_fungus")), "flowers", "nature", "leaves and flowers");
        group("shulkers", tag(ItemTags.SHULKER_BOXES), "shulker", "shulker boxes", "boxes", "shulks");
        group("fireworks", re("firework_.*"), "rockets", "rocket", "firework");
        group("music", re("music_disc_.*|disc_fragment.*|jukebox|note_block|goat_horn"), "discs", "music discs");
        group("maps", re("map|filled_map"), "map art", "mapart");
        group("banners", tag(ItemTags.BANNERS).or(re(".*banner_pattern")), "banner");
        group("templates", re(".*_smithing_template"), "trims", "armor trims", "smithing templates");
        group("light", re(".*torch|.*lantern|glowstone|sea_lantern|shroomlight|end_rod|.*candle|.*campfire|redstone_lamp|.*froglight"), "lights", "lighting");
        group("blocks", i -> BlockRegistry.REGISTRY.get(i.name()) != null && !i.itemTags().contains(ItemTags.SHULKER_BOXES), "building", "building blocks", "block");
    }

    private static Predicate<ItemData> re(String pattern) {
        var p = Pattern.compile(pattern);
        return i -> p.matcher(i.name()).matches();
    }

    private static Predicate<ItemData> tag(ItemTags tag) {
        return i -> i.itemTags().contains(tag);
    }

    private static void group(String name, Predicate<ItemData> rule, String... aliases) {
        RULES.put(name, rule);
        ALIASES.put(name, name);
        for (var a : aliases) ALIASES.put(a, name);
    }

    public static Set<String> names() { return RULES.keySet(); }

    static @Nullable String find(String words) {
        var n = ALIASES.get(words);
        return n != null ? n : ALIASES.get(single(words));
    }

    static synchronized Set<String> items(String group) {
        return ITEMS.computeIfAbsent(group, g -> matching(RULES.get(g)));
    }

    static Set<String> matching(Predicate<ItemData> rule) {
        var out = new TreeSet<String>();
        for (int id = 1; id < ItemRegistry.REGISTRY.size(); id++) {
            var i = ItemRegistry.REGISTRY.get(id);
            if (i != null && rule.test(i)) out.add(i.name());
        }
        return out;
    }

    /** One item by its name, also in the plural: "oak logs". */
    static @Nullable String item(String words) {
        for (var w : new LinkedHashSet<>(java.util.List.of(words, single(words)))) {
            var id = switch (w) {
                case "cobble" -> "cobblestone";
                case "lapis" -> "lapis_lazuli";
                case "gapple", "golden apple" -> "golden_apple";
                case "xp bottle", "exp bottle", "xp" -> "experience_bottle";
                case "totem" -> "totem_of_undying";
                case "ender pearl", "pearl", "epearl" -> "ender_pearl";
                case "echest" -> "ender_chest";
                default -> w.replace(' ', '_');
            };
            var i = ItemRegistry.REGISTRY.get(id);
            if (i != null && i != ItemRegistry.AIR) return i.name();
        }
        return null;
    }

    /** Every item with all these words in its name: "spruce", "iron". */
    static Set<String> withWords(String words) {
        var want = words.split(" ");
        for (var w : want) if (w.length() < 3) return Set.of();
        return matching(i -> {
            var have = new LinkedHashSet<String>();
            for (var w : i.name().split("_")) { have.add(w); have.add(single(w)); }
            for (var w : want) if (!have.contains(w) && !have.contains(single(w))) return false;
            return true;
        });
    }

    static String single(String w) {
        if (w.endsWith("ies") && w.length() > 4) return w.substring(0, w.length() - 3) + "y";
        if (w.endsWith("oes") || w.endsWith("ches") || w.endsWith("shes") || w.endsWith("xes")) return w.substring(0, w.length() - 2);
        return w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w;
    }
}
