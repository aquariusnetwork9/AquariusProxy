package com.aquarius.feature.sorter;

import com.aquarius.feature.sorter.SortLabel.Kind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class SortLabelTest {
    private static SortLabel sign(String... lines) { return SortLabel.parse(List.of(lines)); }

    private static String text(String... lines) { return sign(lines).text(); }

    @Test
    public void itemsAsPeopleWriteThem() {
        assertEquals("oak log", text("Oak", "Logs"));
        assertEquals("oak log", text("", "minecraft:oak_log", "", ""));
        assertEquals("cobblestone", text("COBBLE"));
        assertEquals("potato, carrot", text("Potatoes", "Carrots"));
        assertEquals("dirt, cobblestone, gunpowder", text("dirt, cobblestone", "+ gunpowder"));
        assertEquals("ender pearl", text("~ Pearls ~"));
        assertEquals("diamond", text("Diamonds"));
    }

    @Test
    public void groupsAndWords() {
        assertEquals("ores", text("Ores &", "Ingots").split(",")[0]);
        assertEquals("mob drops", text("Mob", "Drops"));
        assertEquals("food", text("-- FOOD --"));
        assertEquals("shulkers", text("Shulker Boxes"));
        assertTrue(sign("Spruce").fit(List.of("spruce_planks")) > 1);
        assertEquals(0, sign("Spruce").fit(List.of("oak_planks")));
        assertTrue(sign("ores").fit(List.of("iron_ingot")) > 0);
        assertTrue(sign("ores").fit(List.of("deepslate_diamond_ore")) > 0);
        assertTrue(sign("stone").fit(List.of("cobblestone")) > 0);
        assertEquals(0, sign("stone").fit(List.of("glowstone")));
        assertEquals(0, sign("stone").fit(List.of("stone_pickaxe")));
        assertTrue(sign("wood").fit(List.of("dark_oak_door")) > 0);
        assertEquals(0, sign("dirt").fit(List.of("sand")));
        assertEquals(0, sign("wood").fit(List.of("iron_door")));
        assertTrue(sign("food").fit(List.of("cooked_beef")) > 0);
        assertTrue(sign("blocks").fit(List.of("dirt")) > sign("dirt").fit(List.of("dirt")));
    }

    @Test
    public void everyGroupHoldsSomething() {
        for (var g : ItemGroups.names()) assertFalse(ItemGroups.items(g).isEmpty(), g);
    }

    @Test
    public void specialChests() {
        assertEquals(Kind.REST, sign("Everything", "else").kind());
        assertEquals(Kind.REST, sign("Misc").kind());
        assertEquals(Kind.INPUT, sign("Drop-off").kind());
        assertEquals(Kind.INPUT, sign("SORT ME").kind());
        assertEquals(Kind.INPUT, sign("to be", "sorted").kind());
        assertEquals("ores", text("Ores &", "Ingots"));
        assertEquals(Kind.INPUT, sign("Unsorted", "loot").kind());
        assertEquals(Kind.PRIVATE, sign("Diamonds", "don't touch").kind());
        assertEquals(Kind.UNKNOWN, sign("Bob's", "place").kind());
        assertNull(sign("", " ", "", ""));
    }

    @Test
    public void shulkersByWhatIsInThem() {
        assertEquals(1, sign("Empty shulkers").fit(List.of(ItemGroups.EMPTY_SHULKER, "red_shulker_box")));
        assertEquals(0, sign("Empty shulkers").fit(List.of(ItemGroups.FULL_SHULKER, "red_shulker_box")));
        assertTrue(sign("Shulkers").fit(List.of(ItemGroups.FULL_SHULKER, "red_shulker_box")) > 0);
    }
}
