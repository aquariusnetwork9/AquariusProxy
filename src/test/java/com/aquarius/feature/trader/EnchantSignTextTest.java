package com.aquarius.feature.trader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EnchantSignTextTest {
    private static EnchantSignText.Match parse(String s) { return EnchantSignText.parse(Arrays.asList(s.split("\\|", -1))); }

    // '/' = sign line break
    @ParameterizedTest
    @CsvSource({
        "Aqua Affinity, aqua_affinity, 1", "Depth/Strider/III, depth_strider, 3", "Mending, mending, 1",
        "Blast Prot 4, blast_protection, 4", "Unbreaking 3, unbreaking, 3", "Feather/Falling 4, feather_falling, 4",
        "Efficiency 5, efficiency, 5", "Fire Aspect, fire_aspect, 2", "Fortune 3, fortune, 3", "Frost Walker, frost_walker, 2",
        "Sweeping Edge, sweeping_edge, 3", "Knockback 2, knockback, 2", "Protection 4, protection, 4", "Sharpness V, sharpness, 5",
        "Respiration III, respiration, 3", "Looting III, looting, 3",
        "FIre Aspect, fire_aspect, 2", "/Feather Falling//, feather_falling, 4", "Depth Strider, depth_strider, 3", "Efficiency V, efficiency, 5",
        "Sharpness IV, sharpness, 4", "eff5, efficiency, 5", "Prot 4, protection, 4", "PROT IV BOOKS, protection, 4",
        "Fire Prot, fire_protection, 4", "Proj Prot 3, projectile_protection, 3", "Bane of Arthropods, bane_of_arthropods, 5",
        "Luck of the Sea III, luck_of_the_sea, 3", "Curse of Vanishing, vanishing_curse, 1", "Mending 5, mending, 1",
        "§dSilk/§dTouch, silk_touch, 1", "Feather 4, feather_falling, 4",
    })
    void reads(String text, String name, int level) {
        var m = parse(text.replace('/', '|'));
        assertNotNull(m, text);
        assertEquals(name, m.enchantment().name());
        assertEquals(level, m.level());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "Loot", "Feather", "Fire 4", "Curse", "Emeralds", "Books", "IMPULSE|DO NOT TOUCH", "rtp||Pearl_Monkey|", "I helped|....a little...lol||-shallowplague",
        "jetsada05|I help Shallow|move the villager|5/27/25", "pennx |--->||", "Built to help|shallowplague|Melon Men|Elders Guild", "||GetDiddyOn5|", "4", "V",
        "Mending|Unbreaking 3", "FlowboJoe slid by|MMOT!!!|.gg/melonmen|10-12-2026",
    })
    void ignores(String text) {
        assertNull(parse(text), text);
    }

    @Test
    void knowsWhetherTheLevelWasWritten() {
        assertFalse(parse("Sharpness").levelWritten());
        assertTrue(parse("Sharpness 5").levelWritten());
        assertNull(EnchantSignText.parse(List.of("", "", "", "")));
    }
}
