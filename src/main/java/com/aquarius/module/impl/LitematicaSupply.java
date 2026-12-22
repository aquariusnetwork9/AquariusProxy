package com.aquarius.module.impl;

import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.litematica.BuildPlan;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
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

import java.util.*;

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
 * </ul>
 */
final class LitematicaSupply {
    enum Job { NONE, INDEX, TRIP, UNPACK, RETURN }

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

    LitematicaSupply(LitematicaBuilder b) { this.b = b; }

    Job job() { return job; }
    String status() { return job == Job.NONE ? "idle" : job + " " + status; }
    int indexedShulkers() { int n = 0; for (Src s : index) if (s.shulker()) n++; return n; }

    void reset() {
        job = Job.NONE;
        index.clear();
        indexed.clear();
        indexDone = false;
        toIndex.clear();
        picks.clear();
        visitPos = null;
        spot = null;
    }

    void cancel() {
        if (job == Job.NONE) return;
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
        if (!indexDone) {
            startIndex(cfg);
            return job != Job.NONE;
        }
        if (zeroTrips >= 2) {
            zeroTrips = 0;
            if (staleIndex()) return reindex(cfg);
            b.warn("Storage trips aren't getting anything (inventory full?).");
            return false;
        }
        if (startTrip(p, short_)) return true;
        return staleIndex() && reindex(cfg);
    }

    private long lastIndexMs = 0;

    private boolean staleIndex() {
        return System.currentTimeMillis() - lastIndexMs > 20_000;
    }

    private boolean reindex(Config.Client.Extra.Litematica cfg) {
        index.clear();
        indexed.clear();
        indexDone = false;
        startIndex(cfg);
        return job != Job.NONE;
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
            if (b.findContainerSlot(c, x -> x == Container.EMPTY_STACK) < 0) return true;
            int slot = empties ? b.findPlayerWindowSlot(c, b::isEmptyShulker) : b.findPlayerWindowSlot(c, st -> returnable(st) || b.isEmptyShulker(st));
            if (slot < 0) return true;
            b.shiftClick(c, slot);
            return false;
        });
        if (r == null) return;
        if (at != null) { indexed.remove(at); index.removeIf(x -> x.chest().equals(at)); }
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        boolean left = false;
        for (int i = 9; i <= 44; i++) if (returnable(inv.get(i)) || b.isEmptyShulker(inv.get(i))) { left = true; break; }
        if (!left || returnTo.isEmpty()) {
            if (left) b.warn("Storage is full: kept some leftovers.");
            job = Job.NONE;
            indexDone = false;
            return;
        }
        beginVisit(returnTo.removeFirst());
    }

    private int zeroTrips = 0;

    boolean beginItems(BuildPlan p, Set<String> want) {
        var cfg = CONFIG.client.extra.litematica;
        if (startUnpack(p, want)) return true;
        if (!indexDone) { startIndex(cfg); return job != Job.NONE; }
        if (startTrip(p, want)) return true;
        return staleIndex() && reindex(cfg);
    }

    boolean beginScaffold(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        if (loose().getOrDefault(cfg.scaffoldItem, 0) >= 48) return false;
        Set<String> want = Set.of(cfg.scaffoldItem);
        if (startUnpack(p, want)) return true;
        if (!indexDone) { startIndex(cfg); return job != Job.NONE; }
        if (startTrip(p, want)) return true;
        return staleIndex() && reindex(cfg);
    }

    /** Drive the current job one tick. False once it has finished (or given up): the builder takes over again. */
    boolean tick(BuildPlan p) {
        var cfg = CONFIG.client.extra.litematica;
        switch (job) {
            case INDEX -> indexTick(cfg, p);
            case TRIP -> tripTick(cfg, p);
            case UNPACK -> unpackTick(cfg, p);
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
            if (!BARITONE.isActive() && approachTicks % 40 == 0) goal = b.pathToNear(approach);
            return;
        }
        Boolean r = visitTick(c -> {
            BlockPos at = visitPos;
            int chestSlots = Math.max(0, c.getSize() - 36);
            readChest(at, c);
            indexed.add(at);
            if (chestSlots >= 54) for (BlockPos nb : neighbours(at)) if (isStorageBlock(nb)) indexed.add(nb);   // the other half
            return true;
        });
        if (r == null) return;                          // still visiting
        if (!r) indexed.add(visitPos);                  // couldn't reach / open it: don't retry this round
        nextIndexChest();
    }

    private void readChest(BlockPos at, Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        index.removeIf(s -> s.chest().equals(at));
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (s == null || s == Container.EMPTY_STACK) continue;
            if (b.isShulkerBox(s) && !b.isEmptyShulker(s)) {
                index.add(new Src(at, i, true, contents(s)));
            } else {
                String n = b.itemName(s);
                if (n != null) index.add(new Src(at, i, false, Map.of(n, s.getAmount())));
            }
        }
    }

    // ---------------------------------------------------------------- trip

    private boolean startTrip(BuildPlan p, Set<String> mustHave) {
        var cfg = CONFIG.client.extra.litematica;
        Map<String, Integer> need = new HashMap<>(p.upcomingDemand(cfg.demandWindow));
        for (var e : loose().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        for (var e : carried().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        // what the current layer can't do without is wanted no matter how far down the window it sits
        for (String m : mustHave) need.merge(m, 64, Math::max);
        int capacity = cfg.carryShulkers > 0
            ? cfg.carryShulkers - countShulkers(false)
            : emptySlots() + countShulkers(true) - cfg.keepFreeSlots;     // empties leave before we take
        capacity = Math.max(capacity, 1);

        picks.clear();
        List<Src> pool = new ArrayList<>(index);
        int chosen = 0;
        boolean coversMust = false;
        while (chosen < capacity) {
            Src best = null;
            double bestV = 0;
            for (Src s : pool) {
                double v = 0;
                for (var e : s.items().entrySet()) v += Math.min(e.getValue(), need.getOrDefault(e.getKey(), 0));
                if (v <= 0) continue;
                for (String m : mustHave) if (s.items().containsKey(m)) v += 100000;   // the blocker first
                v -= Math.sqrt(dist2(b.playerFeet(), s.chest())) * 0.5;                 // nearer chests on ties
                if (v > bestV) { bestV = v; best = s; }
            }
            if (best == null) break;
            pool.remove(best);
            for (var e : best.items().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
            for (String m : mustHave) if (best.items().containsKey(m)) coversMust = true;
            picks.computeIfAbsent(best.chest(), k -> new ArrayList<>()).add(best);
            chosen++;
        }
        if (picks.isEmpty() || !coversMust) { picks.clear(); return false; }

        depositPending = emptiesToDeposit(p) > 0;
        tripKeep.clear();
        tripKeep.addAll(p.layerItems());
        tripKeep.addAll(p.upcomingDemand(400).keySet());
        tripKeep.addAll(mustHave);
        tripMust.clear();
        tripMust.addAll(mustHave);
        taken = 0;
        job = Job.TRIP;
        b.info("Storage trip: taking {} shulker/stack(s) from {} chest(s).", chosen, picks.size());
        if (depositPending && cfg.emptiesSet) beginVisit(new BlockPos(cfg.emptiesX, cfg.emptiesY, cfg.emptiesZ));
        else nextPickChest();
        return true;
    }

    private void nextPickChest() {
        if (picks.isEmpty()) {
            job = Job.NONE;
            zeroTrips = taken == 0 ? zeroTrips + 1 : 0;
            futile.clear();
            b.info("Storage trip done: took {}.", taken);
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
            List<Src> here = picks.get(at);
            if (here == null || here.isEmpty()) { if (!emptiesVisit) readChest(at, c); return true; }
            if (b.findEmptyPlayerWindowSlot(c) < 0) {
                int dep = depositable(c);
                if (dep >= 0 && b.findContainerSlot(c, x -> x == Container.EMPTY_STACK) >= 0) { b.shiftClick(c, dep); return false; }
                here.clear();
                readChest(at, c);
                return true;
            }
            Src s = here.remove(0);
            int slot = matchSlot(c, s);
            if (slot >= 0) { b.shiftClick(c, slot); taken++; }
            index.remove(s);
            return false;
        });
        if (r == null) return;
        if (emptiesVisit) { nextPickChest(); return; }
        picks.remove(at);
        nextPickChest();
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
            if (n == null || n.equals(scaffold) || tripKeep.contains(n) || n.endsWith("_pickaxe") || n.endsWith("_axe")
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

    private boolean startUnpack(BuildPlan p, Set<String> mustHave) {
        var cfg = CONFIG.client.extra.litematica;
        Map<String, Integer> need = new HashMap<>(p.upcomingDemand(b.seriesActive() ? Integer.MAX_VALUE : Math.min(cfg.demandWindow, 800)));
        for (var e : loose().entrySet()) need.computeIfPresent(e.getKey(), (k, v) -> Math.max(0, v - e.getValue()));
        for (String m : mustHave) need.merge(m, 64, Math::max);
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
        if (sp == null) { job = Job.NONE; return; }
        switch (un) {
            case WALK -> { }
            case HOLD -> {
                if (BARITONE.isActive()) BARITONE.stop();
                if (b.inventoryBusy()) return;
                int slot = findShulker(unSig);
                if (slot < 0) { fail("lost track of the shulker"); return; }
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
                if (!b.isShulkerBox(heldStack) || !contents(heldStack).equals(unSig)) { step(Unpack.HOLD); return; }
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
                if (World.getBlock(sp.x(), sp.y(), sp.z()).name().endsWith("shulker_box")) { step(Unpack.OPEN); return; }
                if (unTicks > cfg.settleTicks + 20) {
                    if (++unTries > 3) { fail("the shulker wouldn't place"); return; }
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
                int chestSlots = c.getSize() - 36;
                if (emptyWindowSlots(c) <= 1) {
                    int spare = stashable(c);
                    boolean room = false;
                    for (int i = 0; i < chestSlots; i++) if (c.getItemStack(i) == Container.EMPTY_STACK) { room = true; break; }
                    if (spare >= 0 && room) { b.shiftClick(c, spare); return; }
                    step(Unpack.CLOSE);
                    return;
                }
                for (int i = 0; i < chestSlots; i++) {
                    ItemStack s = c.getItemStack(i);
                    if (s == null || s == Container.EMPTY_STACK) continue;
                    String n = b.itemName(s);
                    if (n == null || takeNeed.getOrDefault(n, 0) <= 0) continue;
                    takeNeed.merge(n, -s.getAmount(), Integer::sum);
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
                if (!World.getBlock(sp.x(), sp.y(), sp.z()).name().endsWith("shulker_box")) { step(Unpack.PICKUP); return; }
                if (unTicks == 1 || (!BARITONE.isActive() && unTicks % 40 == 0)) {
                    var veto = MovementHelper.BREAK_VETO;
                    MovementHelper.BREAK_VETO = null;
                    b.breakAt(sp, true);
                    MovementHelper.BREAK_VETO = veto;
                }
                if (unTicks > 20 * 15) fail("couldn't break the shulker back up");
            }
            case PICKUP -> {
                if (countShulkers(null) >= shulkersBefore) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    if (unTaken == 0 && unSig != null) futile.put(unSig, System.currentTimeMillis());
                    job = Job.NONE;
                    spot = null;
                    return;
                }
                if (!BARITONE.isActive()) BARITONE.pickup();
                if (unTicks > 20 * 8) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    b.warn("Didn't get the shulker back after breaking it at {}.", sp);
                    job = Job.NONE;
                    spot = null;
                }
            }
        }
    }

    private void step(Unpack s) { un = s; unTicks = 0; }

    private int unTaken = 0;
    private final Map<Map<String, Integer>, Long> futile = new HashMap<>();

    private int stashable(Container c) {
        String scaffold = CONFIG.client.extra.litematica.scaffoldItem;
        for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) {
            ItemStack s = c.getItemStack(i);
            if (s == null || s == Container.EMPTY_STACK || b.isShulkerBox(s)) continue;
            String n = b.itemName(s);
            if (n == null || n.equals(scaffold) || n.endsWith("_pickaxe") || n.endsWith("_axe") || n.endsWith("_shovel")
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
        b.warn("Shulker unpack failed: {}.", why);
        if (b.openContainerId() != 0) b.closeContainer();
        // a placed shulker must not be left behind
        BlockPos sp = spot;
        if (sp != null && World.getBlock(sp.x(), sp.y(), sp.z()).name().endsWith("shulker_box") && un != Unpack.BREAK) {
            step(Unpack.BREAK);
            return;
        }
        job = Job.NONE;
        spot = null;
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
        for (int[] d : dirs) {
            BlockPos c = new BlockPos(f.x() + d[0], f.y(), f.z() + d[1]);
            if (!World.getBlock(c.x(), c.y(), c.z()).isAir() || !World.getBlock(c.x(), c.y() + 1, c.z()).isAir()) continue;
            if (p.at(c.x(), c.y(), c.z()) != null || p.at(c.x(), c.y() + 1, c.z()) != null) continue;
            if (World.getBlock(c.x(), c.y() - 1, c.z()).name().contains("hopper")) continue;
            if (c.x() + 1 > px - 0.3 && c.x() < px + 0.3 && c.z() + 1 > pz - 0.3 && c.z() < pz + 0.3) continue;   // own hitbox
            if (topFace(c.x(), c.y() - 1, c.z()) && !LitematicaBuilder.interactive(c.x(), c.y() - 1, c.z()) && dropsStay(c)) return c;
        }
        return null;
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
                if (goal == null) { goal = b.pathToNear(c); return null; }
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
