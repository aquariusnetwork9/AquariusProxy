package com.aquarius.module.impl;

import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.litematica.BuildPlan;
import com.aquarius.feature.litematica.TargetState;
import com.aquarius.feature.litematica.io.BuildSeries;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.pathfinder.util.ToolSet;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;
import com.aquarius.util.config.Config;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.jspecify.annotations.Nullable;
import com.aquarius.cache.data.inventory.Container;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.aquarius.Globals.*;

/**
 * Material supply for {@link LitematicaBuilder}: shulkers of build blocks kept in chests (usually double chests).
 *
 * <ul>
 *   <li><b>Index</b> — open every chest in the storage area once and read what each shulker holds from its item data
 *       (no placing). Loose stacks in the chests count too.</li>
 *   <li><b>Trip</b> — work out what the next stretch of the build needs ({@code demandWindow} cells in build order),
 *       subtract what the bot already has (loose and in carried shulkers), and greedily pick the shulkers that cover
 *       the most of the rest until the carry slots are full. Empties go into the empties chest first.</li>
 *   <li><b>Unpack</b> — at the build: place a carried shulker beside the bot (airplace, opening upward), take the
 *       stacks the current stretch needs into the free slots, break it and pick it back up.</li>
 *   <li><b>Kit</b> — at the storage: a shulker the bot only needs a little from is opened right there (placed beside
 *       the bot), the stacks taken, and the shulker broken and put back in its chest — it never leaves storage, so it
 *       doesn't use a carry slot and the rest of the fleet can still get at it.</li>
 * </ul>
 * <b>Craft</b> (optional, {@code craft on}): something the bot is out of that it can craft from what it carries
 * (logs into planks, planks into stairs, ...) is crafted on the spot by AutoCrafter instead of a storage trip; a
 * trip for something the storage hasn't got fetches what it's crafted from.
 * <b>Ender chest</b> (optional, {@code echest on}): a trip brings extra whole shulkers beyond the carry limit and puts
 * them in the bot's ender chest (placed beside it, then mined back with silk touch); at the build, a shulker it
 * needs that's in the ender chest is fetched from there instead of walking back to the storage.
 * In a series (fleet) build the bots share what they've seen in the chests ({@code storage.json} in the series
 * folder): a chest one bot read is known to all, so nobody indexes the whole storage again, and when a trip can't
 * find something only the chests nobody has looked into for a minute are read again.
 */
final class LitematicaSupply {
    enum Job { NONE, INDEX, TRIP, KIT, KITBACK, ECHEST, CRAFT, UNPACK, RETURN }

    private enum Visit { GOTO, OPEN, WORK, CLOSE }

    private enum Unpack { WALK, HOLD, AIM, PLACE, SETTLE, OPEN, TAKE, CLOSE, BREAK, PICKUP }

    /** One source of material in storage: a shulker (its contents) or a loose stack, at a chest slot. */
    record Src(BlockPos chest, int slot, boolean shulker, Map<String, Integer> items) {
        int total() { int n = 0; for (int v : items.values()) n += v; return n; }
    }

    private static final int PATH_TIMEOUT = 20 * 45;
    private static final int OPEN_TIMEOUT = 40;

    private final LitematicaBuilder b;
    private Job job = Job.NONE;
    private String status = "";

    // storage index
    private final List<Src> index = new ArrayList<>();
    private final Set<BlockPos> indexed = new HashSet<>();
    private boolean indexDone = false;
    private final ArrayDeque<BlockPos> toIndex = new ArrayDeque<>();

    // chest visit (index / trip)
    private @Nullable BlockPos visitPos;
    private Visit visit = Visit.GOTO;
    private int visitTicks = 0;
    private int openTries = 0;
    private @Nullable GoalNear goal;

    // trip
    private final LinkedHashMap<BlockPos, List<Src>> picks = new LinkedHashMap<>();
    private boolean depositPending = false;
    private int taken = 0;

    // unpack
    private Unpack un = Unpack.HOLD;
    private int unTicks = 0;
    private int unTries = 0;
    private @Nullable Map<String, Integer> unSig;
    private @Nullable BlockPos spot;
    private int shulkersBefore = 0;
    private Map<String, Integer> takeNeed = new HashMap<>();

    // kits (shulkers opened at the storage and put back)
    private record Kit(Map<String, Integer> sig, Map<String, Integer> want) {}
    private final Map<Src, Map<String, Integer>> kitWant = new HashMap<>();
    private final List<Kit> kitsHere = new ArrayList<>();
    private final List<Map<String, Integer>> kitBack = new ArrayList<>();
    private @Nullable BlockPos kitChest;
    private final Map<String, Integer> removed = new HashMap<>();
    private int kitTaken = 0;

    // ender chest (extra shulkers kept in it)
    private enum EchestWork { DEPOSIT, FETCH }
    private boolean echestJob = false;
    private EchestWork ecWork = EchestWork.FETCH;
    /** Filled shulkers in the bot's ender chest as of the last time it was opened. */
    private final List<Map<String, Integer>> echestKnown = new ArrayList<>();
    private final Set<Src> ecPicks = new HashSet<>();
    private final List<Map<String, Integer>> toEchest = new ArrayList<>();
    private final Set<String> fetchMust = new HashSet<>();
    private int echestBefore = 0;
    private int echestMoved = 0;
    private long echestOffUntil = 0;
    private @Nullable Boolean silkWas;

    // shared storage view (series fleets)
    /** When each chest (keyed by its canonical half) was last read, by this bot or — via the shared view — the fleet. */
    private final Map<BlockPos, Long> seenAt = new HashMap<>();
    private final Map<String, BuildSeries.ChestView> outbox = new HashMap<>();
    private volatile BuildSeries.@Nullable StorageView shared;
    private final AtomicBoolean ioBusy = new AtomicBoolean();
    private long lastPullMs = 0;
    private long lastMePushMs = 0;
    /** Shared views from before this are ignored (the storage was refilled since). */
    private long trustAfterMs = 0;
    private static final long SHARED_MAX_AGE_MS = 20 * 60_000L;
    private static final long REFRESH_AGE_MS = 60_000L;
    private static final ExecutorService STORAGE_IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "litematica-storage");
        t.setDaemon(true);
        return t;
    });

    LitematicaSupply(LitematicaBuilder b) { this.b = b; }

    Job job() { return job; }
    String status() { return job == Job.NONE ? "idle" : job + " " + status; }
    int indexedShulkers() { int n = 0; for (Src s : index) if (s.shulker()) n++; return n; }

    /** Need vs have, shortfalls first, with how much of each shortfall could be crafted from what's spare. */
    static String checkReport(Map<String, Integer> need, Map<String, Integer> have, String source, String scope) {
        Map<String, Integer> spare = new HashMap<>();
        for (var e : have.entrySet()) {
            int s = e.getValue() - need.getOrDefault(e.getKey(), 0);
            if (s > 0) spare.put(e.getKey(), s);
        }
        List<String> lines = new ArrayList<>();
        long needTotal = 0, shortTotal = 0, craftTotal = 0;
        List<Map.Entry<String, Integer>> order = new ArrayList<>(need.entrySet());
        order.sort((a, c) -> Integer.compare((c.getValue() - have.getOrDefault(c.getKey(), 0)), (a.getValue() - have.getOrDefault(a.getKey(), 0))));
        for (var e : order) {
            needTotal += e.getValue();
            int shortBy = e.getValue() - have.getOrDefault(e.getKey(), 0);
            if (shortBy <= 0) continue;
            int craft = 0;
            if (com.aquarius.feature.autocraft.RecipeBook.craftable(e.getKey())) {
                var plan = com.aquarius.feature.autocraft.CraftPlanner.plan(e.getKey(), shortBy, spare, Map.of(), 3, true);
                craft = Math.max(0, Math.min(shortBy, plan.produced));
                if (craft > 0) { spare.clear(); plan.end.forEach((k, v) -> { if (v > 0) spare.put(k, v); }); spare.remove(e.getKey()); }
            }
            shortTotal += shortBy;
            craftTotal += craft;
            lines.add(e.getKey() + " short " + shortBy + (craft > 0 ? " (" + craft + " craftable from spare stock)" : ""));
        }
        StringBuilder sb = new StringBuilder();
        sb.append(scope).append(": ").append(needTotal).append(" blocks of ").append(need.size()).append(" kinds, checked against ").append(source).append(". ");
        if (lines.isEmpty()) sb.append("Everything is in stock.");
        else {
            sb.append(lines.size()).append(" kind(s) short by ").append(shortTotal).append(" in all");
            if (craftTotal > 0) sb.append(", ").append(craftTotal).append(" of that craftable");
            sb.append(":\n");
            for (String l : lines) sb.append("  ").append(l).append('\n');
        }
        return sb.toString();
    }

    /** Everything this bot knows to be in the storage (shulker contents and loose stacks), by item. Any thread. */
    Map<String, Integer> storageTotals() {
        for (int tries = 0; tries < 5; tries++) {
            try {
                Map<String, Integer> m = new TreeMap<>();
                for (Src s : new ArrayList<>(index)) s.items().forEach((k, v) -> m.merge(k, v, Integer::sum));
                return m;
            } catch (ConcurrentModificationException ignored) { }
        }
        return Map.of();
    }

    void reset() { reset(false); }

    /** {@code refilled}: the storage may have changed by hand, so what the fleet saw before now isn't trusted. */
    void reset(boolean refilled) {
        job = Job.NONE;
        index.clear();
        indexed.clear();
        seenAt.clear();
        indexDone = false;
        scaffoldMissUntil = 0;
        toIndex.clear();
        picks.clear();
        kitsHere.clear();
        kitBack.clear();
        toEchest.clear();
        visitPos = null;
        spot = null;
        if (refilled) trustAfterMs = System.currentTimeMillis();
    }

    void cancel() {
        if (job == Job.NONE) return;
        if (job == Job.CRAFT) { b.endCraft(); craftItem = null; }
        job = Job.NONE;
        if (BARITONE.isActive()) BARITONE.stop();
        if (b.openContainerId() != 0) b.closeContainer();
    }

    /**
     * Something in the current layer can't be placed from loose stock. Unpack a carried shulker that has it, else go
     * on a storage trip (indexing the storage first). False if neither can help (then: missing-material handling).
     */
    boolean begin(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        Set<String> layer = p.layerItems();
        Map<String, Integer> loose = loose();
        Set<String> short_ = new HashSet<>();
        for (String it : layer) if (loose.getOrDefault(it, 0) == 0) short_.add(it);
        if (short_.isEmpty()) return false;
        if (startUnpack(p, short_)) return true;
        if (cfg.craftMissing) {
            if (startCraft(p, short_)) return true;
            Map<String, Integer> ings = ingredients(p, short_, true);
            if (!ings.isEmpty() && startUnpack(p, ings.keySet(), ings)) return true;   // what it's crafted from is in a carried shulker
        }
        if (echestHas(short_) && startEchest(p, EchestWork.FETCH, short_)) return true;
        if (!indexDone) {
            startIndex(cfg);
            if (job != Job.NONE) return true;
            if (!indexDone) return false;               // couldn't get there
            // the fleet had already read every chest: straight on to the trip
        }
        if (zeroTrips >= 2) {
            zeroTrips = 0;
            if (refresh(cfg)) return true;
            b.warn("Storage trips aren't getting anything (inventory full?).");
            return false;
        }
        if (startTrip(p, short_)) return true;
        return refresh(cfg);
    }

    private long lastIndexMs = 0;

    /**
     * Read again only the chests nobody (this bot or, in a fleet, any other) has looked into for a minute. False if
     * every chest is that fresh: then the storage really hasn't got it.
     */
    private boolean refresh(Config.Client.Extra.Litematica cfg) {
        applyShared();
        long now = System.currentTimeMillis();
        boolean any = false;
        for (BlockPos c : storageChests(cfg)) {
            if (now - seenAt.getOrDefault(canonical(c), 0L) <= REFRESH_AGE_MS) continue;
            indexed.remove(c);
            any = true;
        }
        if (!any) return false;
        indexDone = false;
        startIndex(cfg);
        return job != Job.NONE;
    }

    // ---------------------------------------------------------------- shared storage view

    private boolean sharing() { return b.seriesActive(); }

    private static String key(BlockPos c) { return c.x() + "," + c.y() + "," + c.z(); }

    private static @Nullable BlockPos parsePos(String k) {
        String[] a = k.split(",");
        if (a.length != 3) return null;
        try { return new BlockPos(Integer.parseInt(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2])); }
        catch (NumberFormatException e) { return null; }
    }

    /** Push our chest reads and pull the fleet's, every few seconds, off the game thread. */
    private void shareTick() {
        if (!sharing()) return;
        long now = System.currentTimeMillis();
        if (now - lastPullMs < 3000 && outbox.isEmpty() || now - lastPullMs < 500) return;
        if (!ioBusy.compareAndSet(false, true)) return;
        lastPullMs = now;
        Map<String, BuildSeries.ChestView> push = new HashMap<>(outbox);
        outbox.clear();
        Path dir = b.seriesDir();
        // what this bot holds and still needs, for the fleet's material check (every 15 s is plenty)
        BuildSeries.BotView me = null;
        if (now - lastMePushMs > 15_000) {
            lastMePushMs = now;
            me = new BuildSeries.BotView();
            me.seen = now;
            me.part = CONFIG.client.extra.litematica.seriesPart;
            Map<String, Integer> hold = new TreeMap<>(loose());
            carried().forEach((k, v) -> hold.merge(k, v, Integer::sum));
            for (var sig : echestKnown) sig.forEach((k, v) -> hold.merge(k, v, Integer::sum));
            me.holding.putAll(hold);
            BuildPlan p = b.plan();
            if (p != null) me.remaining.putAll(p.upcomingDemand(Integer.MAX_VALUE));
        }
        BuildSeries.BotView meF = me;
        String name = b.fleetName();
        STORAGE_IO.execute(() -> {
            try {
                if (!push.isEmpty() || meF != null) BuildSeries.writeStorage(dir, push, name, meF);
                shared = BuildSeries.readStorage(dir);
            } catch (Exception ignored) {
                // a busy or half-written file: next round
            } finally {
                ioBusy.set(false);
            }
        });
    }

    /** Take in the chests another bot of the fleet has read more recently than this one. */
    private void applyShared() {
        if (!sharing()) return;
        var v = shared;
        if (v == null) {
            try { v = shared = BuildSeries.readStorage(b.seriesDir()); } catch (Exception e) { return; }
        }
        long now = System.currentTimeMillis();
        for (var e : v.chests.entrySet()) {
            BuildSeries.ChestView cv = e.getValue();
            if (cv == null || cv.slots == null || cv.seen < trustAfterMs || now - cv.seen > SHARED_MAX_AGE_MS) continue;
            BlockPos at = parsePos(e.getKey());
            if (at == null || cv.seen <= seenAt.getOrDefault(at, 0L)) continue;
            if (!World.isChunkLoadedBlockPos(at.x(), at.z()) || !isStorageBlock(at)) continue;
            index.removeIf(s -> s.chest().equals(at));
            for (var sl : cv.slots) if (sl.items != null && !sl.items.isEmpty()) index.add(new Src(at, sl.slot, sl.shulker, new TreeMap<>(sl.items)));
            seenAt.put(at, cv.seen);
            indexed.add(at);
            BlockPos pt = partner(at);
            if (pt != null) indexed.add(pt);
        }
    }

    /** The other half of a double chest, from the block state (left/right + facing); null for a single one. */
    private static @Nullable BlockPos partner(BlockPos c) {
        var bl = World.getBlock(c.x(), c.y(), c.z());
        if (!bl.name().endsWith("chest")) return null;
        int id = World.getBlockStateId(c.x(), c.y(), c.z());
        String type = TargetState.propOf(id, bl, "type"), facing = TargetState.propOf(id, bl, "facing");
        if (type == null || facing == null || type.equals("single")) return null;
        boolean left = type.equals("left");
        int dx = 0, dz = 0;
        switch (facing) {
            case "north" -> dx = left ? 1 : -1;
            case "east" -> dz = left ? 1 : -1;
            case "south" -> dx = left ? -1 : 1;
            case "west" -> dz = left ? -1 : 1;
            default -> { return null; }
        }
        BlockPos p = new BlockPos(c.x() + dx, c.y(), c.z() + dz);
        return isStorageBlock(p) ? p : null;
    }

    /** One position per chest: the lower (x, then z) half of a double chest. */
    private static BlockPos canonical(BlockPos c) {
        BlockPos p = partner(c);
        if (p == null) return c;
        return p.x() < c.x() || p.x() == c.x() && p.z() < c.z() ? p : c;
    }

    private final ArrayDeque<BlockPos> returnTo = new ArrayDeque<>();

    private boolean returnable(@Nullable ItemStack st) {
        if (st == null || st == Container.EMPTY_STACK) return false;
        if (b.isShulkerBox(st)) return !b.isEmptyShulker(st);
        String n = b.itemName(st);
        if (n == null) return false;
        var cfg = CONFIG.client.extra.litematica;
        if (n.equals(cfg.scaffoldItem) || n.endsWith("_pickaxe") || n.endsWith("_axe") || n.endsWith("_shovel") || n.endsWith("_sword")
            || n.endsWith("_hoe") || n.endsWith("_helmet") || n.endsWith("_chestplate") || n.endsWith("_leggings") || n.endsWith("_boots")
            || n.equals("totem_of_undying") || n.equals("elytra") || n.equals("shears") || n.equals("flint_and_steel") || n.contains("apple")
            || n.equals("ender_chest") || n.equals("ender_pearl") || n.endsWith("_bread") || n.equals("bread") || n.startsWith("cooked_")) return false;
        return com.aquarius.mc.block.BlockRegistry.REGISTRY.get(n) != null || n.equals("redstone") || n.endsWith("_seeds");
    }

    boolean beginReturn() {
        var cfg = CONFIG.client.extra.litematica;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        boolean any = false;
        for (int i = 9; i <= 44; i++) if (returnable(inv.get(i)) || b.isEmptyShulker(inv.get(i))) { any = true; break; }
        if (!any) return false;
        returnTo.clear();
        if (cfg.emptiesSet) returnTo.add(new BlockPos(cfg.emptiesX, cfg.emptiesY, cfg.emptiesZ));
        List<BlockPos> chests = new ArrayList<>(storageChests(cfg));
        BlockPos at = b.playerFeet();
        chests.sort(java.util.Comparator.comparingDouble(c -> dist2(at, c)));
        returnTo.addAll(chests);
        if (returnTo.isEmpty()) return false;
        b.info("Part done: taking leftovers back to storage.");
        job = Job.RETURN;
        beginVisit(returnTo.removeFirst());
        status = "returning leftovers";
        return true;
    }

    private void returnTick(Config.Client.Extra.Litematica cfg) {
        BlockPos at = visitPos;
        boolean empties = cfg.emptiesSet && at != null && at.equals(new BlockPos(cfg.emptiesX, cfg.emptiesY, cfg.emptiesZ));
        Boolean r = visitTick(c -> {
            if (b.inventoryBusy()) return false;
            int slot = b.findContainerSlot(c, x -> x == Container.EMPTY_STACK) < 0 ? -1
                : empties ? b.findPlayerWindowSlot(c, b::isEmptyShulker) : b.findPlayerWindowSlot(c, st -> returnable(st) || b.isEmptyShulker(st));
            if (slot < 0) {
                if (!empties && at != null) readChest(at, c);
                return true;
            }
            b.shiftClick(c, slot);
            return false;
        });
        if (r == null) return;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        boolean left = false;
        for (int i = 9; i <= 44; i++) if (returnable(inv.get(i)) || b.isEmptyShulker(inv.get(i))) { left = true; break; }
        if (!left || returnTo.isEmpty()) {
            if (left) b.warn("Storage is full: kept some leftovers.");
            job = Job.NONE;
            return;
        }
        beginVisit(returnTo.removeFirst());
    }

    private int zeroTrips = 0;

    boolean beginItems(BuildPlan p, Set<String> want) {
        var cfg = CONFIG.client.extra.litematica;
        if (startUnpack(p, want)) return true;
        if (!indexDone) { startIndex(cfg); if (job != Job.NONE) return true; if (!indexDone) return false; }
        if (startTrip(p, want)) return true;
        return refresh(cfg);
    }

    boolean beginScaffold(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        if (loose().getOrDefault(cfg.scaffoldItem, 0) >= 48) return false;
        if (System.currentTimeMillis() < scaffoldMissUntil) return false;
        Set<String> want = Set.of(cfg.scaffoldItem);
        if (startUnpack(p, want)) return true;
        if (!indexDone) { startIndex(cfg); if (job != Job.NONE) return true; if (!indexDone) return false; }
        if (startTrip(p, want)) return true;
        // storage has none: re-read it only when nearly out (walking back for a top-up is costly), then back off
        if (loose().getOrDefault(cfg.scaffoldItem, 0) < 8 && refresh(cfg)) return true;
        scaffoldMissUntil = System.currentTimeMillis() + 300_000;
        b.warn("No {} left in storage; carrying on with what's carried (checking again in 5 min).", cfg.scaffoldItem);
        return false;
    }

    private long scaffoldMissUntil = 0;

    /** Drive the current job one tick. False once it has finished (or given up): the builder takes over again. */
    boolean tick(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        shareTick();
        if (job != Job.NONE && b.flying()) { b.flightTick(); return true; }    // elytra leg to / from storage
        switch (job) {
            case INDEX -> indexTick(cfg, p);
            case TRIP -> tripTick(cfg, p);
            case KIT, ECHEST, UNPACK -> unpackTick(cfg, p);
            case CRAFT -> craftTick();
            case KITBACK -> kitBackTick(p);
            case RETURN -> returnTick(cfg);
            default -> { }
        }
        return job != Job.NONE;
    }

    // ---------------------------------------------------------------- index

    private @Nullable BlockPos approach;
    private int approachTicks = 0;

    private void startIndex(Config.Client.Extra.Litematica cfg) {
        if (cfg.storageSet) {
            int cx = (cfg.storageX1 + cfg.storageX2) / 2, cz = (cfg.storageZ1 + cfg.storageZ2) / 2;
            BlockPos c = new BlockPos(cx, Math.max(cfg.storageY1, cfg.storageY2), cz);
            boolean loaded = World.isChunkLoadedBlockPos(cfg.storageX1, cfg.storageZ1) && World.isChunkLoadedBlockPos(cfg.storageX2, cfg.storageZ2);
            if (!loaded || b.distToBot(c) > 64) {
                approach = c;
                approachTicks = 0;
                goal = b.pathToNear(c);
                job = Job.INDEX;
                status = "walking to storage";
                b.info("Walking to the storage area first.");
                return;
            }
        }
        approach = null;
        startIndexNear(cfg);
    }

    private void startIndexNear(Config.Client.Extra.Litematica cfg) {
        applyShared();                                  // what the fleet has already read needn't be opened again
        toIndex.clear();
        for (BlockPos c : storageChests(cfg)) if (!indexed.contains(c)) toIndex.add(c);
        if (toIndex.isEmpty()) { indexDone = true; lastIndexMs = System.currentTimeMillis(); job = Job.NONE; return; }
        // nearest first, then walk the list in order of proximity to the last one
        List<BlockPos> sorted = new ArrayList<>(toIndex);
        toIndex.clear();
        BlockPos at = b.playerFeet();
        while (!sorted.isEmpty()) {
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (BlockPos c : sorted) { double d = dist2(at, c); if (d < bd) { bd = d; best = c; } }
            sorted.remove(best);
            toIndex.add(best);
            at = best;
        }
        b.info("Indexing storage: {} chest(s) to look through.", toIndex.size());
        job = Job.INDEX;
        nextIndexChest();
    }

    private void nextIndexChest() {
        applyShared();
        while (!toIndex.isEmpty() && indexed.contains(toIndex.peekFirst())) toIndex.removeFirst();
        if (toIndex.isEmpty()) {
            indexDone = true;
            lastIndexMs = System.currentTimeMillis();
            job = Job.NONE;
            b.info("Storage indexed: {} shulker(s), {} source(s) in {} chest(s).", indexedShulkers(), index.size(), indexed.size());
            return;
        }
        beginVisit(toIndex.removeFirst());
        status = "indexing " + visitPos + " (" + toIndex.size() + " left)";
    }

    private void indexTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        if (approach != null) {
            approachTicks++;
            boolean loaded = World.isChunkLoadedBlockPos(cfg.storageX1, cfg.storageZ1) && World.isChunkLoadedBlockPos(cfg.storageX2, cfg.storageZ2);
            if (loaded && b.distToBot(approach) <= 48 || approachTicks > 20 * 180) {
                if (BARITONE.isActive()) BARITONE.stop();
                BlockPos was = approach;
                approach = null;
                if (approachTicks > 20 * 180 && !loaded) { b.warn("Couldn't get to the storage area at {}.", was); job = Job.NONE; return; }
                toIndex.clear();
                startIndexNear(cfg);
                return;
            }
            if (approachTicks == 1 && b.flyNear(approach)) return;
            if (!BARITONE.isActive() && approachTicks % 40 == 0) goal = b.pathToNear(approach);
            return;
        }
        Boolean r = visitTick(c -> {
            readChest(visitPos, c);                     // marks both halves of a double chest read
            return true;
        });
        if (r == null) return;                          // still visiting
        if (!r) indexed.add(visitPos);                  // couldn't reach / open it: don't retry this round
        nextIndexChest();
    }

    private void readChest(BlockPos clicked, Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        BlockPos at = canonical(clicked);
        BlockPos pt = partner(clicked);
        index.removeIf(s -> s.chest().equals(at) || s.chest().equals(clicked));
        List<BuildSeries.Slot> view = new ArrayList<>();
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (s == null || s == Container.EMPTY_STACK) continue;
            Src src = null;
            if (b.isShulkerBox(s) && !b.isEmptyShulker(s)) {
                src = new Src(at, i, true, contents(s));
            } else {
                String n = b.itemName(s);
                if (n != null) src = new Src(at, i, false, Map.of(n, s.getAmount()));
            }
            if (src == null) continue;
            index.add(src);
            view.add(new BuildSeries.Slot(i, src.shulker(), src.items()));
        }
        long now = System.currentTimeMillis();
        seenAt.put(at, now);
        indexed.add(at);
        indexed.add(clicked);
        if (pt != null) indexed.add(pt);
        if (sharing()) outbox.put(key(at), new BuildSeries.ChestView(now, b.fleetName(), chestSlots, view));
    }

    // ---------------------------------------------------------------- trip

    private int tripsWithoutProgress = 0;
    private int lastTripDone = -1;
    private long tripsPausedUntil = 0;

    private boolean startTrip(BuildPlan p, Set<String> mustHave) {
        var cfg = CONFIG.client.extra.litematica;
        // a trip that changes nothing would just be made again: after 4 in a row with nothing placed, back off
        long nowT = System.currentTimeMillis();
        if (nowT < tripsPausedUntil) return false;
        int done = p.doneCount();
        tripsWithoutProgress = done == lastTripDone ? tripsWithoutProgress + 1 : 0;
        lastTripDone = done;
        if (tripsWithoutProgress >= 4) {
            tripsWithoutProgress = 0;
            tripsPausedUntil = nowT + 60_000;
            b.warn("Storage trips keep coming back without anything getting placed (short of {}); pausing trips for a minute.", String.join(", ", mustHave));
            return false;
        }
        applyShared();
        // a fleet bot plans for the whole rest of its part: one trip should cover as much of it as fits
        Map<String, Integer> need = new HashMap<>(p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow));
        for (var e : loose().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        for (var e : carried().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        for (var sig : echestKnown) for (var e : sig.entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        // what the current layer can't do without is wanted no matter how far down the window it sits
        for (String m : mustHave) need.merge(m, 64, Math::max);
        // something the storage hasn't got but can be crafted: fetch what it's made of instead
        Map<String, Set<String>> alt = new HashMap<>();
        if (cfg.craftMissing) {
            Map<String, Integer> stock = storageTotals();
            for (String m : mustHave) {
                if (stock.getOrDefault(m, 0) > 0) continue;
                Map<String, Integer> use = craftInputs(p, m, Math.max(64, need.getOrDefault(m, 0)), stock);
                if (use.isEmpty()) continue;
                use.forEach((k, v) -> need.merge(k, v, Integer::sum));
                alt.put(m, use.keySet());
            }
        }
        // extra whole shulkers that go into the ender chest (each needs a free slot until then)
        int ecCap = canEchest() ? Math.max(0, Math.min(cfg.enderChestShulkers, 27 - echestKnown.size())) : 0;
        int shulkerCap = cfg.carryShulkers > 0
            ? cfg.carryShulkers - countShulkers(false)
            : emptySlots() + countShulkers(true) - cfg.keepFreeSlots;     // empties leave before we take
        shulkerCap = Math.max(shulkerCap, 1);
        // loose stacks (from kits and loose chest stacks) go in the free slots; 2 stay free to open a kit shulker
        int slotCap = emptySlots() + countShulkers(true) - cfg.keepFreeSlots - 2;
        boolean kits = cfg.kitShulkers;

        picks.clear();
        kitWant.clear();
        ecPicks.clear();
        toEchest.clear();
        int ecN = 0;
        List<Src> pool = new ArrayList<>(index);
        // shulkers of each item left in storage: the ender chest only takes from what there's plenty of
        Map<String, Integer> copies = new HashMap<>();
        for (Src s : pool) if (s.shulker()) for (String k : s.items().keySet()) copies.merge(k, 1, Integer::sum);
        BlockPos from = b.playerFeet();
        int bulk = 0, kitN = 0, stacksN = 0;
        boolean coversMust = false;
        while (bulk + kitN + stacksN < 60) {
            Src best = null;
            double bestV = 0;
            boolean bestKit = false;
            for (Src s : pool) {
                double v = 0;
                int stacks = 0;
                for (var e : s.items().entrySet()) {
                    int u = Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0));
                    v += u;
                    stacks += (u + 63) / 64;
                }
                if (v <= 0) continue;
                boolean kit;
                if (!s.shulker()) {
                    if (slotCap < 1) continue;
                    kit = false;
                } else {
                    // only a little of it is wanted: take that much at the storage and leave the shulker there
                    // (in a fleet, nearly all of it: a whole shulker carried off is one the other bots can't use)
                    boolean little = v < s.total() * (sharing() ? 0.75 : 0.5);
                    if (kits && little && stacks <= slotCap) kit = true;
                    else if (bulk < shulkerCap) kit = false;
                    else if (!little && ecN < ecCap && slotCap > 0 && plenty(s, copies)) kit = false;   // for the ender chest
                    else if (kits && stacks <= slotCap) kit = true;
                    else continue;
                }
                for (String m : mustHave) if (s.items().containsKey(m)) v += 100000;   // the blocker first
                for (Set<String> a : alt.values()) for (String k : a) if (s.items().containsKey(k)) { v += 100000; break; }
                v /= 1 + Math.sqrt(dist2(from, s.chest())) / 100;                      // nearer chests on ties
                if (v > bestV) { bestV = v; best = s; bestKit = kit; }
            }
            if (best == null) break;
            pool.remove(best);
            Map<String, Integer> want = new TreeMap<>();
            int stacks = 0;
            for (var e : best.items().entrySet()) {
                int u = Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0));
                if (u > 0) { want.put(e.getKey(), u); stacks += (u + 63) / 64; }
            }
            if (bestKit) { kitWant.put(best, want); slotCap -= stacks; kitN++; }
            else if (best.shulker() && bulk >= shulkerCap) { ecPicks.add(best); ecN++; slotCap--; }
            else if (best.shulker()) bulk++;
            else { slotCap--; stacksN++; }
            for (var e : best.items().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
            if (best.shulker()) for (String k : best.items().keySet()) copies.merge(k, -1, Integer::sum);
            for (String m : mustHave) if (best.items().containsKey(m)) coversMust = true;
            for (Set<String> a : alt.values()) for (String k : a) if (best.items().containsKey(k)) coversMust = true;
            picks.computeIfAbsent(best.chest(), k -> new ArrayList<>()).add(best);
        }
        if (picks.isEmpty() || !coversMust) { picks.clear(); kitWant.clear(); return false; }

        depositPending = emptiesToDeposit(p) > 0;
        tripKeep.clear();
        tripKeep.addAll(p.layerItems());
        tripKeep.addAll(p.upcomingDemand(400).keySet());
        tripKeep.addAll(mustHave);
        tripMust.clear();
        tripMust.addAll(mustHave);
        taken = 0;
        kitTaken = 0;
        handBackDone = !cfg.handBack;
        job = Job.TRIP;
        b.info("Storage trip: {} shulker(s) to carry{}, {} to take from at the storage, {} loose stack(s); {} chest(s).",
            bulk, ecN > 0 ? " + " + ecN + " for the ender chest" : "", kitN, stacksN, picks.size());
        if (depositPending && cfg.emptiesSet) beginVisit(new BlockPos(cfg.emptiesX, cfg.emptiesY, cfg.emptiesZ));
        else nextPickChest();
        return true;
    }

    private void nextPickChest() {
        if (picks.isEmpty()) {
            job = Job.NONE;
            zeroTrips = taken == 0 && kitTaken == 0 ? zeroTrips + 1 : 0;
            futile.clear();
            b.info("Storage trip done: took {}{}.", taken, kitTaken > 0 ? ", " + kitTaken + " stack(s) out of shulkers left at the storage" : "");
            BuildPlan p = b.plan();
            if (!toEchest.isEmpty() && p != null && startEchest(p, EchestWork.DEPOSIT, Set.of())) return;
            toEchest.clear();
            return;
        }
        // nearest remaining chest
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos c : picks.keySet()) { double d = dist2(b.playerFeet(), c); if (d < bd) { bd = d; best = c; } }
        beginVisit(best);
        status = "fetching from " + best + " (" + picks.size() + " chest(s) left)";
    }

    private void tripTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        BlockPos at = visitPos;
        boolean emptiesVisit = depositPending && cfg.emptiesSet && at != null && at.equals(new BlockPos(cfg.emptiesX, cfg.emptiesY, cfg.emptiesZ))
            && !picks.containsKey(at);
        Boolean r = visitTick(c -> {
            if (b.inventoryBusy()) return false;
            if (depositPending) {                                             // empties out first
                Set<String> keep = p.layerItems();
                keep.addAll(p.upcomingDemand(CONFIG.client.extra.litematica.demandWindow).keySet());
                int slot = b.findPlayerWindowSlot(c, st -> b.isEmptyShulker(st) && !keep.contains(b.itemName(st)));
                if (slot >= 0 && b.findContainerSlot(c, s -> s == Container.EMPTY_STACK) >= 0) { b.shiftClick(c, slot); return false; }
                depositPending = false;
                if (emptiesVisit) return true;
            }
            if (!emptiesVisit && b.findContainerSlot(c, x -> x == Container.EMPTY_STACK) >= 0) {
                int back = b.findPlayerWindowSlot(c, st -> b.isShulkerBox(st) && !b.isEmptyShulker(st) && unneeded(st));
                if (back >= 0) { b.shiftClick(c, back); returned++; return false; }
            }
            if (!emptiesVisit && !handBackDone) { handBackDone = true; planHandBack(p); }
            List<Src> here = picks.get(at);
            if (here == null || here.isEmpty()) { if (!emptiesVisit) readChest(at, c); return true; }
            Map<String, Integer> kw = kitWant.get(here.get(0));
            if (kw != null) {                                                  // a kit: needs a slot now and its stacks later
                int wantStacks = 0;
                for (Kit k : kitsHere) for (int v : k.want().values()) wantStacks += (v + 63) / 64;
                if (emptyWindowSlots(c) < 2 + wantStacks) { here.remove(0); return false; }
                Src s = here.remove(0);
                int slot = matchSlot(c, s);
                if (slot >= 0) { b.shiftClick(c, slot); kitsHere.add(new Kit(s.items(), kw)); }
                index.remove(s);
                return false;
            }
            if (b.findEmptyPlayerWindowSlot(c) < 0) {
                int dep = depositable(c);
                if (dep >= 0 && b.findContainerSlot(c, x -> x == Container.EMPTY_STACK) >= 0) { b.shiftClick(c, dep); return false; }
                here.clear();
                readChest(at, c);
                return true;
            }
            Src s = here.remove(0);
            int slot = matchSlot(c, s);
            if (slot >= 0) { b.shiftClick(c, slot); taken++; if (ecPicks.contains(s)) toEchest.add(s.items()); }
            index.remove(s);
            return false;
        });
        if (r == null) return;
        if (emptiesVisit) { nextPickChest(); return; }
        if (!kitsHere.isEmpty() && at != null) { startKits(p, at); return; }
        picks.remove(at);
        nextPickChest();
    }

    // ---------------------------------------------------------------- kits (open at the storage, put back)

    private boolean handBackDone = true;

    private final Map<Map<String, Integer>, Boolean> craftUseCache = new HashMap<>();
    private long craftUseCacheAt = 0;

    /** With crafting on: something still to be placed (and not on hand) can be crafted from these items. */
    private boolean craftsSomethingNeeded(Map<String, Integer> items, BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        if (!cfg.craftMissing || items.isEmpty()) return false;
        long now = System.currentTimeMillis();
        if (now - craftUseCacheAt > 10_000) { craftUseCache.clear(); craftUseCacheAt = now; }
        Boolean c = craftUseCache.get(items);
        if (c != null) return c;
        boolean use = false;
        Map<String, Integer> demand = p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow), have = loose();
        com.aquarius.feature.autocraft.CraftPlanner.stations = hasItem("stonecutter");
        for (var e : demand.entrySet()) {
            if (items.containsKey(e.getKey()) || have.getOrDefault(e.getKey(), 0) >= e.getValue()) continue;
            if (!com.aquarius.feature.autocraft.RecipeBook.craftable(e.getKey())) continue;
            var plan = com.aquarius.feature.autocraft.CraftPlanner.plan(e.getKey(), 16, items, Map.of(), 3, true);
            if (plan.produced > 0) { use = true; break; }
        }
        craftUseCache.put(new TreeMap<>(items), use);
        return use;
    }

    // ---------------------------------------------------------------- crafting

    private @Nullable String craftItem;
    private int craftHadBefore = 0;
    private long craftDeadline = 0;
    private final Map<String, Long> craftFailed = new HashMap<>();

    /** Build materials still needed (the rest of the part / window): crafting must not use them up. */
    private Map<String, Integer> craftKeep(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        Map<String, Integer> keep = new HashMap<>(p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow));
        // what carried shulkers (and the ender chest) still hold covers that much of it: loose ones can be used up
        Map<String, Integer> stocked = new HashMap<>(carried());
        for (var sig : echestKnown) sig.forEach((k, v) -> stocked.merge(k, v, Integer::sum));
        stocked.forEach((k, v) -> keep.computeIfPresent(k, (kk, vv) -> Math.max(0, vv - v)));
        keep.put(cfg.scaffoldItem, Math.max(keep.getOrDefault(cfg.scaffoldItem, 0), 64));
        return keep;
    }

    private boolean hasItem(String name) { return countItemNamed(name) > 0; }

    /** What making {@code qty} of {@code item} would use from {@code avail} (empty if it can't be made from it). */
    private Map<String, Integer> craftInputs(BuildPlan p, String item, int qty, Map<String, Integer> avail) {
        if (!com.aquarius.feature.autocraft.RecipeBook.craftable(item)) return Map.of();
        com.aquarius.feature.autocraft.CraftPlanner.stations = hasItem("stonecutter");
        var plan = com.aquarius.feature.autocraft.CraftPlanner.plan(item, qty, avail, craftKeep(p), 3, true);
        if (plan.produced <= 0) return Map.of();
        if (plan.needsTable() && !hasItem("crafting_table")) return Map.of();
        Map<String, Integer> out = new HashMap<>();
        plan.consumed().forEach((k, v) -> { if (v > 0) out.put(k, v); });
        return out;
    }

    /** What the short items could be crafted from that's still in carried shulkers ({@code fromCarried}), and how much. */
    private Map<String, Integer> ingredients(BuildPlan p, Set<String> items, boolean fromCarried) {
        var cfg = CONFIG.client.extra.litematica;
        Map<String, Integer> avail = new HashMap<>(loose());
        if (fromCarried) carried().forEach((k, v) -> avail.merge(k, v, Integer::sum));
        Map<String, Integer> demand = p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow);
        Map<String, Integer> out = new HashMap<>();
        long now = System.currentTimeMillis();
        Map<String, Integer> lo = loose();
        for (String it : items) {
            if (now < craftFailed.getOrDefault(it, 0L)) continue;
            int want = Math.max(16, Math.min(demand.getOrDefault(it, 64), 64 * 6));
            Map<String, Integer> use = craftInputs(p, it, want, avail);
            for (var e : use.entrySet()) {
                int missing = e.getValue() - lo.getOrDefault(e.getKey(), 0);
                if (missing > 0) out.merge(e.getKey(), missing, Integer::sum);
            }
        }
        return out;
    }

    /** Craft the first short item that can be made from what's loose in the inventory. */
    private boolean startCraft(BuildPlan p, Set<String> short_) {
        var cfg = CONFIG.client.extra.litematica;
        long now = System.currentTimeMillis();
        Map<String, Integer> demand = p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow);
        Map<String, Integer> avail = loose();
        for (String it : short_) {
            if (now < craftFailed.getOrDefault(it, 0L)) continue;
            int want = Math.max(1, Math.min(demand.getOrDefault(it, 64), 64 * 6));
            if (!com.aquarius.feature.autocraft.RecipeBook.craftable(it)) continue;
            com.aquarius.feature.autocraft.CraftPlanner.stations = hasItem("stonecutter");
            var plan = com.aquarius.feature.autocraft.CraftPlanner.plan(it, want, avail, craftKeep(p), 3, true);
            if (plan.produced <= 0) continue;
            if (plan.needsTable() && !hasItem("crafting_table")) continue;
            int have = avail.getOrDefault(it, 0);
            Map<String, Integer> keep = craftKeep(p);
            keep.remove(it);
            if (!b.startCraft(it, have + plan.produced, keep, hasItem("stonecutter"))) return false;
            craftItem = it;
            craftHadBefore = have;
            craftDeadline = now + 90_000;
            job = Job.CRAFT;
            status = "crafting " + plan.produced + " " + it;
            b.info("Crafting {} {} from what it carries.", plan.produced, it);
            return true;
        }
        return false;
    }

    private void craftTick() {
        int st = b.craftState();
        if (st == 0 && System.currentTimeMillis() < craftDeadline) return;
        String it = craftItem;
        b.endCraft();
        int got = it == null ? 0 : loose().getOrDefault(it, 0) - craftHadBefore;
        if (it != null) {
            if (st == 0) b.warn("Crafting {} took too long; carrying on.", it);
            else if (st < 0 || got <= 0) b.warn("Couldn't craft {}{}.", it, st < 0 ? " (AutoCrafter stopped on a problem)" : "");
            else b.info("Crafted {} {}.", got, it);
            if (st != 1 || got <= 0) craftFailed.put(it, System.currentTimeMillis() + 120_000);
        }
        craftItem = null;
        job = Job.NONE;
    }

    /**
     * Hand back what this bot is sitting on: a carried shulker it needs less than half of for the rest of its stretch
     * (a fleet bot: its part) is opened here, the stacks it needs are taken and the shulker goes back in this chest,
     * where the other bots can get at it. Runs at the first chest of a trip.
     */
    private void planHandBack(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        Map<String, Integer> need = new HashMap<>(p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow));
        for (var e : loose().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        List<Map<String, Integer>> carriedSigs = new ArrayList<>();
        for (int i = 9; i <= 44; i++) if (b.isShulkerBox(inv.get(i)) && !b.isEmptyShulker(inv.get(i))) carriedSigs.add(contents(inv.get(i)));
        // the ones most of which is wanted keep their share of the need first
        carriedSigs.sort((x, y) -> Double.compare(wantedShare(y, need), wantedShare(x, need)));
        int free = emptySlots() - 4;
        int n = 0;
        for (Map<String, Integer> sig : carriedSigs) {
            Map<String, Integer> want = new TreeMap<>();
            int wantSum = 0, total = 0, stacks = 0;
            for (var e : sig.entrySet()) {
                total += e.getValue();
                int u = Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0));
                if (u > 0) { want.put(e.getKey(), u); wantSum += u; stacks += (u + 63) / 64; }
            }
            boolean keep = sig.containsKey(cfg.scaffoldItem) || wantSum == 0 || wantSum * 2 >= total || stacks > free;
            for (var e : want.entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
            if (keep) continue;
            kitsHere.add(new Kit(sig, want));
            free -= stacks;
            n++;
        }
        if (n > 0) b.info("Handing back {} shulker(s) after taking out what's needed from them.", n);
    }

    private static double wantedShare(Map<String, Integer> sig, Map<String, Integer> need) {
        int total = 0, want = 0;
        for (var e : sig.entrySet()) { total += e.getValue(); want += Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0)); }
        return total == 0 ? 0 : (double) want / total;
    }

    private void startKits(BuildPlan p, BlockPos chest) {
        kitChest = chest;
        kitBack.clear();
        nextKit(p);
    }

    private void nextKit(BuildPlan p) {
        while (!kitsHere.isEmpty()) {
            Kit k = kitsHere.remove(0);
            if (findShulker(k.sig()) < 0) continue;                           // didn't actually get it
            BlockPos sp = unpackSpot(p);
            if (sp == null) { kitBack.add(k.sig()); continue; }                // nowhere to open it here: back it goes
            unSig = k.sig();
            spot = sp;
            takeNeed = new HashMap<>(k.want());
            removed.clear();
            shulkersBefore = countShulkers(null);
            unTaken = 0;
            un = Unpack.HOLD;
            unTicks = 0;
            unTries = 0;
            goal = null;
            job = Job.KIT;
            status = "taking from a shulker at " + sp;
            return;
        }
        BlockPos chest = kitChest;
        if (kitBack.isEmpty() || chest == null) {
            if (chest != null) picks.remove(chest);
            job = Job.TRIP;
            nextPickChest();
            return;
        }
        job = Job.KITBACK;
        beginVisit(chest);
        status = "putting " + kitBack.size() + " shulker(s) back in " + chest;
    }

    private void kitBackTick(BuildPlan p) {
        BlockPos at = visitPos;
        Boolean r = visitTick(c -> {
            if (b.inventoryBusy()) return false;
            if (b.findContainerSlot(c, x -> x == Container.EMPTY_STACK) >= 0) {
                for (Iterator<Map<String, Integer>> it = kitBack.iterator(); it.hasNext(); ) {
                    Map<String, Integer> sig = it.next();
                    int slot = b.findPlayerWindowSlot(c, st -> b.isShulkerBox(st) && !b.isEmptyShulker(st) && contents(st).equals(sig));
                    it.remove();
                    if (slot >= 0) { b.shiftClick(c, slot); return false; }
                }
            }
            if (at != null) readChest(at, c);
            return true;
        });
        if (r == null) return;
        if (!kitBack.isEmpty()) b.warn("Couldn't put {} shulker(s) back in {}; carrying them.", kitBack.size(), at);
        kitBack.clear();
        if (kitChest != null) picks.remove(kitChest);
        job = Job.TRIP;
        nextPickChest();
    }

    /** The unpack (or kit) is over, whichever way: a kit goes on to the next one, an unpack hands back to the builder. */
    private void unpackEnded() {
        spot = null;
        if (silkWas != null) { CONFIG.client.extra.pathfinder.preferSilkTouch = silkWas; silkWas = null; }
        if (job == Job.ECHEST) {
            echestJob = false;
            if (echestMoved > 0) b.info("Ender chest: {} {} shulker(s); {} in it now.", ecWork == EchestWork.DEPOSIT ? "put in" : "took out",
                echestMoved, echestKnown.size());
            toEchest.clear();
            job = Job.NONE;
            return;
        }
        if (job == Job.KIT) {
            Map<String, Integer> post = new TreeMap<>(unSig == null ? Map.of() : unSig);
            removed.forEach((k, v) -> post.computeIfPresent(k, (kk, vv) -> vv - v > 0 ? vv - v : null));
            if (!post.isEmpty()) kitBack.add(post);                            // an emptied one leaves with the empties
            kitTaken += unTaken;
            BuildPlan p = b.plan();
            if (p == null) { job = Job.NONE; return; }
            nextKit(p);
            return;
        }
        job = Job.NONE;
    }

    /** The chest slot holding source {@code s}: its recorded slot if unchanged, else any slot with the same thing. */
    private int matchSlot(Container c, Src s) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        if (s.slot() < chestSlots && same(c.getItemStack(s.slot()), s)) return s.slot();
        for (int i = 0; i < chestSlots; i++) if (same(c.getItemStack(i), s)) return i;
        return -1;
    }

    private final Set<String> tripKeep = new HashSet<>();
    private final Set<String> tripMust = new HashSet<>();
    private int returned = 0;

    private boolean unneeded(ItemStack shulker) {
        Map<String, Integer> has = contents(shulker);
        if (has.containsKey(CONFIG.client.extra.litematica.scaffoldItem)) return false;
        for (String n : has.keySet()) if (tripMust.contains(n)) return false;
        BuildPlan bp = b.plan();
        if (bp != null && craftsSomethingNeeded(has, bp)) return false;     // logs for planks etc.: needed, just not as-is
        if (b.seriesActive()) {
            BuildPlan p = b.plan();
            if (p == null) return true;
            Map<String, Integer> all = p.upcomingDemand(Integer.MAX_VALUE), have = loose();
            for (String n : contents(shulker).keySet()) if (all.getOrDefault(n, 0) > have.getOrDefault(n, 0)) return false;
            return true;
        }
        for (String n : contents(shulker).keySet()) if (tripKeep.contains(n)) return false;
        return true;
    }

    private int depositable(Container c) {
        String scaffold = CONFIG.client.extra.litematica.scaffoldItem;
        int best = -1, bestAmt = -1;
        for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) {
            ItemStack s = c.getItemStack(i);
            if (s == null || s == Container.EMPTY_STACK || b.isShulkerBox(s)) continue;
            String n = b.itemName(s);
            if (n == null || n.equals(scaffold) || n.equals("ender_chest") || tripKeep.contains(n) || n.endsWith("_pickaxe") || n.endsWith("_axe")
                || n.endsWith("_shovel") || n.endsWith("_sword")) continue;
            if (s.getAmount() > bestAmt) { bestAmt = s.getAmount(); best = i; }
        }
        return best;
    }

    private int emptiesToDeposit(BuildPlan p) {
        Set<String> keep = p.layerItems();
        keep.addAll(p.upcomingDemand(CONFIG.client.extra.litematica.demandWindow).keySet());
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (b.isEmptyShulker(inv.get(i)) && !keep.contains(b.itemName(inv.get(i)))) n++;
        return n;
    }

    private boolean same(@Nullable ItemStack st, Src s) {
        if (st == null || st == Container.EMPTY_STACK) return false;
        if (s.shulker()) return b.isShulkerBox(st) && contents(st).equals(s.items());
        String n = b.itemName(st);
        return n != null && s.items().containsKey(n);
    }

    // ---------------------------------------------------------------- unpack

    private boolean startUnpack(BuildPlan p, Set<String> mustHave) { return startUnpack(p, mustHave, Map.of()); }

    /** {@code extra}: amounts wanted on top of the build's own need (what a craft is going to use). */
    private boolean startUnpack(BuildPlan p, Set<String> mustHave, Map<String, Integer> extra) {
        var cfg = CONFIG.client.extra.litematica;
        Map<String, Integer> need = new HashMap<>(p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : Math.min(cfg.demandWindow, 800)));
        for (var e : loose().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        for (String m : mustHave) need.merge(m, 64, Math::max);
        extra.forEach((k, v) -> need.merge(k, v, Integer::sum));
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        int bestSlot = -1;
        double bestV = 0;
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.get(i);
            if (!b.isShulkerBox(s)) continue;
            Map<String, Integer> items = contents(s);
            Long f = futile.get(items);
            if (f != null && System.currentTimeMillis() - f < 60_000) continue;
            boolean has = false;
            for (String m : mustHave) if (items.containsKey(m)) has = true;
            if (!has) continue;
            double v = 0;
            for (var e : items.entrySet()) v += Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0));
            if (v > bestV) { bestV = v; bestSlot = i; }
        }
        if (bestSlot < 0) return false;
        BlockPos sp = unpackSpot(p);
        unSig = contents(inv.get(bestSlot));
        spot = sp;
        takeNeed = need;
        for (String m : mustHave) takeNeed.merge(m, 64, Math::max);
        if (!extra.isEmpty()) takeNeed = new HashMap<>(need);
        shulkersBefore = countShulkers(null);
        unTaken = 0;
        un = sp != null ? Unpack.HOLD : Unpack.WALK;     // standing in the middle of the build: step off it first
        unTicks = 0;
        unTries = 0;
        goal = null;
        job = Job.UNPACK;
        status = sp != null ? "opening a shulker at " + sp : "walking off the build to open a shulker";
        return true;
    }

    private void unpackTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        unTicks++;
        if (un == Unpack.WALK) {
            BlockPos here = unpackSpot(p);
            if (here != null && (goal == null || unTicks > 10)) {
                if (BARITONE.isActive()) BARITONE.stop();
                spot = here;
                status = "opening a shulker at " + here;
                step(Unpack.HOLD);
                return;
            }
            if (goal == null || (!BARITONE.isActive() && unTicks % 40 == 0)) {
                goal = offBuildGoal(p);
                BARITONE.pathTo(goal);
            }
            if (unTicks > PATH_TIMEOUT) { if (BARITONE.isActive()) BARITONE.stop(); b.warn("No spot to open a shulker near the build."); job = Job.NONE; }
            return;
        }
        BlockPos sp = spot;
        if (sp == null) { unpackEnded(); return; }
        switch (un) {
            case WALK -> { }
            case HOLD -> {
                if (BARITONE.isActive()) BARITONE.stop();
                if (b.inventoryBusy()) return;
                int slot = echestJob ? findItem("ender_chest") : findShulker(unSig);
                if (slot < 0) { fail(echestJob ? "no ender chest" : "lost track of the shulker"); return; }
                int held = 36 + CACHE.getPlayerCache().getHeldItemSlot();
                if (slot == held) { step(Unpack.AIM); return; }
                if (unTicks > 60) { fail("couldn't hold the shulker"); return; }
                if (slot >= 36) submitInv(new SetHeldItem(slot - 36));
                else { int btn = freeHotbarButton(); submitInv(new MoveToHotbarSlot(slot, MoveToHotbarAction.from(btn)), new SetHeldItem(btn)); }
            }
            case AIM -> {
                aimSpot(sp);
                if (unTicks >= 2) step(Unpack.PLACE);
            }
            case PLACE -> {
                if (!aimSpot(sp)) return;
                int heldSlot = 36 + CACHE.getPlayerCache().getHeldItemSlot();
                var heldStack = CACHE.getPlayerCache().getPlayerInventory().get(heldSlot);
                if (echestJob ? !"ender_chest".equals(b.itemName(heldStack)) : !b.isShulkerBox(heldStack) || !contents(heldStack).equals(unSig)) { step(Unpack.HOLD); return; }
                if (!BOT.isOnGround() || BARITONE.isActive()) { if (BARITONE.isActive()) BARITONE.stop(); return; }
                var held = CACHE.getPlayerCache().getPlayerInventory().get(36 + CACHE.getPlayerCache().getHeldItemSlot());
                b.dbg("unpack place at " + sp + " holding " + b.itemName(held) + " floor=" + World.getBlock(sp.x(), sp.y() - 1, sp.z()).name()
                    + " bot=" + String.format("%.2f,%.2f,%.2f", CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY(), CACHE.getPlayerCache().getZ()));
                if (topFace(sp.x(), sp.y() - 1, sp.z()) && !LitematicaBuilder.interactive(sp.x(), sp.y() - 1, sp.z())) {
                    BOT.getInteractions().placeAgainst(sp.x(), sp.y() - 1, sp.z(), Direction.UP, 0.5f, 1.0f, 0.5f);
                } else if (!BOT.getInteractions().emitAirPlace(sp.x(), sp.y(), sp.z(), Direction.UP, 0.5f, 1.0f, 0.5f)) {
                    return;
                }
                step(Unpack.SETTLE);
            }
            case SETTLE -> {
                look(sp.x() + 0.5, sp.y() + 1.0, sp.z() + 0.5);
                if (placedHere(sp)) { step(Unpack.OPEN); return; }
                if (unTicks > cfg.settleTicks + 20) {
                    if (++unTries > 3) {
                        badSpots.put(sp, System.currentTimeMillis());
                        if (unSig != null && job == Job.UNPACK) futile.put(unSig, System.currentTimeMillis());
                        fail("the shulker wouldn't place");
                        return;
                    }
                    step(Unpack.HOLD);
                }
            }
            case OPEN -> {
                look(sp.x() + 0.5, sp.y() + 1.0, sp.z() + 0.5);
                Container c = b.openContainer();
                if (b.openContainerId() != 0 && c != null && c.getSize() - 36 == 27) { step(Unpack.TAKE); return; }
                if (unTicks == 2 || unTicks % 20 == 0) {
                    if (unTicks > OPEN_TIMEOUT * 2) { step(Unpack.BREAK); return; }    // give up taking; get it back
                    BOT.getInteractions().ghostUseItemOn(sp.x(), sp.y(), sp.z(), Direction.UP, Hand.MAIN_HAND);
                }
            }
            case TAKE -> {
                if (b.inventoryBusy()) return;
                Container c = b.openContainer();
                if (b.openContainerId() == 0 || c == null) { step(Unpack.BREAK); return; }
                if (echestJob) { echestWork(c); return; }
                int chestSlots = c.getSize() - 36;
                if (emptyWindowSlots(c) <= (cfg.craftMissing && job == Job.UNPACK ? 3 : 1)) {   // crafting needs room to work in
                    int spare = stashable(c);
                    boolean room = false;
                    for (int i = 0; i < chestSlots; i++) if (c.getItemStack(i) == Container.EMPTY_STACK) { room = true; break; }
                    if (spare >= 0 && room && job != Job.KIT) { b.shiftClick(c, spare); return; }   // never stash in a shulker that goes back
                    step(Unpack.CLOSE);
                    return;
                }
                for (int i = 0; i < chestSlots; i++) {
                    ItemStack s = c.getItemStack(i);
                    if (s == null || s == Container.EMPTY_STACK) continue;
                    String n = b.itemName(s);
                    if (n == null || takeNeed.getOrDefault(n, 0) <= 0) continue;
                    takeNeed.merge(n, -s.getAmount(), Integer::sum);
                    removed.merge(n, s.getAmount(), Integer::sum);
                    b.shiftClick(c, i);
                    unTaken++;
                    return;
                }
                step(Unpack.CLOSE);
            }
            case CLOSE -> {
                if (b.openContainerId() == 0) { step(Unpack.BREAK); return; }
                if (!b.inventoryBusy() && (unTicks == 1 || unTicks % 20 == 0)) b.closeContainer();
                if (unTicks > OPEN_TIMEOUT * 2) step(Unpack.BREAK);
            }
            case BREAK -> {
                if (!placedHere(sp)) { step(Unpack.PICKUP); return; }
                if (unTicks == 1 || (!BARITONE.isActive() && unTicks % 40 == 0)) {
                    if (echestJob && silkWas == null) {                                // the ender chest only drops itself to silk touch
                        silkWas = CONFIG.client.extra.pathfinder.preferSilkTouch;
                        CONFIG.client.extra.pathfinder.preferSilkTouch = true;
                    }
                    var veto = MovementHelper.BREAK_VETO;
                    MovementHelper.BREAK_VETO = null;
                    b.breakAt(sp, true);
                    MovementHelper.BREAK_VETO = veto;
                }
                if (unTicks > 20 * 15) fail("couldn't break the shulker back up");
            }
            case PICKUP -> {
                if (echestJob ? countItemNamed("ender_chest") >= echestBefore : countShulkers(null) >= shulkersBefore) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    if (unTaken == 0 && unSig != null && job == Job.UNPACK) futile.put(unSig, System.currentTimeMillis());
                    unpackEnded();
                    return;
                }
                if (!BARITONE.isActive()) BARITONE.pickup();
                if (unTicks > 20 * 8) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    b.warn("Didn't get the shulker back after breaking it at {}.", sp);
                    unpackEnded();
                }
            }
        }
    }

    private void step(Unpack s) { un = s; unTicks = 0; }

    private int unTaken = 0;
    /** Spots a shulker wouldn't place on lately: not tried again for a minute. */
    private final Map<BlockPos, Long> badSpots = new HashMap<>();
    private final Map<Map<String, Integer>, Long> futile = new HashMap<>();

    private int stashable(Container c) {
        String scaffold = CONFIG.client.extra.litematica.scaffoldItem;
        for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) {
            ItemStack s = c.getItemStack(i);
            if (s == null || s == Container.EMPTY_STACK || b.isShulkerBox(s)) continue;
            String n = b.itemName(s);
            if (n == null || n.equals(scaffold) || n.equals("ender_chest") || n.endsWith("_pickaxe") || n.endsWith("_axe") || n.endsWith("_shovel")
                || n.endsWith("_sword") || takeNeed.getOrDefault(n, 0) > -64 && takeNeed.containsKey(n)) continue;
            return i;
        }
        return -1;
    }

    /** Look at what the shulker is placed against: the floor's top face, else the spot's own top (airplace). */
    private boolean aimSpot(BlockPos sp) {
        if (topFace(sp.x(), sp.y() - 1, sp.z()) && !LitematicaBuilder.interactive(sp.x(), sp.y() - 1, sp.z()))
            return look(sp.x() + 0.5, sp.y(), sp.z() + 0.5);
        return look(sp.x() + 0.5, sp.y() + 1.0, sp.z() + 0.5);
    }

    private void fail(String why) {
        b.warn(echestJob ? "Ender chest use failed: {}." : "Shulker unpack failed: {}.", why);
        if (echestJob) echestOffUntil = System.currentTimeMillis() + 60_000;
        // don't come straight back to the same shulker: that loops every few seconds when the cause doesn't go away
        if (job == Job.UNPACK && unSig != null) futile.put(unSig, System.currentTimeMillis());
        if (b.openContainerId() != 0) b.closeContainer();
        // a placed shulker must not be left behind
        BlockPos sp = spot;
        if (sp != null && placedHere(sp) && un != Unpack.BREAK) {
            step(Unpack.BREAK);
            return;
        }
        unpackEnded();
    }

    /** Just outside the build's footprint, on the side nearest the bot, at the bot's height. */
    private GoalNear offBuildGoal(BuildPlan p) {
        double px = CACHE.getPlayerCache().getX(), pz = CACHE.getPlayerCache().getZ();
        int cx = (int) Math.floor(px), cz = (int) Math.floor(pz);
        int[][] c = {
            {p.minX() - 2, Math.max(p.minZ(), Math.min(p.maxZ(), cz))}, {p.maxX() + 2, Math.max(p.minZ(), Math.min(p.maxZ(), cz))},
            {Math.max(p.minX(), Math.min(p.maxX(), cx)), p.minZ() - 2}, {Math.max(p.minX(), Math.min(p.maxX(), cx)), p.maxZ() + 2}};
        int[] best = c[0];
        double bd = Double.MAX_VALUE;
        for (int[] t : c) { double d = (t[0] - px) * (t[0] - px) + (t[1] - pz) * (t[1] - pz); if (d < bd) { bd = d; best = t; } }
        int y = b.playerFeet().y();
        for (int yy = y; yy > y - 40; yy--) {
            var below = World.getBlock(best[0], yy - 1, best[1]);
            if (!below.isAir() && !World.isFluid(below)) { y = yy; break; }
        }
        return new GoalNear(best[0], y, best[1], 2);
    }

    /** An air cell beside the bot at foot level with air above (the lid opens up), not part of the build. */
    private @Nullable BlockPos unpackSpot(BuildPlan p) {
        if (!BOT.isOnGround()) return null;
        BlockPos f = b.playerFeet();
        double px = CACHE.getPlayerCache().getX(), pz = CACHE.getPlayerCache().getZ();
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1},
            {2, 0}, {-2, 0}, {0, 2}, {0, -2}, {2, 1}, {2, -1}, {-2, 1}, {-2, -1}, {1, 2}, {-1, 2}, {1, -2}, {-1, -2}};
        long now = System.currentTimeMillis();
        badSpots.values().removeIf(t -> now - t > 60_000);
        for (int[] d : dirs) {
            BlockPos c = new BlockPos(f.x() + d[0], f.y(), f.z() + d[1]);
            if (badSpots.containsKey(c) || otherPlayerNear(c, 2.5)) continue;   // another bot would pick the shulker up
            if (!World.getBlock(c.x(), c.y(), c.z()).isAir() || !World.getBlock(c.x(), c.y() + 1, c.z()).isAir()) continue;
            if (p.at(c.x(), c.y(), c.z()) != null || p.at(c.x(), c.y() + 1, c.z()) != null) continue;
            if (World.getBlock(c.x(), c.y() - 1, c.z()).name().contains("hopper")) continue;
            if (c.x() + 1 > px - 0.3 && c.x() < px + 0.3 && c.z() + 1 > pz - 0.3 && c.z() < pz + 0.3) continue;   // own hitbox
            if (topFace(c.x(), c.y() - 1, c.z()) && !LitematicaBuilder.interactive(c.x(), c.y() - 1, c.z()) && dropsStay(c)) return c;
        }
        return null;
    }

    private static boolean otherPlayerNear(BlockPos c, double r) {
        long self = CACHE.getPlayerCache().getEntityId();
        double rsq = r * r;
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (!(e instanceof com.aquarius.cache.data.entity.EntityPlayer) || e.getEntityId() == self) continue;
            double dx = e.getX() - (c.x() + 0.5), dy = e.getY() - c.y(), dz = e.getZ() - (c.z() + 0.5);
            if (dx * dx + dy * dy + dz * dz <= rsq) return true;
        }
        return false;
    }

    private static boolean dropsStay(BlockPos c) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (dx == 0 && dz == 0) continue;
            int x = c.x() + dx, z = c.z() + dz;
            if (!World.getBlock(x, c.y(), z).isAir()) continue;
            boolean floor = false;
            for (int d = 1; d <= 2 && !floor; d++) if (!World.getBlock(x, c.y() - d, z).isAir()) floor = true;
            if (!floor) return false;
        }
        return true;
    }

    static boolean topFace(int x, int y, int z) {
        if (LitematicaBuilder.clickable(x, y, z)) return true;
        int id = World.getBlockStateId(x, y, z);
        var bl = World.getBlock(x, y, z);
        if (bl.isAir() || World.isFluid(bl)) return false;
        var boxes = BLOCK_DATA.getCollisionBoxesFromBlockStateId(id);
        if (boxes == null) return false;
        for (var cb : boxes) {
            if (cb.maxY() >= 1 - 1e-4 && cb.minX() <= 0.05 && cb.maxX() >= 0.95 && cb.minZ() <= 0.05 && cb.maxZ() >= 0.95) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- ender chest

    /** Ender chest use is on, and the bot has one and a silk-touch pickaxe to get it back. */
    private boolean canEchest() {
        if (!CONFIG.client.extra.litematica.useEnderChest || System.currentTimeMillis() < echestOffUntil) return false;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        boolean ec = false, silk = false;
        for (int i = 9; i <= 44; i++) {
            ItemStack st = inv.get(i);
            String n = b.itemName(st);
            if (n == null) continue;
            if (n.equals("ender_chest")) ec = true;
            if (n.endsWith("_pickaxe") && ToolSet.hasSilkTouch(st)) silk = true;
        }
        return ec && silk;
    }

    /** At least 3 more shulkers of everything in {@code s} stay in storage after it's taken (for the other bots). */
    private static boolean plenty(Src s, Map<String, Integer> copies) {
        for (String k : s.items().keySet()) if (copies.getOrDefault(k, 0) - 1 < 3) return false;
        return true;
    }

    private boolean echestHas(Set<String> items) {
        if (!canEchest()) return false;
        for (var sig : echestKnown) for (String n : items) if (sig.containsKey(n)) return true;
        return false;
    }

    private boolean startEchest(BuildPlan p, EchestWork w, Set<String> must) {
        if (!canEchest()) return false;
        BlockPos sp = unpackSpot(p);
        if (sp == null) return false;
        echestJob = true;
        ecWork = w;
        fetchMust.clear();
        fetchMust.addAll(must);
        echestMoved = 0;
        echestBefore = countItemNamed("ender_chest");
        spot = sp;
        unTaken = 0;
        un = Unpack.HOLD;
        unTicks = 0;
        unTries = 0;
        goal = null;
        job = Job.ECHEST;
        status = (w == EchestWork.DEPOSIT ? "putting shulkers in the ender chest at " : "fetching from the ender chest at ") + sp;
        return true;
    }

    /** One step inside the open ender chest: put the trip's extra shulkers in, or take out what's needed. */
    private void echestWork(Container c) {
        if (b.inventoryBusy()) return;
        int n = Math.max(0, c.getSize() - 36);
        echestKnown.clear();
        for (int i = 0; i < n; i++) {
            ItemStack st = c.getItemStack(i);
            if (b.isShulkerBox(st) && !b.isEmptyShulker(st)) echestKnown.add(contents(st));
        }
        boolean room = false;
        for (int i = 0; i < n; i++) if (c.getItemStack(i) == Container.EMPTY_STACK) { room = true; break; }
        var cfg = CONFIG.client.extra.litematica;
        if (ecWork == EchestWork.DEPOSIT) {
            while (room && !toEchest.isEmpty()) {
                Map<String, Integer> sig = toEchest.remove(0);
                int slot = b.findPlayerWindowSlot(c, st -> b.isShulkerBox(st) && !b.isEmptyShulker(st) && contents(st).equals(sig));
                if (slot >= 0) { b.shiftClick(c, slot); echestMoved++; unTaken++; return; }
            }
            step(Unpack.CLOSE);
            return;
        }
        BuildPlan p = b.plan();
        if (p == null) { step(Unpack.CLOSE); return; }
        Map<String, Integer> need = new HashMap<>(p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : cfg.demandWindow));
        for (var e : loose().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        for (var e : carried().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        int cap = cfg.carryShulkers > 0 ? cfg.carryShulkers - countShulkers(false) : emptySlots() - cfg.keepFreeSlots;
        boolean slotFree = b.findEmptyPlayerWindowSlot(c) >= 0;
        if ((cap > 0 || !fetchMust.isEmpty()) && slotFree) {
            int best = -1;
            double bestV = 0;
            for (int i = 0; i < n; i++) {
                ItemStack st = c.getItemStack(i);
                if (!b.isShulkerBox(st) || b.isEmptyShulker(st)) continue;
                Map<String, Integer> items = contents(st);
                double v = 0;
                for (var e : items.entrySet()) v += Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0));
                for (String m : fetchMust) if (items.containsKey(m)) v += 100000;
                if (cap <= 0 && v < 100000) continue;                  // over the carry limit: only for what's blocking
                if (v > bestV) { bestV = v; best = i; }
            }
            if (best >= 0) {
                fetchMust.removeAll(contents(c.getItemStack(best)).keySet());
                b.shiftClick(c, best);
                echestMoved++;
                unTaken++;
                return;
            }
        }
        // full up but still blocked: swap out a carried shulker the current layer doesn't need
        if (!fetchMust.isEmpty() && room && (!slotFree || cap <= 0)) {
            Set<String> layer = p.layerItems();
            int slot = b.findPlayerWindowSlot(c, st -> {
                if (!b.isShulkerBox(st) || b.isEmptyShulker(st)) return false;
                for (String k : contents(st).keySet()) if (layer.contains(k)) return false;
                return true;
            });
            if (slot >= 0) { b.shiftClick(c, slot); return; }
        }
        step(Unpack.CLOSE);
    }

    private boolean placedHere(BlockPos sp) {
        String n = World.getBlock(sp.x(), sp.y(), sp.z()).name();
        return echestJob ? n.equals("ender_chest") : n.endsWith("shulker_box");
    }

    private int findItem(String name) {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 36; i <= 44; i++) if (name.equals(b.itemName(inv.get(i)))) return i;
        for (int i = 9; i <= 35; i++) if (name.equals(b.itemName(inv.get(i)))) return i;
        return -1;
    }

    private int countItemNamed(String name) {
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 45; i++) { ItemStack st = inv.get(i); if (name.equals(b.itemName(st))) n += st.getAmount(); }
        return n;
    }

    // ---------------------------------------------------------------- chest visit

    private void beginVisit(BlockPos c) {
        visitPos = c;
        visit = Visit.GOTO;
        visitTicks = 0;
        openTries = 0;
        goal = null;
    }

    /** Walk to, open, work in and close {@link #visitPos}. null while in progress; true done; false unreachable. */
    private @Nullable Boolean visitTick(java.util.function.Predicate<Container> work) {
        BlockPos c = visitPos;
        if (c == null) return false;
        visitTicks++;
        switch (visit) {
            case GOTO -> {
                if (goal == null) {
                    if (visitTicks <= 2 && b.flyNear(c)) return null;
                    goal = b.pathToNear(c);
                    return null;
                }
                if (b.arrivedAt(goal) || b.distToBot(c) <= 4.0) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    visit = Visit.OPEN;
                    visitTicks = 0;
                    return null;
                }
                if (!BARITONE.isActive() && visitTicks > 20) goal = b.pathToNear(c);
                if (visitTicks > PATH_TIMEOUT) { if (BARITONE.isActive()) BARITONE.stop(); b.warn("Couldn't reach the chest at {}.", c); return false; }
                return null;
            }
            case OPEN -> {
                Container cont = b.openContainer();
                if (b.openContainerId() != 0 && cont != null && cont.getSize() > 36) { visit = Visit.WORK; visitTicks = 0; return null; }
                if (visitTicks == 1 || visitTicks % OPEN_TIMEOUT == 0) {
                    if (++openTries > 3) { b.warn("The chest at {} wouldn't open.", c); return false; }
                    b.open(c);
                }
                return null;
            }
            case WORK -> {
                Container cont = b.openContainer();
                if (b.openContainerId() == 0 || cont == null) { visit = Visit.OPEN; visitTicks = 0; return null; }
                if (work.test(cont)) { visit = Visit.CLOSE; visitTicks = 0; }
                return null;
            }
            case CLOSE -> {
                if (b.openContainerId() == 0) return true;
                if (!b.inventoryBusy() && (visitTicks == 1 || visitTicks % 20 == 0)) b.closeContainer();
                if (visitTicks > 100) return true;
                return null;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- storage scope

    private List<BlockPos> storageChests(Config.Client.Extra.Litematica cfg) {
        int x1, y1, z1, x2, y2, z2;
        if (cfg.storageSet) {
            x1 = Math.min(cfg.storageX1, cfg.storageX2); x2 = Math.max(cfg.storageX1, cfg.storageX2);
            y1 = Math.min(cfg.storageY1, cfg.storageY2); y2 = Math.max(cfg.storageY1, cfg.storageY2);
            z1 = Math.min(cfg.storageZ1, cfg.storageZ2); z2 = Math.max(cfg.storageZ1, cfg.storageZ2);
        } else {
            int r = cfg.restockRadius;
            x1 = cfg.originX - r; x2 = cfg.originX + r;
            z1 = cfg.originZ - r; z2 = cfg.originZ + r;
            y1 = cfg.originY - cfg.restockVerticalRange; y2 = cfg.originY + cfg.restockVerticalRange;
        }
        BuildPlan p = b.plan();
        List<BlockPos> out = new ArrayList<>();
        BlockPos empties = cfg.emptiesSet ? new BlockPos(cfg.emptiesX, cfg.emptiesY, cfg.emptiesZ) : null;
        for (int x = x1; x <= x2; x++)
            for (int z = z1; z <= z2; z++) {
                if (!World.isChunkLoadedBlockPos(x, z)) continue;
                for (int y = y1; y <= y2; y++) {
                    BlockPos c = new BlockPos(x, y, z);
                    if (!isStorageBlock(c)) continue;
                    if (p != null && p.at(x, y, z) != null) continue;           // part of the build
                    if (c.equals(empties)) continue;
                    out.add(c);
                }
            }
        return out;
    }

    private static boolean isStorageBlock(BlockPos c) {
        String n = World.getBlock(c.x(), c.y(), c.z()).name();
        return n.equals("chest") || n.equals("trapped_chest") || n.equals("barrel");
    }

    private static List<BlockPos> neighbours(BlockPos c) {
        return List.of(new BlockPos(c.x() + 1, c.y(), c.z()), new BlockPos(c.x() - 1, c.y(), c.z()),
            new BlockPos(c.x(), c.y(), c.z() + 1), new BlockPos(c.x(), c.y(), c.z() - 1));
    }

    // ---------------------------------------------------------------- inventory helpers

    private Map<String, Integer> contents(@Nullable ItemStack shulker) {
        Map<String, Integer> m = new TreeMap<>();
        for (ItemStack in : b.containerContents(shulker)) {
            if (in == null || in == Container.EMPTY_STACK) continue;
            String n = b.itemName(in);
            if (n != null) m.merge(n, in.getAmount(), Integer::sum);
        }
        return m;
    }

    /** Loose (not in shulkers) item counts in the inventory. */
    Map<String, Integer> loose() {
        Map<String, Integer> m = new HashMap<>();
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 45; i++) {
            ItemStack s = inv.get(i);
            if (s == null || s == Container.EMPTY_STACK || b.isShulkerBox(s) && !b.isEmptyShulker(s)) continue;
            String n = b.itemName(s);
            if (n != null) m.merge(n, s.getAmount(), Integer::sum);
        }
        return m;
    }

    /** Item counts inside carried shulkers. */
    Map<String, Integer> carried() {
        Map<String, Integer> m = new HashMap<>();
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.get(i);
            if (!b.isShulkerBox(s)) continue;
            contents(s).forEach((k, v) -> m.merge(k, v, Integer::sum));
        }
        return m;
    }

    /** Carried shulkers: empty ones ({@code true}), filled ones ({@code false}), or all ({@code null}). */
    private int countShulkers(@Nullable Boolean empty) {
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.get(i);
            if (!b.isShulkerBox(s)) continue;
            if (empty == null || empty == b.isEmptyShulker(s)) n++;
        }
        return n;
    }

    private int findShulker(@Nullable Map<String, Integer> sig) {
        if (sig == null) return -1;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 36; i <= 44; i++) if (b.isShulkerBox(inv.get(i)) && contents(inv.get(i)).equals(sig)) return i;
        for (int i = 9; i <= 35; i++) if (b.isShulkerBox(inv.get(i)) && contents(inv.get(i)).equals(sig)) return i;
        return -1;
    }

    private static int emptySlots() {
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (inv.get(i) == Container.EMPTY_STACK) n++;
        return n;
    }

    private static int emptyWindowSlots(Container c) {
        int n = 0;
        for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) if (c.getItemStack(i) == Container.EMPTY_STACK) n++;
        return n;
    }

    /** A hotbar slot to bring the shulker into: an empty one, else 7 (0/6/8 are the pathfinder's tool + scaffold). */
    private static int freeHotbarButton() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 36; s <= 44; s++) if (inv.get(s) == Container.EMPTY_STACK) return s - 36;
        return 7;
    }

    private void submitInv(com.aquarius.feature.inventory.actions.InventoryAction... actions) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(b).actions(actions).priority(AbstractFieldModule.ACTION_PRIORITY).build());
    }

    private boolean look(double tx, double ty, double tz) {
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + 1.62, ez = CACHE.getPlayerCache().getZ();
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return INPUTS.submit(InputRequest.builder().owner(b).priority(AbstractFieldModule.ACTION_PRIORITY).yaw(yaw).pitch(pitch).build())
            != com.aquarius.feature.player.InputRequestFuture.rejected;
    }

    private static double dist2(BlockPos a, BlockPos c) {
        double dx = a.x() - c.x(), dy = a.y() - c.y(), dz = a.z() - c.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
