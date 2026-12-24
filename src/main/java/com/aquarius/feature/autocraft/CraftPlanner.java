package com.aquarius.feature.autocraft;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

public final class CraftPlanner {

    public record Step(CraftRecipe recipe, String[] picks, int crafts) {
        public String cellItem(int cell) {
            int ing = recipe.cells()[cell];
            return ing < 0 ? null : picks[ing];
        }

        public Map<String, Integer> perCraft() {
            Map<String, Integer> m = new LinkedHashMap<>();
            for (int c : recipe.cells()) if (c >= 0) m.merge(picks[c], 1, Integer::sum);
            return m;
        }
    }

    public static final class Plan {
        public final List<Step> steps;
        public final int produced;
        public final Map<String, Integer> start;
        public final Map<String, Integer> end;
        public String missing = "";

        Plan(List<Step> steps, int produced, Map<String, Integer> start, Map<String, Integer> end) {
            this.steps = steps; this.produced = produced; this.start = start; this.end = end;
        }

        public boolean needsTable() {
            for (Step s : steps) if (!s.recipe().fits2x2()) return true;
            return false;
        }

        public java.util.Set<String> stations() {
            java.util.Set<String> out = new java.util.LinkedHashSet<>();
            for (Step s : steps) if (s.recipe().station() != null) out.add(s.recipe().station());
            return out;
        }

        /** How much of each starting item the steps need on hand: the deepest the running count dips below its start
         *  while the steps run in order. For most plans that is just start - end, but a recipe that uses its own
         *  output (1 trim template in, 2 out) needs its first template up front even though it ends with more. */
        public Map<String, Integer> consumed() {
            Map<String, Integer> cur = new HashMap<>(start), low = new HashMap<>(start);
            for (Step s : steps) {
                Map<String, Integer> per = s.perCraft();
                for (var e : per.entrySet()) low.merge(e.getKey(), cur.merge(e.getKey(), -e.getValue() * s.crafts(), Integer::sum), Math::min);
                for (var e : per.entrySet()) {
                    String rem = REMAINDER.get(e.getKey());
                    if (rem != null) cur.merge(rem, e.getValue() * s.crafts(), Integer::sum);
                }
                cur.merge(s.recipe().out(), s.crafts() * s.recipe().count(), Integer::sum);
            }
            Map<String, Integer> m = new LinkedHashMap<>();
            for (var e : start.entrySet()) {
                int d = e.getValue() - low.getOrDefault(e.getKey(), e.getValue());
                if (d > 0) m.put(e.getKey(), d);
            }
            return m;
        }
    }

    public static final Map<String, String> REMAINDER = Map.of(
        "milk_bucket", "bucket", "water_bucket", "bucket", "lava_bucket", "bucket",
        "powder_snow_bucket", "bucket", "honey_bottle", "glass_bottle");

    private final Map<String, Integer> avail;
    private final Map<String, Integer> keep;
    private final int flight;
    private final int maxDepth;
    private final boolean recursive;
    public static volatile boolean stations = true;
    private final List<Step> steps = new ArrayList<>();

    private CraftPlanner(Map<String, Integer> avail, Map<String, Integer> keep, int flight, int maxDepth, boolean recursive) {
        this.avail = new HashMap<>(avail);
        this.keep = keep;
        this.flight = flight;
        this.maxDepth = maxDepth;
        this.recursive = recursive;
    }

    public static Plan plan(String target, int qty, Map<String, Integer> avail, Map<String, Integer> keep,
                            int flight, boolean recursive) {
        CraftPlanner p = new CraftPlanner(avail, keep, flight, 6, recursive);
        int produced = qty <= 0 ? 0 : p.make(target, qty, new ArrayDeque<>(), 0);
        return new Plan(List.copyOf(p.steps), produced, Map.copyOf(avail), Map.copyOf(p.avail));
    }

    public record Req(String item, int qty) {}

    public static Plan chain(List<Req> reqs, Map<String, Integer> avail, Map<String, Integer> keep, int flight, boolean recursive) {
        Map<String, Integer> cur = new HashMap<>(avail);
        List<Step> steps = new ArrayList<>();
        StringBuilder missing = new StringBuilder();
        for (Req r : reqs) {
            if (r.qty() <= 0) continue;
            int usable = Math.max(0, cur.getOrDefault(r.item(), 0) - keep.getOrDefault(r.item(), 0));
            if (usable < r.qty()) {
                Plan p = plan(r.item(), r.qty() - usable, cur, keep, flight, recursive);
                if (p.produced < r.qty() - usable) {
                    if (missing.length() > 0) missing.append(", ");
                    missing.append(r.item()).append(" x").append(r.qty() - usable - Math.max(0, p.produced));
                    continue;
                }
                cur = new HashMap<>(p.end);
                steps.addAll(p.steps);
            }
            cur.merge(r.item(), -r.qty(), Integer::sum);
        }
        Plan out = new Plan(List.copyOf(steps), missing.length() == 0 ? 1 : 0, Map.copyOf(avail), Map.copyOf(cur));
        out.missing = missing.toString();
        return out;
    }

    private int usable(String item) {
        return Math.max(0, avail.getOrDefault(item, 0) - keep.getOrDefault(item, 0));
    }

    private int make(String item, int qty, Deque<String> stack, int depth) {
        if (depth > maxDepth) return 0;
        stack.push(item);
        int produced = 0;
        try {
            for (CraftRecipe r : RecipeBook.forOutput(item)) {
                if (r.flight() != 0 && r.flight() != flight) continue;
                if (r.id().equals("firework_rocket_simple") && flight != 1) continue;
                if (r.station() != null && !stations) continue;
                if (usesStacked(r, stack)) continue;
                // a recipe that uses its own output (trim / upgrade template copies: 1 template in, 2 out) only
                // gains its net amount per craft
                int net = r.count() - selfUse(r);
                if (net <= 0) continue;
                int guard = 0;
                while (produced < qty && guard++ < 64) {
                    int want = (qty - produced + net - 1) / net;
                    String[] picks = pick(r);
                    int m = maxCrafts(r, picks);
                    if (m < want && recursive && depth < maxDepth) {
                        boolean any = false;
                        for (int i = 0; i < r.ings().size(); i++) {
                            Map<String, Integer> need = needPer(r, picks);
                            String cur = picks[i];
                            int deficit = need.getOrDefault(cur, 0) * want - usable(cur);
                            if (deficit <= 0) continue;
                            List<String> order = new ArrayList<>();
                            order.add(cur);
                            for (String o : r.ings().get(i)) if (!o.equals(cur)) order.add(o);
                            for (String opt : order) {
                                if (stack.contains(opt) || !RecipeBook.craftable(opt)) continue;
                                Map<String, Integer> snapA = new HashMap<>(avail);
                                int snapS = steps.size();
                                int got = make(opt, deficit, stack, depth + 1);
                                if (got > 0) { any = true; break; }
                                avail.clear(); avail.putAll(snapA);
                                while (steps.size() > snapS) steps.remove(steps.size() - 1);
                            }
                            picks = pick(r);
                        }
                        if (any) { picks = pick(r); m = maxCrafts(r, picks); }
                    }
                    if (m <= 0) break;
                    int c = Math.min(m, want);
                    for (var e : needPer(r, picks).entrySet()) {
                        avail.merge(e.getKey(), -e.getValue() * c, Integer::sum);
                        String rem = REMAINDER.get(e.getKey());
                        if (rem != null) avail.merge(rem, e.getValue() * c, Integer::sum);
                    }
                    avail.merge(r.out(), c * r.count(), Integer::sum);
                    steps.add(new Step(r, picks.clone(), c));
                    produced += c * net;
                }
                if (produced >= qty) break;
            }
        } finally {
            stack.pop();
        }
        return produced;
    }

    /** How many of the recipe's own output each craft uses (cells whose only option is the output item). */
    private static int selfUse(CraftRecipe r) {
        int n = 0;
        for (int c : r.cells()) {
            if (c < 0) continue;
            List<String> opts = r.ings().get(c);
            if (opts.size() == 1 && opts.get(0).equals(r.out())) n++;
        }
        return n;
    }

    private boolean usesStacked(CraftRecipe r, Deque<String> stack) {
        for (List<String> opts : r.ings()) {
            if (opts.size() == 1 && opts.get(0).equals(r.out())) continue;
            boolean allStacked = true;
            for (String o : opts) if (!stack.contains(o)) { allStacked = false; break; }
            if (allStacked) return true;
        }
        return false;
    }

    private String[] pick(CraftRecipe r) {
        String[] picks = new String[r.ings().size()];
        for (int i = 0; i < picks.length; i++) {
            String best = null;
            int bestN = -1;
            for (String o : r.ings().get(i)) {
                int n = usable(o);
                if (n > bestN) { best = o; bestN = n; }
            }
            if (bestN <= 0) {
                for (String o : r.ings().get(i)) if (RecipeBook.craftable(o)) { best = o; break; }
            }
            picks[i] = best;
        }
        return picks;
    }

    private static Map<String, Integer> needPer(CraftRecipe r, String[] picks) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int c : r.cells()) if (c >= 0) m.merge(picks[c], 1, Integer::sum);
        return m;
    }

    private int maxCrafts(CraftRecipe r, String[] picks) {
        int m = Integer.MAX_VALUE;
        for (var e : needPer(r, picks).entrySet()) m = Math.min(m, usable(e.getKey()) / e.getValue());
        return m == Integer.MAX_VALUE ? 0 : m;
    }

    public static int slotsFor(Map<String, Integer> counts, ToIntFunction<String> stackSize) {
        int s = 0;
        for (var e : counts.entrySet()) {
            int n = e.getValue();
            if (n <= 0) continue;
            int st = Math.max(1, stackSize.applyAsInt(e.getKey()));
            s += (n + st - 1) / st;
        }
        return s;
    }

    public static int peakSlots(Plan plan, ToIntFunction<String> stackSize) {
        Map<String, Integer> cur = new HashMap<>(plan.start);
        int peak = slotsFor(cur, stackSize);
        for (Step s : plan.steps) {
            for (var e : s.perCraft().entrySet()) {
                cur.merge(e.getKey(), -e.getValue() * s.crafts(), Integer::sum);
                String rem = REMAINDER.get(e.getKey());
                if (rem != null) cur.merge(rem, e.getValue() * s.crafts(), Integer::sum);
            }
            cur.merge(s.recipe().out(), s.crafts() * s.recipe().count(), Integer::sum);
            peak = Math.max(peak, slotsFor(cur, stackSize));
        }
        return peak;
    }
}
