package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.enchant.EnchantCost;
import com.aquarius.feature.enchant.EnchantCost.EnchItem;
import com.aquarius.feature.enchant.EnchantOptimizer;
import com.aquarius.feature.enchant.EnchantTemplates;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.enchantment.EnchantmentData;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.ItemEnchantments;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;

/**
 * Enchanter — auto-builds max-template gear in a purpose-built anvil station.
 *
 * <p>The bot auto-discovers the station within {@link Config.Client.Extra.Enchanter#scanRadius}
 * blocks (an anvil — the bottom of a gravity-fed anvil pillar — plus chests/barrels it classifies as
 * the un-enchanted-gear input, the enchanted-book source(s), and the finished-gear output), then
 * loops: pull a base item, resolve its built-in template (e.g. <i>max Sharpness sword</i> with all
 * other compatible enchants), compute the <b>cheapest anvil combine order</b> with
 * {@link EnchantOptimizer}, gather the needed books, run the anvil operations in that order, and
 * deposit the finished item.
 *
 * <p>The optimizer keeps every single anvil op under the survival "Too Expensive!" cap and minimizes
 * total XP by merging books into intermediates before applying them to the gear (the prior-work
 * penalty doubles each time the gear itself is used). The bot can't read its XP level or the anvil's
 * cost from the cache, so it detects a blocked/under-funded combine by reading the anvil output slot
 * (slot 2) and confirming the result actually reached its inventory.
 *
 * <p>When the working anvil shatters, the next anvil in the pillar falls into its place; the bot
 * detects the gap, waits for the replacement to land and settle, then continues. Pillar exhausted
 * (or any unexpected state) -> soft pause + operator alert, never a hang.
 *
 * <p>Shulkers: placed shulker boxes (a wall of them) are scanned like chests. Books and XP bottles packed in shulker
 * items inside a chest are used too: the shulker is taken out, placed beside the bot, opened, the needed books (or
 * bottles) taken, then it's broken, picked up and put back in its chest. Before gathering, a missing book is reported
 * from what the scan read (loose and inside shulkers). Only the piece pulled from the gear input is ever worked on or
 * deposited, never the bot's own gear. Modelled on
 * {@link KitMaker}; reuses the container/pathing/inventory primitives in {@link AbstractFieldModule}.
 */
public class Enchanter extends AbstractFieldModule {

    private enum State {
        IDLE, SCAN_LAYOUT, NEXT_ITEM, PLAN, GATHER, PULL_BOTTLES, UNPACK, COMBINE, DEPOSIT, DONE
    }

    /** What a shulker is being unpacked for: needed books, or XP bottles up to {@link #bottleTarget}. */
    private enum UnpackFor { BOOKS, BOTTLES }

    /** One enchanted book the plan still needs to pull from the book chests. */
    private record Need(String ench, int level) {}

    /** Ticks to wait for the world to stream in after a (re)connect before scanning the station. */
    private static final int RECONNECT_GRACE_TICKS = 100;   // ~5s once our own chunk has loaded

    private State state = State.IDLE;
    private int step;
    private int timer;
    private int attempts;
    private int reconnectGrace;
    private @Nullable GoalNear pathGoal;

    // discovered station
    private @Nullable BlockPos anvilPos;
    private @Nullable BlockPos inputChest;
    private final List<BlockPos> bookChests = new ArrayList<>();
    private @Nullable BlockPos outputChest;
    private @Nullable BlockPos xpChest;
    private final List<BlockPos> scanQueue = new ArrayList<>();

    // xp-bottle charging
    private State afterBottles = State.COMBINE;   // where PULL_BOTTLES returns to
    private int bottleTarget;                      // pull bottles until carrying at least this many
    private int throwState;                        // throw cycle: 0 = press (throw), 1 = confirm + release
    private int bottlesBeforeThrow;                // carried-bottle count snapshot, to confirm a throw landed
    private int throwTries;

    // current item being built
    private @Nullable String currentItemName;
    /** Signature (name + enchants) of the piece pulled from the gear input, kept across a reconnect so an interrupted
     *  piece is resumed - and so nothing else the bot carries is ever mistaken for it. Cleared once it's deposited. */
    private @Nullable String workedGear;
    private final List<Need> neededBooks = new ArrayList<>();
    private EnchantOptimizer.@Nullable Plan plan;
    private int stepIdx;        // which combine step
    private int bookChestIdx;   // which book chest during GATHER
    private int gatherPass;     // 0 = loose books from every source first, 1 = then unpack shulkers for what's left
    private int lastGatherSlot = -1;   // last book slot we pulled from, to detect a stalled (un-moving) pull

    // shulker unpacking: books / bottles packed in shulkers inside a source chest. The shulker is taken out, placed
    // beside the bot, opened, what's needed is taken, then it's broken, picked up and put back in its chest.
    private UnpackFor unpackFor = UnpackFor.BOOKS;
    private State unpackReturn = State.GATHER;
    private @Nullable BlockPos unpackChest;
    private @Nullable BlockPos placedShulker;
    private @Nullable BlockPos avoidSpot;
    private int unpackSlot = -1;                        // player-inventory slot (9-44) of the shulker while carried
    private int unpackTaken;
    private int placeTries;
    private Set<Integer> shulkersBefore = new HashSet<>();
    /** Last-read contents of each book source (container half), for the missing-book check before a gather. */
    private final Map<BlockPos, List<ItemStack>> seen = new HashMap<>();

    // anvil pillar settle tracking
    private int anvilStableTicks;
    private int pillarWaitTicks;

    private volatile int anvilCost = -1;
    private int xpNeed;
    private int cyclesDone;
    private String doneReason = "stopped";
    private boolean paused;
    private boolean complete;
    private boolean hazardPaused;
    private volatile boolean rescanRequested;

    @Override
    public boolean enabledSetting() { return CONFIG.client.extra.enchanter.enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, this::onStarting)
        );
    }

    @Override
    public com.aquarius.network.codec.PacketHandlerCodec registerClientPacketHandlerCodec() {
        return com.aquarius.network.codec.PacketHandlerCodec.clientBuilder()
            .setId("enchanter")
            .setPriority(-5)
            .state(org.geysermc.mcprotocollib.protocol.data.ProtocolState.GAME, com.aquarius.network.codec.PacketHandlerStateCodec.clientBuilder()
                .inbound(org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket.class,
                    (com.aquarius.network.codec.ClientEventLoopPacketHandler<org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket, com.aquarius.network.client.ClientSession>)
                        (pk, session) -> {
                            if (pk.getRawProperty() == 0) anvilCost = pk.getValue();
                            return true;
                        })
                .build())
            .build();
    }

    @Override
    public void onEnable() {
        paused = false; complete = false; hazardPaused = false;
        reconnectGrace = 0;
        cyclesDone = 0;
        anvilPos = null; inputChest = null; outputChest = null; xpChest = null;
        bookChests.clear(); scanQueue.clear(); seen.clear();
        throwState = 0;
        if (placedShulker != null) warn("Enchanter: a shulker it was unpacking may still be placed at {} - check it.", placedShulker);
        placedShulker = null; unpackChest = null; unpackSlot = -1;
        resetItem();
        setBreakingAllowed(false);     // never dig in the station
        go(State.SCAN_LAYOUT);
        info("Enchanter: scanning the station (anvil + chests) within {} blocks.", CONFIG.client.extra.enchanter.scanRadius);
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        if (placedShulker != null) warn("Enchanter: stopped while unpacking - a shulker may still be placed at {}.", placedShulker);
        state = State.IDLE;
    }

    private void onStarting(ClientBotTick.Starting event) {
        if (state != State.IDLE && !complete) {
            onEnable();                              // re-scan cleanly after a (re)connect...
            reconnectGrace = RECONNECT_GRACE_TICKS;  // ...but let the world stream in first (see onTick gate)
        }
    }

    private void resetItem() {
        currentItemName = null;
        neededBooks.clear();
        plan = null;
        stepIdx = 0;
        bookChestIdx = 0;
    }

    private void go(State s) { state = s; step = 0; timer = 0; attempts = 0; }

    private void stop(String reason) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        complete = true;
        state = State.IDLE;
        info("Enchanter: {} ({} items enchanted).", reason, cyclesDone);
        inGameAlertActivePlayer("<green>Enchanter done: " + reason + " (" + cyclesDone + " items)");
        CONFIG.client.extra.enchanter.enabled = false;
        syncEnabledFromConfig();
        if (CONFIG.client.extra.enchanter.autoDisconnect) executeCommand("disconnect", true);
    }

    private void abort(String reason) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        paused = true;
        state = State.IDLE;
        warn("Enchanter paused: {}. Fix it and toggle /enc off/on.", reason);
        inGameAlertActivePlayer("<red>Enchanter paused: " + reason);
    }

    // ---------------------------------------------------------------- tick

    /** Ask the tick thread to re-discover the station from a clean state (consumed at the top of onTick). */
    public void requestRescan() { rescanRequested = true; }

    private void onTick(ClientBotTick event) {
        var cfg = CONFIG.client.extra.enchanter;
        if (notReady()) return;
        if (reconnectGrace > 0) {
            // notReady() above already confirmed our chunk is loaded; count the settle down so neighbouring
            // chunks (the station can be up to scanRadius away) stream in before the first scan reads them.
            if (--reconnectGrace > 0) return;
            info("Enchanter: world loaded after (re)connect - resuming.");
        }
        if (rescanRequested) { rescanRequested = false; onEnable(); return; }
        if (state == State.IDLE || complete || paused) return;

        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) {
            if (!hazardPaused) {
                hazardPaused = true;
                if (BARITONE.isActive()) BARITONE.stop();
                warn("Enchanter: player within {} blocks - pausing.", (int) cfg.playerPauseRange);
            }
            return;
        }
        if (hazardPaused) { hazardPaused = false; info("Enchanter: clear - resuming."); }

        if (timer > 0) { timer--; return; }

        switch (state) {
            case SCAN_LAYOUT -> tickScanLayout();
            case NEXT_ITEM -> tickNextItem();
            case PLAN -> tickPlan();
            case GATHER -> tickGather();
            case PULL_BOTTLES -> tickPullBottles();
            case UNPACK -> tickUnpack();
            case COMBINE -> tickCombine();
            case DEPOSIT -> tickDeposit();
            case DONE -> stop(doneReason);
            default -> { }
        }
    }

    // ---------------------------------------------------------------- scan / classify

    private void tickScanLayout() {
        var cfg = CONFIG.client.extra.enchanter;
        switch (step) {
            case 0 -> {
                BlockPos pf = playerFeet();
                int radius = Math.min(32, cfg.scanRadius);
                anvilPos = nearestBlock(radius, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, Enchanter::isAnvilName);
                // placed shulker boxes (e.g. a wall of them, sorted by enchant) are containers like any chest
                List<BlockPos> raw = findBlocks(radius, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp,
                    n -> isContainerBlockName(n) || n.endsWith("shulker_box"));
                scanQueue.clear();
                bookChests.clear(); inputChest = null; outputChest = null;
                // Deliberately NO double-chest dedup: visiting both halves of a double is harmless (they share
                // one inventory — the second open just re-reads it), while any adjacency dedup silently drops the
                // MIDDLE container in a row of singles. With mixed singles/doubles, "classify everything" is the
                // only safe rule (mirrors KitMaker).
                scanQueue.addAll(raw);
                if (anvilPos == null) { abort("no anvil found within " + radius + " blocks"); return; }
                if (scanQueue.isEmpty()) { abort("no chests/barrels found within " + radius + " blocks"); return; }
                info("Enchanter: anvil @ {}, classifying {} containers.", anvilPos, scanQueue.size());
                step = 1;
            }
            case 1 -> {
                if (scanQueue.isEmpty()) { finishLayout(); return; }
                BlockPos cand = scanQueue.get(0);
                if (!arrivedAt(new GoalNear(cand, REACH_RANGE_SQ))) { pathGoal = pathToNear(cand); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(cand); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            default -> {
                BlockPos cand = scanQueue.get(0);
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { scanQueue.remove(0); step = 1; return; }    // skip unreachable
                    open(cand); timer = cfg.settleTicks; return;
                }
                Container c = openContainer();
                if (c != null) classify(cand, c);
                closeContainer();
                scanQueue.remove(0);
                step = 1; timer = cfg.actionDelayTicks;
            }
        }
    }

    /** Classify a container by its contents: XP-bottle source, book source, gear input, or finished output. */
    private void classify(BlockPos pos, Container c) {
        boolean anyBottle = false, anyBook = false, anyGear = false, anyItem = false, onlyGear = true;
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isRealItem(s)) continue;
            anyItem = true;
            if (isBottle(s)) anyBottle = true;
            else if (isEnchantedBook(s)) anyBook = true;
            else if (isBaseGear(s)) anyGear = true;
            if (!isBaseGear(s)) onlyGear = false;
        }
        // Shulkers inside the chest are read from their CONTAINER component (no opening). Books and XP bottles in
        // them are usable: the bot unpacks such a shulker (see tickUnpack). Gear packed in shulkers isn't pulled,
        // so it never makes a chest the gear input, but it does keep the chest from being taken as the output.
        if (!anyBottle && !anyBook && !anyGear) {
            if (findShulkerSlotContaining(c, this::isBottle) != -1) { anyItem = true; anyBottle = true; }
            if (findShulkerSlotContaining(c, this::isEnchantedBook) != -1) { anyItem = true; anyBook = true; }
            if (findShulkerSlotContaining(c, this::isBaseGear) != -1) anyItem = true;
        }
        boolean claimed = false;
        if (anyBottle && xpChest == null) { xpChest = pos; claimed = true; info("Enchanter:  XP-bottle source @ {}", pos); }
        if (anyBook) {      // a chest of bottles AND books serves as both
            if (!bookChests.contains(pos)) bookChests.add(pos);
            remember(pos, c);
            info("Enchanter:  book source @ {} ({})", pos, bookCensus(c));
            return;
        }
        if (claimed) return;
        // The gear input holds gear and nothing else: a storage chest with a sword or elytra among other things is
        // somebody's kit, not gear left to be enchanted.
        if (anyGear && onlyGear && inputChest == null) { inputChest = pos; info("Enchanter:  gear input @ {}", pos); return; }
        if (anyGear && !onlyGear) info("Enchanter:  {} holds gear among other things - not used as the gear input", pos);
        // an empty chest/barrel beats an empty placed shulker (a spare one on a wall of book shulkers) for the output
        if (!anyItem && (outputChest == null || (isShulkerBlock(outputChest) && !isShulkerBlock(pos)))) {
            outputChest = pos; info("Enchanter:  finished output @ {}", pos);
        }
    }

    /** A genuine, non-empty item. Empty container slots can arrive as air stacks (id AIR, count 0), NOT the
     *  {@link Container#EMPTY_STACK} sentinel, so a sentinel-only check would mis-read an empty chest as full
     *  (e.g. the empty output chest would never be recognised). Mirrors {@link KitMaker}'s isRealItem. */
    private boolean isRealItem(@Nullable ItemStack s) {
        return s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }

    private void finishLayout() {
        if (inputChest == null) { abort("no chest holding only gear to enchant found (the input)"); return; }
        if (bookChests.isEmpty()) { abort("no chest of enchanted books found (the book source)"); return; }
        if (outputChest == null) {      // finished pieces go back where they came from; they're skipped there next time
            outputChest = inputChest;
            info("Enchanter:  no empty chest - finished gear goes back into the gear input @ {}", inputChest);
        }
        if (CONFIG.client.extra.enchanter.throwXp && xpChest == null) { abort("no XP-bottle chest found (or turn off /enc xp)"); return; }
        info("Enchanter: layout OK - {} book source(s){}. Enchanting.", bookChests.size(), xpChest != null ? ", XP chest" : "");
        go(State.NEXT_ITEM);
    }

    // ---------------------------------------------------------------- next item

    private void tickNextItem() {
        var cfg = CONFIG.client.extra.enchanter;
        if (cfg.maxItems > 0 && cyclesDone >= cfg.maxItems) { doneReason = "reached max items (" + cfg.maxItems + ")"; go(State.DONE); return; }
        switch (step) {
            case 0 -> {
                // resume-safe: if the piece it pulled is still carried (interrupted cycle), carry on with it. Only that
                // piece: the bot's own sword, pickaxe or spare armour in its inventory are never touched.
                int held = findInInv(this::isWorkedGear);
                if (held != -1) { go(State.PLAN); return; }
                if (!arrivedAt(new GoalNear(inputChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(inputChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(inputChest); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort("gear input chest wouldn't open"); return; }
                    open(inputChest); timer = cfg.settleTicks; return;
                }
                Container c = openContainer();
                int src = c == null ? -1 : findContainerSlot(c, st -> isBaseGear(st) && !atTemplate(st));
                if (src == -1) { closeContainer(); doneReason = "no more gear to enchant in the input chest"; go(State.DONE); return; }
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                workedGear = gearSig(c.getItemStack(src));
                shiftClick(c, src);
                timer = cfg.fillDelayTicks; step = 2;
            }
            default -> {
                Container c = openContainer();
                if (c != null && findPlayerWindowSlot(c, this::isWorkedGear) != -1) { closeContainer(); go(State.PLAN); }
                else if (++attempts >= 12) { abort("pulled a gear item but it didn't reach the inventory"); }
                else timer = cfg.fillDelayTicks;
            }
        }
    }

    // ---------------------------------------------------------------- plan

    private void tickPlan() {
        // the inventory cache only catches up once the gear chest's window has closed
        if (openContainerId() != 0) { if (++attempts > 40) closeContainer(); timer = 1; return; }
        int slot = findInInv(this::isWorkedGear);
        if (slot == -1) {
            if (++attempts < 20) { timer = 1; return; }
            workedGear = null; go(State.NEXT_ITEM); return;      // gear really gone -> pull another
        }
        ItemStack gear = CACHE.getPlayerCache().getPlayerInventory().get(slot);
        currentItemName = itemName(gear);
        Map<String, Integer> existing = enchMapOf(gear);
        int repairCost = repairCostOf(gear);

        Map<String, Integer> target = EnchantTemplates.forItem(currentItemName,
            CONFIG.client.extra.enchanter.variantChoices, CONFIG.client.extra.enchanter.curseChoices);
        if (target == null) { abort("no template for " + currentItemName); return; }

        neededBooks.clear();
        for (var e : target.entrySet()) {
            if (existing.getOrDefault(e.getKey(), 0) < e.getValue()) neededBooks.add(new Need(e.getKey(), e.getValue()));
        }
        if (neededBooks.isEmpty()) {            // already at template -> just deposit it
            info("Enchanter: {} already matches its template - depositing.", currentItemName);
            go(State.DEPOSIT); return;
        }
        List<Need> missing = unavailable(neededBooks);
        if (!missing.isEmpty()) {               // say so now, before carrying books (or unpacking shulkers) for nothing
            if (!CONFIG.client.extra.enchanter.skipMissing) {
                abort("the book chests have no " + needList(missing) + " book (looked at loose books and inside shulkers)"
                    + " - stock it, or .enc skipmissing on to build without it");
                return;
            }
            neededBooks.removeAll(missing);
            if (neededBooks.isEmpty()) { abort("none of the books " + currentItemName + " still needs are in the station"); return; }
            info("Enchanter: no {} book - building {} without it (skipmissing on).", needList(missing), currentItemName);
        }

        EnchItem base = EnchItem.item(existing, repairCost);
        List<EnchItem> bookLeaves = new ArrayList<>();
        for (Need n : neededBooks) bookLeaves.add(EnchItem.book(n.ench(), n.level()));
        plan = EnchantOptimizer.optimize(base, bookLeaves);
        if (!plan.feasible) {
            abort("can't build " + currentItemName + " under the 40-level cap (" + neededBooks.size() + " enchants)");
            return;
        }
        stepIdx = 0; bookChestIdx = 0; gatherPass = 0;
        info("Enchanter: {} -> {} books, {} anvil steps, ~{} levels total.",
            currentItemName, neededBooks.size(), plan.steps.size(), plan.totalCost);
        go(State.GATHER);
    }

    // ---------------------------------------------------------------- gather books

    private void tickGather() {
        var cfg = CONFIG.client.extra.enchanter;
        switch (step) {
            case 0 -> {
                if (allBooksGathered()) { if (openContainerId() != 0) closeContainer(); afterGather(); return; }
                if (bookChestIdx >= bookChests.size() && gatherPass == 0) { gatherPass = 1; bookChestIdx = 0; }
                // the unpacking pass only revisits sources that had a shulker holding a book still needed
                while (gatherPass == 1 && bookChestIdx < bookChests.size() && !holdsNeededShulker(bookChests.get(bookChestIdx))) bookChestIdx++;
                if (bookChestIdx >= bookChests.size()) { if (openContainerId() != 0) closeContainer(); abort("missing books: " + missingBooksStr()); return; }
                BlockPos src = bookChests.get(bookChestIdx);
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { bookChestIdx++; step = 0; return; }   // skip unreachable
                    open(bookChests.get(bookChestIdx)); timer = cfg.settleTicks; return;
                }
                step = 2; attempts = 0; lastGatherSlot = -1;
            }
            default -> {
                if (openContainerId() == 0) { step = 0; return; }
                Container c = openContainer();
                if (c == null) { timer = cfg.fillDelayTicks; return; }
                BlockPos here = bookChests.get(bookChestIdx);
                remember(here, c);
                int slot = neededBookContainerSlot(c);
                if (slot != -1) {
                    // A book is stack-size 1, so it needs a free slot to land in. No room -> we'd loop forever.
                    if (emptyMainSlots() == 0) { abort("inventory full - free some slots so books can be gathered"); return; }
                    if (slot != lastGatherSlot) { lastGatherSlot = slot; attempts = 0; }   // moved on to a new book = progress
                    else if (++attempts >= 40) { abort("stuck gathering a book (container desynced)"); return; }
                    if (!inventoryBusy()) shiftClick(c, slot);
                    timer = cfg.fillDelayTicks;
                    return;
                }
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }   // let the last book land before looking in shulkers
                int sh = gatherPass == 0 ? -1 : neededBookShulkerSlot(c);
                if (sh != -1) { startUnpack(c, sh, here, UnpackFor.BOOKS, State.GATHER); return; }
                closeContainer(); bookChestIdx++; step = 0; lastGatherSlot = -1; timer = cfg.actionDelayTicks;
            }
        }
    }

    /** Container-half slot of a single-enchant book this plan still needs and doesn't yet hold, or -1. */
    private int neededBookContainerSlot(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isRealItem(s)) continue;
            for (Need n : neededBooks) {
                if (!liveHasSingleBook(c, n) && isSingleBook(s, n)) return i;
            }
        }
        return -1;
    }

    private boolean allBooksGathered() {
        Container c = openContainerId() != 0 ? openContainer() : null;
        for (Need n : neededBooks) if (!liveHasSingleBook(c, n)) return false;
        return true;
    }

    private String missingBooksStr() {
        Container c = openContainerId() != 0 ? openContainer() : null;
        StringBuilder sb = new StringBuilder();
        for (Need n : neededBooks) {
            if (liveHasSingleBook(c, n)) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(n.ench()).append(' ').append(n.level());
        }
        return sb.toString();
    }

    /** Do we carry a single-enchant book for {@code need}? Reads the OPEN window's player slots if a
     *  container is open ({@code c} != null; the standalone cache is stale then), else the inventory. */
    private boolean liveHasSingleBook(@Nullable Container c, Need need) {
        if (c != null) {
            int size = c.getSize();
            for (int i = size - 36; i < size; i++) if (isSingleBook(c.getItemStack(i), need)) return true;
            return false;
        }
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (isSingleBook(inv.get(i), need)) return true;
        return false;
    }

    /** After books are gathered: top up the XP-bottle reserve (if charging) before combining. */
    private void afterGather() {
        var cfg = CONFIG.client.extra.enchanter;
        if (cfg.throwXp && xpChest != null) {
            int want = Math.max(cfg.xpBottleReserve, bottleEstimate());
            if (countBottlesInInv() < want) { bottleTarget = want; afterBottles = State.COMBINE; go(State.PULL_BOTTLES); return; }
        }
        go(State.COMBINE);
    }

    /** Pull XP bottles from the bottle chest until carrying {@link #bottleTarget}, then return to {@link #afterBottles}. */
    private void tickPullBottles() {
        var cfg = CONFIG.client.extra.enchanter;
        if (xpChest == null) { go(afterBottles); return; }
        switch (step) {
            case 0 -> {
                if (countBottlesInInv() >= bottleTarget) { go(afterBottles); return; }
                if (!arrivedAt(new GoalNear(xpChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(xpChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(xpChest); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort("XP-bottle chest wouldn't open"); return; }
                    open(xpChest); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            default -> {
                if (openContainerId() == 0) { step = 0; return; }
                Container c = openContainer();
                if (c == null) { timer = cfg.fillDelayTicks; return; }
                if (countBottlesInInv() >= bottleTarget) { closeContainer(); go(afterBottles); return; }
                int slot = findContainerSlot(c, this::isBottle);
                if (slot == -1 && !inventoryBusy()) {
                    int sh = findRichestShulkerSlot(c, this::isBottle);
                    if (sh != -1) { startUnpack(c, sh, xpChest, UnpackFor.BOTTLES, State.PULL_BOTTLES); return; }
                }
                if (slot == -1) {     // chest dry — use what we have (or fail if none at all)
                    if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                    closeContainer();
                    if (countBottlesInInv() <= 0) { abort("XP-bottle chest is empty - restock it"); return; }
                    go(afterBottles);
                    return;
                }
                if (!inventoryBusy()) shiftClick(c, slot);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    // ---------------------------------------------------------------- unpack a shulker (books / bottles)

    /** Take the shulker at container slot {@code slot} out of {@code chest} (open as {@code c}) to unpack it. */
    private void startUnpack(Container c, int slot, BlockPos chest, UnpackFor what, State back) {
        var cfg = CONFIG.client.extra.enchanter;
        // room for the shulker itself plus at least one stack taken out of it
        if (freePlayerSlots(c) < 2) { abort("inventory full - free at least 2 slots so a shulker can be unpacked"); return; }
        shulkersBefore = shulkerInvSlots();
        unpackChest = chest; unpackFor = what; unpackReturn = back;
        unpackTaken = 0; unpackSlot = -1; placeTries = 0; avoidSpot = null; placedShulker = null;
        shiftClick(c, slot);
        info("Enchanter: unpacking a shulker of {} from {}.", what == UnpackFor.BOOKS ? "books" : "XP bottles", chest);
        go(State.UNPACK);
        timer = cfg.fillDelayTicks;
    }

    private void tickUnpack() {
        var cfg = CONFIG.client.extra.enchanter;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        switch (step) {
            case 0 -> {     // the shulker reaches the inventory
                if (inventoryBusy()) return;
                int s = newShulkerSlot();
                if (s == -1) {
                    if (++attempts >= 12) abort("took a shulker out of " + unpackChest + " but it didn't reach the inventory");
                    else timer = cfg.fillDelayTicks;
                    return;
                }
                unpackSlot = s;
                closeContainer();
                step = 1; attempts = 0; timer = cfg.actionDelayTicks;
            }
            case 1 -> {     // hold it in hotbar slot 1: placing takes the first shulker of that colour it finds, so it
                            // must be this one and not one of the bot's own
                if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
                if (inventoryBusy()) return;
                ItemStack mine = inv.get(unpackSlot);
                if (!isShulkerBox(mine)) { abort("lost track of the shulker taken from " + unpackChest); return; }
                ItemStack off = inv.get(45);
                if (isRealItem(off) && off.getId() == mine.getId()) {
                    abort("the offhand holds a shulker of the same colour, so it can't place the right one");
                    return;
                }
                var req = InventoryActionRequest.builder().owner(this).priority(ACTION_PRIORITY);
                if (unpackSlot == 36) req.actions(new SetHeldItem(0));
                else req.actions(new MoveToHotbarSlot(unpackSlot, MoveToHotbarAction.SLOT_1), new SetHeldItem(0));
                INVENTORY.submit(req.build());
                unpackSlot = 36;
                step = 2; timer = cfg.fillDelayTicks;
            }
            case 2 -> {     // place it beside the bot
                if (inventoryBusy()) return;
                if (!isShulkerBox(inv.get(36))) { abort("lost track of the shulker taken from " + unpackChest); return; }
                if (BARITONE.isActive()) BARITONE.stop();
                BlockPos spot = selectSpotBeside(avoidSpot);
                if (spot == null) {
                    if (++placeTries > 8) abort("no free spot beside the bot to place a shulker");
                    else timer = cfg.actionDelayTicks;
                    return;
                }
                place(spot, itemDataAt(36));
                placedShulker = spot;
                step = 3; attempts = 0; timer = cfg.settleTicks;
            }
            case 3 -> {     // wait for it to appear
                if (isShulkerBlock(placedShulker)) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    unpackTaken = -carriedCount(null);   // what it carries before taking; the difference is reported
                    step = 4; attempts = 0; return;
                }
                if (++attempts > 10) {
                    avoidSpot = placedShulker; placedShulker = null;
                    if (++placeTries > 8) { abort("couldn't place the shulker"); return; }
                    step = 2; return;
                }
                timer = 2;
            }
            case 4 -> {     // open it
                if (BARITONE.isActive()) BARITONE.stop();
                open(placedShulker); timer = cfg.settleTicks; step = 5; attempts = 0;
            }
            case 5 -> {
                Container c = openContainer();
                if (openContainerId() == 0 || c == null || c.getType() != ContainerType.SHULKER_BOX) {
                    if (++attempts >= 6) { abort("the placed shulker at " + placedShulker + " wouldn't open"); return; }
                    open(placedShulker); timer = cfg.settleTicks; return;
                }
                step = 6; attempts = 0; lastGatherSlot = -1;
            }
            case 6 -> {     // take what's needed
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 4; return; }
                int slot;
                if (unpackFor == UnpackFor.BOOKS) {
                    slot = freePlayerSlots(c) == 0 ? -1 : neededBookContainerSlot(c);
                } else {
                    slot = countBottlesInInv() >= bottleTarget || !roomForBottles(c) ? -1 : findContainerSlot(c, this::isBottle);
                }
                if (slot != -1) {
                    if (slot != lastGatherSlot) { lastGatherSlot = slot; attempts = 0; }
                    else if (++attempts >= 40) { abort("stuck taking from the shulker at " + placedShulker); return; }
                    shiftClick(c, slot);
                    timer = cfg.fillDelayTicks;
                    return;
                }
                unpackTaken += carriedCount(c);
                closeContainer();
                step = 7; attempts = 0; timer = cfg.actionDelayTicks;
            }
            case 7 -> {     // break it (it always drops itself, contents kept)
                if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
                if (inventoryBusy()) return;
                shulkersBefore = shulkerInvSlots();
                setBreakingAllowed(true);
                step = 8; attempts = 0;
            }
            case 8 -> {
                if (isShulkerBlock(placedShulker)) {
                    if (++attempts > 200) { setBreakingAllowed(false); abort("couldn't break the shulker at " + placedShulker); return; }
                    breakAt(placedShulker, true);
                    return;
                }
                step = 9; attempts = 0;
            }
            case 9 -> {     // pick it up
                int s = newShulkerSlot();
                if (s != -1) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    setBreakingAllowed(false);
                    placedShulker = null;
                    unpackSlot = s;
                    step = 10; attempts = 0; timer = cfg.actionDelayTicks;
                    return;
                }
                if (!BARITONE.isActive()) BARITONE.pickup();
                if (++attempts > 80) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    setBreakingAllowed(false);
                    abort("the shulker from " + unpackChest + " wasn't picked up (it dropped near " + placedShulker + ")");
                    return;
                }
                timer = 2;
            }
            case 10 -> {    // back to its chest
                if (unpackChest == null) { abort("lost the chest the shulker came from"); return; }
                if (!arrivedAt(new GoalNear(unpackChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(unpackChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(unpackChest); timer = cfg.settleTicks; step = 11; attempts = 0;
            }
            case 11 -> {
                if (openContainerId() == 0 || openContainer() == null) {
                    if (++attempts >= 6) { abort("couldn't reopen " + unpackChest + " to put the shulker back"); return; }
                    open(unpackChest); timer = cfg.settleTicks; return;
                }
                step = 12; attempts = 0;
            }
            default -> {    // put it back
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 10; return; }
                int w = c.getSize() - 36 + (unpackSlot - 9);
                if (!isShulkerBox(c.getItemStack(w))) {      // gone from the inventory = back in the chest
                    remember(unpackChest, c);
                    closeContainer();
                    String what = unpackFor == UnpackFor.BOOKS ? "book(s)" : "XP bottles";
                    if (unpackTaken == 0) { abort("unpacked a shulker from " + unpackChest + " but nothing in it could be taken"); return; }
                    info("Enchanter: took {} {} from a shulker and put it back in {}.", unpackTaken, what, unpackChest);
                    unpackChest = null; unpackSlot = -1;
                    go(unpackReturn);
                    timer = cfg.actionDelayTicks;
                    return;
                }
                if (findContainerSlot(c, s -> !isRealItem(s)) == -1) { abort("no room in " + unpackChest + " to put the shulker back"); return; }
                if (++attempts > 12) { abort("couldn't put the shulker back in " + unpackChest); return; }
                shiftClick(c, w);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    /** Books or XP bottles (whatever is being unpacked) in the player half of the open window. */
    private int carriedCount(@Nullable Container c) {
        if (unpackFor == UnpackFor.BOTTLES) return countBottlesInInv();
        int n = 0;
        if (c != null) {
            int size = c.getSize();
            for (int i = Math.max(0, size - 36); i < size; i++) if (isEnchantedBook(c.getItemStack(i))) n++;
        } else {
            var inv = CACHE.getPlayerCache().getPlayerInventory();
            for (int i = 9; i <= 44; i++) if (isEnchantedBook(inv.get(i))) n++;
        }
        return n;
    }

    private boolean isShulkerBlock(@Nullable BlockPos p) {
        return p != null && com.aquarius.feature.player.World.getBlock(p.x(), p.y(), p.z()).name().endsWith("shulker_box");
    }

    /** Player-inventory slots (9-44) holding a shulker box, read from the open window when one is open. */
    private Set<Integer> shulkerInvSlots() {
        Set<Integer> out = new HashSet<>();
        Container c = openContainerId() != 0 ? openContainer() : null;
        if (c != null) {
            int base = c.getSize() - 36;
            for (int k = 0; k < 36; k++) if (isShulkerBox(c.getItemStack(base + k))) out.add(9 + k);
        } else {
            var inv = CACHE.getPlayerCache().getPlayerInventory();
            for (int i = 9; i <= 44; i++) if (isShulkerBox(inv.get(i))) out.add(i);
        }
        return out;
    }

    /** The inventory slot of a shulker that wasn't there at the last {@link #shulkersBefore} snapshot, or -1. */
    private int newShulkerSlot() {
        for (int i : shulkerInvSlots()) if (!shulkersBefore.contains(i)) return i;
        return -1;
    }

    private int freePlayerSlots(Container c) {
        int n = 0, size = c.getSize();
        for (int i = Math.max(0, size - 36); i < size; i++) if (!isRealItem(c.getItemStack(i))) n++;
        return n;
    }

    private boolean roomForBottles(Container c) {
        int size = c.getSize();
        for (int i = Math.max(0, size - 36); i < size; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isRealItem(s) || (isBottle(s) && s.getAmount() < 64)) return true;
        }
        return false;
    }

    /** The shulker in this chest holding the most distinct books the plan still needs (and doesn't carry), or -1. */
    private int neededBookShulkerSlot(Container c) {
        int best = -1, bestN = 0;
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isShulkerBox(s)) continue;
            List<ItemStack> in = containerContents(s);
            int n = 0;
            for (Need need : neededBooks) {
                if (liveHasSingleBook(c, need)) continue;
                for (ItemStack x : in) if (isSingleBook(x, need)) { n++; break; }
            }
            if (n > bestN) { bestN = n; best = i; }
        }
        return best;
    }

    /** From what was last read there: does this source hold a shulker with a book the plan still needs? */
    private boolean holdsNeededShulker(BlockPos pos) {
        Container open = openContainerId() != 0 ? openContainer() : null;
        for (ItemStack s : seen.getOrDefault(pos, List.of())) {
            if (!isShulkerBox(s)) continue;
            for (ItemStack in : containerContents(s))
                for (Need n : neededBooks) if (!liveHasSingleBook(open, n) && isSingleBook(in, n)) return true;
        }
        return false;
    }

    /** Keep a copy of a book source's contents (container half), for {@link #unavailable}. */
    private void remember(@Nullable BlockPos pos, Container c) {
        if (pos == null) return;
        int chestSlots = Math.max(0, c.getSize() - 36);
        List<ItemStack> l = new ArrayList<>(chestSlots);
        for (int i = 0; i < chestSlots; i++) l.add(c.getItemStack(i));
        seen.put(pos, l);
    }

    /** The needs that neither the bot carries nor any book source holds (loose or in a shulker). */
    private List<Need> unavailable(List<Need> needs) {
        Container open = openContainerId() != 0 ? openContainer() : null;
        List<Need> out = new ArrayList<>();
        for (Need n : needs) if (!liveHasSingleBook(open, n) && !inStock(n)) out.add(n);
        return out;
    }

    private boolean inStock(Need n) {
        for (BlockPos b : bookChests) {
            for (ItemStack s : seen.getOrDefault(b, List.of())) {
                if (isSingleBook(s, n)) return true;
                if (isShulkerBox(s)) for (ItemStack in : containerContents(s)) if (isSingleBook(in, n)) return true;
            }
        }
        return false;
    }

    private static String needList(List<Need> needs) {
        StringBuilder sb = new StringBuilder();
        for (Need n : needs) { if (sb.length() > 0) sb.append(", "); sb.append(n.ench()).append(' ').append(n.level()); }
        return sb.toString();
    }

    /** "12 loose books, 3 shulkers holding 81 books" for the scan log. */
    private String bookCensus(Container c) {
        int loose = 0, shulkers = 0, packed = 0;
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (isEnchantedBook(s)) loose++;
            else if (isShulkerBox(s)) {
                int n = 0;
                for (ItemStack in : containerContents(s)) if (isEnchantedBook(in)) n++;
                if (n > 0) { shulkers++; packed += n; }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(loose).append(" loose book").append(loose == 1 ? "" : "s");
        if (shulkers > 0) sb.append(", ").append(shulkers).append(" shulker").append(shulkers == 1 ? "" : "s")
            .append(" holding ").append(packed).append(" book").append(packed == 1 ? "" : "s");
        return sb.toString();
    }

    /** A safe over-estimate of bottles a run consumes (XP points per step / a conservative 5 per bottle). */
    private int bottleEstimate() {
        if (plan == null) return 0;
        int points = 0;
        for (EnchantOptimizer.Step s : plan.steps) points += EnchantCost.xpForLevel(s.cost + CONFIG.client.extra.enchanter.xpBufferLevels);
        return (int) Math.ceil(points / 5.0);
    }

    // ---------------------------------------------------------------- combine in the anvil

    private void tickCombine() {
        var cfg = CONFIG.client.extra.enchanter;
        if (plan == null || stepIdx >= plan.steps.size()) { go(State.DEPOSIT); return; }
        EnchantOptimizer.Step s = plan.steps.get(stepIdx);

        switch (step) {
            case 0 -> {     // top up XP for THIS step, throwing bottles in place (stays low on the XP curve)
                if (!cfg.throwXp || curLevel() >= xpNeed) { step = 1; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                if (countBottlesInInv() <= 0) {      // out of bottles -> refill from the chest, then resume this step
                    bottleTarget = Math.max(cfg.xpBottleReserve, bottleEstimate());
                    afterBottles = State.COMBINE;
                    go(State.PULL_BOTTLES);
                    return;
                }
                if (!isBottle(heldStack())) {        // hold a bottle first
                    int bslot = findInInv(this::isBottle);
                    if (bslot != -1) holdItemAt(bslot);
                    throwState = 0; timer = cfg.fillDelayTicks; return;
                }
                int need = EnchantCost.xpForLevel(xpNeed) - curPoints();
                int tick = (int) (System.nanoTime() / 50_000_000L);
                recentThrows.removeIf(t -> tick - t > 8);
                if (pendingOrbXp() + recentThrows.size() * 7 >= need) {
                    if (throwState == 1) { submitRelease(); throwState = 0; }
                    timer = 1; return;
                }
                if (throwState == 0) {
                    submitThrow(cfg.xpThrowPitch);
                    recentThrows.add(tick);
                    throwState = 1;
                } else {
                    submitRelease(); throwState = 0;
                }
                timer = 0;
            }
            case 1 -> {     // ensure the anvil is present + settled, then go to it and open
                if (anvilPos == null) { abort("lost the anvil position"); return; }
                if (!anvilPresent()) {
                    anvilStableTicks = 0;
                    if (++pillarWaitTicks > cfg.pillarTimeoutTicks) { abort("anvil pillar exhausted (no anvil fell into place)"); return; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    timer = 2; return;
                }
                if (++anvilStableTicks < cfg.anvilSettleTicks) { timer = 2; return; }   // let a freshly-fallen anvil settle
                pillarWaitTicks = 0;
                if (!arrivedAt(new GoalNear(anvilPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(anvilPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                anvilCost = -1;
                open(anvilPos); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            case 2 -> {     // wait for the anvil window
                Container c = openContainer();
                if (openContainerId() == 0 || c == null || c.getType() != ContainerType.ANVIL) {
                    if (!anvilPresent()) { step = 1; return; }       // it shattered while opening
                    if (++attempts >= 6) { abort("anvil wouldn't open"); return; }
                    open(anvilPos); timer = cfg.settleTicks; return;
                }
                step = 3; attempts = 0;
            }
            case 3 -> {     // place the target into input slot 0
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 1; return; }
                if (matchesSig(c.getItemStack(0), s.target)) { step = 4; attempts = 0; return; }
                int tslot = findPlayerWindowSlot(c, w -> matchesSig(w, s.target));
                if (tslot == -1 || ++attempts > 20) { abort(anvilDump(c, s, "target")); return; }
                if (!inventoryBusy()) shiftClick(c, tslot);
                timer = cfg.fillDelayTicks;
            }
            case 4 -> {     // place the sacrifice into input slot 1
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 1; return; }
                if (matchesSig(c.getItemStack(1), s.sacrifice)) { timer = cfg.anvilSettleTicks; step = 5; attempts = 0; return; }
                int sslot = findPlayerWindowSlot(c, w -> matchesSig(w, s.sacrifice));
                if (sslot == -1 || ++attempts > 20) { abort(anvilDump(c, s, "sacrifice")); return; }
                if (!inventoryBusy()) shiftClick(c, sslot);
                timer = cfg.fillDelayTicks;
            }
            case 5 -> {     // read + take the result from output slot 2
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 1; return; }
                ItemStack out = c.getItemStack(2);
                if (out == Container.EMPTY_STACK) {
                    if (++attempts >= 8) { abort("anvil output empty on step " + (stepIdx + 1) + " (too expensive / items mismatch)"); return; }
                    timer = cfg.anvilSettleTicks; return;
                }
                if (cfg.throwXp && anvilCost > 0 && curLevel() < anvilCost) {
                    xpNeed = anvilCost;
                    closeContainer();
                    step = 0; timer = cfg.actionDelayTicks; return;
                }
                if (!inventoryBusy()) shiftClick(c, 2);
                timer = cfg.anvilSettleTicks; step = 6; attempts = 0;
            }
            default -> {    // verify the result reached the inventory, then advance to the next step
                if (carrying(s.result)) {
                    if (openContainerId() != 0) closeContainer();
                    if (!s.result.isBook) workedGear = currentItemName + new java.util.TreeMap<>(s.result.enchants);
                    stepIdx++;
                    xpNeed = 0;
                    step = 0; timer = cfg.actionDelayTicks;     // step 0 re-checks XP for the next step
                    return;
                }
                if (++attempts >= 12) { abort("couldn't take the anvil result on step " + (stepIdx + 1) + " (insufficient XP?)"); return; }
                timer = cfg.anvilSettleTicks;
            }
        }
    }

    private String anvilDump(Container c, EnchantOptimizer.Step s, String what) {
        StringBuilder sb = new StringBuilder("couldn't place the " + what + " for anvil step " + (stepIdx + 1)
            + " (want target " + sigStr(s.target) + ", sacrifice " + sigStr(s.sacrifice) + "; anvil has");
        for (int i = 0; i < 3; i++) {
            ItemStack st = c.getItemStack(i);
            sb.append(' ').append(i).append('=').append(isRealItem(st) ? itemName(st) + enchMapOf(st) : "empty");
        }
        return sb.append(")").toString();
    }

    private static String sigStr(EnchItem e) { return (e.isBook ? "book" : "item") + e.enchants; }

    private boolean anvilPresent() {
        return anvilPos != null && isAnvilName(com.aquarius.feature.player.World.getBlock(anvilPos.x(), anvilPos.y(), anvilPos.z()).name());
    }

    /** Is the result stack carried? Reads the open window's player slots if a container is open, else the inv. */
    private boolean carrying(EnchItem sig) {
        if (openContainerId() != 0) {
            Container c = openContainer();
            return c != null && findPlayerWindowSlot(c, w -> matchesSig(w, sig)) != -1;
        }
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (matchesSig(inv.get(i), sig)) return true;
        return false;
    }

    // ---------------------------------------------------------------- xp bottles

    private int curLevel() { return CACHE.getPlayerCache().getThePlayer().getLevel(); }

    private final List<Integer> recentThrows = new ArrayList<>();

    private int curPoints() {
        var p = CACHE.getPlayerCache().getThePlayer();
        int l = p.getLevel();
        int base = EnchantCost.xpForLevel(l);
        return base + (int) (p.getExperience() * (EnchantCost.xpForLevel(l + 1) - base));
    }

    private int pendingOrbXp() {
        var p = CACHE.getPlayerCache().getThePlayer();
        int sum = 0;
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (!(e instanceof com.aquarius.cache.data.entity.EntityExperienceOrb orb)) continue;
            double dx = e.getX() - p.getX(), dy = e.getY() - p.getY(), dz = e.getZ() - p.getZ();
            if (dx * dx + dy * dy + dz * dz <= 16) sum += orb.getExp();
        }
        return sum;
    }

    private boolean isBottle(@Nullable ItemStack s) { return matchesName(s, "experience_bottle"); }

    private int countBottlesInInv() {
        if (openContainerId() != 0) {
            Container c = openContainer();
            if (c != null) {
                int n = 0, size = c.getSize();
                for (int i = Math.max(0, size - 36); i < size; i++) { ItemStack st = c.getItemStack(i); if (isBottle(st)) n += st.getAmount(); }
                return n;
            }
        }
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int i = 9; i <= 44; i++) { ItemStack st = inv.get(i); if (isBottle(st)) n += st.getAmount(); }
        return n;
    }

    private ItemStack heldStack() {
        var pc = CACHE.getPlayerCache();
        return pc.getPlayerInventory().get(36 + pc.getHeldItemSlot());
    }

    /** Use the held XP bottle (a single right-click "throw"), looking down so it breaks at the bot's feet. */
    private void submitThrow(float pitch) {
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .pressingForward(false).pressingBack(false).sneaking(false).sprinting(false)
                .rightClick(true).hand(Hand.MAIN_HAND)
                .clickTarget(ClickTarget.None.INSTANCE).clickRequiresRotation(false)
                .build())
            .yaw(CACHE.getPlayerCache().getYaw())
            .pitch(pitch)
            .priority(ACTION_PRIORITY)
            .build());
    }

    /** Release the right-click between throws so the next press registers as a fresh use. */
    private void submitRelease() {
        var pc = CACHE.getPlayerCache();
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .pressingForward(false).pressingBack(false).sneaking(false).sprinting(false)
                .rightClick(false).hand(Hand.MAIN_HAND)
                .clickTarget(ClickTarget.None.INSTANCE).clickRequiresRotation(false)
                .build())
            .yaw(pc.getYaw())
            .pitch(pc.getPitch())
            .priority(ACTION_PRIORITY)
            .build());
    }

    // ---------------------------------------------------------------- deposit

    private void tickDeposit() {
        var cfg = CONFIG.client.extra.enchanter;
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(outputChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(outputChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(outputChest); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() != 0) { step = 2; attempts = 0; }
                else if (++attempts >= 6) abort("output chest wouldn't open");
                else { open(outputChest); timer = cfg.settleTicks; }
            }
            default -> {
                Container c = openContainer();
                if (c == null) { step = 0; return; }
                int src = findPlayerWindowSlot(c, this::isFinishedGear);
                if (src == -1) {                         // gear deposited -> next item
                    closeContainer();
                    cyclesDone++;
                    info("Enchanter: item #{} ({}) finished + deposited.", cyclesDone, currentItemName);
                    workedGear = null;
                    resetItem();
                    go(State.NEXT_ITEM);
                    return;
                }
                if (outputFull(c)) { closeContainer(); doneReason = "output chest is full"; go(State.DONE); return; }
                if (!inventoryBusy()) shiftClick(c, src);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    private boolean outputFull(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (!isRealItem(c.getItemStack(i))) return false;   // air stacks are empty too
        return true;
    }

    /** The finished gear = the piece it has been working on (not just any carried item of that type). */
    private boolean isFinishedGear(@Nullable ItemStack s) {
        return isWorkedGear(s);
    }

    /** Item name + enchant map: what identifies the piece being worked on from pull to deposit. */
    private @Nullable String gearSig(@Nullable ItemStack s) {
        if (!isRealItem(s) || isEnchantedBook(s)) return null;
        return itemName(s) + new java.util.TreeMap<>(enchMapOf(s));
    }

    /** Gear with nothing left to add: its whole template, or (skipmissing on) all that the stocked books allow.
     *  It's left where it is in the gear input. */
    private boolean atTemplate(@Nullable ItemStack s) {
        var cfg = CONFIG.client.extra.enchanter;
        Map<String, Integer> target = EnchantTemplates.forItem(itemName(s), cfg.variantChoices, cfg.curseChoices);
        if (target == null) return false;
        Map<String, Integer> have = enchMapOf(s);
        List<Need> needs = new ArrayList<>();
        for (var e : target.entrySet()) if (have.getOrDefault(e.getKey(), 0) < e.getValue()) needs.add(new Need(e.getKey(), e.getValue()));
        if (needs.isEmpty()) return true;
        return cfg.skipMissing && unavailable(needs).size() == needs.size();
    }

    /** The piece pulled from the gear input (as it stands after the anvil steps done so far). */
    private boolean isWorkedGear(@Nullable ItemStack s) {
        String sig = workedGear;
        return sig != null && sig.equals(gearSig(s));
    }

    // ---------------------------------------------------------------- item / enchant helpers

    private static boolean isAnvilName(String n) { return n.endsWith("anvil"); }   // anvil / chipped_anvil / damaged_anvil

    private boolean isEnchantedBook(@Nullable ItemStack s) { return matchesName(s, "enchanted_book"); }

    /** A container item we'd treat as raw input gear: has a known template family and isn't a book. */
    private boolean isBaseGear(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK || isEnchantedBook(s)) return false;
        return EnchantTemplates.familyOf(itemName(s)) != null;
    }

    /** A single-enchant book carrying {@code need} at >= its level. */
    private boolean isSingleBook(@Nullable ItemStack s, Need need) {
        if (!isEnchantedBook(s)) return false;
        Map<String, Integer> m = enchMapOf(s);
        Integer lv = m.get(need.ench());
        return m.size() == 1 && lv != null && lv >= need.level();
    }

    /** A stack matches a plan signature: same book-ness, same enchant set (and item type, for gear). */
    private boolean matchesSig(@Nullable ItemStack s, EnchItem sig) {
        if (s == null || s == Container.EMPTY_STACK) return false;
        boolean book = isEnchantedBook(s);
        if (book != sig.isBook) return false;
        if (!book && !matchesName(s, currentItemName)) return false;   // pin gear to the worked item type
        return enchMapOf(s).equals(sig.enchants);
    }

    /** The enchant map (registry name -> level) of a stack: STORED_ENCHANTMENTS for books, else ENCHANTMENTS. */
    private Map<String, Integer> enchMapOf(@Nullable ItemStack s) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (s == null || s == Container.EMPTY_STACK) return out;
        var comps = s.getDataComponentsOrEmpty();
        ItemEnchantments e = isEnchantedBook(s) ? comps.get(DataComponentTypes.STORED_ENCHANTMENTS) : comps.get(DataComponentTypes.ENCHANTMENTS);
        if (e == null) e = comps.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (e == null) e = comps.get(DataComponentTypes.ENCHANTMENTS);
        if (e == null) return out;
        for (var entry : e.getEnchantments().int2IntEntrySet()) {
            EnchantmentData data = EnchantmentRegistry.REGISTRY.get(entry.getIntKey());
            if (data != null) out.put(data.name(), entry.getIntValue());
        }
        return out;
    }

    /** The prior-work penalty (minecraft:repair_cost) of a stack — 0 for a fresh item. */
    private int repairCostOf(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return 0;
        Integer rc = s.getDataComponentsOrEmpty().get(DataComponentTypes.REPAIR_COST);
        return rc == null ? 0 : rc;
    }

    // ---------------------------------------------------------------- status

    public String statusLine() {
        if (complete) return "done (" + cyclesDone + " items)";
        if (paused) return "paused";
        if (state == State.IDLE) return "idle";
        String item = currentItemName == null ? "" : " " + currentItemName;
        String prog = (plan != null && state == State.COMBINE) ? " step " + (stepIdx + 1) + "/" + plan.steps.size() : "";
        return state.name().toLowerCase() + item + prog + " (" + cyclesDone + " done)";
    }

    public String setupLine() {
        return "anvil " + (anvilPos != null) + ", input " + (inputChest != null)
            + ", books " + bookChests.size() + ", output " + (outputChest != null)
            + ", xp-chest " + (xpChest != null);
    }

    /** Current XP level + carried bottles, for the command embed. */
    public String xpLine() {
        return "level " + curLevel() + ", bottles carried " + countBottlesInInv();
    }

    public boolean isPaused() { return paused; }
    public boolean isComplete() { return complete; }
}
