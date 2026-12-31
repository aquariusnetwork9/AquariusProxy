package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.enchant.EnchantCost;
import com.aquarius.feature.enchant.EnchantCost.EnchItem;
import com.aquarius.feature.enchant.EnchantOptimizer;
import com.aquarius.feature.enchant.EnchantTemplates;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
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
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.ItemEnchantments;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;

public class Enchanter extends AbstractFieldModule implements Job {

    private enum State {
        IDLE, SCAN_LAYOUT, NEXT_ITEM, PLAN, GATHER, PULL_BOTTLES, UNPACK, COMBINE, DEPOSIT, DONE
    }

    private enum UnpackFor { BOOKS, BOTTLES }

    private record Need(String ench, int level) {}

    private static final int RECONNECT_GRACE_TICKS = 100;

    private State state = State.IDLE;
    private int step;
    private int timer;
    private int attempts;
    private int reconnectGrace;
    private @Nullable GoalNear pathGoal;

    private @Nullable BlockPos anvilPos;
    private @Nullable BlockPos inputChest;
    private final List<BlockPos> bookChests = new ArrayList<>();
    private @Nullable BlockPos outputChest;
    private @Nullable BlockPos xpChest;
    private final List<BlockPos> scanQueue = new ArrayList<>();

    private State afterBottles = State.COMBINE;
    private int bottleTarget;
    private int throwState;
    private int bottlesBeforeThrow;
    private int throwTries;

    private @Nullable String currentItemName;
    private @Nullable String workedGear;
    private final List<Need> neededBooks = new ArrayList<>();
    private EnchantOptimizer.@Nullable Plan plan;
    private int stepIdx;
    private int bookChestIdx;
    private int gatherPass;
    private int lastGatherSlot = -1;

    private UnpackFor unpackFor = UnpackFor.BOOKS;
    private State unpackReturn = State.GATHER;
    private final ShulkerUnpack unpack = new ShulkerUnpack();
    private final Map<BlockPos, List<ItemStack>> seen = new HashMap<>();

    private int anvilStableTicks;
    private int pillarWaitTicks;

    private volatile int anvilCost = -1;
    private int xpNeed;
    private int cyclesDone;
    private String doneReason = "stopped";
    private boolean doneShort;
    private volatile String lastReason = "";
    private boolean paused;
    private boolean complete;
    private boolean hazardPaused;
    private volatile boolean rescanRequested;
    private volatile boolean scanOnly;

    @Override
    public String jobName() { return "Enchanter"; }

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
        paused = false; complete = false; hazardPaused = false; doneShort = false;
        lastReason = "";
        reconnectGrace = 0;
        cyclesDone = 0;
        anvilPos = null; inputChest = null; outputChest = null; xpChest = null;
        bookChests.clear(); scanQueue.clear(); seen.clear();
        throwState = 0;
        if (state == State.UNPACK && unpack.placedAt() != null)
            warn("Enchanter: a shulker it was unpacking may still be placed at {} - check it.", unpack.placedAt());
        resetItem();
        setBreakingAllowed(false);
        go(State.SCAN_LAYOUT);
        info("Enchanter: scanning the station (anvil + chests) within {} blocks.", CONFIG.client.extra.enchanter.scanRadius);
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        if (state == State.UNPACK && unpack.placedAt() != null)
            warn("Enchanter: stopped while unpacking - a shulker may still be placed at {}.", unpack.placedAt());
        state = State.IDLE;
    }

    private void onStarting(ClientBotTick.Starting event) {
        if (state != State.IDLE && !complete) {
            onEnable();
            reconnectGrace = RECONNECT_GRACE_TICKS;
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
        lastReason = reason;
        if (doneShort) Jobs.failed(this, reason, tally());
        else Jobs.finished(this, reason, tally());
        CONFIG.client.extra.enchanter.enabled = false;
        syncEnabledFromConfig();
        if (CONFIG.client.extra.enchanter.autoDisconnect && !Routines.isRunning()) executeCommand("disconnect", true);
    }

    private void abort(String reason) {
        scanOnly = false;
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        paused = true;
        state = State.IDLE;
        lastReason = reason;
        Jobs.failed(this, reason, tally());
    }

    private String tally() { return cyclesDone + " enchanted"; }

    public void requestRescan() { rescanRequested = true; }

    public void scanOnlyRun() {
        scanOnly = true;
        CONFIG.client.extra.enchanter.enabled = true;
        syncEnabledFromConfig();
    }

    private void onTick(ClientBotTick event) {
        var cfg = CONFIG.client.extra.enchanter;
        if (notReady()) return;
        if (reconnectGrace > 0) {
            if (--reconnectGrace > 0) return;
            info("Enchanter: world loaded after (re)connect - resuming.");
        }
        if (rescanRequested) { rescanRequested = false; Jobs.started(this); onEnable(); return; }
        if (state == State.IDLE || complete || paused) return;

        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) {
            if (!hazardPaused) {
                hazardPaused = true;
                if (BARITONE.isActive()) BARITONE.stop();
                warn("Enchanter: player within {} blocks - pausing.", (int) cfg.playerPauseRange);
                Jobs.waiting(this, "a player is nearby");
            }
            return;
        }
        if (hazardPaused) { hazardPaused = false; Jobs.started(this); info("Enchanter: clear - resuming."); }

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

    private void tickScanLayout() {
        var cfg = CONFIG.client.extra.enchanter;
        switch (step) {
            case 0 -> {
                BlockPos pf = playerFeet();
                int radius = Math.min(32, cfg.scanRadius);
                anvilPos = nearestBlock(radius, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, Enchanter::isAnvilName);
                List<BlockPos> raw = findBlocks(radius, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp,
                    n -> isContainerBlockName(n) || n.endsWith("shulker_box"));
                scanQueue.clear();
                bookChests.clear(); inputChest = null; outputChest = null;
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
                    if (++attempts >= 6) { scanQueue.remove(0); step = 1; return; }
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
        if (!anyBottle && !anyBook && !anyGear) {
            if (findShulkerSlotContaining(c, this::isBottle) != -1) { anyItem = true; anyBottle = true; }
            if (findShulkerSlotContaining(c, this::isEnchantedBook) != -1) { anyItem = true; anyBook = true; }
            if (findShulkerSlotContaining(c, this::isBaseGear) != -1) anyItem = true;
        }
        boolean claimed = false;
        if (anyBottle && xpChest == null) { xpChest = pos; claimed = true; info("Enchanter:  XP-bottle source @ {}", pos); }
        if (anyBook) {
            if (!bookChests.contains(pos)) bookChests.add(pos);
            remember(pos, c);
            info("Enchanter:  book source @ {} ({})", pos, bookCensus(c));
            return;
        }
        if (claimed) return;
        if (anyGear && onlyGear && inputChest == null) { inputChest = pos; info("Enchanter:  gear input @ {}", pos); return; }
        if (anyGear && !onlyGear) info("Enchanter:  {} holds gear among other things - not used as the gear input", pos);
        if (!anyItem && (outputChest == null || (isShulkerBlockAt(outputChest) && !isShulkerBlockAt(pos)))) {
            outputChest = pos; info("Enchanter:  finished output @ {}", pos);
        }
    }

    private boolean isRealItem(@Nullable ItemStack s) {
        return s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }

    private void finishLayout() {
        if (inputChest == null && outputChest != null && findInInv(this::isWorkedGear) != -1) {
            inputChest = outputChest;
            info("Enchanter:  carrying on with the {} it holds; gear chest @ {}", workedGear, inputChest);
        }
        if (inputChest == null) { abort("no chest holding only gear to enchant found (the input)"); return; }
        if (bookChests.isEmpty()) { abort("no chest of enchanted books found (the book source)"); return; }
        if (outputChest == null) {
            outputChest = inputChest;
            info("Enchanter:  no empty chest - finished gear goes back into the gear input @ {}", inputChest);
        }
        if (CONFIG.client.extra.enchanter.throwXp && xpChest == null) { abort("no XP-bottle chest found (or turn off /enc xp)"); return; }
        if (scanOnly) {
            scanOnly = false;
            info("Enchanter: layout OK - {} book source(s){}. Scan only - not enchanting.", bookChests.size(), xpChest != null ? ", XP chest" : "");
            complete = true;
            state = State.IDLE;
            lastReason = "station scanned";
            Jobs.stopped(this, lastReason);
            CONFIG.client.extra.enchanter.enabled = false;
            syncEnabledFromConfig();
            return;
        }
        info("Enchanter: layout OK - {} book source(s){}. Enchanting.", bookChests.size(), xpChest != null ? ", XP chest" : "");
        go(State.NEXT_ITEM);
    }

    private void tickNextItem() {
        var cfg = CONFIG.client.extra.enchanter;
        if (cfg.maxItems > 0 && cyclesDone >= cfg.maxItems) { doneReason = "reached max items (" + cfg.maxItems + ")"; go(State.DONE); return; }
        switch (step) {
            case 0 -> {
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

    private void tickPlan() {
        if (openContainerId() != 0) { if (++attempts > 40) closeContainer(); timer = 1; return; }
        int slot = findInInv(this::isWorkedGear);
        if (slot == -1) {
            if (++attempts < 20) { timer = 1; return; }
            workedGear = null; go(State.NEXT_ITEM); return;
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
        if (neededBooks.isEmpty()) {
            info("Enchanter: {} already matches its template - depositing.", currentItemName);
            go(State.DEPOSIT); return;
        }
        List<Need> missing = unavailable(neededBooks);
        if (!missing.isEmpty()) {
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

    private void tickGather() {
        var cfg = CONFIG.client.extra.enchanter;
        switch (step) {
            case 0 -> {
                if (allBooksGathered()) { if (openContainerId() != 0) closeContainer(); afterGather(); return; }
                if (bookChestIdx >= bookChests.size() && gatherPass == 0) { gatherPass = 1; bookChestIdx = 0; }
                while (gatherPass == 1 && bookChestIdx < bookChests.size() && !holdsNeededShulker(bookChests.get(bookChestIdx))) bookChestIdx++;
                if (bookChestIdx >= bookChests.size()) { if (openContainerId() != 0) closeContainer(); abort("missing books: " + missingBooksStr()); return; }
                BlockPos src = bookChests.get(bookChestIdx);
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { bookChestIdx++; step = 0; return; }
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
                    if (emptyMainSlots() == 0) { abort("inventory full - free some slots so books can be gathered"); return; }
                    if (slot != lastGatherSlot) { lastGatherSlot = slot; attempts = 0; }
                    else if (++attempts >= 40) { abort("stuck gathering a book (container desynced)"); return; }
                    if (!inventoryBusy()) shiftClick(c, slot);
                    timer = cfg.fillDelayTicks;
                    return;
                }
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                int sh = gatherPass == 0 ? -1 : neededBookShulkerSlot(c);
                if (sh != -1) { startUnpack(c, sh, here, UnpackFor.BOOKS, State.GATHER); return; }
                closeContainer(); bookChestIdx++; step = 0; lastGatherSlot = -1; timer = cfg.actionDelayTicks;
            }
        }
    }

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

    private void afterGather() {
        var cfg = CONFIG.client.extra.enchanter;
        if (cfg.throwXp && xpChest != null) {
            int want = Math.max(cfg.xpBottleReserve, bottleEstimate());
            if (countBottlesInInv() < want) { bottleTarget = want; afterBottles = State.COMBINE; go(State.PULL_BOTTLES); return; }
        }
        go(State.COMBINE);
    }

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
                if (slot == -1) {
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

    private void startUnpack(Container c, int slot, BlockPos chest, UnpackFor what, State back) {
        var cfg = CONFIG.client.extra.enchanter;
        unpackFor = what; unpackReturn = back;
        ShulkerUnpack.Taker taker = what == UnpackFor.BOOKS
            ? w -> { int s = freePlayerSlots(w) == 0 ? -1 : neededBookContainerSlot(w); return s < 0 ? null : new int[]{s, 0}; }
            : w -> {
                if (countBottlesInInv() >= bottleTarget || !roomForBottles(w)) return null;
                int s = findContainerSlot(w, this::isBottle);
                return s < 0 ? null : new int[]{s, 0};
            };
        if (!unpack.start(c, slot, chest, taker, w -> remember(chest, w), cfg.settleTicks, cfg.fillDelayTicks, cfg.actionDelayTicks)) {
            abort(unpack.reason()); return;
        }
        info("Enchanter: unpacking a shulker of {} from {}.", what == UnpackFor.BOOKS ? "books" : "XP bottles", chest);
        go(State.UNPACK);
        timer = unpack.waitTicks();
    }

    private void tickUnpack() {
        var st = unpack.tick();
        timer = unpack.waitTicks();
        if (st == ShulkerUnpack.Status.FAILED) { abort(unpack.reason()); return; }
        if (st != ShulkerUnpack.Status.DONE) return;
        if (unpack.taken() == 0) { abort("unpacked a shulker from " + unpack.chest() + " but nothing in it could be taken"); return; }
        info("Enchanter: took {} {} from a shulker and put it back in {}.", unpack.taken(),
            unpackFor == UnpackFor.BOOKS ? "book(s)" : "XP bottles", unpack.chest());
        go(unpackReturn);
        timer = CONFIG.client.extra.enchanter.actionDelayTicks;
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

    private boolean holdsNeededShulker(BlockPos pos) {
        Container open = openContainerId() != 0 ? openContainer() : null;
        for (ItemStack s : seen.getOrDefault(pos, List.of())) {
            if (!isShulkerBox(s)) continue;
            for (ItemStack in : containerContents(s))
                for (Need n : neededBooks) if (!liveHasSingleBook(open, n) && isSingleBook(in, n)) return true;
        }
        return false;
    }

    private void remember(@Nullable BlockPos pos, Container c) {
        if (pos == null) return;
        int chestSlots = Math.max(0, c.getSize() - 36);
        List<ItemStack> l = new ArrayList<>(chestSlots);
        for (int i = 0; i < chestSlots; i++) l.add(c.getItemStack(i));
        seen.put(pos, l);
    }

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

    private int bottleEstimate() {
        if (plan == null) return 0;
        int points = 0;
        for (EnchantOptimizer.Step s : plan.steps) points += EnchantCost.xpForLevel(s.cost + CONFIG.client.extra.enchanter.xpBufferLevels);
        return (int) Math.ceil(points / 5.0);
    }

    private void tickCombine() {
        var cfg = CONFIG.client.extra.enchanter;
        if (plan == null || stepIdx >= plan.steps.size()) { go(State.DEPOSIT); return; }
        EnchantOptimizer.Step s = plan.steps.get(stepIdx);

        switch (step) {
            case 0 -> {
                if (!cfg.throwXp || curLevel() >= xpNeed) { step = 1; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                if (countBottlesInInv() <= 0) {
                    bottleTarget = Math.max(cfg.xpBottleReserve, bottleEstimate());
                    afterBottles = State.COMBINE;
                    go(State.PULL_BOTTLES);
                    return;
                }
                if (!isBottle(heldStack())) {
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
            case 1 -> {
                if (anvilPos == null) { abort("lost the anvil position"); return; }
                if (!anvilPresent()) {
                    anvilStableTicks = 0;
                    if (++pillarWaitTicks > cfg.pillarTimeoutTicks) {
                        BlockPos pf = playerFeet();
                        BlockPos next = nearestBlock(Math.min(32, cfg.scanRadius), pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, Enchanter::isAnvilName);
                        if (next == null) { abort("no anvil left (the last one broke and none fell into place)"); return; }
                        info("Enchanter: the anvil at {} broke - carrying on at {}.", anvilPos, next);
                        anvilPos = next; pillarWaitTicks = 0; anvilStableTicks = 0;
                        return;
                    }
                    if (BARITONE.isActive()) BARITONE.stop();
                    timer = 2; return;
                }
                if (++anvilStableTicks < cfg.anvilSettleTicks) { timer = 2; return; }
                pillarWaitTicks = 0;
                if (!arrivedAt(new GoalNear(anvilPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(anvilPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                anvilCost = -1;
                open(anvilPos); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            case 2 -> {
                Container c = openContainer();
                if (openContainerId() == 0 || c == null || c.getType() != ContainerType.ANVIL) {
                    if (!anvilPresent()) { step = 1; return; }
                    if (++attempts >= 6) { abort("anvil wouldn't open"); return; }
                    open(anvilPos); timer = cfg.settleTicks; return;
                }
                step = 3; attempts = 0;
            }
            case 3 -> {
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 1; return; }
                if (matchesSig(c.getItemStack(0), s.target)) { step = 4; attempts = 0; return; }
                int tslot = findPlayerWindowSlot(c, w -> matchesSig(w, s.target));
                if (tslot == -1 || ++attempts > 20) { abort(anvilDump(c, s, "target")); return; }
                if (!inventoryBusy()) shiftClick(c, tslot);
                timer = cfg.fillDelayTicks;
            }
            case 4 -> {
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 1; return; }
                if (matchesSig(c.getItemStack(1), s.sacrifice)) { timer = cfg.anvilSettleTicks; step = 5; attempts = 0; return; }
                int sslot = findPlayerWindowSlot(c, w -> matchesSig(w, s.sacrifice));
                if (sslot == -1 || ++attempts > 20) { abort(anvilDump(c, s, "sacrifice")); return; }
                if (!inventoryBusy()) shiftClick(c, sslot);
                timer = cfg.fillDelayTicks;
            }
            case 5 -> {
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
            default -> {
                if (carrying(s.result)) {
                    if (openContainerId() != 0) closeContainer();
                    if (!s.result.isBook) workedGear = currentItemName + new java.util.TreeMap<>(s.result.enchants);
                    stepIdx++;
                    xpNeed = 0;
                    step = 0; timer = cfg.actionDelayTicks;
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

    private boolean carrying(EnchItem sig) {
        if (openContainerId() != 0) {
            Container c = openContainer();
            return c != null && findPlayerWindowSlot(c, w -> matchesSig(w, sig)) != -1;
        }
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (matchesSig(inv.get(i), sig)) return true;
        return false;
    }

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
                if (src == -1) {
                    closeContainer();
                    cyclesDone++;
                    info("Enchanter: item #{} ({}) finished + deposited.", cyclesDone, currentItemName);
                    workedGear = null;
                    resetItem();
                    go(State.NEXT_ITEM);
                    return;
                }
                if (outputFull(c)) { closeContainer(); doneReason = "output chest is full"; doneShort = true; go(State.DONE); return; }
                if (!inventoryBusy()) shiftClick(c, src);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    private boolean outputFull(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (!isRealItem(c.getItemStack(i))) return false;
        return true;
    }

    private boolean isFinishedGear(@Nullable ItemStack s) {
        return isWorkedGear(s);
    }

    private @Nullable String gearSig(@Nullable ItemStack s) {
        if (!isRealItem(s) || isEnchantedBook(s)) return null;
        return itemName(s) + new java.util.TreeMap<>(enchMapOf(s));
    }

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

    private boolean isWorkedGear(@Nullable ItemStack s) {
        String sig = workedGear;
        return sig != null && sig.equals(gearSig(s));
    }

    private static boolean isAnvilName(String n) { return n.endsWith("anvil"); }

    private boolean isEnchantedBook(@Nullable ItemStack s) { return matchesName(s, "enchanted_book"); }

    private boolean isBaseGear(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK || isEnchantedBook(s)) return false;
        return EnchantTemplates.familyOf(itemName(s)) != null;
    }

    private boolean isSingleBook(@Nullable ItemStack s, Need need) {
        if (!isEnchantedBook(s)) return false;
        Map<String, Integer> m = enchMapOf(s);
        Integer lv = m.get(need.ench());
        return m.size() == 1 && lv != null && lv >= need.level();
    }

    private boolean matchesSig(@Nullable ItemStack s, EnchItem sig) {
        if (s == null || s == Container.EMPTY_STACK) return false;
        boolean book = isEnchantedBook(s);
        if (book != sig.isBook) return false;
        if (!book && !matchesName(s, currentItemName)) return false;
        return enchMapOf(s).equals(sig.enchants);
    }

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

    private int repairCostOf(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return 0;
        Integer rc = s.getDataComponentsOrEmpty().get(DataComponentTypes.REPAIR_COST);
        return rc == null ? 0 : rc;
    }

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

    public String xpLine() {
        return "level " + curLevel() + ", bottles carried " + countBottlesInInv();
    }

    public Map<String, Object> statusJson() {
        var cfg = CONFIG.client.extra.enchanter;
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("running", isEnabled() && state != State.IDLE && !complete && !paused);
            m.put("paused", paused);
            m.put("complete", complete);
            m.put("hazardPaused", hazardPaused);
            m.put("state", state.name().toLowerCase());
            m.put("item", currentItemName == null ? "" : currentItemName);
            var pl = plan;
            m.put("step", pl != null && state == State.COMBINE ? stepIdx + 1 : 0);
            m.put("steps", pl == null ? 0 : pl.steps.size());
            m.put("planCost", pl == null ? 0 : pl.totalCost);
            m.put("done", cyclesDone);
            m.put("maxItems", cfg.maxItems);
            m.put("reason", lastReason);
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("scanned", anvilPos != null);
            st.put("anvil", posJson(anvilPos));
            st.put("input", posJson(inputChest));
            st.put("output", posJson(outputChest));
            st.put("outputIsInput", outputChest != null && outputChest.equals(inputChest));
            st.put("xp", posJson(xpChest));
            List<Object> books = new ArrayList<>();
            for (BlockPos b : new ArrayList<>(bookChests)) books.add(posJson(b));
            st.put("books", books);
            m.put("station", st);
            m.put("level", curLevel());
            m.put("templates", templatesJson());
        } catch (RuntimeException e) {
            m.put("partial", true);
        }
        return m;
    }

    private static @Nullable List<Integer> posJson(@Nullable BlockPos p) {
        return p == null ? null : List.of(p.x(), p.y(), p.z());
    }

    private final Map<String, int[]> costCache = new java.util.concurrent.ConcurrentHashMap<>();

    private List<Map<String, Object>> templatesJson() {
        var cfg = CONFIG.client.extra.enchanter;
        boolean scanned = !bookChests.isEmpty();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String fam : EnchantTemplates.families()) {
            Map<String, Integer> target = EnchantTemplates.resolveFamily(fam, cfg.variantChoices, cfg.curseChoices);
            if (target == null) continue;
            int[] cost = costCache.computeIfAbsent(fam + target, k -> {
                List<EnchItem> leaves = new ArrayList<>();
                for (var e : target.entrySet()) leaves.add(EnchItem.book(e.getKey(), e.getValue()));
                var p = EnchantOptimizer.optimize(EnchItem.item(new LinkedHashMap<>(), 0), leaves);
                return new int[]{p.totalCost, p.feasible ? 1 : 0};
            });
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("family", fam);
            List<Object> en = new ArrayList<>();
            List<Object> missing = new ArrayList<>();
            for (var e : target.entrySet()) {
                en.add(List.of(e.getKey(), e.getValue()));
                if (scanned && !inStock(new Need(e.getKey(), e.getValue()))) missing.add(List.of(e.getKey(), e.getValue()));
            }
            t.put("enchants", en);
            t.put("cost", cost[0]);
            t.put("feasible", cost[1] == 1);
            if (scanned) t.put("missing", missing);
            out.add(t);
        }
        return out;
    }

    public boolean isPaused() { return paused; }
    public boolean isComplete() { return complete; }
}
