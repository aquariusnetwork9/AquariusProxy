package com.aquarius.module.impl;

import com.aquarius.feature.sorter.ItemGroups;
import com.aquarius.feature.sorter.SortLabel;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SorterTest {
    private static final Map<Integer, String> NAMES = Map.of(1, "dirt", 2, "sand");

    private static List<String> names(String item, int... inside) {
        return Sorter.names(item, java.util.Arrays.stream(inside).mapToObj(i -> new ItemStack(i, 1)).toList(), s -> NAMES.get(s.getId()));
    }

    @Test
    public void shulkersGoByWhatIsInThem() {
        assertEquals(List.of("dirt"), names("dirt"));
        assertEquals(List.of(ItemGroups.EMPTY_SHULKER, "red_shulker_box"), names("red_shulker_box"));
        assertEquals(List.of(ItemGroups.FULL_SHULKER, "red_shulker_box", "dirt"), names("red_shulker_box", 1, 1));
        assertEquals(List.of(ItemGroups.FULL_SHULKER, "red_shulker_box"), names("red_shulker_box", 1, 2));

        var full = names("red_shulker_box", 1);
        assertTrue(SortLabel.parse("full shulkers").fit(full) > 0);
        assertTrue(SortLabel.parse("shulkers").fit(full) > 0);
        assertTrue(SortLabel.parse("dirt").fit(full) > 0);
        assertEquals(0, SortLabel.parse("empty shulkers").fit(full));
        assertEquals(0, SortLabel.parse("sand").fit(full));
        assertEquals(0, SortLabel.parse("dirt").fit(names("red_shulker_box", 1, 2)));
    }

    @Test
    public void chestRulesByPosition() {
        assertEquals(new com.aquarius.mc.block.BlockPos(-3, 64, 12), Sorter.pos("-3 64 12"));
        assertNull(Sorter.pos("here"));
        assertNull(Sorter.pos("1 2 x"));
    }
}
