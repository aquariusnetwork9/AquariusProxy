package com.aquarius.module.impl;

import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.INPUTS;

/**
 * Placement probe: measures what a server accepts, standing still, with the builder's own airplace. Used to line the
 * Grim test rig up with 2b2t.
 *
 * <ul>
 *   <li><b>reach</b>: one block at a time at rising distances (eyes to the nearest point of the block), farthest
 *       first, 3 s apart so violation levels decay — the farthest that still sticks is the server's limit.</li>
 *   <li><b>rot &lt;degrees&gt;</b>: 4 blocks about 3 away, placed while looking that many degrees beside them
 *       (Grim RotationPlace).</li>
 *   <li><b>face</b>: 3 blocks clicking the face that points away from the bot (Grim PositionPlace).</li>
 *   <li><b>rate &lt;ticks&gt; [jump]</b>: a wall two blocks in front (up to 27), one place every n ticks with the
 *       look sent the same tick and no waiting; {@code jump} alternates the ends so every place turns far.</li>
 * </ul>
 * Only plain air cells with nothing delicate (water, redstone, doors...) next to them are used. Placed blocks stay.
 */
final class PlaceProbe {
    private final LitematicaBuilder b;

    PlaceProbe(LitematicaBuilder b) { this.b = b; }

    /** One probe place: the cell, the face clicked, the click point, the look (yaw/pitch, possibly off on purpose). */
    private record Target(BlockPos pos, Direction face, float cx, float cy, float cz, double dist, double closest,
                          float yaw, float pitch, String note) {}

    private enum Mode { NONE, SINGLE, RATE }
    private Mode mode = Mode.NONE;
    private String kind = "";
    private final List<Target> targets = new ArrayList<>();
    private final List<String> results = new ArrayList<>();
    private int idx, ticks, gap, itemId, step, spacing;
    private String itemName = "";
    private long startMs;
    private String summary = "no probe run yet";

    boolean active() { return mode != Mode.NONE; }
    String summary() { return summary; }
    List<String> results() { return results; }

    void stop() {
        if (mode != Mode.NONE) b.info("Probe stopped.");
        mode = Mode.NONE;
    }

    /** Null if started, else why not. {@code arg} = rate ticks / rot degrees; {@code flag} = "jump" for rate. */
    @Nullable String start(String kind, String item, int arg, String flag) {
        ItemData it = ItemRegistry.REGISTRY.get(item.replace("minecraft:", ""));
        if (it == null) return "Unknown item " + item;
        if (!b.haveItemNamed(it.name())) return "No " + it.name() + " in the inventory";
        itemId = it.id();
        itemName = it.name();
        this.kind = kind;
        targets.clear();
        results.clear();
        idx = 0;
        ticks = 0;
        step = 0;
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + 1.62, ez = CACHE.getPlayerCache().getZ();
        float yaw = CACHE.getPlayerCache().getYaw();
        int ax = 0, az = 0;                                  // facing axis, rounded to a cardinal
        double r = Math.toRadians(yaw);
        double fx = -Math.sin(r), fz = Math.cos(r);
        if (Math.abs(fx) > Math.abs(fz)) ax = fx > 0 ? 1 : -1; else az = fz > 0 ? 1 : -1;
        int lx = -az, lz = ax;                               // lateral axis
        int bx = (int) Math.floor(ex), bz = (int) Math.floor(ez), eyeY = (int) Math.floor(ey);

        List<Target> cands = new ArrayList<>();
        for (int n = 2; n <= 8; n++) for (int l = -4; l <= 4; l++) for (int dy = -1; dy <= 1; dy++) {
            Target t = aim(new BlockPos(bx + ax * n + lx * l, eyeY + dy, bz + az * n + lz * l), ex, ey, ez, false, 0);
            if (t != null) cands.add(t);
        }
        switch (kind) {
            case "reach" -> {
                double[] want = {4.2, 4.35, 4.5, 4.6, 4.7, 4.8, 4.9, 5.0, 5.2, 5.5};
                for (double w : want) {
                    Target best = null;
                    for (Target t : cands) {
                        if (targets.stream().anyMatch(o -> o.pos().equals(t.pos()))) continue;
                        if (best == null || Math.abs(t.closest() - w) < Math.abs(best.closest() - w)) best = t;
                    }
                    if (best != null && Math.abs(best.closest() - w) < 0.06) targets.add(best);
                }
                // farthest first: a nearer probe block would sit in the line of sight to a farther one
                targets.sort((x, y) -> Double.compare(y.closest(), x.closest()));
                spacing = 60;
                mode = Mode.SINGLE;
            }
            case "rot", "face" -> {
                int count = kind.equals("rot") ? 4 : 3;
                for (Target t : cands) {
                    if (targets.size() >= count) break;
                    if (t.closest() < 2.5 || t.closest() > 3.6) continue;
                    if (targets.stream().anyMatch(o -> Math.abs(o.pos().x() - t.pos().x()) + Math.abs(o.pos().y() - t.pos().y())
                        + Math.abs(o.pos().z() - t.pos().z()) < 2)) continue;     // spread out
                    Target u = aim(t.pos(), ex, ey, ez, kind.equals("face"), kind.equals("rot") ? arg : 0);
                    if (u != null) targets.add(u);
                }
                spacing = 60;
                mode = Mode.SINGLE;
            }
            case "rate", "multi" -> {
                gap = kind.equals("multi") ? 1 : Math.max(1, arg);
                perTick = kind.equals("multi") ? Math.max(1, arg) : 1;
                List<Target> wall = new ArrayList<>();
                for (int dist = 2; dist <= 3 && wall.size() < 12; dist++) {   // 2 in front, else 3 (2 used up)
                    wall.clear();
                    for (int dy = -2; dy <= 1; dy++) for (int l = -4; l <= 4; l++) {
                        Target t = aim(new BlockPos(bx + ax * dist + lx * l, eyeY + dy, bz + az * dist + lz * l), ex, ey, ez, false, 0);
                        if (t != null && t.closest() <= 4.3) wall.add(t);
                    }
                }
                if (flag.equals("jump")) {                    // left end, right end, left+1, right-1, ...
                    int i = 0, j = wall.size() - 1;
                    while (i <= j) { targets.add(wall.get(i++)); if (i <= j) targets.add(wall.get(j--)); }
                } else targets.addAll(wall);
                mode = Mode.RATE;
            }
            default -> { return "Unknown probe " + kind; }
        }
        if (targets.isEmpty()) { mode = Mode.NONE; return "No open air cells in front to probe (turn the bot)"; }
        startMs = System.currentTimeMillis();
        summary = "running " + kind + (mode == Mode.RATE ? (perTick > 1 ? " " + perTick + " per tick" : " every " + gap + " tick(s)") + (flag.equals("jump") ? " jumping" : "") : "")
            + (kind.equals("rot") ? " " + arg + " deg off" : "") + " with " + itemName + " (" + targets.size() + " blocks)";
        b.info("Probe: {}.", summary);
        return null;
    }

    private static final String[] DELICATE = {"water", "lava", "trapdoor", "door", "gate", "button", "lever", "pressure_plate",
        "redstone", "repeater", "comparator", "observer", "piston", "rail", "tripwire", "string", "kelp", "seagrass", "bubble",
        "soul_sand", "magma", "chest", "shulker", "barrel", "hopper", "sign", "bed", "torch", "lantern", "portal"};

    /**
     * Plain air cell only. Clicks the face toward the bot at its point nearest the eyes (or, {@code backFace}, the
     * centre of the face pointing away); looks at the click point, {@code yawOff} degrees beside it.
     */
    private static @Nullable Target aim(BlockPos p, double ex, double ey, double ez, boolean backFace, int yawOff) {
        if (World.getBlockStateId(p.x(), p.y(), p.z()) != 0) return null;
        int[][] n6 = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : n6) {
            String nb = World.getBlock(p.x() + d[0], p.y() + d[1], p.z() + d[2]).name();
            for (String s : DELICATE) if (nb.contains(s)) return null;
        }
        double qx = clamp(ex, p.x(), p.x() + 1), qy = clamp(ey, p.y(), p.y() + 1), qz = clamp(ez, p.z(), p.z() + 1);
        double closest = Math.sqrt(sq(qx - ex) + sq(qy - ey) + sq(qz - ez));
        double dx = ex - (p.x() + 0.5), dy = ey - (p.y() + 0.5), dz = ez - (p.z() + 0.5);
        Direction face;
        if (Math.abs(dx) >= Math.abs(dz) && Math.abs(dx) >= Math.abs(dy)) face = dx > 0 ? Direction.EAST : Direction.WEST;
        else if (Math.abs(dz) >= Math.abs(dy)) face = dz > 0 ? Direction.SOUTH : Direction.NORTH;
        else face = dy > 0 ? Direction.UP : Direction.DOWN;
        if (backFace) face = opposite(face);
        // click point on that face: nearest point to the eyes (inset a little), or the face centre for the back face
        double px, py, pz;
        if (backFace) {
            px = p.x() + 0.5 + face.x() * 0.5; py = p.y() + 0.5 + face.y() * 0.5; pz = p.z() + 0.5 + face.z() * 0.5;
        } else {
            px = face.x() != 0 ? p.x() + 0.5 + face.x() * 0.5 : clamp(ex, p.x() + 0.05, p.x() + 0.95);
            py = face.y() != 0 ? p.y() + 0.5 + face.y() * 0.5 : clamp(ey, p.y() + 0.05, p.y() + 0.95);
            pz = face.z() != 0 ? p.z() + 0.5 + face.z() * 0.5 : clamp(ez, p.z() + 0.05, p.z() + 0.95);
        }
        double tx = px - ex, ty = py - ey, tz = pz - ez;
        double dist = Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (backFace) {                                      // look at the block centre (the back face can't be seen)
            tx = p.x() + 0.5 - ex; ty = p.y() + 0.5 - ey; tz = p.z() + 0.5 - ez;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-tx, tz)) + yawOff;
        float pitch = (float) -Math.toDegrees(Math.atan2(ty, Math.hypot(tx, tz)));
        String note = backFace ? "back face" : yawOff != 0 ? yawOff + " deg off" : "";
        return new Target(p, face, (float) (px - p.x()), (float) (py - p.y()), (float) (pz - p.z()), dist, closest, yaw, pitch, note);
    }

    private static Direction opposite(Direction d) {
        for (Direction o : Direction.values()) if (o.x() == -d.x() && o.y() == -d.y() && o.z() == -d.z()) return o;
        return d;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double sq(double v) { return v * v; }

    private boolean look(Target t) {
        return INPUTS.submit(InputRequest.builder().owner(b).priority(3000).yaw(t.yaw()).pitch(t.pitch()).build())
            != com.aquarius.feature.player.InputRequestFuture.rejected;
    }

    private boolean place(Target t) {
        return BOT.getInteractions().emitAirPlace(t.pos().x(), t.pos().y(), t.pos().z(), t.face(), t.cx(), t.cy(), t.cz());
    }

    private static boolean filled(BlockPos p) {
        return World.getBlockStateId(p.x(), p.y(), p.z()) != 0;
    }

    private static boolean yawClose(float a, float b) {
        float d = Math.abs(a - b) % 360;
        return d < 1.5 || d > 358.5;
    }

    void tick() {
        if (mode == Mode.NONE) return;
        ticks++;
        if (mode == Mode.SINGLE) singleTick(); else rateTick();
    }

    // single: hold, look (until the server has it), place with the look held, check 30 ticks later, rest `spacing`
    private void singleTick() {
        if (idx >= targets.size()) { finishSingle(); return; }
        Target t = targets.get(idx);
        switch (step) {
            case 0 -> { if (b.ensureHeld(itemId)) { step = 1; ticks = 0; } else if (ticks > 100) abort("couldn't hold " + itemName); }
            case 1 -> {
                boolean lk = look(t);
                if (ticks >= 3 && yawClose(BOT.getLastYaw(), t.yaw()) && Math.abs(BOT.getLastPitch() - t.pitch()) < 1.5) {
                    if (lk && place(t)) { step = 2; ticks = 0; }
                }
                if (step == 1 && ticks > 60) { record(t, "NOT SENT"); next(); }
            }
            case 2 -> {
                look(t);
                if (ticks < 30) return;
                boolean ok = filled(t.pos());
                record(t, ok ? "STUCK" : "rejected");
                b.info("Probe {} {}: {} at {}{}.", kind, String.format("%.2f", t.closest()), ok ? "stuck" : "rejected", pos(t),
                    t.note().isEmpty() ? "" : " (" + t.note() + ")");
                step = 3;
                ticks = 0;
            }
            case 3 -> { if (ticks >= spacing) next(); }
            default -> { }
        }
    }

    private void record(Target t, String what) {
        results.add(String.format("near %.2f  click %.2f  %s  %s%s", t.closest(), t.dist(), pos(t), what,
            t.note().isEmpty() ? "" : "  (" + t.note() + ")"));
    }

    private void next() { idx++; step = 0; ticks = 0; }

    private void finishSingle() {
        int ok = 0;
        double maxOk = 0, minBad = 99;
        for (int i = 0; i < results.size(); i++) {
            Target t = targets.get(i);
            if (results.get(i).contains("STUCK")) { ok++; maxOk = Math.max(maxOk, t.closest()); }
            else minBad = Math.min(minBad, t.closest());
        }
        if (kind.equals("reach")) {
            summary = String.format("reach with %s: farthest stuck %.2f, nearest rejected %s (nearest-point distances, %d probes)",
                itemName, maxOk, minBad == 99 ? "none" : String.format("%.2f", minBad), results.size());
        } else {
            summary = String.format("%s with %s: %d/%d stuck", kind + (targets.isEmpty() ? "" : " " + targets.get(0).note()),
                itemName, ok, results.size());
        }
        b.info("Probe done: {} ({} s).", summary, String.format("%.0f", (System.currentTimeMillis() - startMs) / 1000.0));
        mode = Mode.NONE;
    }

    // rate: hold, then one look+place every `gap` ticks; count what stuck 40 ticks after the last
    private int sent = 0, waitAfter = 0, perTick = 1, batches = 0;

    private void rateTick() {
        if (step == 0) {
            if (b.ensureHeld(itemId)) { step = 1; ticks = 0; sent = 0; batches = 0; }
            else if (ticks > 100) abort("couldn't hold " + itemName);
            return;
        }
        if (step == 1) {
            if (idx >= targets.size()) { step = 2; waitAfter = 0; return; }
            Target t = targets.get(idx);
            boolean lk = look(t);                            // one look per tick: at the first block of this tick's batch
            if (ticks < gap) return;
            if (!b.ensureHeld(itemId)) return;
            if (!lk) { if (ticks > gap + 40) { idx++; ticks = 0; } return; }
            int n = 0;
            while (n < perTick && idx < targets.size() && place(targets.get(idx))) { sent++; idx++; n++; }
            if (n > 0) { ticks = 0; batches++; }
            else if (ticks > gap + 40) { idx++; ticks = 0; }
            return;
        }
        if (++waitAfter < 40) return;
        int stuck = 0;
        StringBuilder bad = new StringBuilder();
        for (Target t : targets) {
            boolean ok = filled(t.pos());
            if (ok) stuck++; else bad.append(' ').append(pos(t));
            record(t, ok ? "STUCK" : "missing");
        }
        summary = String.format("%s with %s: %d/%d stuck%s", perTick > 1 ? perTick + " per tick (" + batches + " ticks)" : "rate every " + gap + " tick(s) (" + String.format("%.1f", 20.0 / gap) + "/s)", itemName, stuck, targets.size(),
            bad.length() > 0 ? "; missing:" + bad : "");
        b.info("Probe done: {} (sent {} in {} s).", summary, sent, String.format("%.1f", sent * gap / 20.0));
        mode = Mode.NONE;
    }

    private void abort(String why) {
        summary = "aborted: " + why;
        b.warn("Probe aborted: {}.", why);
        mode = Mode.NONE;
    }

    private static String pos(Target t) { return t.pos().x() + " " + t.pos().y() + " " + t.pos().z(); }
}
