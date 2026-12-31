package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.inventory.Container;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import com.aquarius.feature.inventory.actions.ShiftClick;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.util.config.Config.Client.Extra.KitMaker.SlotMatch;
import com.aquarius.util.config.Config.Client.Extra.KitMaker.TemplateSlot;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentType;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.ItemEnchantments;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INVENTORY;

public class KitMaker extends AbstractFieldModule implements Job {

    private enum State {
        IDLE, SCAN_TEMPLATE, SCAN_LAYOUT, ENSURE_UNIT, GATHER, PLACE_SHULKER, FILL, BREAK_SHULKER, FILL_BUNDLE, DEPOSIT, DONE
    }

    private record KitSlot(int index, int itemId, int count, SlotMatch match, List<Integer> reqEnch, @Nullable ItemStack sample, List<KitSlot> contents, boolean emptyBundle) {
        KitSlot(int index, int itemId, int count, SlotMatch match, List<Integer> reqEnch, @Nullable ItemStack sample) {
            this(index, itemId, count, match, reqEnch, sample, List.of(), false);
        }
        boolean bundleSlot() { return !contents.isEmpty(); }
    }
    private record Need(KitSlot slot, int count) {}

    private State state = State.IDLE;
    private int step;
    private int timer;
    private long awaitFrom = -1;
    private boolean fillPlanned;
    private long fillStartMs;
    private int ownPickaxeInvSlot = -1;
    private int fillPlanClicks, fillSlowClicks;
    private int attempts;
    private @Nullable GoalNear pathGoal;

    private final List<KitSlot> template = new ArrayList<>();
    private @Nullable BlockPos shulkerSrc;
    private final List<BlockPos> itemSrcs = new ArrayList<>();
    private @Nullable BlockPos depositChest;
    private final List<BlockPos> scanQueue = new ArrayList<>();
    private int srcIdx;
    private int fillIdx;

    private @Nullable BlockPos templatePos;
    private @Nullable BlockPos placedShulker;
    private @Nullable BlockPos pendingPlace;
    private @Nullable BlockPos lastPlaceSpot;
    private int cyclesDone;
    private String doneReason = "stopped";
    private boolean doneOk;

    private boolean bundleMode;
    private @Nullable List<Need> bNeeds;
    private int bNeedIdx;
    private int bBundleSlot = -1;
    private final List<Integer> bStaged = new ArrayList<>();
    private int bStageSlot = -1;
    private @Nullable KitSlot prepSlot;
    private int prepBefore, vacuumExpect;
    private final java.util.Set<Integer> skippedPrep = new java.util.HashSet<>();

    private String lastError = "";
    private String lastErrorKind = "";
    private int kitsBuildable = -1;
    private double nextKitFillable = 0.0;
    private final List<Map<String, Object>> shortfalls = new ArrayList<>();
    private @Nullable List<Need> needsCache;
    private long @Nullable [] availPerNeed;

    private boolean paused;
    private boolean complete;
    private boolean hazardPaused;

    @Override
    public String jobName() { return "Kit Maker"; }

    @Override
    public boolean enabledSetting() { return CONFIG.client.extra.kitMaker.enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, this::onStarting)
        );
    }

    @Override
    public void onEnable() {
        paused = false; complete = false; hazardPaused = false; doneOk = false;
        cyclesDone = 0;
        template.clear(); shulkerSrc = null; itemSrcs.clear(); depositChest = null; scanQueue.clear();
        placedShulker = null; pendingPlace = null; lastPlaceSpot = null; templatePos = null;
        lastError = ""; lastErrorKind = ""; kitsBuildable = -1; nextKitFillable = 0.0; shortfalls.clear(); needsCache = null; availPerNeed = null;
        bundleMode = activeBundleMode();
        bNeeds = null; bNeedIdx = 0; bBundleSlot = -1; bStaged.clear(); bStageSlot = -1;
        setBreakingAllowed(false);
        ownPickaxeInvSlot = findOwnPickaxe();
        go(State.SCAN_TEMPLATE);
        info("Kit Maker: reading the {} template + scanning the chest layout.", bundleMode ? "bundle" : "shulker");
    }

    private boolean activeBundleMode() {
        var cfg = CONFIG.client.extra.kitMaker;
        String ak = cfg.activeKit == null ? "" : cfg.activeKit.trim();
        if (!ak.isEmpty() && !ak.equals("__auto")) {
            var kd = cfg.kits.get(ak);
            if (kd != null && "bundle".equalsIgnoreCase(kd.fillMode)) return true;
        }
        return false;
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        state = State.IDLE;
    }

    private void onStarting(ClientBotTick.Starting event) {
        if (state != State.IDLE && !complete) { onEnable(); }
    }

    private void go(State s) { state = s; step = 0; timer = 0; attempts = 0; }

    private void stop(String reason) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        complete = true;
        state = State.IDLE;
        setError(reason);
        if (doneOk) Jobs.finished(this, reason, tally());
        else Jobs.failed(this, reason, tally());
        CONFIG.client.extra.kitMaker.enabled = false;
        syncEnabledFromConfig();
        if (CONFIG.client.extra.kitMaker.autoDisconnect && !Routines.isRunning()) {
            executeCommand("disconnect", true);
        }
    }

    private void abort(String reason) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        paused = true;
        state = State.IDLE;
        setError(reason);
        Jobs.failed(this, reason, tally());
    }

    private String tally() { return cyclesDone + (cyclesDone == 1 ? " kit made" : " kits made"); }

    /** Running out is the normal end when no number of kits was set. */
    private boolean usedItAllUp() { return CONFIG.client.extra.kitMaker.maxKits <= 0 && cyclesDone > 0; }

    private void setError(String reason) {
        lastError = reason == null ? "" : reason;
        lastErrorKind = classifyKind(lastError);
    }

    private String classifyKind(String reason) {
        String r = reason == null ? "" : reason.toLowerCase();
        if (r.isEmpty() || r.contains("reached max") || r.equals("stopped")) return "";
        if (r.contains("no empty shulker") || r.contains("no chest of empty") || r.contains("empty shulkers left")) return "shulkerEmpty";
        if (r.contains("deposit") && r.contains("full")) return "depositFull";
        if (r.contains("not enough items") || r.contains("ran out of") || r.contains("no item-source")) return "missingSupply";
        if (r.contains("template")) return "setup";
        return "other";
    }

    private void onTick(ClientBotTick event) {
        var cfg = CONFIG.client.extra.kitMaker;
        if (notReady()) return;
        if (state == State.IDLE || complete || paused) return;

        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) {
            if (!hazardPaused) {
                hazardPaused = true;
                if (BARITONE.isActive()) BARITONE.stop();
                warn("Kit Maker: player within {} blocks - pausing.", (int) cfg.playerPauseRange);
                Jobs.waiting(this, "a player is nearby");
            }
            return;
        }
        if (hazardPaused) { hazardPaused = false; Jobs.started(this); info("Kit Maker: clear - resuming."); }

        if (timer > 0) {
            if (awaitFrom >= 0 && openContainerId() != 0
                && CACHE.getPlayerCache().getInventoryCache().serverUpdates() > awaitFrom) {
                awaitFrom = -1;
                if (timer > 1) timer = 1;
            }
            timer--;
            return;
        }
        long u0 = CACHE.getPlayerCache().getInventoryCache().serverUpdates();
        tickState();
        awaitFrom = timer > 0 ? u0 : -1;
    }

    private static int predictedWait() {
        long ping;
        try { ping = com.aquarius.Proxy.getInstance().getClient().getPing(); } catch (Exception e) { ping = 100; }
        return (int) Math.max(1, Math.min(CONFIG.client.extra.kitMaker.settleTicks, (ping + 49) / 50 + 1));
    }

    private void burst(List<InventoryAction> actions) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(actions)
            .actionDelayTicks(0).priority(ACTION_PRIORITY).build());
    }

    private void tickState() {
        switch (state) {
            case SCAN_TEMPLATE -> tickScanTemplate();
            case SCAN_LAYOUT -> tickScanLayout();
            case ENSURE_UNIT -> tickEnsureUnit();
            case GATHER -> tickGather();
            case PLACE_SHULKER -> tickPlaceShulker();
            case FILL -> tickFill();
            case BREAK_SHULKER -> tickBreakShulker();
            case FILL_BUNDLE -> tickFillBundle();
            case DEPOSIT -> tickDeposit();
            case DONE -> stop(doneReason);
            default -> { }
        }
    }

    private void tickScanTemplate() {
        var cfg = CONFIG.client.extra.kitMaker;
        var slotMap = activeSlotMap();
        if (slotMap != null) {
            buildTemplateFromSlots(slotMap);
            if (template.isEmpty()) { abort("the selected kit has no valid items - build one in the dashboard"); return; }
            String heavy = overweightBundleSlot();
            if (heavy != null) { abort(heavy); return; }
            if (bundleMode) {
                double w = bundleWeight();
                if (w > 1.0 + 1e-6) { abort("this bundle kit needs " + (int) Math.round(w * 100) + "% of a bundle - trim items so it fits one bundle (100%)"); return; }
            }
            info("Kit Maker: using {} ({} slots{}).", activeKitLabel(), template.size(), bundleMode ? ", bundle" : "");
            go(State.SCAN_LAYOUT);
            return;
        }
        if (bundleMode) { abort("bundle kit has no items - build one in the dashboard"); return; }
        switch (step) {
            case 0 -> {
                if (templatePos == null) {
                    if (cfg.templateChestX == 0 && cfg.templateChestY == 0 && cfg.templateChestZ == 0) {
                        BlockPos pf = playerFeet();
                        templatePos = nearestPlacedShulker(pf, cfg.scanRadius);
                        if (templatePos == null) {
                            abort("no template set and no placed shulker box found nearby - build a kit in the dashboard, place an example shulker, or use .km template <x> <y> <z>"); return;
                        }
                        info("Kit Maker: auto-detected template shulker @ {}.", templatePos);
                    } else {
                        templatePos = new BlockPos(cfg.templateChestX, cfg.templateChestY, cfg.templateChestZ);
                    }
                }
                if (!arrivedAt(new GoalNear(templatePos, REACH_RANGE_SQ))) { pathGoal = pathToNear(templatePos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(templatePos); timer = cfg.settleTicks; step = 1;
            }
            default -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort("template container wouldn't open"); return; }
                    open(templatePos); timer = cfg.settleTicks; return;
                }
                Container c = openContainer();
                if (c == null) { closeContainer(); abort("template container read failed"); return; }
                boolean placedShulkerTemplate = com.aquarius.feature.player.World
                    .getBlock(templatePos.x(), templatePos.y(), templatePos.z()).name().endsWith("shulker_box");
                if (placedShulkerTemplate) {
                    buildTemplateFromContainer(c);
                } else {
                    int slot = findContainerSlot(c, this::isFilledShulker);
                    if (slot == -1) { closeContainer(); abort("template chest holds no example (filled) kit shulker"); return; }
                    buildTemplate(c.getItemStack(slot));
                }
                closeContainer();
                if (template.isEmpty()) { abort("the template is empty"); return; }
                String heavyP = overweightBundleSlot();
                if (heavyP != null) { abort(heavyP); return; }
                captureCurrentTemplateToConfig();
                info("Kit Maker: template = {} filled slots (from {}).", template.size(),
                    placedShulkerTemplate ? "placed shulker" : "chest example");
                go(State.SCAN_LAYOUT);
            }
        }
    }

    private @Nullable Map<String, TemplateSlot> activeSlotMap() {
        var cfg = CONFIG.client.extra.kitMaker;
        String ak = cfg.activeKit == null ? "" : cfg.activeKit.trim();
        if (ak.equals("__auto")) return null;
        if (!ak.isEmpty()) {
            var kd = cfg.kits.get(ak);
            if (kd != null && kd.slots != null && !kd.slots.isEmpty()) return kd.slots;
        }
        if (!cfg.template.isEmpty()) return cfg.template;
        return null;
    }

    private String activeKitLabel() {
        var cfg = CONFIG.client.extra.kitMaker;
        String ak = cfg.activeKit == null ? "" : cfg.activeKit.trim();
        if (!ak.isEmpty() && !ak.equals("__auto") && cfg.kits.containsKey(ak)) return "kit '" + ak + "'";
        return "the configured template";
    }

    private void buildTemplateFromSlots(Map<String, TemplateSlot> slots) {
        template.clear();
        for (var e : slots.entrySet()) {
            int idx;
            try { idx = Integer.parseInt(e.getKey().trim()); } catch (NumberFormatException ex) { continue; }
            if (idx < 0) continue;
            var ts = e.getValue();
            if (ts == null || ts.item == null || ts.item.isBlank()) continue;
            ItemData d = ItemRegistry.REGISTRY.get(stripNs(ts.item));
            if (d == null) { warn("Kit Maker: unknown item '{}' in slot {} - skipped.", ts.item, idx); continue; }
            int count = Math.max(1, Math.min(ts.count <= 0 ? 1 : ts.count, d.stackSize()));
            SlotMatch match = ts.match == null ? SlotMatch.Auto : ts.match;
            List<Integer> reqEnch = new ArrayList<>();
            if (match == SlotMatch.ByEnchants && ts.enchants != null) {
                for (String en : ts.enchants) {
                    if (en == null || en.isBlank()) continue;
                    var ed = EnchantmentRegistry.REGISTRY.get(stripNs(en));
                    if (ed != null) reqEnch.add(ed.id());
                    else warn("Kit Maker: unknown enchant '{}' in slot {} - ignored.", en, idx);
                }
            }
            List<KitSlot> contents = new ArrayList<>();
            if (ts.bundle != null && !ts.bundle.isEmpty() && d.itemTags().contains(com.aquarius.mc.item.ItemTags.BUNDLES)) {
                for (var bs : ts.bundle) {
                    if (bs == null || bs.item == null || bs.item.isBlank()) continue;
                    ItemData bd = ItemRegistry.REGISTRY.get(stripNs(bs.item));
                    if (bd == null) { warn("Kit Maker: unknown item '{}' in the bundle in slot {} - skipped.", bs.item, idx); continue; }
                    SlotMatch bm = bs.match == null ? SlotMatch.Auto : bs.match;
                    List<Integer> be = new ArrayList<>();
                    if (bm == SlotMatch.ByEnchants && bs.enchants != null) for (String en : bs.enchants) {
                        var ed = en == null ? null : EnchantmentRegistry.REGISTRY.get(stripNs(en));
                        if (ed != null) be.add(ed.id());
                    }
                    contents.add(new KitSlot(-1, bd.id(), Math.max(1, bs.count), bm, be, null));
                }
                count = 1;
            }
            template.add(new KitSlot(idx, d.id(), count, match, reqEnch, null, List.copyOf(contents), false));
        }
        template.sort(Comparator.comparingInt(KitSlot::index));
    }

    private void captureCurrentTemplateToConfig() {
        var cfg = CONFIG.client.extra.kitMaker;
        LinkedHashMap<String, TemplateSlot> cap = new LinkedHashMap<>();
        for (KitSlot ks : template) {
            ItemData d = ItemRegistry.REGISTRY.get(ks.itemId());
            if (d == null) continue;
            TemplateSlot ts = new TemplateSlot();
            ts.item = d.name();
            ts.count = ks.count();
            List<String> ench = ks.sample() != null ? detectEnchants(ks.sample()) : List.of();
            if (!ench.isEmpty()) { ts.match = SlotMatch.ByEnchants; ts.enchants = new ArrayList<>(ench); }
            else { ts.match = SlotMatch.Auto; ts.enchants = new ArrayList<>(); }
            for (KitSlot in : ks.contents()) {
                ItemData id = ItemRegistry.REGISTRY.get(in.itemId());
                if (id == null) continue;
                TemplateSlot b = new TemplateSlot();
                b.item = id.name(); b.count = in.count();
                List<String> be = in.sample() != null ? detectEnchants(in.sample()) : List.of();
                if (!be.isEmpty()) { b.match = SlotMatch.ByEnchants; b.enchants = new ArrayList<>(be); }
                ts.bundle.add(b);
            }
            cap.put(String.valueOf(ks.index()), ts);
        }
        cfg.captured = cap;
        com.aquarius.Globals.saveConfigAsync();
        info("Kit Maker: captured {} detected slots for the dashboard import.", cap.size());
    }

    private List<String> detectEnchants(ItemStack s) {
        List<String> out = new ArrayList<>();
        addEnchNames(out, s, DataComponentTypes.ENCHANTMENTS);
        addEnchNames(out, s, DataComponentTypes.STORED_ENCHANTMENTS);
        return out;
    }

    private void addEnchNames(List<String> out, ItemStack s, DataComponentType<ItemEnchantments> type) {
        ItemEnchantments e = s.getDataComponentsOrEmpty().get(type);
        if (e == null) return;
        for (int id : e.getEnchantments().keySet()) {
            var ed = EnchantmentRegistry.REGISTRY.get(id);
            if (ed != null && !out.contains(ed.name())) out.add(ed.name());
        }
    }

    private String stripNs(String s) { int i = s.indexOf(':'); return (i >= 0 ? s.substring(i + 1) : s).trim().toLowerCase(); }

    private void buildTemplateFromContainer(Container c) {
        template.clear();
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (isRealItem(s)) template.add(slotFromSample(i, s));
        }
    }

    private @Nullable BlockPos nearestPlacedShulker(BlockPos from, int radius) {
        BlockPos best = null;
        long bestD = Long.MAX_VALUE;
        for (BlockPos b : findBlocks(radius, from.y() - 3, from.y() + 3, n -> n.endsWith("shulker_box"))) {
            long dx = b.x() - from.x(), dy = b.y() - from.y(), dz = b.z() - from.z();
            long d = dx * dx + dy * dy + dz * dz;
            if (d < bestD) { bestD = d; best = b; }
        }
        return best;
    }

    private void buildTemplate(@Nullable ItemStack shulker) {
        template.clear();
        List<ItemStack> contents = containerContents(shulker);
        for (int i = 0; i < contents.size(); i++) {
            ItemStack s = contents.get(i);
            if (isRealItem(s)) template.add(slotFromSample(i, s));
        }
    }

    private KitSlot slotFromSample(int index, ItemStack s) {
        if (isFilledBundle(s)) {
            List<KitSlot> contents = new ArrayList<>();
            for (ItemStack in : bundleContents(s)) if (isRealItem(in)) contents.add(new KitSlot(-1, in.getId(), in.getAmount(), SlotMatch.Auto, List.of(), in));
            if (!contents.isEmpty()) return new KitSlot(index, s.getId(), 1, SlotMatch.Auto, List.of(), null, List.copyOf(contents), false);
        }
        return new KitSlot(index, s.getId(), s.getAmount(), SlotMatch.Auto, List.of(), s);
    }

    private boolean isRealItem(@Nullable ItemStack s) {
        return s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }

    private void tickScanLayout() {
        var cfg = CONFIG.client.extra.kitMaker;
        switch (step) {
            case 0 -> {
                needsCache = aggregateNeeds();
                availPerNeed = new long[needsCache.size()];
                BlockPos pf = playerFeet();
                List<BlockPos> raw = findBlocks(cfg.scanRadius, pf.y() - cfg.floorBandDown, pf.y() + cfg.floorBandUp, this::isContainerBlockName);
                scanQueue.clear();
                for (BlockPos b : raw) {
                    if (b.equals(templatePos)) continue;
                    scanQueue.add(b);
                }
                if (scanQueue.isEmpty()) { abort("no floor-level containers found within " + cfg.scanRadius + " blocks"); return; }
                info("Kit Maker: classifying {} containers.", scanQueue.size());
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
                step = 1; timer = 1;
            }
        }
    }

    private void classify(BlockPos pos, Container c) {
        boolean anyEmptyUnit = false, anyMaterial = false;
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (s == Container.EMPTY_STACK) continue;
            if (isEmptyUnit(s)) anyEmptyUnit = true;
            else if (!isUnitItem(s)) anyMaterial = true;
        }
        if (!anyMaterial && findShulkerSlotContaining(c, s -> isRealItem(s) && !isUnitItem(s)) != -1) anyMaterial = true;
        // The deposit fills with finished kits across runs, so it doesn't have to be empty.
        if (anyMaterial)                          { itemSrcs.add(pos); tallySupply(c); info("Kit Maker:  item source @ {}", pos); return; }
        if (anyEmptyUnit) { if (shulkerSrc == null) { shulkerSrc = pos; info("Kit Maker:  {} source @ {}", unitName(), pos); } return; }
        if (depositChest == null)                 { depositChest = pos; info("Kit Maker:  kit deposit @ {}", pos); }
    }

    private void tallySupply(Container c) {
        if (needsCache == null || availPerNeed == null) return;
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (s == Container.EMPTY_STACK) continue;
            for (int n = 0; n < needsCache.size(); n++) {
                if (matchesSlot(s, needsCache.get(n).slot())) { availPerNeed[n] += s.getAmount(); break; }
            }
        }
    }

    private void finishLayout() {
        computeEstimate();
        if (shulkerSrc == null) { abort("no chest of empty " + unitName() + "s found (the " + unitName() + " source)"); return; }
        if (depositChest == null) { abort("no empty chest found for finished kits (the deposit)"); return; }
        if (itemSrcs.isEmpty()) { abort("no item-source chests found"); return; }
        info("Kit Maker: layout OK - {} item sources, ~{} kits buildable. Making kits.", itemSrcs.size(), kitsBuildable);
        go(State.ENSURE_UNIT);
    }

    private void computeEstimate() {
        shortfalls.clear();
        nextKitFillable = 0.0;
        if (needsCache == null || availPerNeed == null || needsCache.isEmpty()) { kitsBuildable = -1; return; }

        long full = Long.MAX_VALUE;
        for (int n = 0; n < needsCache.size(); n++) {
            int per = Math.max(1, needsCache.get(n).count());
            full = Math.min(full, availPerNeed[n] / per);
        }
        int kits = (full == Long.MAX_VALUE) ? 0 : (int) Math.min(Integer.MAX_VALUE, full);
        int maxKits = CONFIG.client.extra.kitMaker.maxKits;
        if (maxKits > 0) kits = Math.min(kits, Math.max(0, maxKits - cyclesDone));
        kitsBuildable = kits;

        long[] rem = new long[needsCache.size()];
        for (int n = 0; n < needsCache.size(); n++) {
            rem[n] = availPerNeed[n] - (long) kits * Math.max(1, needsCache.get(n).count());
            if (rem[n] < 0) rem[n] = 0;
            Need need = needsCache.get(n);
            int per = Math.max(1, need.count());
            if (rem[n] < per) {
                Map<String, Object> sf = new LinkedHashMap<>();
                sf.put("item", itemNameOf(need.slot()));
                sf.put("have", rem[n]);
                sf.put("need", per);
                sf.put("short", per - rem[n]);
                sf.put("enchants", enchNames(need.slot()));
                shortfalls.add(sf);
            }
        }

        long[] r2 = rem.clone();
        int fill = 0, total = template.size();
        for (KitSlot ks : template) {
            int n = needIndexOf(ks);
            if (n >= 0 && r2[n] >= ks.count()) { fill++; r2[n] -= ks.count(); }
        }
        nextKitFillable = total > 0 ? (double) fill / total : 0.0;
    }

    private int needIndexOf(KitSlot ks) {
        if (needsCache == null) return -1;
        for (int n = 0; n < needsCache.size(); n++) if (sameNeed(needsCache.get(n).slot(), ks)) return n;
        return -1;
    }

    private void tickEnsureUnit() {
        var cfg = CONFIG.client.extra.kitMaker;
        if (cfg.maxKits > 0 && cyclesDone >= cfg.maxKits) { doneReason = "reached max kits (" + cfg.maxKits + ")"; doneOk = true; go(State.DONE); return; }
        switch (step) {
            case 0 -> {
                if (countInInv(this::isEmptyUnit) > 0) { srcIdx = 0; go(State.GATHER); return; }
                if (!arrivedAt(new GoalNear(shulkerSrc, REACH_RANGE_SQ))) { pathGoal = pathToNear(shulkerSrc); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(shulkerSrc); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort(unitName() + " source wouldn't open"); return; }
                    open(shulkerSrc); timer = cfg.settleTicks; return;
                }
                Container c = openContainer();
                int src = c == null ? -1 : findContainerSlot(c, this::isEmptyUnit);
                if (src == -1) { closeContainer(); doneReason = "no empty " + unitName() + "s left in the source"; doneOk = usedItAllUp(); go(State.DONE); return; }
                if (!inventoryBusy()) shiftClick(c, src);
                timer = cfg.fillDelayTicks; step = 2;
            }
            default -> {
                Container c = openContainer();
                if (c != null && findPlayerWindowSlot(c, this::isEmptyUnit) != -1) { closeContainer(); srcIdx = 0; go(State.GATHER); }
                else if (++attempts >= 12) { abort("pulled a " + unitName() + " but it didn't reach the inventory"); }
                else timer = cfg.fillDelayTicks;
            }
        }
    }

    private void tickGather() {
        var cfg = CONFIG.client.extra.kitMaker;
        switch (step) {
            case 0 -> {
                if (allNeedsMet()) { proceedToFill(); return; }
                if (srcIdx >= itemSrcs.size()) {
                    double frac = gatheredSlotFraction();
                    if (cfg.allowPartial && frac >= cfg.partialMinSlotFraction) {
                        info("Kit Maker: sources short - building a partial kit ({}% of slots filled).", (int) Math.round(frac * 100));
                        proceedToFill(); return;
                    }
                    if (openContainerId() != 0) closeContainer();
                    doneReason = "not enough items in the sources for a kit"; doneOk = usedItAllUp(); go(State.DONE); return;
                }
                BlockPos src = itemSrcs.get(srcIdx);
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 0; return; }
                    open(itemSrcs.get(srcIdx)); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            default -> {
                if (openContainerId() == 0) { step = 0; return; }
                Container c = openContainer();
                if (c == null) { timer = cfg.fillDelayTicks; return; }
                List<Need> needs = aggregateNeeds();
                int chestSlots = Math.max(0, c.getSize() - 36);
                if (!inventoryBusy()) {
                    int[] want = new int[needs.size()];
                    for (int n = 0; n < needs.size(); n++) want[n] = needs.get(n).count() - liveInvCount(needs.get(n).slot());
                    int free = 0;
                    for (int i = c.getSize() - 36; i < c.getSize(); i++) if (c.getItemStack(i) == Container.EMPTY_STACK) free++;
                    List<InventoryAction> pulls = new ArrayList<>();
                    for (int i = 0; i < chestSlots && free > 0; i++) {
                        ItemStack cs = c.getItemStack(i);
                        if (cs == Container.EMPTY_STACK) continue;
                        for (int n = 0; n < needs.size(); n++) {
                            if (want[n] <= 0 || !matchesSlot(cs, needs.get(n).slot())) continue;
                            want[n] -= cs.getAmount();
                            free--;
                            pulls.add(new ShiftClick(c.getContainerId(), i, ShiftClickItemAction.LEFT_CLICK));
                            break;
                        }
                    }
                    if (!pulls.isEmpty()) { burst(pulls); timer = predictedWait(); return; }
                }
                int slot = -1;
                for (int i = 0; i < chestSlots; i++) {
                    ItemStack cs = c.getItemStack(i);
                    if (cs != Container.EMPTY_STACK && windowHasRoomFor(c, cs) && satisfiesUnmetNeed(cs, needs)) { slot = i; break; }
                }
                if (slot != -1) { if (!inventoryBusy()) shiftClick(c, slot); timer = cfg.fillDelayTicks; }
                else { closeContainer(); srcIdx++; step = 0; timer = 1; }
            }
        }
    }

    private void goPlaceShulker() { lastPlaceSpot = null; go(State.PLACE_SHULKER); }

    private void proceedToFill() {
        if (openContainerId() != 0) closeContainer();
        skippedPrep.clear();
        if (bundleMode) { prepSlot = null; go(State.FILL_BUNDLE); }
        else prepNextBundle();
    }

    private void prepNextBundle() {
        List<KitSlot> done = new ArrayList<>();
        for (KitSlot ks : template) {
            if (!ks.bundleSlot()) continue;
            boolean seen = false;
            for (KitSlot d : done) if (sameNeed(d, ks)) { seen = true; break; }
            if (seen) continue;
            done.add(ks);
            int required = 0;
            for (KitSlot o : template) if (o.bundleSlot() && sameNeed(o, ks)) required++;
            if (countInInv(st -> matchesSlot(st, ks)) < required) {
                if (skippedPrep.contains(ks.index())) continue;
                prepSlot = ks;
                go(State.FILL_BUNDLE);
                return;
            }
        }
        prepSlot = null;
        goPlaceShulker();
    }

    private void tickPlaceShulker() {
        var cfg = CONFIG.client.extra.kitMaker;
        switch (step) {
            case 0 -> {
                pendingPlace = selectSpotBeside(lastPlaceSpot);
                if (pendingPlace == null) pendingPlace = selectSpotBeside(null);
                if (pendingPlace == null) {
                    if (++attempts >= 8) { abort("no open block beside the bot to place a shulker"); return; }
                    timer = cfg.actionDelayTicks * 2; return;
                }
                int slot = findInInv(this::isEmptyShulker);
                if (slot == -1) { go(State.ENSURE_UNIT); return; }
                place(pendingPlace, itemDataAt(slot));
                lastPlaceSpot = pendingPlace;
                timer = cfg.placeVerifyTicks; step = 1;
            }
            default -> {
                if (placed(pendingPlace)) { placedShulker = pendingPlace; attempts = 0; lastPlaceSpot = null; go(State.FILL); return; }
                if (++attempts >= 8) { abort("shulker placement kept failing (server rejected / spot blocked)"); return; }
                step = 0; timer = cfg.actionDelayTicks;
            }
        }
    }

    private void tickFill() {
        var cfg = CONFIG.client.extra.kitMaker;
        switch (step) {
            case 0 -> {
                if (!placed(placedShulker)) { placedShulker = null; goPlaceShulker(); return; }
                open(placedShulker); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() != 0) { fillIdx = 0; step = 2; fillPlanned = false; timer = 1; }
                else if (++attempts >= 6) abort("placed shulker wouldn't open");
                else { open(placedShulker); timer = cfg.settleTicks; }
            }
            default -> fillStep();
        }
    }

    private void fillStep() {
        var cfg = CONFIG.client.extra.kitMaker;
        if (openContainerId() == 0) { abort("shulker closed unexpectedly while filling"); return; }
        if (inventoryBusy()) { timer = 1; return; }
        Container c = openContainer();
        if (c == null) { timer = cfg.fillDelayTicks; return; }
        if (!fillPlanned && cursorEmpty()) {
            fillPlanned = true;
            fillStartMs = System.currentTimeMillis();
            fillSlowClicks = 0;
            List<InventoryAction> plan = planFill(c);
            fillPlanClicks = plan.size();
            if (!plan.isEmpty()) { burst(plan); timer = predictedWait(); return; }
        }
        while (fillIdx < template.size() && cursorEmpty()) {
            KitSlot k = template.get(fillIdx);
            ItemStack at = c.getItemStack(k.index());
            if (at == Container.EMPTY_STACK || !matchesSlot(at, k) || at.getAmount() < k.count()) break;
            fillIdx++;
        }

        if (fillIdx >= template.size()) {
            if (!cursorEmpty()) { stashCursor(c); timer = cfg.fillDelayTicks; return; }
            if (fillStartMs > 0)
                info("Kit Maker: filled in {} ms ({} planned clicks, {} one-by-one).", System.currentTimeMillis() - fillStartMs, fillPlanClicks, fillSlowClicks);
            fillStartMs = 0;
            closeContainer(); go(State.BREAK_SHULKER); return;
        }

        KitSlot ks = template.get(fillIdx);
        int idx = ks.index();
        int needed = ks.count();

        ItemStack inSlot = c.getItemStack(idx);
        int current;
        if (inSlot == Container.EMPTY_STACK) current = 0;
        else if (matchesSlot(inSlot, ks)) current = inSlot.getAmount();
        else { abort("shulker slot " + idx + " already holds a different item"); return; }

        if (current >= needed) {
            if (!cursorEmpty()) { stashCursor(c); timer = cfg.fillDelayTicks; return; }
            fillIdx++; timer = cfg.fillDelayTicks; return;
        }

        ItemStack cursor = mouseStack();
        if (cursor == Container.EMPTY_STACK || !matchesSlot(cursor, ks)) {
            if (cursor != Container.EMPTY_STACK) { stashCursor(c); timer = cfg.fillDelayTicks; return; }
            int ownPick = ownPickaxeWindowSlot(c);
            int src = -1;
            for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) if (i != ownPick && matchesSlot(c.getItemStack(i), ks)) { src = i; break; }
            if (src == -1) {
                if (cfg.allowPartial) { fillIdx++; timer = cfg.fillDelayTicks; return; }
                doneReason = "ran out of " + itemNameOf(ks) + " while filling"; closeContainer(); go(State.DONE); return;
            }
            leftClick(c, src);
            fillSlowClicks++;
            timer = cfg.fillDelayTicks; return;
        }

        if (current == 0 && cursor.getAmount() == needed) leftClick(c, idx);
        else rightClick(c, idx);
        fillSlowClicks++;
        timer = cfg.fillDelayTicks;
    }

    private List<InventoryAction> planFill(Container c) {
        int size = c.getSize(), cid = c.getContainerId();
        ItemStack[] w = new ItemStack[size];
        for (int i = 0; i < size; i++) w[i] = c.getItemStack(i) == Container.EMPTY_STACK ? Container.EMPTY_STACK : c.getItemStack(i).clone();
        List<InventoryAction> out = new ArrayList<>();
        int ownPick = ownPickaxeWindowSlot(c);
        for (KitSlot ks : template) {
            int idx = ks.index();
            if (idx < 0 || idx >= size - 36) continue;
            ItemStack in = w[idx];
            if (in != Container.EMPTY_STACK && !matchesSlot(in, ks)) continue;
            int cur = in == Container.EMPTY_STACK ? 0 : in.getAmount();
            int guard = 0;
            while (cur < ks.count() && guard++ < 8) {
                int d = ks.count() - cur, src = -1;
                for (int i = size - 36; i < size; i++) {
                    ItemStack s = w[i];
                    if (i == ownPick || s == Container.EMPTY_STACK || !matchesSlot(s, ks)) continue;
                    if (src == -1 || s.getAmount() == d && w[src].getAmount() != d) src = i;
                }
                if (src == -1) break;
                ItemStack s = w[src];
                int m = s.getAmount();
                if (m <= d) {
                    out.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    out.add(new ClickItem(cid, idx, ClickItemAction.LEFT_CLICK));
                    w[idx] = new ItemStack(s.getId(), cur + m, s.getDataComponents());
                    w[src] = Container.EMPTY_STACK;
                    cur += m;
                } else if (cur == 0 && d >= (m + 1) / 2) {
                    int half = (m + 1) / 2, back = d - (m - half);
                    out.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    out.add(new ClickItem(cid, idx, ClickItemAction.LEFT_CLICK));
                    out.add(new ClickItem(cid, idx, ClickItemAction.RIGHT_CLICK));
                    for (int k = 0; k < back; k++) out.add(new ClickItem(cid, idx, ClickItemAction.RIGHT_CLICK));
                    out.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    w[idx] = new ItemStack(s.getId(), d, s.getDataComponents());
                    w[src] = new ItemStack(s.getId(), m - d, s.getDataComponents());
                    cur = d;
                } else {
                    if (d > 32) break;
                    out.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    for (int k = 0; k < d; k++) out.add(new ClickItem(cid, idx, ClickItemAction.RIGHT_CLICK));
                    out.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    w[idx] = new ItemStack(s.getId(), cur + d, s.getDataComponents());
                    w[src] = new ItemStack(s.getId(), m - d, s.getDataComponents());
                    cur += d;
                }
            }
        }
        return out;
    }

    private int findOwnPickaxe() {
        String[] tiers = {"netherite", "diamond", "iron", "stone", "golden", "wooden"};
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (String t : tiers) {
            for (int i = 36; i <= 44; i++) if ((t + "_pickaxe").equals(itemName(inv.get(i)))) return i;
            for (int i = 9; i <= 35; i++) if ((t + "_pickaxe").equals(itemName(inv.get(i)))) return i;
        }
        return -1;
    }

    private int ownPickaxeWindowSlot(Container c) {
        if (ownPickaxeInvSlot < 9) return -1;
        int w = c.getContainerId() == 0 ? ownPickaxeInvSlot : c.getSize() - 36 + (ownPickaxeInvSlot - 9);
        if (w < 0 || w >= c.getSize()) return -1;
        String n = itemName(c.getItemStack(w));
        return n != null && n.endsWith("_pickaxe") ? w : -1;
    }

    private void stashCursor(Container c) {
        int empty = findEmptyPlayerWindowSlot(c);
        if (empty != -1) leftClick(c, empty);
    }

    private void tickFillBundle() {
        var cfg = CONFIG.client.extra.kitMaker;
        Container c = openContainer();
        switch (step) {
            case 0 -> {
                if (openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                if (!cursorEmpty()) { stashCursorInv(c); timer = cfg.fillDelayTicks; return; }
                bBundleSlot = findInInv(this::isPrepBundle);
                if (bBundleSlot == -1) {
                    if (prepSlot != null) {
                        if (!CONFIG.client.extra.kitMaker.allowPartial) { doneReason = "no empty " + itemNameOf(prepSlot) + " for the bundle in slot " + prepSlot.index(); go(State.DONE); return; }
                        skippedPrep.add(prepSlot.index()); prepNextBundle(); return;
                    }
                    go(State.ENSURE_UNIT); return;
                }
                bNeeds = prepSlot != null ? aggregate(prepSlot.contents()) : aggregateNeeds();
                if (prepSlot != null) { KitSlot ps = prepSlot; prepBefore = countInInv(st -> matchesSlot(st, ps)); }
                bNeedIdx = 0; bStaged.clear(); bStageSlot = -1;
                step = 1;
            }
            case 1 -> {
                if (bNeeds == null) { step = 0; return; }
                if (bNeedIdx >= bNeeds.size()) {
                    if (!cursorEmpty()) { stashCursorInv(c); timer = cfg.fillDelayTicks; return; }
                    if (bStaged.isEmpty()) { doneReason = "no items available to fill the bundle"; go(State.DONE); return; }
                    bNeedIdx = 0; step = 3; return;
                }
                stageNextNeed(c, cfg);
            }
            case 3 -> {
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                ItemStack cur = mouseStack();
                if (cur != Container.EMPTY_STACK && isBundle(cur)) { bNeedIdx = 0; vacuumExpect = 0; attempts = 0; step = 4; return; }
                if (cur != Container.EMPTY_STACK) { stashCursorInv(c); timer = cfg.fillDelayTicks; return; }
                bBundleSlot = findInInv(this::isPrepBundle);
                if (bBundleSlot == -1) { doneReason = "lost the empty bundle before filling"; go(State.DONE); return; }
                leftClick(c, bBundleSlot); timer = cfg.fillDelayTicks;
            }
            case 4 -> {
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                ItemStack cur = mouseStack();
                if (cur == Container.EMPTY_STACK || !isBundle(cur)) { step = 3; return; }
                if (bNeedIdx >= bStaged.size()) {
                    int in2 = 0;
                    for (ItemStack st : bundleContents(cur)) if (isRealItem(st)) in2 += st.getAmount();
                    if (in2 < vacuumExpect && ++attempts < 20) { timer = 1; return; }
                    step = 5; attempts = 0; return;
                }
                int inside = 0;
                for (ItemStack st : bundleContents(cur)) if (isRealItem(st)) inside += st.getAmount();
                if (inside < vacuumExpect && ++attempts < 20) { timer = 1; return; }
                int slot = bStaged.get(bNeedIdx);
                if (c.getItemStack(slot) == Container.EMPTY_STACK) { bNeedIdx++; return; }
                vacuumExpect = inside + c.getItemStack(slot).getAmount();
                attempts = 0;
                leftClick(c, slot); bNeedIdx++; timer = cfg.fillDelayTicks;
            }
            default -> {
                if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
                ItemStack cur = mouseStack();
                if (cur != Container.EMPTY_STACK && isBundle(cur)) {
                    int dst = findEmptyInvSlot(c, -1);
                    if (dst == -1) { doneReason = "no inventory room to set down the filled bundle"; go(State.DONE); return; }
                    leftClick(c, dst); timer = cfg.settleTicks; attempts = 0; return;
                }
                if (prepSlot != null) {
                    KitSlot ps = prepSlot;
                    if (countInInv(st -> matchesSlot(st, ps)) > prepBefore) { prepNextBundle(); return; }
                    if (++attempts >= 12) { abort("the bundle for slot " + ps.index() + " didn't come out with the right contents"); return; }
                    timer = cfg.fillDelayTicks; return;
                }
                if (countInInv(this::isFilledBundle) > 0 || ++attempts >= 12) { go(State.DEPOSIT); }
                else timer = cfg.fillDelayTicks;
            }
        }
    }

    private void stageNextNeed(Container c, com.aquarius.util.config.Config.Client.Extra.KitMaker cfg) {
        if (inventoryBusy()) { timer = cfg.fillDelayTicks; return; }
        Need need = bNeeds.get(bNeedIdx);
        KitSlot ks = need.slot();
        int want = need.count();

        if (bStageSlot == -1) {
            if (!cursorEmpty()) { stashCursorInv(c); timer = cfg.fillDelayTicks; return; }
            int exact = findInvSlot(i -> i != bBundleSlot && !bStaged.contains(i)
                && matchesSlot(c.getItemStack(i), ks) && c.getItemStack(i).getAmount() == want);
            if (exact != -1) { bStaged.add(exact); bNeedIdx++; return; }
            int scratch = findEmptyInvSlot(c, bBundleSlot);
            if (scratch == -1) { doneReason = "not enough inventory space to stage the bundle"; go(State.DONE); return; }
            bStageSlot = scratch;
        }

        ItemStack staged = c.getItemStack(bStageSlot);
        int have = (staged != Container.EMPTY_STACK && matchesSlot(staged, ks)) ? staged.getAmount() : 0;
        if (have >= want) { bStaged.add(bStageSlot); bStageSlot = -1; bNeedIdx++; return; }

        ItemStack cur = mouseStack();
        if (cur != Container.EMPTY_STACK && matchesSlot(cur, ks)) { rightClick(c, bStageSlot); timer = cfg.fillDelayTicks; return; }
        if (cur != Container.EMPTY_STACK) { stashCursorInv(c); timer = cfg.fillDelayTicks; return; }

        int src = findInvSlot(i -> i != bStageSlot && i != bBundleSlot && !bStaged.contains(i)
            && matchesSlot(c.getItemStack(i), ks) && c.getItemStack(i).getAmount() > 0);
        if (src == -1) {
            if (have > 0) { bStaged.add(bStageSlot); bStageSlot = -1; bNeedIdx++; }
            else if (CONFIG.client.extra.kitMaker.allowPartial) { bStageSlot = -1; bNeedIdx++; }
            else { doneReason = "ran out of " + itemNameOf(ks) + " while filling the bundle"; go(State.DONE); }
            return;
        }
        leftClick(c, src); timer = cfg.fillDelayTicks;
    }

    private void stashCursorInv(Container c) {
        int e = findEmptyInvSlot(c, -1);
        if (e != -1) leftClick(c, e);
    }
    private int findInvSlot(java.util.function.IntPredicate pred) {
        for (int i = 9; i <= 44; i++) if (pred.test(i)) return i;
        return -1;
    }
    private int findEmptyInvSlot(Container c, int except) {
        for (int i = 9; i <= 44; i++) if (i != except && c.getItemStack(i) == Container.EMPTY_STACK) return i;
        return -1;
    }

    private boolean isPrepBundle(@Nullable ItemStack s) {
        return isEmptyBundle(s) && (prepSlot == null || s.getId() == prepSlot.itemId());
    }

    private boolean isEmptyUnit(@Nullable ItemStack s) { return bundleMode ? isEmptyBundle(s) : isEmptyShulker(s); }
    private boolean isFilledUnit(@Nullable ItemStack s) { return bundleMode ? isFilledBundle(s) : isFilledShulker(s); }
    private boolean isUnitItem(@Nullable ItemStack s) { return bundleMode ? isBundle(s) : isShulkerBox(s); }
    private String unitName() { return bundleMode ? "bundle" : "shulker"; }

    private double bundleWeight() {
        double w = 0;
        for (Need n : aggregateNeeds()) {
            ItemData d = ItemRegistry.REGISTRY.get(n.slot().itemId());
            int max = d == null ? 64 : Math.max(1, d.stackSize());
            w += (double) n.count() / max;
        }
        return w;
    }

    private void tickBreakShulker() {
        var cfg = CONFIG.client.extra.kitMaker;
        if (step == 0) { setBreakingAllowed(true); step = 1; attempts = 0; }
        if (placed(placedShulker)) {
            if (++attempts > 200) { setBreakingAllowed(false); abort("couldn't break the filled shulker"); return; }
            breakAt(placedShulker, true);
            return;
        }
        if (!BARITONE.isActive()) BARITONE.pickup();
        boolean collected = countInInv(this::isFilledShulker) > 0;
        if (collected || ++step > 60) {
            if (BARITONE.isActive()) BARITONE.stop();
            setBreakingAllowed(false);
            placedShulker = null;
            go(State.DEPOSIT);
        } else {
            timer = cfg.fillDelayTicks;
        }
    }

    private void tickDeposit() {
        var cfg = CONFIG.client.extra.kitMaker;
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(depositChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(depositChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(depositChest); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() != 0) { step = 2; attempts = 0; }
                else if (++attempts >= 6) abort("deposit chest wouldn't open");
                else { open(depositChest); timer = cfg.settleTicks; }
            }
            default -> {
                Container c = openContainer();
                if (c == null) { step = 0; return; }
                int src = findPlayerWindowSlot(c, this::isFilledUnit);
                if (src == -1) {
                    closeContainer();
                    cyclesDone++;
                    info("Kit Maker: kit #{} deposited.", cyclesDone);
                    go(State.ENSURE_UNIT);
                    return;
                }
                if (containerFull(c)) { closeContainer(); doneReason = "deposit chest is full"; go(State.DONE); return; }
                if (!inventoryBusy()) shiftClick(c, src);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    private boolean containerFull(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (c.getItemStack(i) == Container.EMPTY_STACK) return false;
        return true;
    }

    private List<Need> aggregateNeeds() {
        List<KitSlot> flat = new ArrayList<>();
        for (KitSlot ks : template) {
            if (!ks.bundleSlot()) { flat.add(ks); continue; }
            flat.add(new KitSlot(-2, ks.itemId(), 1, SlotMatch.ByType, List.of(), null, List.of(), true));
            flat.addAll(ks.contents());
        }
        return aggregate(flat);
    }

    private List<Need> aggregate(List<KitSlot> slots) {
        List<Need> needs = new ArrayList<>();
        for (KitSlot ks : slots) {
            int found = -1;
            for (int i = 0; i < needs.size(); i++) if (sameNeed(needs.get(i).slot(), ks)) { found = i; break; }
            if (found == -1) needs.add(new Need(ks, ks.count()));
            else { Need n = needs.get(found); needs.set(found, new Need(n.slot(), n.count() + ks.count())); }
        }
        return needs;
    }

    private boolean sameNeed(KitSlot a, KitSlot b) {
        if (a.itemId() != b.itemId()) return false;
        if (a.emptyBundle() != b.emptyBundle() || a.bundleSlot() != b.bundleSlot()) return false;
        if (a.bundleSlot()) return sameContents(a, b);
        if (a.match() != b.match()) return false;
        if (a.match() == SlotMatch.ByEnchants) return new HashSet<>(a.reqEnch()).equals(new HashSet<>(b.reqEnch()));
        if (a.sample() != null && b.sample() != null) return matchesGlobal(a.sample(), b.sample());
        if (a.sample() != null || b.sample() != null) return false;
        return true;
    }

    private boolean allNeedsMet() {
        for (Need need : aggregateNeeds()) if (liveInvCount(need.slot()) < need.count()) return false;
        return true;
    }

    private boolean gatheredAnyTemplateItem() {
        for (Need need : aggregateNeeds()) if (liveInvCount(need.slot()) > 0) return true;
        return false;
    }

    private double gatheredSlotFraction() {
        if (template.isEmpty()) return 0.0;
        List<Need> needs = aggregateNeeds();
        long[] rem = new long[needs.size()];
        for (int n = 0; n < needs.size(); n++) rem[n] = liveInvCount(needs.get(n).slot());
        int fill = 0;
        for (KitSlot ks : template) {
            int idx = -1;
            for (int n = 0; n < needs.size(); n++) if (sameNeed(needs.get(n).slot(), ks)) { idx = n; break; }
            if (idx >= 0 && rem[idx] >= ks.count()) { fill++; rem[idx] -= ks.count(); }
        }
        return (double) fill / template.size();
    }

    private boolean satisfiesUnmetNeed(ItemStack candidate, List<Need> needs) {
        if (candidate == Container.EMPTY_STACK) return false;
        for (Need need : needs) if (matchesSlot(candidate, need.slot()) && liveInvCount(need.slot()) < need.count()) return true;
        return false;
    }

    private int liveInvCount(KitSlot slot) {
        int n = 0;
        if (openContainerId() != 0) {
            Container c = openContainer();
            if (c == null) return 0;
            int size = c.getSize(), own = ownPickaxeWindowSlot(c);
            for (int i = size - 36; i < size; i++) { ItemStack s = c.getItemStack(i); if (i != own && matchesSlot(s, slot)) n += s.getAmount(); }
        } else {
            List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
            int own = ownPickaxeInvSlot >= 9 && itemName(inv.get(ownPickaxeInvSlot)) != null
                && itemName(inv.get(ownPickaxeInvSlot)).endsWith("_pickaxe") ? ownPickaxeInvSlot : -1;
            for (int i = 9; i <= 44; i++) { ItemStack s = inv.get(i); if (i != own && matchesSlot(s, slot)) n += s.getAmount(); }
        }
        return n;
    }

    private boolean windowHasRoomFor(Container c, ItemStack s) {
        int size = c.getSize();
        for (int i = size - 36; i < size; i++) {
            ItemStack m = c.getItemStack(i);
            if (m == Container.EMPTY_STACK) return true;
            if (maxStack(s) > 1 && matches(m, s) && m.getAmount() < maxStack(s)) return true;
        }
        return false;
    }

    private int maxStack(ItemStack s) {
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d == null ? 64 : d.stackSize();
    }

    private boolean matches(@Nullable ItemStack a, @Nullable ItemStack b) {
        if (a == Container.EMPTY_STACK || b == Container.EMPTY_STACK || a == null || b == null) return false;
        return a.getId() == b.getId();
    }

    private boolean matchesSlot(@Nullable ItemStack cand, KitSlot slot) {
        if (cand == Container.EMPTY_STACK || cand == null) return false;
        if (cand.getId() != slot.itemId()) return false;
        if (slot.emptyBundle()) return isEmptyBundle(cand);
        if (slot.bundleSlot()) return bundleHolds(cand, slot);
        SlotMatch eff = slot.match() == null ? SlotMatch.Auto : slot.match();
        return switch (eff) {
            case ByType -> true;
            case ByEnchants -> hasAllEnchants(cand, slot.reqEnch());
            case Exact -> slot.sample() == null || Objects.equals(cand.getDataComponents(), slot.sample().getDataComponents());
            case Auto -> slot.sample() == null || matchesGlobal(cand, slot.sample());
        };
    }

    private boolean hasAllEnchants(ItemStack cand, List<Integer> req) {
        if (req == null || req.isEmpty()) return true;
        Map<Integer, Integer> have = new HashMap<>();
        putEnch(have, cand, DataComponentTypes.ENCHANTMENTS);
        putEnch(have, cand, DataComponentTypes.STORED_ENCHANTMENTS);
        for (int id : req) if (!have.containsKey(id)) return false;
        return true;
    }

    private void putEnch(Map<Integer, Integer> into, ItemStack s, DataComponentType<ItemEnchantments> type) {
        ItemEnchantments e = s.getDataComponentsOrEmpty().get(type);
        if (e != null) into.putAll(e.getEnchantments());
    }

    private boolean matchesGlobal(@Nullable ItemStack a, @Nullable ItemStack b) {
        if (a == Container.EMPTY_STACK || b == Container.EMPTY_STACK || a == null || b == null) return false;
        if (a.getId() != b.getId()) return false;
        return switch (CONFIG.client.extra.kitMaker.matchMode) {
            case Loose -> true;
            case Exact -> Objects.equals(a.getDataComponents(), b.getDataComponents());
            case Smart -> enchMatch(a, b, DataComponentTypes.ENCHANTMENTS)
                && enchMatch(a, b, DataComponentTypes.STORED_ENCHANTMENTS)
                && Objects.equals(a.getDataComponentsOrEmpty().get(DataComponentTypes.POTION_CONTENTS),
                                  b.getDataComponentsOrEmpty().get(DataComponentTypes.POTION_CONTENTS));
        };
    }

    private boolean enchMatch(ItemStack a, ItemStack b, DataComponentType<ItemEnchantments> type) {
        ItemEnchantments ea = a.getDataComponentsOrEmpty().get(type);
        ItemEnchantments eb = b.getDataComponentsOrEmpty().get(type);
        Map<Integer, Integer> ma = ea == null ? Map.of() : ea.getEnchantments();
        Map<Integer, Integer> mb = eb == null ? Map.of() : eb.getEnchantments();
        return CONFIG.client.extra.kitMaker.ignoreEnchantLevels ? ma.keySet().equals(mb.keySet()) : ma.equals(mb);
    }

    private boolean sameContents(KitSlot a, KitSlot b) {
        List<Need> na = aggregate(a.contents()), nb = aggregate(b.contents());
        if (na.size() != nb.size()) return false;
        outer:
        for (Need x : na) {
            for (Need y : nb) if (sameNeed(x.slot(), y.slot()) && x.count() == y.count()) continue outer;
            return false;
        }
        return true;
    }

    private boolean bundleHolds(ItemStack cand, KitSlot slot) {
        List<ItemStack> in = new ArrayList<>();
        for (ItemStack st : bundleContents(cand)) if (isRealItem(st)) in.add(st);
        int total = 0;
        for (ItemStack st : in) total += st.getAmount();
        int want = 0;
        for (Need n : aggregate(slot.contents())) {
            int have = 0;
            for (ItemStack st : in) if (matchesSlot(st, n.slot())) have += st.getAmount();
            if (have != n.count()) return false;
            want += n.count();
        }
        return total == want;
    }

    private @Nullable String overweightBundleSlot() {
        for (KitSlot ks : template) {
            if (!ks.bundleSlot()) continue;
            double w = 0;
            for (Need n : aggregate(ks.contents())) {
                ItemData d = ItemRegistry.REGISTRY.get(n.slot().itemId());
                w += (double) n.count() / (d == null ? 64 : Math.max(1, d.stackSize()));
            }
            if (w > 1.0 + 1e-6) return "the bundle in slot " + ks.index() + " needs " + (int) Math.round(w * 100) + "% of a bundle - trim it to fit one bundle (100%)";
        }
        return null;
    }

    private String itemNameOf(KitSlot slot) {
        ItemData d = ItemRegistry.REGISTRY.get(slot.itemId());
        return d != null ? d.name() : "item";
    }

    private List<String> enchNames(KitSlot slot) {
        List<String> out = new ArrayList<>();
        for (int id : slot.reqEnch()) { var e = EnchantmentRegistry.REGISTRY.get(id); out.add(e != null ? e.name() : ("ench#" + id)); }
        return out;
    }

    public String statusLine() {
        if (complete) return "done (" + cyclesDone + " kits)";
        if (paused) return "paused";
        if (state == State.IDLE) return "idle";
        return state.name().toLowerCase() + " (" + cyclesDone + " kits)";
    }

    public String setupLine() {
        return "template " + template.size() + " slots, shulkerSrc " + (shulkerSrc != null)
            + ", itemSrcs " + itemSrcs.size() + ", deposit " + (depositChest != null);
    }

    public Map<String, Object> statusJson() {
        var cfg = CONFIG.client.extra.kitMaker;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("phase", statusLine());
        m.put("state", state.name());
        m.put("running", state != State.IDLE && !complete && !paused);
        m.put("paused", paused);
        m.put("complete", complete);
        m.put("hazardPaused", hazardPaused);
        m.put("kits", cyclesDone);
        m.put("maxKits", cfg.maxKits);
        m.put("fillMode", bundleMode ? "bundle" : "shulker");
        m.put("bundleFullPct", bundleMode ? (int) Math.round(bundleWeight() * 100) : 0);
        m.put("templateSlots", template.size());
        m.put("templateConfigured", !cfg.template.isEmpty());
        m.put("shulkerSrcOk", shulkerSrc != null);
        m.put("depositOk", depositChest != null);
        m.put("itemSrcs", itemSrcs.size());
        m.put("kitsBuildable", kitsBuildable);
        m.put("nextKitFillablePct", (int) Math.round(nextKitFillable * 100));
        m.put("partialMinPct", (int) Math.round(cfg.partialMinSlotFraction * 100));
        m.put("shortfalls", shortfalls);
        m.put("lastError", lastError);
        m.put("lastErrorKind", lastErrorKind);
        m.put("activeKit", cfg.activeKit == null ? "" : cfg.activeKit);
        m.put("kitsSaved", cfg.kits.size());
        m.put("hasCaptured", !cfg.captured.isEmpty());
        return m;
    }

    public boolean isPaused() { return paused; }
    public boolean isComplete() { return complete; }
}
