package com.aquarius.module.impl;

import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.Entity;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.litematica.BuildPlan;
import com.aquarius.feature.litematica.BuildPlan.Placement;
import com.aquarius.feature.litematica.Schematic;
import com.aquarius.feature.litematica.SchematicExtras;
import com.aquarius.feature.litematica.TargetState;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.viaversion.nbt.io.MNBTIO;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.NumberTag;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityInfo;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundSignUpdatePacket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BLOCK_DATA;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;

/**
 * Everything after the blocks: sign text / colour / glow / wax, item frames (placed, filled, turned), waterlogged
 * blocks and water sources. Runs once the block build is complete, before scaffold cleanup.
 */
final class LitematicaExtras {
    private enum Kind { SIGN, FRAME, WATERLOG, WATER }
    private enum Act { TEXT, DYE, GLOW, UNGLOW, WAX, FRAME, PUT, TURN, WATERLOG, WATER, CLEAR }

    private record Target(Kind kind, int x, int y, int z, @Nullable Object data) {}
    private record Aim(float yaw, float pitch, Runnable fire) {}

    private static final double EYE = 1.62;
    private static final double ENTITY_REACH = 3.0;

    private final LitematicaBuilder b;
    private final List<Target> targets = new ArrayList<>();
    private final Map<Target, Integer> fails = new HashMap<>();
    private final Set<Target> given = new HashSet<>();
    private final Set<String> unavailable = new HashSet<>();
    private volatile Map<Long, SchematicExtras.Sign> signsAt = Map.of();
    private volatile LongOpenHashSet vetoCells = new LongOpenHashSet();

    private @Nullable Target cur;
    private @Nullable Act act;
    private boolean actFront;
    private @Nullable String actItem;
    private int step, ticks, tries;
    private @Nullable GoalNear goal;
    private @Nullable Aim aim;
    int textDone, frameDone, waterDone;

    LitematicaExtras(LitematicaBuilder b) { this.b = b; }

    void prepare(Schematic s, BuildPlan p, int ox, int oy, int oz) {
        targets.clear();
        Map<Long, SchematicExtras.Sign> signs = new HashMap<>();
        LongOpenHashSet water = new LongOpenHashSet();
        SchematicExtras e = s.extras();
        for (var sg : e.signs()) {
            var w = new SchematicExtras.Sign(ox + sg.x(), oy + sg.y(), oz + sg.z(), sg.front(), sg.back(), sg.waxed());
            signs.put(key(w.x(), w.y(), w.z()), w);
            targets.add(new Target(Kind.SIGN, w.x(), w.y(), w.z(), w));
        }
        for (var f : e.frames()) {
            targets.add(new Target(Kind.FRAME, ox + f.x(), oy + f.y(), oz + f.z(), f));
            water.add(key(ox + f.x(), oy + f.y(), oz + f.z()));
        }
        for (Placement c : p.placements()) {
            if ("true".equals(c.entry().props().get("waterlogged"))) targets.add(new Target(Kind.WATERLOG, c.x(), c.y(), c.z(), null));
        }
        for (var wt : e.water()) {
            targets.add(new Target(Kind.WATER, ox + wt.x(), oy + wt.y(), oz + wt.z(), null));
            water.add(key(ox + wt.x(), oy + wt.y(), oz + wt.z()));
        }
        signsAt = signs;
        vetoCells = water;
        reset();
    }

    void reset() {
        fails.clear();
        given.clear();
        unavailable.clear();
        clear();
        textDone = frameDone = waterDone = 0;
    }

    private void clear() {
        cur = null;
        act = null;
        actItem = null;
        step = ticks = tries = 0;
        goal = null;
        aim = null;
    }

    int total() { return targets.size(); }
    int left() { int n = 0; for (Target t : targets) if (next(t) != null) n++; return n; }
    boolean isVetoCell(int x, int y, int z) { return vetoCells.contains(key(x, y, z)); }

    boolean begin(BuildPlan p) {
        for (Target t : targets) if (!given.contains(t) && next(t) != null) return true;
        return false;
    }

    /** 0 working, 1 all done, 2 a supply job was started for a missing item. */
    int tick(BuildPlan p, LitematicaSupply supply) {
        if (cur == null) {
            cur = pick();
            if (cur == null) { if (BARITONE.isActive()) BARITONE.stop(); return 1; }
            step = 0;
            tries = 0;
        }
        Target t = cur;
        ticks++;
        switch (step) {
            case 0 -> {
                Act a = next(t);
                if (a == null) { done(t); clear(); return 0; }
                act = a;
                actItem = itemFor(t, a);
                if (actItem != null && !b.haveItemNamed(actItem) && !inOffhand(actItem)) {
                    if (!unavailable.contains(actItem) && supply.beginItems(p, missingItems(actItem))) { cur = null; return 2; }
                    if (unavailable.add(actItem)) b.warn("No {} in the inventory or storage; skipping what needs it.", actItem);
                    giveUp(t, "no " + actItem);
                    return 0;
                }
                if (a == Act.CLEAR) {
                    b.startBreakAt(new BlockPos(t.x(), t.y(), t.z()));
                    step = 4;
                    ticks = 0;
                    return 0;
                }
                aim = aimFor(t, a);
                if (aim == null) {
                    if (++tries > 6) { giveUp(t, "no spot to reach it from"); return 0; }
                    GoalNear sg = tries % 2 == 1 ? spotGoal(t, a) : null;
                    b.dbg(String.format("extras no aim for %s @%d,%d,%d from %.2f,%.2f,%.2f try %d spot %s", a, t.x(), t.y(), t.z(),
                        CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY(), CACHE.getPlayerCache().getZ(), tries, sg));
                    goal = sg != null ? sg : standGoal(t, a, tries);
                    BARITONE.pathTo(goal);
                    step = 1;
                    ticks = 0;
                    return 0;
                }
                if (BARITONE.isActive()) BARITONE.stop();
                step = 2;
                ticks = 0;
            }
            case 1 -> {
                Act a = act;
                if (a != null && ticks % 5 == 0 && aimFor(t, a) != null) { if (BARITONE.isActive()) BARITONE.stop(); step = 0; return 0; }
                if (BARITONE.isActive() && !b.arrivedAt(goal) && ticks < 20 * 30) return 0;
                if (BARITONE.isActive()) BARITONE.stop();
                if (ticks < 15) return 0;
                step = 0;
            }
            case 2 -> {
                Act a = act;
                if (a == null) { step = 0; return 0; }
                if (!hold(a)) { if (ticks > 60) step = 0; return 0; }
                aim = aimFor(t, a);
                if (aim == null) { step = 0; return 0; }
                look(aim);
                if (ticks < 3) return 0;
                if (Math.abs(wrap(BOT.getLastYaw() - aim.yaw())) > 1.5 || Math.abs(BOT.getLastPitch() - aim.pitch()) > 1.5) {
                    if (ticks > 40) step = 0;
                    return 0;
                }
                b.dbg("extras " + a + " " + t.kind() + " @" + t.x() + "," + t.y() + "," + t.z() + (actItem != null ? " with " + actItem : ""));
                aim.fire().run();
                step = 3;
                ticks = 0;
            }
            case 3 -> {
                if (aim != null) look(aim);
                int wait = act == Act.TURN || act == Act.PUT ? 6 : 12;
                if (ticks < wait) return 0;
                Act now = next(t);
                if (now == null) { done(t); clear(); return 0; }
                if (now == act && (act == Act.TURN || act == Act.PUT)) {
                    if (fails.merge(t, 1, Integer::sum) > 12) giveUp(t, act + " didn't take");
                    else step = 0;
                    return 0;
                }
                if (now == act && fails.merge(t, 1, Integer::sum) > 4) { giveUp(t, act + " didn't take"); return 0; }
                step = 0;
            }
            case 4 -> {
                Block bl = World.getBlock(t.x(), t.y(), t.z());
                if (bl.isAir() || World.isFluid(bl) || ticks > 200) step = 0;
            }
            default -> step = 0;
        }
        return 0;
    }

    private void done(Target t) {
        switch (t.kind()) {
            case SIGN -> textDone++;
            case FRAME -> frameDone++;
            default -> waterDone++;
        }
    }

    private void giveUp(Target t, String why) {
        given.add(t);
        b.warn("Leaving {} at {} {} {}: {}.", t.kind().name().toLowerCase(), t.x(), t.y(), t.z(), why);
        if (BARITONE.isActive()) BARITONE.stop();
        clear();
    }

    private Set<String> missingItems(String first) {
        Set<String> out = new HashSet<>();
        out.add(first);
        for (Target t : targets) {
            if (given.contains(t)) continue;
            Act a = next(t);
            String it = a == null ? null : itemFor(t, a);
            if (it != null && !unavailable.contains(it) && !b.haveItemNamed(it) && !inOffhand(it)) out.add(it);
            if (a == Act.FRAME && t.data() instanceof SchematicExtras.Frame f && f.item() != null
                && !unavailable.contains(f.item()) && !b.haveItemNamed(f.item()) && !inOffhand(f.item())) out.add(f.item());
        }
        return out;
    }

    private boolean inOffhand(String name) {
        return name.equals(itemName(CACHE.getPlayerCache().getPlayerInventory().get(45)));
    }

    private @Nullable Target pick() {
        BlockPos f = b.playerFeet();
        for (Kind k : Kind.values()) {
            Target best = null;
            double bd = Double.MAX_VALUE;
            for (Target t : targets) {
                if (t.kind() != k || given.contains(t) || next(t) == null) continue;
                double d = sq(t.x() - f.x()) + sq(t.y() - f.y()) * 2 + sq(t.z() - f.z()) + (k == Kind.WATER ? t.y() * 1000.0 : 0);
                if (d < bd) { bd = d; best = t; }
            }
            if (best != null) return best;
        }
        return null;
    }

    // ---------------------------------------------------------------- what's left to do on a target

    private @Nullable Act next(Target t) {
        return switch (t.kind()) {
            case SIGN -> nextSign(t, (SchematicExtras.Sign) t.data());
            case FRAME -> nextFrame(t, (SchematicExtras.Frame) t.data());
            case WATERLOG -> {
                int id = World.getBlockStateId(t.x(), t.y(), t.z());
                Block bl = BuildPlan.worldBlock(id);
                if (bl == null || bl.isAir()) yield null;
                String w = TargetState.propOf(id, bl, "waterlogged");
                yield w == null || w.equals("true") ? null : Act.WATERLOG;
            }
            case WATER -> {
                int id = World.getBlockStateId(t.x(), t.y(), t.z());
                Block bl = BuildPlan.worldBlock(id);
                if (bl == null || bl.isAir()) yield Act.WATER;
                if (bl.name().equals("bubble_column")) yield null;
                if (bl.name().equals("water")) yield "0".equals(TargetState.propOf(id, bl, "level")) ? null : Act.WATER;
                if (BLOCK_DATA.isReplaceable(id)) yield Act.WATER;
                yield bl.name().equals(CONFIG.client.extra.litematica.scaffoldItem) ? Act.CLEAR : null;
            }
        };
    }

    private @Nullable Act nextSign(Target t, SchematicExtras.Sign s) {
        Block bl = World.getBlock(t.x(), t.y(), t.z());
        if (!bl.name().contains("sign")) return null;
        CompoundTag nbt = signNbt(t.x(), t.y(), t.z());
        boolean waxed = nbt != null && nbt.get("is_waxed") instanceof NumberTag n && n.asInt() != 0;
        for (int i = 0; i < 2; i++) {
            boolean front = i == 0;
            SchematicExtras.Side want = front ? s.front() : s.back();
            SchematicExtras.Side have = SchematicExtras.side(nbt == null ? null : nbt.getCompoundTag(front ? "front_text" : "back_text"));
            Act a = null;
            if (!want.lines().equals(have.lines())) a = Act.TEXT;
            else if (want.hasText() && !want.color().equals(have.color())) a = Act.DYE;
            else if (want.hasText() && want.glow() != have.glow()) a = want.glow() ? Act.GLOW : Act.UNGLOW;
            if (a != null) {
                if (waxed) return null;
                actFront = front;
                return a;
            }
        }
        return s.waxed() && !waxed ? Act.WAX : null;
    }

    private @Nullable Act nextFrame(Target t, SchematicExtras.Frame f) {
        if (World.getBlock(t.x() - dir(f).x(), t.y() - dir(f).y(), t.z() - dir(f).z()).isAir()) return null;
        Entity e = frameAt(t, f);
        if (e == null) return Act.FRAME;
        ItemStack st = e.getMetadataValue(8, MetadataTypes.ITEM, ItemStack.class);
        String have = itemName(st);
        if (f.item() != null && have == null) return Act.PUT;
        if (f.item() == null || !f.item().equals(have)) return null;
        Integer rot = e.getMetadataValue(9, MetadataTypes.INT, Integer.class);
        return (rot == null ? 0 : rot) % 8 != f.rotation() ? Act.TURN : null;
    }

    private @Nullable String itemFor(Target t, Act a) {
        SchematicExtras.Sign s = t.data() instanceof SchematicExtras.Sign sg ? sg : null;
        return switch (a) {
            case DYE -> s == null ? null : (actFront ? s.front() : s.back()).color() + "_dye";
            case GLOW -> "glow_ink_sac";
            case UNGLOW -> "ink_sac";
            case WAX -> "honeycomb";
            case FRAME -> ((SchematicExtras.Frame) t.data()).glow() ? "glow_item_frame" : "item_frame";
            case PUT -> ((SchematicExtras.Frame) t.data()).item();
            case WATERLOG, WATER -> "water_bucket";
            default -> null;
        };
    }

    // ---------------------------------------------------------------- aiming

    private @Nullable Aim aimFor(Target t, Act a) {
        return aimFor(t, a, CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY(), CACHE.getPlayerCache().getZ());
    }

    private @Nullable GoalNear spotGoal(Target t, Act a) {
        BlockPos f = b.playerFeet();
        int[] best = null;
        double bd = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) for (int dy = -3; dy <= 3; dy++) for (int dz = -4; dz <= 4; dz++) {
            int sx = t.x() + dx, sy = t.y() + dy, sz = t.z() + dz;
            double d = sq(sx - f.x()) + sq(sy - f.y()) + sq(sz - f.z());
            if (d >= bd || !standable(sx, sy, sz)) continue;
            if (aimFor(t, a, sx + 0.5, sy, sz + 0.5) == null || aimFor(t, a, sx + 0.25, sy, sz + 0.25) == null
                || aimFor(t, a, sx + 0.75, sy, sz + 0.25) == null || aimFor(t, a, sx + 0.25, sy, sz + 0.75) == null
                || aimFor(t, a, sx + 0.75, sy, sz + 0.75) == null) continue;
            bd = d;
            best = new int[] {sx, sy, sz};
        }
        return best == null ? null : new GoalNear(best[0], best[1], best[2], 0);
    }

    private boolean standable(int x, int y, int z) {
        if (!LitematicaBuilder.clickable(x, y - 1, z, Direction.UP)) return false;
        if (vetoCells.contains(key(x, y, z)) || vetoCells.contains(key(x, y + 1, z))) return false;
        return passable(x, y, z) && passable(x, y + 1, z);
    }

    private static boolean passable(int x, int y, int z) {
        var boxes = BLOCK_DATA.getCollisionBoxesFromBlockStateId(World.getBlockStateId(x, y, z));
        return boxes == null || boxes.isEmpty();
    }

    private @Nullable Aim aimFor(Target t, Act a, double px, double py, double pz) {
        double ex = px, ey = py + EYE, ez = pz;
        double reach = CONFIG.client.extra.litematica.reach;
        return switch (a) {
            case TEXT, DYE, GLOW, UNGLOW, WAX -> {
                int id = World.getBlockStateId(t.x(), t.y(), t.z());
                Block bl = BuildPlan.worldBlock(id);
                if (bl == null) yield null;
                double[] c = signCenter(t, id, bl);
                float syaw = signYaw(id, bl);
                boolean front = a == Act.WAX || actFront;
                if (isFront(syaw, px - c[0], pz - c[2]) != front) yield null;
                if (dist(ex, ey, ez, c[0], c[1], c[2]) > reach) yield null;
                Direction face = horizontalToward(ex - c[0], ez - c[2]);
                float cx = (float) (c[0] - t.x()), cy = (float) (c[1] - t.y()), cz = (float) (c[2] - t.z());
                yield new Aim(yaw(c[0] - ex, c[2] - ez), pitch(c[0] - ex, c[1] - ey, c[2] - ez),
                    () -> BOT.getInteractions().placeAgainst(t.x(), t.y(), t.z(), face, cx, cy, cz));
            }
            case FRAME -> {
                SchematicExtras.Frame f = (SchematicExtras.Frame) t.data();
                Direction d = dir(f);
                int sx = t.x() - d.x(), sy = t.y() - d.y(), sz = t.z() - d.z();
                double fx = t.x() + 0.5 - d.x() * 0.5, fy = t.y() + 0.5 - d.y() * 0.5, fz = t.z() + 0.5 - d.z() * 0.5;
                if ((ex - fx) * d.x() + (ey - fy) * d.y() + (ez - fz) * d.z() < 0.1) yield null;
                if (dist(ex, ey, ez, fx, fy, fz) > reach) yield null;
                float yw = yaw(fx - ex, fz - ez), pt = pitch(fx - ex, fy - ey, fz - ez);
                var hit = RaycastHelper.blockRaycastFromPos(ex, ey, ez, yw, pt, reach + 0.5, false);
                if (!hit.hit() || hit.x() != sx || hit.y() != sy || hit.z() != sz) yield null;
                float cx = (float) (0.5 + d.x() * 0.5), cy = (float) (0.5 + d.y() * 0.5), cz = (float) (0.5 + d.z() * 0.5);
                yield new Aim(yw, pt, () -> BOT.getInteractions().placeAgainst(sx, sy, sz, d, cx, cy, cz));
            }
            case PUT, TURN -> {
                SchematicExtras.Frame f = (SchematicExtras.Frame) t.data();
                Entity e = frameAt(t, f);
                if (e == null) yield null;
                if (dist(ex, ey, ez, e.getX(), e.getY(), e.getZ()) > ENTITY_REACH) yield null;
                int eid = e.getEntityId();
                boolean off = a == Act.PUT && f.item() != null && !b.haveItemNamed(f.item()) && inOffhand(f.item());
                yield new Aim(yaw(e.getX() - ex, e.getZ() - ez), pitch(e.getX() - ex, e.getY() - ey, e.getZ() - ez),
                    () -> BOT.getInteractions().interactEntity(eid, 0f, 0f, 0f, false, off));
            }
            case WATERLOG -> aimAtCell(t.x(), t.y(), t.z(), ex, ey, ez, reach);
            case WATER -> aimBeside(t.x(), t.y(), t.z(), ex, ey, ez, reach);
            case CLEAR -> null;
        };
    }

    private static @Nullable Aim aimAtCell(int x, int y, int z, double ex, double ey, double ez, double reach) {
        double[] bx = {0, 0, 0, 1, 1, 1};
        var boxes = BLOCK_DATA.getCollisionBoxesFromBlockStateId(World.getBlockStateId(x, y, z));
        if (boxes != null && !boxes.isEmpty()) {
            bx = new double[] {1, 1, 1, 0, 0, 0};
            for (var cb : boxes) {
                bx[0] = Math.min(bx[0], cb.minX()); bx[1] = Math.min(bx[1], cb.minY()); bx[2] = Math.min(bx[2], cb.minZ());
                bx[3] = Math.max(bx[3], cb.maxX()); bx[4] = Math.max(bx[4], cb.maxY()); bx[5] = Math.max(bx[5], cb.maxZ());
            }
        }
        double cx0 = x + (bx[0] + bx[3]) / 2, cy0 = y + (bx[1] + bx[4]) / 2, cz0 = z + (bx[2] + bx[5]) / 2;
        double hx = (bx[3] - bx[0]) / 2 * 0.98, hy = (bx[4] - bx[1]) / 2 * 0.98, hz = (bx[5] - bx[2]) / 2 * 0.98;
        for (Direction f : Direction.values()) {
            double px0 = cx0 + f.x() * hx, py0 = cy0 + f.y() * hy, pz0 = cz0 + f.z() * hz;
            if ((ex - px0) * f.x() + (ey - py0) * f.y() + (ez - pz0) * f.z() <= 0) continue;
            for (double u : new double[] {0, -0.5, 0.5}) for (double v : new double[] {0, -0.5, 0.5}) {
                double qx = px0, qy = py0, qz = pz0;
                if (f.x() != 0) { qy += u * hy; qz += v * hz; } else if (f.y() != 0) { qx += u * hx; qz += v * hz; } else { qx += u * hx; qy += v * hy; }
                if (dist(ex, ey, ez, qx, qy, qz) > reach) continue;
                float yw = yaw(qx - ex, qz - ez), pt = pitch(qx - ex, qy - ey, qz - ez);
                var hit = RaycastHelper.blockRaycastFromPos(ex, ey, ez, yw, pt, reach, false);
                boolean clear = !hit.hit() || hit.x() == x && hit.y() == y && hit.z() == z
                    || hit.intersection() != null && dist(ex, ey, ez, hit.intersection().x(), hit.intersection().y(), hit.intersection().z()) >= dist(ex, ey, ez, qx, qy, qz) - 0.05;
                if (clear) {
                    return new Aim(yw, pt, () -> BOT.getInteractions().useItemFacing(yw, pt));
                }
            }
        }
        return null;
    }

    private static @Nullable Aim aimBeside(int x, int y, int z, double ex, double ey, double ez, double reach) {
        for (Direction d : new Direction[] {Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.DOWN}) {
            int nx = x - d.x(), ny = y - d.y(), nz = z - d.z();
            if (!LitematicaBuilder.clickable(nx, ny, nz, d)) continue;
            int nid = World.getBlockStateId(nx, ny, nz);
            Block nb = BuildPlan.worldBlock(nid);
            if (nb == null || TargetState.propOf(nid, nb, "waterlogged") != null) continue;
            double fx = x + 0.5 - d.x() * 0.5, fy = y + 0.5 - d.y() * 0.5, fz = z + 0.5 - d.z() * 0.5;
            if ((ex - fx) * d.x() + (ey - fy) * d.y() + (ez - fz) * d.z() < 0.05) continue;
            for (double u : new double[] {0, -0.3, 0.3}) for (double v : new double[] {0, -0.3, 0.3}) {
                double qx = fx, qy = fy, qz = fz;
                if (d.x() != 0) { qy += u; qz += v; } else if (d.y() != 0) { qx += u; qz += v; } else { qx += u; qy += v; }
                if (dist(ex, ey, ez, qx, qy, qz) > reach) continue;
                float yw = yaw(qx - ex, qz - ez), pt = pitch(qx - ex, qy - ey, qz - ez);
                var hit = RaycastHelper.blockRaycastFromPos(ex, ey, ez, yw, pt, reach, false);
                if (hit.hit() && hit.x() == nx && hit.y() == ny && hit.z() == nz && hit.direction() == d) {
                    return new Aim(yw, pt, () -> BOT.getInteractions().useItemFacing(yw, pt));
                }
            }
        }
        return null;
    }

    private GoalNear standGoal(Target t, Act a, int tries) {
        int dy = switch (tries % 4) { case 2 -> -1; case 3 -> 1; default -> 0; };
        switch (a) {
            case TEXT, DYE, GLOW, UNGLOW, WAX -> {
                int id = World.getBlockStateId(t.x(), t.y(), t.z());
                Block bl = BuildPlan.worldBlock(id);
                float syaw = bl != null ? signYaw(id, bl) : 0;
                boolean front = a == Act.WAX || actFront;
                double r = Math.toRadians(syaw);
                double vx = -Math.sin(r), vz = Math.cos(r);
                if (!front) { vx = -vx; vz = -vz; }
                return new GoalNear((int) Math.floor(t.x() + 0.5 + vx * 2.5), t.y() + dy, (int) Math.floor(t.z() + 0.5 + vz * 2.5), 1 + tries);
            }
            case FRAME, PUT, TURN -> {
                Direction d = dir((SchematicExtras.Frame) t.data());
                if (d == Direction.UP) return new GoalNear(t.x(), t.y() + Math.max(0, dy), t.z(), 2 + tries);
                if (d == Direction.DOWN) return new GoalNear(t.x(), t.y() - 2, t.z(), 2 + tries);
                return new GoalNear(t.x() + d.x() * 2, t.y() - 1 + Math.max(0, dy), t.z() + d.z() * 2, 1 + tries);
            }
            default -> {
                return new GoalNear(t.x(), t.y() + new int[] {1, 2, 0, 3}[tries % 4], t.z(), 4 + tries * 2);
            }
        }
    }

    private boolean hold(Act a) {
        if (a == Act.TURN) return true;
        if (a == Act.TEXT) {
            var inv = CACHE.getPlayerCache().getPlayerInventory();
            int held = 36 + CACHE.getPlayerCache().getHeldItemSlot();
            if (!applicator(inv.get(held))) return true;
            if (b.inventoryBusy()) return false;
            for (int s = 36; s <= 44; s++) {
                if (!applicator(inv.get(s))) { b.submitInv(new SetHeldItem(s - 36)); return false; }
            }
            return false;
        }
        String n = actItem;
        if (n == null) return true;
        if (a == Act.PUT && !b.haveItemNamed(n) && inOffhand(n)) return true;
        ItemData it = ItemRegistry.REGISTRY.get(n);
        return it != null && b.ensureHeld(it.id());
    }

    private boolean applicator(@Nullable ItemStack s) {
        String n = itemName(s);
        return n != null && (n.endsWith("_dye") || n.equals("glow_ink_sac") || n.equals("ink_sac") || n.equals("honeycomb"));
    }

    private void look(Aim a) {
        INPUTS.submit(InputRequest.builder().owner(b).priority(AbstractFieldModule.ACTION_PRIORITY).yaw(a.yaw()).pitch(a.pitch()).build());
    }

    // ---------------------------------------------------------------- sign editor

    void onOpenSignEditor(int x, int y, int z, boolean front) {
        SchematicExtras.Sign s = signsAt.get(key(x, y, z));
        if (s == null) return;
        List<String> lines = (front ? s.front() : s.back()).lines();
        Proxy.getInstance().getClient().send(new ServerboundSignUpdatePacket(x, y, z, lines.toArray(new String[0]), front));
        b.dbg("sign text " + (front ? "front" : "back") + " @" + x + "," + y + "," + z + ": " + String.join(" | ", lines));
    }

    private static @Nullable CompoundTag signNbt(int x, int y, int z) {
        var chunk = CACHE.getChunkCache().get(x >> 4, z >> 4);
        if (chunk == null) return null;
        synchronized (chunk.getBlockEntities()) {
            for (BlockEntityInfo be : chunk.getBlockEntities()) {
                if (be.getX() != (x & 15) || be.getY() != y || be.getZ() != (z & 15)) continue;
                try {
                    return be.getNbt() != null && MNBTIO.read(be.getNbt()) instanceof CompoundTag c ? c : null;
                } catch (Throwable e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static float signYaw(int id, Block bl) {
        String r = TargetState.propOf(id, bl, "rotation");
        if (r != null) return Integer.parseInt(r) * 22.5f;
        String f = TargetState.propOf(id, bl, "facing");
        if (f == null) return 0;
        return switch (f) { case "west" -> 90; case "north" -> 180; case "east" -> 270; default -> 0; };
    }

    private static double[] signCenter(Target t, int id, Block bl) {
        double cx = t.x() + 0.5, cy = t.y() + 0.5, cz = t.z() + 0.5;
        if (bl.name().contains("wall") && TargetState.propOf(id, bl, "rotation") == null) {
            String f = TargetState.propOf(id, bl, "facing");
            Direction d = f == null ? null : switch (f) {
                case "north" -> Direction.NORTH; case "south" -> Direction.SOUTH; case "west" -> Direction.WEST; default -> Direction.EAST; };
            if (d != null) { cx -= d.x() * 0.4375; cz -= d.z() * 0.4375; }
        }
        return new double[] {cx, cy, cz};
    }

    private static boolean isFront(float signYaw, double dx, double dz) {
        float pa = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90);
        return Math.abs(wrap(signYaw - pa)) <= 89;
    }

    // ---------------------------------------------------------------- frames

    private static Direction dir(SchematicExtras.Frame f) {
        return Direction.values()[Math.max(0, Math.min(5, f.facing()))];
    }

    private static @Nullable Entity frameAt(Target t, SchematicExtras.Frame f) {
        EntityType want = f.glow() ? EntityType.GLOW_ITEM_FRAME : EntityType.ITEM_FRAME;
        for (Entity e : CACHE.getEntityCache().snapshot()) {
            if (e.getEntityType() != want) continue;
            if ((int) Math.floor(e.getX()) != t.x() || (int) Math.floor(e.getY()) != t.y() || (int) Math.floor(e.getZ()) != t.z()) continue;
            if (e.getObjectData() instanceof org.geysermc.mcprotocollib.protocol.data.game.entity.object.Direction d && d.ordinal() != f.facing()) continue;
            return e;
        }
        return null;
    }

    private static @Nullable String itemName(@Nullable ItemStack s) {
        if (s == null || s.getAmount() <= 0) return null;
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d != null ? d.name() : null;
    }

    // ---------------------------------------------------------------- math

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private static Direction horizontalToward(double dx, double dz) {
        return Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? Direction.EAST : Direction.WEST) : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
    }

    private static float yaw(double dx, double dz) { return (float) Math.toDegrees(Math.atan2(-dx, dz)); }

    private static float pitch(double dx, double dy, double dz) { return (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))); }

    private static float wrap(float a) {
        a %= 360;
        if (a >= 180) a -= 360;
        if (a < -180) a += 360;
        return a;
    }

    private static double dist(double ax, double ay, double az, double bx, double by, double bz) {
        return Math.sqrt(sq(ax - bx) + sq(ay - by) + sq(az - bz));
    }

    private static double sq(double v) { return v * v; }
}
