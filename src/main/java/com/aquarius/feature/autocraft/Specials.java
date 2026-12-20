package com.aquarius.feature.autocraft;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Specials {
    private Specials() {}

    public static final int[] FIREWORK_RGB = {15790320, 15435844, 12801229, 6719955, 14602026, 4312372, 14188952,
        4408131, 11250603, 2651799, 8073150, 2437522, 5320730, 3887386, 11743532, 1973019};

    public static final int[] DIFFUSE_RGB = {0xF9FFFE, 0xF9801D, 0xC74EBD, 0x3AB3DA, 0xFED83D, 0x80C71F, 0xF38BAA,
        0x474F52, 0x9D9D97, 0x169C9C, 0x8932B8, 0x3C44AA, 0x835432, 0x5E7C16, 0xB02E26, 0x1D1D21};

    public static final List<String> SHAPES = List.of("small_ball", "large_ball", "star", "creeper", "burst");
    public static final Map<String, String> SHAPE_ITEM = Map.of("large_ball", "fire_charge", "star", "gold_nugget",
        "creeper", "creeper_head", "burst", "feather");

    public static int colorIndex(String c) {
        int i = BannerDesign.COLORS.indexOf(BannerDesign.normColor(c));
        if (i < 0) throw new IllegalArgumentException("unknown color: " + c);
        return i;
    }

    public record Star(String shape, List<String> colors, List<String> fade, boolean trail, boolean twinkle) {
        public int[] rgb() { return rgbOf(colors); }
        public int[] fadeRgb() { return rgbOf(fade); }
        public Star base() { return new Star(shape, colors, List.of(), trail, twinkle); }

        public String encode() {
            StringBuilder sb = new StringBuilder(shape).append(':').append(String.join("+", colors));
            if (!fade.isEmpty()) sb.append(":fade=").append(String.join("+", fade));
            if (trail) sb.append(":trail");
            if (twinkle) sb.append(":twinkle");
            return sb.toString();
        }

        public List<String> starItems() {
            List<String> l = new ArrayList<>();
            l.add("gunpowder");
            for (String c : colors) l.add(c + "_dye");
            String si = SHAPE_ITEM.get(shape);
            if (si != null) l.add(si);
            if (trail) l.add("diamond");
            if (twinkle) l.add("glowstone_dust");
            return l;
        }
    }

    private static int[] rgbOf(List<String> cs) {
        int[] out = new int[cs.size()];
        for (int i = 0; i < out.length; i++) out[i] = FIREWORK_RGB[colorIndex(cs.get(i))];
        return out;
    }

    public record Firework(int flight, List<Star> stars) {
        public String encode() {
            StringBuilder sb = new StringBuilder().append(flight).append('|');
            for (int i = 0; i < stars.size(); i++) { if (i > 0) sb.append(';'); sb.append(stars.get(i).encode()); }
            return sb.toString();
        }
    }

    public static Firework parseFirework(String s) {
        s = s.trim();
        int bar = s.indexOf('|');
        String fl = bar < 0 ? s : s.substring(0, bar);
        String rest = bar < 0 ? "" : s.substring(bar + 1);
        int flight = Integer.parseInt(fl.trim().replace("flight=", ""));
        if (flight < 1 || flight > 3) throw new IllegalArgumentException("flight must be 1-3");
        List<Star> stars = new ArrayList<>();
        for (String st : rest.split(";")) {
            if (st.isBlank()) continue;
            String[] p = st.trim().split(":");
            String shape = p[0].toLowerCase(Locale.ROOT);
            if (!SHAPES.contains(shape)) throw new IllegalArgumentException("unknown star shape " + shape + " (" + String.join(", ", SHAPES) + ")");
            if (p.length < 2) throw new IllegalArgumentException("star needs colors, e.g. large_ball:red+blue");
            List<String> colors = colorList(p[1]);
            List<String> fade = List.of();
            boolean trail = false, twinkle = false;
            for (int i = 2; i < p.length; i++) {
                String f = p[i].toLowerCase(Locale.ROOT);
                if (f.startsWith("fade=")) fade = colorList(f.substring(5));
                else if (f.equals("trail")) trail = true;
                else if (f.equals("twinkle")) twinkle = true;
                else throw new IllegalArgumentException("unknown star option " + f);
            }
            int items = 1 + colors.size() + (SHAPE_ITEM.containsKey(shape) ? 1 : 0) + (trail ? 1 : 0) + (twinkle ? 1 : 0);
            if (items > 9) throw new IllegalArgumentException("a star uses at most 9 crafting cells");
            if (fade.size() > 8) throw new IllegalArgumentException("at most 8 fade colors");
            stars.add(new Star(shape, colors, fade, trail, twinkle));
        }
        if (1 + flight + stars.size() > 9) throw new IllegalArgumentException("paper + " + flight + " gunpowder + " + stars.size() + " stars is more than 9 cells");
        return new Firework(flight, List.copyOf(stars));
    }

    private static List<String> colorList(String s) {
        List<String> out = new ArrayList<>();
        for (String c : s.split("\\+")) {
            if (c.isBlank()) continue;
            out.add(BannerDesign.COLORS.get(colorIndex(c)));
        }
        if (out.isEmpty() || out.size() > 8) throw new IllegalArgumentException("1-8 colors per star");
        return List.copyOf(out);
    }

    public static boolean sameExplosion(int shapeId, int[] colors, int[] fade, boolean trail, boolean twinkle, Star s) {
        return SHAPES.indexOf(s.shape()) == shapeId && Arrays.equals(colors, s.rgb()) && Arrays.equals(fade == null ? new int[0] : fade, s.fadeRgb())
            && trail == s.trail() && twinkle == s.twinkle();
    }

    public static int leatherColor(List<String> dyes) {
        int r = 0, g = 0, b = 0, max = 0, n = 0;
        for (String d : dyes) {
            int c = DIFFUSE_RGB[colorIndex(d)];
            int cr = (c >> 16) & 255, cg = (c >> 8) & 255, cb = c & 255;
            r += cr; g += cg; b += cb; max += Math.max(cr, Math.max(cg, cb)); n++;
        }
        if (n == 0) return -1;
        int ar = r / n, ag = g / n, ab = b / n;
        float avgMax = (float) max / n;
        float curMax = Math.max(ar, Math.max(ag, ab));
        ar = (int) (ar * avgMax / curMax);
        ag = (int) (ag * avgMax / curMax);
        ab = (int) (ab * avgMax / curMax);
        return (ar << 16) | (ag << 8) | ab;
    }

    public static final List<String> SHERDS = List.of("angler", "archer", "arms_up", "blade", "brewer", "burn", "danger",
        "explorer", "flow", "friend", "guster", "heart", "heartbreak", "howl", "miner", "mourner", "plenty", "prize",
        "scrape", "sheaf", "shelter", "skull", "snort");

    public static String potItem(String s) {
        s = s.toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (s.equals("brick") || s.equals("bricks")) return "brick";
        if (s.endsWith("_pottery_sherd")) return s;
        if (SHERDS.contains(s)) return s + "_pottery_sherd";
        throw new IllegalArgumentException("unknown sherd " + s + " (brick or: " + String.join(", ", SHERDS) + ")");
    }
}
