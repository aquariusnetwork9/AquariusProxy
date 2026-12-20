package com.aquarius.feature.litematica;

import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.aquarius.Globals.BLOCK_DATA;

/**
 * A schematic placed at a world origin, as an ordered placement queue tracked against the live world.
 *
 * <p><b>Order:</b> layer by layer, bottom up. Within a layer the cells are swept row by row from the schematic's
 * north-west corner, alternating direction each row (a "lawnmower" sweep), so the bot works outward from one corner
 * and walks the shortest path along each row.
 *
 * <p><b>Done</b> means the world block is the target in its exact state (orientation, half, axis, ...), ignoring only
 * properties the world derives itself (see {@link TargetState}). The plan is resume-safe: anything already right is
 * skipped, so a half-built structure or a reloaded schematic picks up where it left off. A cell can be skipped (out of
 * material, unplaceable) so a run can finish and report what's left.
 */
public final class BuildPlan {

    /** One target placement in absolute world coordinates. */
    public record Placement(int x, int y, int z, PaletteEntry entry) {
        public @Nullable TargetState target() { return entry.target(); }
    }

    private final List<Placement> placements;
    private final Long2ObjectOpenHashMap<Placement> byPos;
    private final Set<Placement> skipped = new HashSet<>();
    private final Set<Placement> accepted = new HashSet<>();   // placed, but a detail couldn't be set: count as done
    private final int minX, minY, minZ, maxX, maxY, maxZ;
    private int layerCursor;               // index of the first placement of the lowest unfinished layer

    public BuildPlan(Schematic schematic, int originX, int originY, int originZ) {
        List<Placement> list = new ArrayList<>(schematic.blocks().size());
        for (Schematic.BlockEntry b : schematic.blocks()) {
            if (!b.entry().placeable()) continue;
            list.add(new Placement(originX + b.x(), originY + b.y(), originZ + b.z(), b.entry()));
        }
        // bottom-up; rows by Z; X alternates per row (serpentine from the north-west corner)
        list.sort(Comparator.comparingInt(Placement::y)
            .thenComparingInt(Placement::z)
            .thenComparingInt(p -> ((p.z() - originZ) & 1) == 0 ? p.x() : -p.x()));
        this.placements = list;
        this.byPos = new Long2ObjectOpenHashMap<>(list.size());
        for (Placement p : list) byPos.put(key(p.x(), p.y(), p.z()), p);
        this.minX = originX;
        this.minY = originY;
        this.minZ = originZ;
        this.maxX = originX + schematic.sizeX() - 1;
        this.maxY = originY + schematic.sizeY() - 1;
        this.maxZ = originZ + schematic.sizeZ() - 1;
    }

    static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    // ------------------------------------------------------------------ world checks

    /** World state id at a cell. */
    public static int worldState(int x, int y, int z) {
        return World.getBlockStateId(x, y, z);
    }

    public static @Nullable Block worldBlock(int stateId) {
        return BLOCK_DATA.getBlockDataFromBlockStateId(stateId);
    }

    /** Fully done: exact state, including right-click properties (open doors, repeater delay, ...). */
    public boolean done(Placement p) {
        if (accepted.contains(p) && !World.getBlock(p.x(), p.y(), p.z()).isAir()) return true;
        TargetState t = p.target();
        if (t == null) return true;                     // unknown block: nothing we can check / place
        int id = worldState(p.x(), p.y(), p.z());
        Block b = worldBlock(id);
        if (soilVariant(t, b)) return true;
        return t.matches(id, b, true) && chestJoin(p, t, id, b) != Join.WRONG;
    }

    private static boolean soilVariant(TargetState t, @Nullable Block b) {
        if (b == null) return false;
        String n = t.blockName();
        return (n.equals("grass_block") || n.equals("podzol") || n.equals("mycelium") || n.equals("dirt_path") || n.equals("farmland"))
            && b.name().equals("dirt") || n.equals("dirt") && b.name().equals("grass_block");
    }

    private enum Join { OK, PENDING, WRONG }

    /**
     * Double-chest halves: left/right isn't something a single placement sets — the first half goes down single and
     * turns into a half when its partner joins it. PENDING while the partner isn't placed yet; WRONG when the halves
     * ended up joined to the wrong chest (or not at all) with the partner there.
     */
    private Join chestJoin(Placement p, TargetState t, int id, @Nullable Block b) {
        String want = t.prop("type");
        if (want == null || b == null || !t.blockName().endsWith("chest") || !b.name().equals(t.blockName())) return Join.OK;
        String actual = TargetState.propOf(id, b, "type");
        if (want.equals(actual)) return Join.OK;
        Direction pd = chestPartnerDir(t);
        if (pd == null) return Join.WRONG;                                   // wants single but got joined
        Placement partner = at(p.x() + pd.x(), p.y(), p.z() + pd.z());
        int pid = worldState(p.x() + pd.x(), p.y(), p.z() + pd.z());
        Block pb = worldBlock(pid);
        boolean partnerThere = pb != null && pb.name().equals(t.blockName());
        if ("single".equals(actual) && !partnerThere) return partner != null && skipped.contains(partner) ? Join.OK : Join.PENDING;
        return Join.WRONG;
    }

    /** Where a double-chest half's partner is (left: clockwise of its facing, right: counter-clockwise), else null. */
    public static @Nullable Direction chestPartnerDir(TargetState t) {
        String type = t.prop("type"), facing = t.prop("facing");
        if (type == null || facing == null || type.equals("single")) return null;
        Direction f = PlacementSolver.dir(facing);
        boolean left = type.equals("left");
        return switch (f) {
            case NORTH -> left ? Direction.EAST : Direction.WEST;
            case EAST -> left ? Direction.SOUTH : Direction.NORTH;
            case SOUTH -> left ? Direction.WEST : Direction.EAST;
            case WEST -> left ? Direction.NORTH : Direction.SOUTH;
            default -> null;
        };
    }

    /** Placed in the right orientation, but a right-click property (open, delay, ...) still differs. */
    public boolean needsToggle(Placement p) {
        TargetState t = p.target();
        if (t == null) return false;
        int id = worldState(p.x(), p.y(), p.z());
        Block b = worldBlock(id);
        return t.matches(id, b, false) && !t.matches(id, b, true);
    }

    /** Something other than the target (or the target in the wrong state) occupies the cell. */
    public boolean wrongBlock(Placement p) {
        int id = worldState(p.x(), p.y(), p.z());
        Block b = worldBlock(id);
        if (b == null || b.isAir() || BLOCK_DATA.isReplaceable(id)) return false;
        TargetState t = p.target();
        if (t != null && soilVariant(t, b)) return false;
        return t != null && (!t.matches(id, b, false) || chestJoin(p, t, id, b) == Join.WRONG);
    }

    // ------------------------------------------------------------------ queue

    public boolean isSkipped(Placement p) { return skipped.contains(p); }

    public void skip(Placement p) { skipped.add(p); }

    /** Put a skipped cell back in play (a second pass over cells the bot couldn't get to). */
    public void unskip(Placement p) { if (skipped.remove(p)) layerCursor = 0; }

    /** Accept a placed block as done although a detail (orientation / toggle) couldn't be set. */
    public void accept(Placement p) { accepted.add(p); }

    public int acceptedCount() { return accepted.size(); }

    public void unskipAll() { skipped.clear(); layerCursor = 0; }

    private boolean open(Placement p) { return !skipped.contains(p) && !done(p) && ready(p); }

    /**
     * Redstone-safe order. Stage 0: everything except power sources (redstone blocks, torches, levers that are on)
     * and observers. Stage 1: power sources (so the circuit settles into its resting state with nothing able to
     * fire). Stage 2: observers, each once the block it watches is final (an observer placed into a settled circuit
     * doesn't pulse; one placed earlier fires as soon as wire it watches gets powered). Blocks that stand on / hang
     * from another wait for it in every stage. Stage 3: anything left (a cycle / a skipped block).
     */
    private int stage = 0;

    private boolean ready(Placement p) {
        TargetState t = p.target();
        if (t == null) return true;
        if (stage >= 3) {
            Direction s = supportDir(t);
            if (s == null) return true;
            Placement sup = at(p.x() + s.x(), p.y() + s.y(), p.z() + s.z());
            return sup == null || done(sup);
        }
        String n = t.blockName();
        boolean deferredNow = stage == 0 && isPowerSource(t) || n.equals("observer") && stage < 2;
        if (deferredNow && openSides(p, null) > 1) return false;
        if (!deferredNow && closesLastSide(p)) return false;
        if (n.equals("observer") && t.prop("facing") != null) {
            // what it watches must be final first (a skipped one may still be placed by the second pass)
            Direction f = PlacementSolver.dir(t.prop("facing"));
            Placement w = at(p.x() + f.x(), p.y() + f.y(), p.z() + f.z());
            if (w != null && !done(w)) return false;
        }
        // blocks that need a block to stand on / hang from wait for it (wire on a redstone block that comes last)
        Direction s = supportDir(t);
        if (s != null) {
            Placement sup = at(p.x() + s.x(), p.y() + s.y(), p.z() + s.z());
            if (sup != null && !done(sup)) return false;
        }
        return true;
    }

    /** Where the block that holds {@code t} up is (down for floor-standing redstone parts, behind for wall-mounted). */
    private static @Nullable Direction supportDir(TargetState t) {
        String n = t.blockName();
        String face = t.prop("face"), facing = t.prop("facing");
        if (face != null && facing != null) {                              // buttons, levers, grindstones
            return switch (face) {
                case "floor" -> Direction.DOWN;
                case "ceiling" -> Direction.UP;
                default -> PlacementSolver.dir(facing).invert();
            };
        }
        if ((n.endsWith("lantern") || n.endsWith("_hanging_sign")) && "true".equals(t.prop("hanging")) || n.endsWith("_hanging_sign") && !n.contains("wall")) {
            return Direction.UP;
        }
        if ((n.contains("wall_") || n.equals("ladder") || n.equals("tripwire_hook")) && facing != null) {
            return PlacementSolver.dir(facing).invert();
        }
        if (n.equals("redstone_wire") || n.equals("repeater") || n.equals("comparator") || n.endsWith("rail")
            || n.endsWith("_carpet") || n.endsWith("pressure_plate") || n.equals("redstone_torch") || n.equals("torch")
            || n.equals("soul_torch") || n.endsWith("_door") || n.endsWith("_sign") && !n.contains("wall")
            || n.equals("flower_pot") || n.endsWith("_banner") && !n.contains("wall") || n.equals("snow")) {
            return Direction.DOWN;
        }
        return null;
    }

    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private int openSides(Placement d, @Nullable Placement except) {
        int open = 0;
        for (int[] s : SIDES) {
            int x = d.x() + s[0], y = d.y() + s[1], z = d.z() + s[2];
            if (except != null && except.x() == x && except.y() == y && except.z() == z) continue;
            int id = worldState(x, y, z);
            if (id == 0 || BLOCK_DATA.isReplaceable(id)) open++;
        }
        return open;
    }

    private boolean closesLastSide(Placement p) {
        for (int[] s : SIDES) {
            Placement d = at(p.x() + s[0], p.y() + s[1], p.z() + s[2]);
            if (d == null || skipped.contains(d) || done(d)) continue;
            TargetState dt = d.target();
            if (dt == null) continue;
            boolean deferred = stage == 0 && isPowerSource(dt) || dt.blockName().equals("observer") && stage < 2;
            if (deferred && openSides(d, p) == 0) return true;
        }
        return false;
    }

    static boolean isPowerSource(TargetState t) {
        String n = t.blockName();
        return n.equals("redstone_block") || n.equals("redstone_torch") || n.equals("redstone_wall_torch")
            || (n.equals("lever") && "true".equals(t.prop("powered")));
    }

    /**
     * Called when the current stage has run out of placeable cells. True if a later stage still has work (the bot
     * carries on), false when the build is really finished.
     */
    public boolean nextStage() {
        boolean pending = false, anyReady = false;
        for (Placement p : placements) {
            if (skipped.contains(p) || done(p)) continue;
            pending = true;
            if (ready(p)) { anyReady = true; break; }
        }
        if (!pending) return false;
        if (!anyReady) {
            if (stage >= 3) return false;
            stage++;
        }
        layerCursor = 0;
        return true;
    }

    public int stage() { return stage; }

    /** Y of the lowest layer that still has open (not done, not skipped) cells, or {@code Integer.MIN_VALUE}. */
    public int currentLayer() {
        while (layerCursor < placements.size()) {
            int y = placements.get(layerCursor).y();
            for (int i = layerCursor; i < placements.size() && placements.get(i).y() == y; i++) {
                if (open(placements.get(i))) return y;
            }
            while (layerCursor < placements.size() && placements.get(layerCursor).y() == y) layerCursor++;
        }
        return Integer.MIN_VALUE;
    }

    /** Recheck from the bottom (e.g. after a reconnect: something may have been broken). */
    public void rewind() { layerCursor = 0; }

    public boolean isComplete() { return currentLayer() == Integer.MIN_VALUE; }

    /** Open cells of the current layer, in sweep order. */
    public List<Placement> layerCells() {
        int y = currentLayer();
        List<Placement> out = new ArrayList<>();
        if (y == Integer.MIN_VALUE) return out;
        for (int i = layerCursor; i < placements.size() && placements.get(i).y() == y; i++) {
            Placement p = placements.get(i);
            if (open(p)) out.add(p);
        }
        return out;
    }

    /** First open cell of the current layer the caller can place (holds the item). */
    public @Nullable Placement next(Predicate<ItemData> haveItem) {
        for (Placement p : layerCells()) {
            ItemData it = p.entry().placeItem();
            if (it != null && haveItem.test(it)) return p;
        }
        return null;
    }

    public @Nullable Placement at(int x, int y, int z) { return byPos.get(key(x, y, z)); }

    public boolean inBox(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    public int minX() { return minX; }
    public int minY() { return minY; }
    public int minZ() { return minZ; }
    public int maxX() { return maxX; }
    public int maxY() { return maxY; }
    public int maxZ() { return maxZ; }

    // ------------------------------------------------------------------ progress + materials

    public int total() { return placements.size(); }

    public List<Placement> placements() { return java.util.Collections.unmodifiableList(placements); }

    public int doneCount() {
        int n = 0;
        for (Placement p : placements) if (done(p)) n++;
        return n;
    }

    public int skippedCount() { return skipped.size(); }

    /** Item -> count still needed over all open cells (current layer and above), highest first. */
    public List<Schematic.MaterialEntry> remainingMaterials() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = layerCursor; i < placements.size(); i++) {
            Placement p = placements.get(i);
            if (!open(p)) continue;
            ItemData it = p.entry().placeItem();
            if (it != null) counts.merge(it.name(), clicksFor(p), Integer::sum);
        }
        List<Schematic.MaterialEntry> out = new ArrayList<>();
        counts.forEach((k, v) -> out.add(new Schematic.MaterialEntry(k, v)));
        out.sort(Comparator.comparingInt(Schematic.MaterialEntry::count).reversed());
        return out;
    }

    /** Items needed by the open cells of the current layer only. */
    public Set<String> layerItems() {
        Set<String> out = new HashSet<>();
        for (Placement p : layerCells()) {
            ItemData it = p.entry().placeItem();
            if (it != null) out.add(it.name());
        }
        return out;
    }

    /** Skip up to {@code max} open cells that need {@code item} (in build order). Returns how many were skipped. */
    public int skipMissing(String item, int max) {
        int n = 0;
        for (int i = layerCursor; i < placements.size() && n < max; i++) {
            Placement p = placements.get(i);
            ItemData it = p.entry().placeItem();
            if (it != null && it.name().equals(item) && open(p)) { skipped.add(p); n++; }
        }
        return n;
    }

    /** Skipped cells, for the end-of-build report. */
    public List<Placement> skippedCells() { return new ArrayList<>(skipped); }

    private final Map<PaletteEntry, Integer> clicksCache = new java.util.HashMap<>();

    private int clicksFor(Placement p) {
        return clicksCache.computeIfAbsent(p.entry(), e -> {
            TargetState t = e.target();
            if (t == null) return 1;
            var rs = PlacementSolver.recipes(t);
            return rs.isEmpty() ? 1 : rs.get(0).clicks();
        });
    }

    /**
     * Item -> count needed by the next {@code maxCells} open cells in build order (current layer first, then up):
     * what the bot should carry for the next stretch of the build.
     */
    public Map<String, Integer> upcomingDemand(int maxCells) {
        Map<String, Integer> out = new LinkedHashMap<>();
        int n = 0;
        for (int i = layerCursor; i < placements.size() && n < maxCells; i++) {
            Placement p = placements.get(i);
            if (!open(p)) continue;
            ItemData it = p.entry().placeItem();
            if (it == null) continue;
            out.merge(it.name(), clicksFor(p), Integer::sum);
            n++;
        }
        return out;
    }

    /** The next up-to-{@code max} open placements (waypoint display; read-only). */
    public List<Placement> upcoming(int max) {
        List<Placement> out = new ArrayList<>(Math.min(max, 16));
        for (int i = layerCursor; i < placements.size() && out.size() < max; i++) {
            Placement p = placements.get(i);
            if (open(p)) out.add(p);
        }
        return out;
    }
}
