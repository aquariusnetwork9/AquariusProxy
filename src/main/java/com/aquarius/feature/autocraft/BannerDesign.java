package com.aquarius.feature.autocraft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record BannerDesign(String base, List<Layer> layers) {

    public record Layer(String color, String pattern) {}

    public static final int MAX_LAYERS = 6;

    public static final List<String> COLORS = List.of("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink",
        "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black");

    public static final List<String> NO_ITEM = List.of("square_bottom_left", "square_bottom_right", "square_top_left",
        "square_top_right", "stripe_bottom", "stripe_top", "stripe_left", "stripe_right", "stripe_center", "stripe_middle",
        "stripe_downright", "stripe_downleft", "small_stripes", "cross", "straight_cross", "triangle_bottom", "triangle_top",
        "triangles_bottom", "triangles_top", "diagonal_left", "diagonal_up_right", "diagonal_up_left", "diagonal_right",
        "circle", "rhombus", "half_vertical", "half_horizontal", "half_vertical_right", "half_horizontal_bottom", "border",
        "gradient", "gradient_up");

    public static final Map<String, String> PATTERN_ITEM = Map.of(
        "flower", "flower_banner_pattern", "creeper", "creeper_banner_pattern", "skull", "skull_banner_pattern",
        "mojang", "mojang_banner_pattern", "bricks", "field_masoned_banner_pattern",
        "curly_border", "bordure_indented_banner_pattern", "globe", "globe_banner_pattern",
        "piglin", "piglin_banner_pattern", "flow", "flow_banner_pattern", "guster", "guster_banner_pattern");

    private static final Map<String, String> ALIAS = new LinkedHashMap<>();
    static {
        String[][] a = {
            {"base_dexter_canton", "square_bottom_left"}, {"base_sinister_canton", "square_bottom_right"},
            {"chief_dexter_canton", "square_top_left"}, {"chief_sinister_canton", "square_top_right"},
            {"base", "stripe_bottom"}, {"chief", "stripe_top"}, {"pale_dexter", "stripe_left"}, {"pale_sinister", "stripe_right"},
            {"pale", "stripe_center"}, {"fess", "stripe_middle"}, {"bend", "stripe_downright"}, {"bend_sinister", "stripe_downleft"},
            {"paly", "small_stripes"}, {"saltire", "cross"}, {"chevron", "triangle_bottom"}, {"inverted_chevron", "triangle_top"},
            {"base_indented", "triangles_bottom"}, {"chief_indented", "triangles_top"}, {"per_bend_sinister", "diagonal_left"},
            {"per_bend_sinister_inverted", "diagonal_up_right"}, {"per_bend_inverted", "diagonal_up_left"}, {"per_bend", "diagonal_right"},
            {"roundel", "circle"}, {"lozenge", "rhombus"}, {"per_pale", "half_vertical"}, {"per_fess", "half_horizontal"},
            {"per_pale_inverted", "half_vertical_right"}, {"per_fess_inverted", "half_horizontal_bottom"}, {"bordure", "border"},
            {"base_gradient", "gradient_up"}, {"creeper_charge", "creeper"}, {"skull_charge", "skull"}, {"flower_charge", "flower"},
            {"thing", "mojang"}, {"snout", "piglin"}, {"field_masoned", "bricks"}, {"bordure_indented", "curly_border"}};
        for (String[] p : a) ALIAS.put(p[0], p[1]);
    }

    public static boolean isPattern(String p) { return NO_ITEM.contains(p) || PATTERN_ITEM.containsKey(p); }

    public static String normPattern(String p) {
        p = strip(p).toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        return ALIAS.getOrDefault(p, p);
    }

    public static String normColor(String c) {
        c = strip(c).toLowerCase(Locale.ROOT).replace(' ', '_');
        if (c.equals("silver")) c = "light_gray";
        return c;
    }

    private static String strip(String s) {
        s = s.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) s = s.substring(1, s.length() - 1);
        return s.startsWith("minecraft:") ? s.substring(10) : s;
    }

    public String bannerItem() { return base + "_banner"; }

    public String encode() {
        StringBuilder sb = new StringBuilder(base).append('|');
        for (int i = 0; i < layers.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(layers.get(i).color()).append(':').append(layers.get(i).pattern());
        }
        return sb.toString();
    }

    public static int loomButton(String pattern) {
        int i = NO_ITEM.indexOf(pattern);
        return i >= 0 ? i : 0;
    }

    public Map<String, Integer> dyes() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Layer l : layers) m.merge(l.color() + "_dye", 1, Integer::sum);
        return m;
    }

    public List<String> patternItems() {
        List<String> out = new ArrayList<>();
        for (Layer l : layers) {
            String it = PATTERN_ITEM.get(l.pattern());
            if (it != null && !out.contains(it)) out.add(it);
        }
        return out;
    }

    public static BannerDesign parse(String s) {
        s = s.trim();
        if (s.contains("banner_patterns") || s.startsWith("/give") || s.startsWith("give ")) return parseGive(s);
        String base;
        String rest;
        int bar = s.indexOf('|');
        if (bar >= 0) { base = s.substring(0, bar); rest = s.substring(bar + 1); }
        else {
            String[] parts = s.split("[\\s,;]+", 2);
            base = parts[0];
            rest = parts.length > 1 ? parts[1] : "";
        }
        base = normColor(base.replace("_banner", ""));
        if (!COLORS.contains(base)) throw new IllegalArgumentException("unknown base color: " + base);
        List<Layer> layers = new ArrayList<>();
        for (String tok : rest.split("[\\s,;]+")) {
            if (tok.isBlank()) continue;
            int c = tok.indexOf(':');
            if (c < 0) throw new IllegalArgumentException("layer must be color:pattern, got " + tok);
            layers.add(layer(tok.substring(0, c), tok.substring(c + 1)));
        }
        return check(new BannerDesign(base, List.copyOf(layers)));
    }

    private static final Pattern GIVE_ITEM = Pattern.compile("(?:minecraft:)?([a-z_]+)_banner");
    private static final Pattern GIVE_LAYER = Pattern.compile("\\{[^{}]*?pattern\\s*:\\s*\"?(?:minecraft:)?([a-z_]+)\"?[^{}]*?color\\s*:\\s*\"?([a-z_]+)\"?[^{}]*?}"
        + "|\\{[^{}]*?color\\s*:\\s*\"?([a-z_]+)\"?[^{}]*?pattern\\s*:\\s*\"?(?:minecraft:)?([a-z_]+)\"?[^{}]*?}");

    private static BannerDesign parseGive(String s) {
        Matcher im = GIVE_ITEM.matcher(s);
        if (!im.find()) throw new IllegalArgumentException("no <color>_banner item in the give string");
        String base = normColor(im.group(1));
        List<Layer> layers = new ArrayList<>();
        int at = s.indexOf("banner_patterns");
        if (at >= 0) {
            Matcher lm = GIVE_LAYER.matcher(s.substring(at));
            while (lm.find()) {
                if (lm.group(1) != null) layers.add(layer(lm.group(2), lm.group(1)));
                else layers.add(layer(lm.group(3), lm.group(4)));
            }
        }
        return check(new BannerDesign(base, List.copyOf(layers)));
    }

    private static Layer layer(String color, String pattern) {
        String c = normColor(color), p = normPattern(pattern);
        if (!COLORS.contains(c)) throw new IllegalArgumentException("unknown color: " + color);
        if (!isPattern(p)) throw new IllegalArgumentException("unknown pattern: " + pattern);
        return new Layer(c, p);
    }

    private static BannerDesign check(BannerDesign d) {
        if (!COLORS.contains(d.base())) throw new IllegalArgumentException("unknown base color: " + d.base());
        if (d.layers().size() > MAX_LAYERS) throw new IllegalArgumentException("a loom allows at most " + MAX_LAYERS + " layers (got " + d.layers().size() + ")");
        return d;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder(base).append(" banner");
        for (Layer l : layers) sb.append("\n- ").append(l.color()).append(' ').append(l.pattern())
            .append(PATTERN_ITEM.containsKey(l.pattern()) ? " (needs " + PATTERN_ITEM.get(l.pattern()) + ")" : "");
        return sb.toString();
    }
}
