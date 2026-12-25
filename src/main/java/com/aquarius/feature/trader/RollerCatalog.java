package com.aquarius.feature.trader;

import com.aquarius.mc.enchantment.EnchantmentData;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@NullMarked
public final class RollerCatalog {
    private RollerCatalog() {}

    public static final String LECTERN = "lectern";

    private static final Set<String> NEVER_SOLD = Set.of("soul_speed", "swift_sneak", "wind_burst");
    private static final Set<String> DOUBLE_PRICE = Set.of("mending", "frost_walker", "binding_curse", "vanishing_curse");

    public record Job(String profession, List<String> trades) {}

    private static final Map<String, Job> JOBS = new LinkedHashMap<>();
    static {
        JOBS.put(LECTERN, new Job("LIBRARIAN", List.of("paper", "enchanted_book", "bookshelf")));
        JOBS.put("composter", new Job("FARMER", List.of("wheat", "potato", "carrot", "beetroot", "bread")));
        JOBS.put("barrel", new Job("FISHERMAN", List.of("string", "coal", "cooked_cod", "cod_bucket")));
        JOBS.put("loom", new Job("SHEPHERD", List.of("white_wool", "brown_wool", "black_wool", "gray_wool", "shears")));
        JOBS.put("fletching_table", new Job("FLETCHER", List.of("stick", "arrow", "flint")));
        JOBS.put("cartography_table", new Job("CARTOGRAPHER", List.of("paper", "map")));
        JOBS.put("brewing_stand", new Job("CLERIC", List.of("rotten_flesh", "redstone")));
        JOBS.put("blast_furnace", new Job("ARMORER", List.of("coal", "iron_leggings", "iron_boots", "iron_helmet", "iron_chestplate")));
        JOBS.put("grindstone", new Job("WEAPONSMITH", List.of("coal", "iron_axe", "iron_sword")));
        JOBS.put("smithing_table", new Job("TOOLSMITH", List.of("coal", "stone_axe", "stone_shovel", "stone_pickaxe", "stone_hoe")));
        JOBS.put("smoker", new Job("BUTCHER", List.of("chicken", "porkchop", "rabbit", "rabbit_stew")));
        JOBS.put("cauldron", new Job("LEATHERWORKER", List.of("leather", "leather_leggings", "leather_chestplate")));
        JOBS.put("stonecutter", new Job("MASON", List.of("clay_ball", "brick")));
    }

    public static Map<String, Job> jobs() { return JOBS; }
    public static @Nullable Job job(String workstation) { return JOBS.get(workstation); }

    public static List<EnchantmentData> books() {
        List<EnchantmentData> out = new ArrayList<>();
        for (var e : EnchantmentRegistry.REGISTRY.getLoadedRegistry().getIdMap().values()) if (!NEVER_SOLD.contains(e.name())) out.add(e);
        out.sort(Comparator.comparing(EnchantmentData::name));
        return out;
    }

    public static @Nullable EnchantmentData book(String name) {
        return NEVER_SOLD.contains(name) ? null : EnchantmentRegistry.REGISTRY.get(name);
    }

    public static boolean isCurse(String enchantment) { return enchantment.endsWith("_curse"); }

    public static int minPrice(String enchantment, int level) {
        return Math.min(64, (2 + 3 * level) * (DOUBLE_PRICE.contains(enchantment) ? 2 : 1));
    }

    public static int maxPrice(String enchantment, int level) {
        return Math.min(64, (6 + 13 * level) * (DOUBLE_PRICE.contains(enchantment) ? 2 : 1));
    }

    public static double bookOdds(EnchantmentData e, int minLevel, int maxPrice) {
        double levels = 0;
        int factor = DOUBLE_PRICE.contains(e.name()) ? 2 : 1;
        for (int l = Math.max(1, minLevel); l <= e.maxLevel(); l++) {
            int steps = 5 + 10 * l, fit = 0;
            for (int r = 0; r < steps; r++) if (Math.min(64, (2 + r + 3 * l) * factor) <= maxPrice) fit++;
            levels += (double) fit / steps;
        }
        return 2.0 / 3 / books().size() * levels / e.maxLevel();
    }

    public static double itemOdds(String workstation, String item) {
        Job job = JOBS.get(workstation);
        return job == null || !job.trades.contains(item) ? 0 : Math.min(1, 2.0 / job.trades.size());
    }
}
