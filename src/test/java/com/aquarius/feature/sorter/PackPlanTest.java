package com.aquarius.feature.sorter;

import com.aquarius.feature.sorter.PackPlan.Choice;
import com.aquarius.feature.sorter.PackPlan.Loose;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class PackPlanTest {
    private static List<Choice> plan(int min, int leave, Map<String, Integer> started, Loose... loose) {
        return PackPlan.choices(List.of(loose), started, min, leave, Set.of("skipped"));
    }

    @Test
    public void onlyFullShulkersByDefault() {
        assertEquals(List.of(), plan(27, 0, Map.of(), new Loose("dirt", 64, 1727), new Loose("skipped", 64, 9999)));
        assertEquals(List.of(new Choice("dirt", 64, 0, 1728)), plan(27, 0, Map.of(), new Loose("dirt", 64, 1728)));
        assertEquals(List.of(new Choice("egg", 16, 0, 432)), plan(27, 0, Map.of(), new Loose("egg", 16, 1000)));
    }

    @Test
    public void unfinishedShulkersAreFilledUp() {
        assertEquals(List.of(new Choice("dirt", 64, 1600, 128)), plan(27, 0, Map.of("dirt", 1600), new Loose("dirt", 64, 500)));
        assertEquals(List.of(), plan(27, 0, Map.of("dirt", 1600), new Loose("dirt", 64, 100)));
        assertEquals(List.of(), plan(5, 0, Map.of("dirt", 1600), new Loose("dirt", 64, 63)));
    }

    @Test
    public void fewerStacksAndSomeLeftLoose() {
        assertEquals(List.of(new Choice("sand", 64, 0, 640), new Choice("dirt", 64, 0, 320)),
            plan(5, 0, Map.of(), new Loose("dirt", 64, 320), new Loose("sand", 64, 640), new Loose("clay", 64, 300)));
        assertEquals(List.of(), plan(27, 2, Map.of(), new Loose("dirt", 64, 28 * 64)));
        assertEquals(1728, plan(27, 2, Map.of(), new Loose("dirt", 64, 29 * 64)).getFirst().need());
    }
}
