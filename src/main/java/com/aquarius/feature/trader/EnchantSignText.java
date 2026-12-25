package com.aquarius.feature.trader;

import com.aquarius.mc.enchantment.EnchantmentData;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads an enchantment and level out of what a player wrote on a sign: "Mending", "Feather / Falling 4",
 * "Blast Prot 4", "FIre Aspect", "Sharpness V", "eff5".
 *
 * <p>A sign without a level means the enchantment's highest level. A sign word may be a shortened enchantment word
 * (3+ letters). A sign holding just one shortened or incomplete word ("Loot", "Feather") only counts with a level next
 * to it, so a chest labelled "Loot" is not taken for Looting.
 */
@NullMarked
public final class EnchantSignText {
    private EnchantSignText() {}

    /** @param levelWritten the sign itself names the level (else {@code level} is the enchantment's maximum) */
    public record Match(EnchantmentData enchantment, int level, boolean levelWritten) {
        public boolean isMaxLevel() { return level == enchantment.maxLevel(); }
    }

    private static final Pattern COLOR_CODE = Pattern.compile("(?i)[§&][0-9a-fk-orx]");
    private static final Pattern WORD = Pattern.compile("[a-z]+|\\d+");
    private static final Pattern ROMAN = Pattern.compile("i{1,3}|iv|v");
    private static final Pattern DIGITS = Pattern.compile("[1-9]|10");
    /** Words that say nothing about which enchantment it is. */
    private static final Set<String> NOISE = Set.of("book", "books", "enchanted", "enchant", "level", "lvl", "lv", "max", "of", "the");

    public static @Nullable Match parse(List<String> lines) {
        String text = COLOR_CODE.matcher(String.join(" ", lines)).replaceAll("").toLowerCase(Locale.ROOT);
        List<String> words = new ArrayList<>();
        var m = WORD.matcher(text);
        while (m.find()) if (!NOISE.contains(m.group())) words.add(m.group());
        int level = -1;
        if (words.size() > 1) {
            level = level(words.getLast());
            if (level > 0) words.removeLast();
        }
        if (words.isEmpty()) return null;

        EnchantmentData full = null, partial = null;
        boolean fullTie = false, partialTie = false;
        for (EnchantmentData e : EnchantmentRegistry.REGISTRY.getLoadedRegistry().getIdMap().values()) {
            List<String> name = new ArrayList<>(List.of(e.name().split("_")));
            name.removeAll(NOISE);
            if (!matches(words, name)) continue;
            if (words.size() == name.size()) {
                fullTie |= full != null;
                full = e;
            } else {
                partialTie |= partial != null;
                partial = e;
            }
        }
        EnchantmentData found = full != null ? (fullTie ? null : full) : (partialTie ? null : partial);
        if (found == null) return null;
        if (level < 0 && words.size() == 1 && !words.getFirst().equals(found.name())) return null;
        return new Match(found, level < 0 ? found.maxLevel() : Math.min(level, found.maxLevel()), level > 0);
    }

    /** Every sign word stands for a different word of the name. */
    private static boolean matches(List<String> words, List<String> name) {
        if (words.size() > name.size()) return false;
        List<String> left = new ArrayList<>(name);
        for (String w : words) {
            if (left.remove(w)) continue;
            String hit = null;
            if (w.length() >= 3) for (String n : left) if (n.startsWith(w)) { hit = n; break; }
            if (hit == null) return false;
            left.remove(hit);
        }
        return true;
    }

    private static int level(String word) {
        if (DIGITS.matcher(word).matches()) return Integer.parseInt(word);
        if (!ROMAN.matcher(word).matches()) return -1;
        return switch (word) { case "i" -> 1; case "ii" -> 2; case "iii" -> 3; case "iv" -> 4; default -> 5; };
    }
}
