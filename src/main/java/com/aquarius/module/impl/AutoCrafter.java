package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.autocraft.BannerDesign;
import com.aquarius.feature.autocraft.Brewing;
import com.aquarius.feature.autocraft.CraftPlanner;
import com.aquarius.feature.autocraft.CraftRecipe;
import com.aquarius.feature.autocraft.RecipeBook;
import com.aquarius.feature.autocraft.Specials;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.actions.ShiftClick;
import com.aquarius.feature.inventory.actions.SpreadItems;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INVENTORY;
import static com.aquarius.Globals.INPUTS;

public class AutoCrafter extends AbstractFieldModule {

    private enum State {
        IDLE, SCAN, SELECT, GATHER, UNPACK, TABLE, CRAFT, DEPOSIT, SHULKER_GET, SHULKER_PLACE, SHULKER_FILL,
        SHULKER_BREAK, RETURN, TABLE_PICKUP, WAIT, DONE, LOOM, DUP, SHIELD, GRID, STATION, BREW, REPAIR, RECOLOR
    }

    private State state = State.IDLE;
    private int step, timer, attempts;
    /** Server inventory-update count when the current wait began (-1 = not waiting on the server). */
    private long awaitFrom = -1;
    private boolean paused, complete;
    private String doneReason = "stopped";
    private @Nullable GoalNear pathGoal;

    private final List<BlockPos> sources = new ArrayList<>();
    private final Map<BlockPos, List<ItemStack>> snapshot = new LinkedHashMap<>();
    private final List<BlockPos> scanQueue = new ArrayList<>();
    private @Nullable BlockPos outputPos;
    private @Nullable BlockPos tablePos;
    private boolean tableOurs;
    private State afterTable = State.CRAFT;
    private int waitTicks;

    private @Nullable String target;
    private CraftPlanner.@Nullable Plan plan;
    private int stepIdx;
    private int remaining;
    private int outBefore;
    private boolean useTable;
    private final Map<String, Integer> pullNeed = new LinkedHashMap<>();
    private int srcIdx;
    private final Map<String, Integer> original = new HashMap<>();
    private final java.util.Set<String> touched = new java.util.HashSet<>();
    /** Containers the bot pulled ingredients from this run: leftovers go back to these first. */
    private final java.util.LinkedHashSet<BlockPos> pulledFrom = new java.util.LinkedHashSet<>();
    /** Which chests each item was pulled from, so leftovers go back to their own chest, not just any we opened. */
    private final Map<String, java.util.LinkedHashSet<BlockPos>> pulledItemFrom = new HashMap<>();
    private int returnPass;
    private int cycles, crafted, noProgress;
    private @Nullable BlockPos placedShulker;
    // ingredients packed in shulkers inside a source chest: unpacked when the loose stock doesn't cover the shortfall
    private final ShulkerUnpack unpack = new ShulkerUnpack();
    private @Nullable BlockPos unpackSrc;
    private final java.util.Set<String> unpackFor = new java.util.HashSet<>();
    private int resultClicks;
    private int replans;
    private @Nullable BannerJob job;
    private @Nullable BlockPos loomPos;
    private boolean loomOurs;
    private int lastButtonLayer = -1;
    private final List<GridJob> gridQueue = new ArrayList<>();
    private @Nullable StationJob stationJob;
    private @Nullable State stationReturn = State.CRAFT;
    private final List<StationJob> pendingStations = new ArrayList<>();
    private final Map<String, BlockPos> stationPos = new HashMap<>();
    private final List<BlockPos> placedStations = new ArrayList<>();
    private int lastStationButton = -1;
    private @Nullable BrewJob brewJob;

    private static final class BrewJob {
        final String key, form, potion;
        final List<String> stages, ingredients;
        final int target;
        boolean loaded;
        int wait, fills, lastWater = -1;
        BrewJob(String key, String form, String potion, List<String> stages, List<String> ingredients, int target) {
            this.key = key; this.form = form; this.potion = potion; this.stages = stages; this.ingredients = ingredients; this.target = target;
        }
    }

    private record StationJob(String block, String item, ContainerType type, List<GCell> inputs, int resultSlot,
                              Predicate<ItemStack> result, int target, int perClick, String out, boolean oneShot) {}

    private record GCell(int slot, Predicate<ItemStack> match, boolean one, String desc) {}

    private static final class GridJob {
        final String label;
        final boolean table;
        final List<GCell> cells;
        final Predicate<ItemStack> result;
        final int target;
        GridJob(String label, boolean table, List<GCell> cells, Predicate<ItemStack> result, int target) {
            this.label = label; this.table = table; this.cells = cells; this.result = result; this.target = target;
        }
    }

    private static final class BannerJob {
        final String key;
        final BannerDesign d;
        final boolean shield;
        final int count;
        final boolean needLoom;
        int phase;
        int designTarget;
        int shieldTarget;
        BannerJob(String key, BannerDesign d, boolean shield, int count, boolean needLoom) {
            this.key = key; this.d = d; this.shield = shield; this.count = count; this.needLoom = needLoom;
        }
    }

    @Override
    public boolean enabledSetting() { return CONFIG.client.extra.autoCrafter.enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(of(ClientBotTick.class, this::onTick));
    }

    private volatile int standFuel = -1, fuelCid = -1;
    private int knownFuel = -1;

    @Override
    public com.aquarius.network.codec.PacketHandlerCodec registerClientPacketHandlerCodec() {
        return com.aquarius.network.codec.PacketHandlerCodec.clientBuilder()
            .setId("autocrafter")
            .setPriority(-5)
            .state(org.geysermc.mcprotocollib.protocol.data.ProtocolState.GAME, com.aquarius.network.codec.PacketHandlerStateCodec.clientBuilder()
                .inbound(org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket.class,
                    (com.aquarius.network.codec.ClientEventLoopPacketHandler<org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket, com.aquarius.network.client.ClientSession>)
                        (pk, session) -> {
                            if (pk.getRawProperty() == 1) { standFuel = pk.getValue(); fuelCid = pk.getContainerId(); }
                            return true;
                        })
                .build())
            .build();
    }

    @Override
    public void onEnable() {
        paused = false; complete = false;
        sources.clear(); snapshot.clear(); scanQueue.clear();
        tablePos = null; tableOurs = false; placedShulker = null;
        original.clear(); touched.clear(); pulledFrom.clear(); pulledItemFrom.clear();
        cycles = 0; crafted = 0; noProgress = 0; replans = 0;
        var cfg = CONFIG.client.extra.autoCrafter;
        CraftPlanner.stations = cfg.stations;
        outputPos = cfg.outputSet ? new BlockPos(cfg.outputX, cfg.outputY, cfg.outputZ) : null;
        setBreakingAllowed(false);
        go(State.SCAN);
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        state = State.IDLE;
    }

    private void dbg(String msg, Object... args) {
        if (CONFIG.client.extra.autoCrafter.debug) info("AutoCrafter[dbg] " + msg, args);
    }

    private void go(State s) { state = s; step = 0; timer = 0; attempts = 0; }

    private void stop(String reason) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        complete = true;
        state = State.IDLE;
        info("AutoCrafter: {} ({} items crafted in {} cycles).", reason, crafted, cycles);
        inGameAlertActivePlayer("<green>AutoCrafter done: " + reason);
        CONFIG.client.extra.autoCrafter.enabled = false;
        syncEnabledFromConfig();
    }

    private void abort(String reason) {
        recolorAfter = false; recolorDyeCrafts = 0;
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        paused = true;
        state = State.IDLE;
        warn("AutoCrafter paused: {}", reason);
        inGameAlertActivePlayer("<red>AutoCrafter paused: " + reason);
    }

    private void finish(String reason) {
        recolorAfter = false; recolorDyeCrafts = 0;
        doneReason = reason;
        if (openContainerId() != 0) closeContainer();
        go(State.RETURN);
    }

    private void onTick(ClientBotTick event) {
        if (notReady()) return;
        if (state == State.IDLE || complete || paused) return;
        if (timer > 0) {
            // a wait inside a window ends one tick after the server answered (an inventory packet)
            // (only with a window open: a placed block's item count can change before the block shows up)
            if (awaitFrom >= 0 && windowState() && openContainerId() != 0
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

    /** States that wait on container windows (where an inventory packet is the server's answer). */
    private boolean windowState() {
        return switch (state) {
            case SCAN, GATHER, UNPACK, TABLE, CRAFT, DEPOSIT, RETURN, SHULKER_GET, SHULKER_FILL, GRID, STATION, REPAIR, RECOLOR -> true;
            default -> false;
        };
    }

    /** Ticks to wait after clicks whose result the client already predicted: about one round trip. */
    private static int predictedWait() {
        long ping;
        try { ping = com.aquarius.Proxy.getInstance().getClient().getPing(); } catch (Exception e) { ping = 100; }
        return (int) Math.max(1, Math.min(CONFIG.client.extra.autoCrafter.settleTicks, (ping + 49) / 50 + 1));
    }

    private void tickState() {
        switch (state) {
            case SCAN -> tickScan();
            case SELECT -> tickSelect();
            case GATHER -> tickGather();
            case UNPACK -> tickUnpack();
            case TABLE -> tickTable();
            case CRAFT -> tickCraft();
            case DEPOSIT -> tickDeposit();
            case SHULKER_GET -> tickShulkerGet();
            case SHULKER_PLACE -> tickShulkerPlace();
            case SHULKER_FILL -> tickShulkerFill();
            case SHULKER_BREAK -> tickShulkerBreak();
            case RETURN -> tickReturn();
            case TABLE_PICKUP -> tickTablePickup();
            case LOOM -> tickLoom();
            case DUP -> tickDup();
            case SHIELD -> tickShield();
            case GRID -> tickGrid();
            case STATION -> tickStation();
            case BREW -> tickBrew();
            case REPAIR -> tickRepair();
            case RECOLOR -> tickRecolor();
            case WAIT -> { if (--waitTicks <= 0) go(State.SCAN); }
            case DONE -> stop(doneReason);
            default -> { }
        }
    }

    // ---------------------------------------------------------------- item helpers

    private static int stackSize(String name) {
        if (name.startsWith("banner:")) return 16;
        if (name.startsWith("shield:") || name.startsWith("dyed:") || name.startsWith("book:") && false) return 1;
        if (name.startsWith("pot:") || name.startsWith("potion:")) return 1;
        if (name.startsWith("book:")) return 16;
        if (name.startsWith("firework:") || name.startsWith("map:") || name.startsWith("tipped:")) return 64;
        ItemData d = ItemRegistry.REGISTRY.get(name);
        return d == null ? 64 : d.stackSize();
    }

    private boolean plain(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK || s.getAmount() <= 0) return false;
        var c = s.getDataComponentsOrEmpty();
        if (c.get(DataComponentTypes.CUSTOM_NAME) != null) return false;
        if (c.get(DataComponentTypes.ENCHANTMENTS) != null) {
            var e = c.get(DataComponentTypes.ENCHANTMENTS);
            if (e != null && !e.getEnchantments().isEmpty()) return false;
        }
        if (isFilledShulker(s) || isFilledBundle(s)) return false;
        Integer dmg = c.get(DataComponentTypes.DAMAGE);
        return dmg == null || dmg == 0;
    }

    private static boolean sameStack(ItemStack a, ItemStack b) {
        if (a.getId() != b.getId()) return false;
        var ca = a.getDataComponents();
        var cb = b.getDataComponents();
        boolean ea = ca == null || ca.getDataComponents() == null || ca.getDataComponents().isEmpty();
        boolean eb = cb == null || cb.getDataComponents() == null || cb.getDataComponents().isEmpty();
        if (ea || eb) return ea == eb;
        return java.util.Objects.equals(ca.getDataComponents(), cb.getDataComponents());
    }

    private boolean real(@Nullable ItemStack s) {
        return s != null && s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }

    private Container window() {
        Container c = openContainer();
        return c;
    }

    private int invStart(Container c) { return c.getContainerId() == 0 ? 9 : c.getSize() - 36; }
    private int invEnd(Container c) { return c.getContainerId() == 0 ? 44 : c.getSize() - 1; }

    private Map<String, Integer> invCounts() {
        Map<String, Integer> m = new HashMap<>();
        Container c = window();
        if (c == null) return m;
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack s = c.getItemStack(i);
            if (plain(s) || gearAny(s)) m.merge(itemName(s), s.getAmount(), Integer::sum);
        }
        return m;
    }

    private boolean gearAny(@Nullable ItemStack s) {
        if (!real(s)) return false;
        String n = itemName(s);
        if (n == null) return false;
        boolean armor = n.endsWith("_helmet") || n.endsWith("_chestplate") || n.endsWith("_leggings") || n.endsWith("_boots");
        boolean tool = n.endsWith("_sword") || n.endsWith("_pickaxe") || n.endsWith("_axe") || n.endsWith("_shovel") || n.endsWith("_hoe");
        return armor || (tool && n.startsWith("diamond_"));
    }

    private Predicate<ItemStack> gearIs(String name) {
        return st -> real(st) && matchesName(st, name) && (plain(st) || gearAny(st))
            && st.getDataComponentsOrEmpty().get(DataComponentTypes.TRIM) == null;
    }

    private int otherSlots() {
        Container c = window();
        if (c == null) return 0;
        int n = 0;
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack s = c.getItemStack(i);
            if (real(s) && !plain(s)) n++;
        }
        return n;
    }

    private int usedSlots() {
        Container c = window();
        if (c == null) return 0;
        int n = 0;
        for (int i = invStart(c); i <= invEnd(c); i++) if (real(c.getItemStack(i))) n++;
        return n;
    }

    private int countTargetIn(List<ItemStack> stacks, String item, boolean inShulkers) {
        int n = 0;
        for (ItemStack s : stacks) {
            if (!real(s)) continue;
            if (isTarget(s, item)) n += s.getAmount();
            else if (inShulkers && isShulkerBox(s)) for (ItemStack in : containerContents(s)) if (real(in) && isTarget(in, item)) n += in.getAmount();
        }
        return n;
    }

    private boolean isTarget(@Nullable ItemStack s, String item) {
        if (item.startsWith("banner:") || item.startsWith("shield:")) {
            BannerDesign d = design(item);
            return d != null && matchesDesign(s, d, item.startsWith("shield:"), d.layers().size());
        }
        if (isSpecialKey(item)) return specialMatch(item).test(s);
        if (!matchesName(s, item)) return false;
        if (!item.equals("firework_rocket")) return true;
        var fw = s.getDataComponentsOrEmpty().get(DataComponentTypes.FIREWORKS);
        int flight = fw == null ? 1 : fw.getFlightDuration();
        return flight == CONFIG.client.extra.autoCrafter.fireworkFlight;
    }

    private List<ItemStack> invStacks() {
        List<ItemStack> l = new ArrayList<>();
        Container c = window();
        if (c == null) return l;
        for (int i = invStart(c); i <= invEnd(c); i++) l.add(c.getItemStack(i));
        return l;
    }

    // ---------------------------------------------------------------- scan

    private void tickScan() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (openContainerId() != 0) closeContainer();
                if (original.isEmpty()) original.putAll(invCounts());
                BlockPos pf = playerFeet();
                int r = Math.min(32, cfg.scanRadius);
                if (tablePos == null || !isTable(tablePos)) {
                    tablePos = nearestBlock(r, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, n -> n.equals("crafting_table"));
                    tableOurs = false;
                }
                sources.clear(); snapshot.clear(); scanQueue.clear();
                if (cfg.useSources) {
                    // placed shulker boxes (a storage wall) are sources too; the one it placed itself to fill is not
                    for (BlockPos p : findBlocks(r, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp,
                            n -> isContainerBlockName(n) || n.endsWith("shulker_box"))) {
                        if (p.equals(outputPos) || p.equals(placedShulker)) continue;
                        scanQueue.add(p);
                    }
                }
                if (needsOutputRead() && outputPos != null) scanQueue.add(outputPos);
                if (needsOutputRead() && outputPos == null) { abort("output is " + cfg.output + " but no output chest is set (.autocraft outputpos)"); return; }
                info("AutoCrafter: scanning {} containers{}.", scanQueue.size(), tablePos != null ? ", crafting table @ " + tablePos : "");
                step = 1;
            }
            case 1 -> {
                if (scanQueue.isEmpty()) { go(State.SELECT); return; }
                BlockPos p = scanQueue.get(0);
                if (!arrivedAt(new GoalNear(p, REACH_RANGE_SQ))) { pathGoal = pathToNear(p); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(p); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            default -> {
                BlockPos p = scanQueue.get(0);
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { scanQueue.remove(0); step = 1; return; }
                    open(p); timer = cfg.settleTicks; return;
                }
                Container c = openContainer();
                if (c != null) {
                    List<ItemStack> l = new ArrayList<>();
                    for (int i = 0; i < invStart(c); i++) l.add(c.getItemStack(i));
                    snapshot.put(p, l);
                    if (!p.equals(outputPos)) sources.add(p);
                }
                closeContainer();
                scanQueue.remove(0);
                step = 1; timer = 1;     // the next chest opens right away
            }
        }
    }

    private boolean needsOutputRead() {
        String o = CONFIG.client.extra.autoCrafter.output;
        return o.equals("chest") || o.equals("shulker");
    }

    private boolean isTable(BlockPos p) { return World.getBlock(p.x(), p.y(), p.z()).name().equals("crafting_table"); }

    // ---------------------------------------------------------------- select + plan

    private int destHave(String item) {
        String o = CONFIG.client.extra.autoCrafter.output;
        int inv = countTargetIn(invStacks(), item, !o.equals("inventory"));
        if (o.equals("inventory")) return inv;
        // into a chest: what's carried counts only if it was made this run (the bot's own pickaxe isn't output)
        inv = Math.max(0, inv - original.getOrDefault(item, 0));
        List<ItemStack> out = outputPos == null ? List.of() : snapshot.getOrDefault(outputPos, List.of());
        return inv + countTargetIn(out, item, true);
    }

    private int destRoom(String item) {
        String o = CONFIG.client.extra.autoCrafter.output;
        if (o.equals("inventory")) return Integer.MAX_VALUE;
        List<ItemStack> out = outputPos == null ? List.of() : snapshot.getOrDefault(outputPos, List.of());
        int st = stackSize(item);
        int room = 0;
        if (o.equals("chest")) {
            for (ItemStack s : out) {
                if (!real(s)) room += st;
                else if (matchesName(s, item) && plain(s)) room += st - s.getAmount();
            }
        } else {
            int free = 0;
            for (ItemStack s : out) if (!real(s)) free++;
            room = free * 27 * st;
        }
        return room - countTargetIn(invStacks(), item, false);
    }

    /** What the source chests hold: loose stacks plus what's packed in shulkers in them (unpacked when needed). */
    private Map<String, Integer> sourceCounts() {
        Map<String, Integer> m = new HashMap<>();
        for (BlockPos p : sources) for (ItemStack s : snapshot.getOrDefault(p, List.of())) {
            if (plain(s)) m.merge(itemName(s), s.getAmount(), Integer::sum);
            else if (isFilledShulker(s)) for (ItemStack in : containerContents(s)) if (plain(in)) m.merge(itemName(in), in.getAmount(), Integer::sum);
        }
        return m;
    }

    private Map<String, Integer> pullsFor(CraftPlanner.Plan p, Map<String, Integer> inv) {
        Map<String, Integer> pulls = new LinkedHashMap<>();
        for (var e : p.consumed().entrySet()) {
            int short_ = e.getValue() - inv.getOrDefault(e.getKey(), 0);
            if (short_ <= 0) continue;
            int got = 0;
            outer:
            for (BlockPos b : sources) for (ItemStack s : snapshot.getOrDefault(b, List.of())) {
                if (got >= short_) break outer;
                if (plain(s) && matchesName(s, e.getKey())) got += s.getAmount();
                else if (isFilledShulker(s)) for (ItemStack in : containerContents(s))
                    if (plain(in) && matchesName(in, e.getKey())) got += Math.min(in.getAmount(), short_ - got);   // exact takes
            }
            pulls.put(e.getKey(), got);
        }
        return pulls;
    }

    private int peak(CraftPlanner.Plan p, Map<String, Integer> inv, Map<String, Integer> pulls) {
        Map<String, Integer> cur = new HashMap<>(inv);
        pulls.forEach((k, v) -> cur.merge(k, v, Integer::sum));
        int slack = usedSlots() - otherSlots() - CraftPlanner.slotsFor(inv, AutoCrafter::stackSize);
        int extra = otherSlots() + Math.max(0, slack);
        int peak = CraftPlanner.slotsFor(cur, AutoCrafter::stackSize);
        for (CraftPlanner.Step s : p.steps) {
            for (var e : s.perCraft().entrySet()) {
                cur.merge(e.getKey(), -e.getValue() * s.crafts(), Integer::sum);
                String rem = CraftPlanner.REMAINDER.get(e.getKey());
                if (rem != null) cur.merge(rem, e.getValue() * s.crafts(), Integer::sum);
            }
            cur.merge(s.recipe().out(), s.crafts() * s.recipe().count(), Integer::sum);
            peak = Math.max(peak, CraftPlanner.slotsFor(cur, AutoCrafter::stackSize));
        }
        return peak + extra;
    }

    private CraftPlanner.@Nullable Plan fit(String item, int need, int hardCap, StringBuilder why) {
        var cfg = CONFIG.client.extra.autoCrafter;
        Map<String, Integer> inv = invCounts();
        Map<String, Integer> avail = new HashMap<>(inv);
        sourceCounts().forEach((k, v) -> avail.merge(k, v, Integer::sum));
        int cap = 36 - cfg.reserveSlots;
        CraftPlanner.Plan full = CraftPlanner.plan(item, need, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
        if (full.produced <= 0) { why.append(item).append(": missing ingredients"); return null; }
        int lo = 1, hi = Math.min(need, full.produced);
        CraftPlanner.Plan best = null;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            CraftPlanner.Plan p = CraftPlanner.plan(item, mid, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
            if (p.produced > 0 && p.produced <= Math.min(hardCap, need + recipeCount(item) - 1) && peak(p, inv, pullsFor(p, inv)) <= cap) { best = p; lo = mid + 1; }
            else hi = mid - 1;
        }
        if (best == null) why.append(item).append(": not enough inventory room");
        return best;
    }

    private int recipeCount(String item) {
        int m = 1;
        for (CraftRecipe r : RecipeBook.forOutput(item)) m = Math.max(m, r.count());
        return m;
    }

    private void tickSelect() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (!repairDrop.isEmpty()) { repairDrop.forEach(cfg.targets::remove); repairDrop.clear(); }
        if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
        StringBuilder why = new StringBuilder();
        boolean anyNeed = false, full = false;
        for (var e : cfg.targets.entrySet()) {
            String item = e.getKey();
            if (isSpecialKey(item)) {
                int need = e.getValue() - destHave(item);
                int room = destRoom(item);
                if (need <= 0) continue;
                if (room <= 0) { why.append(item).append(": output is full; "); full = true; continue; }
                anyNeed = true;
                if (selectSpecial(item, Math.min(Math.min(need, room), 64 * 4), why)) return;
                why.append("; ");
                continue;
            }
            if (item.startsWith("banner:") || item.startsWith("shield:")) {
                int need = e.getValue() - destHave(item);
                int room = destRoom(item);
                if (need <= 0) continue;
                if (room <= 0) { why.append(item).append(": output is full; "); full = true; continue; }
                anyNeed = true;
                if (selectBanner(item, Math.min(Math.min(need, room), item.startsWith("shield:") ? 8 : 16), why)) return;
                why.append("; ");
                continue;
            }
            if (!RecipeBook.craftable(item)) { why.append(item).append(": no crafting recipe; "); continue; }
            int need = e.getValue() - destHave(item);
            int room = destRoom(item);
            if (need <= 0) continue;
            if (room <= 0) { why.append(item).append(": output is full; "); full = true; continue; }
            // template copies (1 template in, 2 out): the copies in the source chests come along and end up in the
            // output too, so only the rest are made; when the chests already hold enough, there is nothing to copy
            int borrow = 0;
            if (RecipeBook.copiesItself(item)) {
                borrow = sourceCounts().getOrDefault(item, 0);
                if (borrow >= need) { why.append(item).append(": enough in the source chests already; "); continue; }
            }
            anyNeed = true;
            int st = stackSize(item);
            if (cfg.output.equals("shulker")) room = Math.min(room, 27 * st);
            CraftPlanner.Plan p0 = fit(item, Math.min(need - borrow, room), room, why);
            if (p0 == null) { why.append("; "); continue; }
            Map<String, Integer> av = new HashMap<>(invCounts());
            sourceCounts().forEach((k, val) -> av.merge(k, val, Integer::sum));
            CraftPlanner.Plan p = withStations(p0, item, av);
            job = null; gridQueue.clear(); pendingStations.clear(); brewJob = null;
            target = item; plan = p; stepIdx = 0; remaining = p.steps.isEmpty() ? 0 : p.steps.get(0).crafts();
            useTable = p.needsTable();
            pullNeed.clear();
            Map<String, Integer> invNow = invCounts();
            for (var ce : p.consumed().entrySet()) if (ce.getValue() > invNow.getOrDefault(ce.getKey(), 0)) pullNeed.put(ce.getKey(), ce.getValue());
            if (borrow > 0) pullNeed.merge(item, invNow.getOrDefault(item, 0) + borrow, Math::max);   // every source copy comes along
            touched.addAll(p.consumed().keySet());
            for (CraftPlanner.Step s : p.steps) if (!s.recipe().out().equals(item)) touched.add(s.recipe().out());
            info("AutoCrafter: {} x{} -> {} craft steps{}, pulling {}.", item, p.produced, p.steps.size(),
                useTable ? " (crafting table)" : " (inventory grid)", pullNeed.isEmpty() ? "nothing" : shortfall());
            srcIdx = 0;
            go(State.GATHER);
            return;
        }
        if (!repairDrop.isEmpty()) { repairDrop.forEach(cfg.targets::remove); repairDrop.clear(); }
        if (!anyNeed) {
            if (cfg.recheckSeconds > 0) { finishToWait(); return; }
            finish(full ? "output full: " + why : "all targets met");
            return;
        }
        finish("can't craft more: " + why);
    }

    private void finishToWait() {
        waitTicks = CONFIG.client.extra.autoCrafter.recheckSeconds * 20;
        info("AutoCrafter: targets met - rechecking in {}s.", CONFIG.client.extra.autoCrafter.recheckSeconds);
        go(State.WAIT);
    }

    // ---------------------------------------------------------------- gather

    private void tickGather() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (shortfall().isEmpty()) { if (openContainerId() != 0) closeContainer(); go(useTable ? State.TABLE : State.CRAFT); return; }
                while (srcIdx < sources.size() && !hasNeeded(snapshot.getOrDefault(sources.get(srcIdx), List.of()))) srcIdx++;
                if (srcIdx >= sources.size()) {
                    if (openContainerId() != 0) closeContainer();
                    // the loose stock is used up: unpack a shulker that holds what's still short
                    BlockPos sp = shulkerSourceFor(shortfall());
                    if (sp != null) { unpackSrc = sp; go(State.UNPACK); return; }
                    if (++replans > 5) { abort("sources changed under the plan (missing " + shortfall() + ")"); return; }
                    go(State.SCAN); return;
                }
                BlockPos src = sources.get(srcIdx);
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 0; return; }
                    open(sources.get(srcIdx)); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                List<ItemStack> live = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) live.add(c.getItemStack(i));
                snapshot.put(sources.get(srcIdx), live);
                Map<String, Integer> shortNow = shortfall();
                if (shortNow.isEmpty()) { closeContainer(); step = 0; timer = cfg.actionDelayTicks; return; }
                // every needed stack this chest holds in one burst (the click budget spaces them if needed)
                Map<String, Integer> stillShort = new HashMap<>(shortNow);
                int free = 0;
                for (int i = invStart(c); i <= invEnd(c); i++) if (!real(c.getItemStack(i))) free++;
                free -= Math.max(0, cfg.reserveSlots);
                List<InventoryAction> pulls = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!plain(s)) continue;
                    String n = itemName(s);
                    Integer w = stillShort.get(n);
                    if (w == null || w <= 0) continue;
                    if (free <= 0) break;
                    free--;
                    stillShort.put(n, w - s.getAmount());
                    pulls.add(new ShiftClick(c.getContainerId(), i, ShiftClickItemAction.LEFT_CLICK));
                    pulledItemFrom.computeIfAbsent(n, k -> new java.util.LinkedHashSet<>()).add(sources.get(srcIdx));
                }
                if (!pulls.isEmpty()) {
                    pulledFrom.add(sources.get(srcIdx));
                    dbg("pull {} stacks in one burst", pulls.size());
                    submit(pulls.toArray(new InventoryAction[0]));
                    timer = predictedWait();
                    return;
                }
                // nothing pullable here (or no room): fall through to the one-stack path, which reports it
                for (int i = 0; i < invStart(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!plain(s)) continue;
                    String n = itemName(s);
                    Integer want = shortNow.get(n);
                    if (want == null || want <= 0) continue;
                    if (!roomFor(c, s)) { abort("inventory full while gathering " + n); return; }
                    shiftClick(c, i);
                    pulledFrom.add(sources.get(srcIdx));
                    pulledItemFrom.computeIfAbsent(n, k -> new java.util.LinkedHashSet<>()).add(sources.get(srcIdx));
                    dbg("pull {} x{} from slot {} (short {})", n, s.getAmount(), i, want);
                    timer = cfg.settleTicks;
                    return;
                }
                closeContainer();
                srcIdx++; step = 0; timer = 1;
            }
        }
    }

    /** A source chest holding a shulker with something still short (from what was last read there), or null. */
    private @Nullable BlockPos shulkerSourceFor(Map<String, Integer> sh) {
        if (sh.isEmpty()) return null;
        for (BlockPos p : sources) for (ItemStack s : snapshot.getOrDefault(p, List.of())) {
            if (!isFilledShulker(s)) continue;
            for (ItemStack in : containerContents(s)) if (plain(in) && sh.getOrDefault(itemName(in), 0) > 0) return p;
        }
        return null;
    }

    private List<ItemStack> chestHalf(Container c) {
        List<ItemStack> l = new ArrayList<>();
        for (int i = 0; i < invStart(c); i++) l.add(c.getItemStack(i));
        return l;
    }

    // ---------------------------------------------------------------- unpack a shulker of ingredients

    private void tickUnpack() {
        var cfg = CONFIG.client.extra.autoCrafter;
        BlockPos src = unpackSrc;
        if (src == null) { go(State.GATHER); return; }
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort("couldn't open " + src + " to unpack a shulker"); return; }
                    open(src); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            case 2 -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                snapshot.put(src, chestHalf(c));
                Map<String, Integer> sh = shortfall();
                // the shulker covering the most of what's short
                int best = -1, bestN = 0;
                for (int i = 0; i < invStart(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!isFilledShulker(s)) continue;
                    Map<String, Integer> left = new HashMap<>(sh);
                    int n = 0;
                    for (ItemStack in : containerContents(s)) {
                        if (!plain(in)) continue;
                        int w = left.getOrDefault(itemName(in), 0);
                        if (w <= 0) continue;
                        int t = Math.min(w, in.getAmount());
                        n += t; left.put(itemName(in), w - t);
                    }
                    if (n > bestN) { bestN = n; best = i; }
                }
                if (best == -1) { closeContainer(); srcIdx = 0; go(State.GATHER); timer = cfg.actionDelayTicks; return; }
                unpackFor.clear(); unpackFor.addAll(sh.keySet());
                ShulkerUnpack.Taker taker = w -> {
                    Map<String, Integer> need = shortfall();
                    int free = 0;
                    for (int i = invStart(w); i <= invEnd(w); i++) if (!real(w.getItemStack(i))) free++;
                    for (int i = 0; i < invStart(w); i++) {
                        ItemStack s = w.getItemStack(i);
                        if (!plain(s)) continue;
                        int want = need.getOrDefault(itemName(s), 0);
                        if (want <= 0) continue;
                        if (free <= Math.max(0, cfg.reserveSlots) && !roomFor(w, s)) return null;
                        return new int[]{i, Math.min(want, s.getAmount())};
                    }
                    return null;
                };
                if (!unpack.start(c, best, src, taker, w -> snapshot.put(src, chestHalf(w)),
                        cfg.settleTicks, cfg.clickDelayTicks + 1, cfg.actionDelayTicks)) { abort(unpack.reason()); return; }
                info("AutoCrafter: unpacking a shulker in {} for {}.", src, sh);
                step = 3; timer = unpack.waitTicks();
            }
            default -> {
                var st = unpack.tick();
                timer = unpack.waitTicks();
                if (st == ShulkerUnpack.Status.FAILED) { abort(unpack.reason()); return; }
                if (st != ShulkerUnpack.Status.DONE) return;
                if (unpack.taken() == 0) { abort("unpacked a shulker in " + src + " but took nothing from it"); return; }
                pulledFrom.add(src);
                for (String n : unpackFor) pulledItemFrom.computeIfAbsent(n, k -> new java.util.LinkedHashSet<>()).add(src);
                info("AutoCrafter: took {} item(s) from a shulker and put it back in {}.", unpack.taken(), src);
                srcIdx = 0;
                go(State.GATHER);
                timer = cfg.actionDelayTicks;
            }
        }
    }

    private boolean hasNeeded(List<ItemStack> l) {
        Map<String, Integer> sh = shortfall();
        for (ItemStack s : l) if (plain(s) && sh.getOrDefault(itemName(s), 0) > 0) return true;
        return false;
    }

    private Map<String, Integer> shortfall() {
        Map<String, Integer> inv = invCounts();
        Map<String, Integer> m = new LinkedHashMap<>();
        for (var e : pullNeed.entrySet()) {
            int sh = e.getValue() - inv.getOrDefault(e.getKey(), 0);
            if (sh > 0) m.put(e.getKey(), sh);
        }
        return m;
    }

    private boolean roomFor(Container c, ItemStack s) {
        int st = stackSize(itemName(s));
        int room = 0;
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack w = c.getItemStack(i);
            if (!real(w)) room += st;
            else if (sameStack(w, s)) room += st - w.getAmount();
            if (room >= s.getAmount()) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- crafting table

    private void tickTable() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (tablePos != null && isTable(tablePos)) { step = 2; return; }
                if (!cfg.placeTable) { abort("a recipe needs a crafting table and none is nearby (placeTable off)"); return; }
                int slot = findInInv(s -> matchesName(s, "crafting_table"));
                if (slot == -1) { abort("a recipe needs a crafting table: none nearby and none carried"); return; }
                BlockPos spot = selectSpotBeside(null);
                if (spot == null) { if (++attempts > 8) abort("no spot to place a crafting table"); timer = cfg.actionDelayTicks; return; }
                place(spot, itemDataAt(slot));
                tablePos = spot; tableOurs = true;
                timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (isTable(tablePos)) { step = 2; return; }
                if (++attempts > 10) { tablePos = null; tableOurs = false; step = 0; attempts = 0; return; }
                timer = 2;
            }
            case 2 -> {
                if (!arrivedAt(new GoalNear(tablePos, REACH_RANGE_SQ))) { pathGoal = pathToNear(tablePos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(tablePos); timer = cfg.settleTicks; step = 3; attempts = 0;
            }
            default -> {
                Container c = openContainer();
                if (openContainerId() != 0 && c != null && c.getType() == ContainerType.CRAFTING) { State nx = afterTable; afterTable = State.CRAFT; go(nx); return; }
                if (++attempts >= 6) { abort("crafting table wouldn't open"); return; }
                open(tablePos); timer = cfg.settleTicks;
            }
        }
    }

    // ---------------------------------------------------------------- craft

    private void submit(InventoryAction... actions) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(actions)
            .actionDelayTicks(0).priority(ACTION_PRIORITY).build());
    }

    private void tickCraft() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (inventoryBusy()) return;
        Container c = openContainer();
        if (c == null) return;
        if (useTable && (openContainerId() == 0 || c.getType() != ContainerType.CRAFTING)) { go(State.TABLE); step = 2; return; }
        if (!useTable && openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
        int cid = c.getContainerId();
        int gridN = useTable ? 9 : 4;
        if (plan == null) { go(State.SELECT); return; }

        if (resultClicks > 0 && stepIdx < plan.steps.size()) {
            CraftRecipe r0 = plan.steps.get(stepIdx).recipe();
            int have = countOut(c, r0.out());
            int done = Math.max(0, have - outBefore) / r0.count();
            dbg("result: had {} now {} -> {} crafts, remaining {} -> {}", outBefore, have, done, remaining, remaining - done);
            remaining -= done;
            crafted += done * r0.count();
            resultClicks = 0;
            if (done == 0 && ++noProgress > 6) { abort("crafting " + r0.out() + " stopped making progress (inventory full?)"); return; }
            if (done > 0) noProgress = 0;
            return;
        }
        ItemStack cursor = mouseStack();
        if (real(cursor)) {
            int put = cursorHome(c, cursor);
            if (put == -1) { abort("inventory full - nowhere to put the crafted " + itemName(cursor)); return; }
            submit(new ClickItem(cid, put, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks;
            return;
        }

        if (stepIdx >= plan.steps.size()) {
            if (clearGrid(c, gridN)) { timer = cfg.settleTicks; return; }
            cycles++;
            afterCraft();
            return;
        }
        CraftPlanner.Step s = plan.steps.get(stepIdx);
        CraftRecipe r = s.recipe();
        if (remaining <= 0) {
            if (clearGrid(c, gridN)) { timer = cfg.settleTicks; return; }
            stepIdx++;
            remaining = stepIdx < plan.steps.size() ? plan.steps.get(stepIdx).crafts() : 0;
            resultClicks = 0;
            return;
        }
        if (r.station() != null) {
            if (clearGrid(c, gridN)) { timer = cfg.settleTicks; return; }
            int haveOut = countWindow(st -> plain(st) && matchesName(st, r.out()));
            List<GCell> in = new ArrayList<>();
            if (r.station().equals("stonecutter")) {
                in.add(new GCell(0, itemIs(s.cellItem(0)), false, s.cellItem(0)));
                stationJob = new StationJob("stonecutter", "stonecutter", ContainerType.STONECUTTER, in, 1,
                    st -> plain(st) && matchesName(st, r.out()), haveOut + remaining * r.count(), r.count(), r.out(), false);
            } else {
                in.add(new GCell(0, itemIs(s.cellItem(0)), true, s.cellItem(0)));
                in.add(new GCell(1, gearIs(s.cellItem(1)), true, s.cellItem(1)));
                in.add(new GCell(2, itemIs(s.cellItem(2)), true, s.cellItem(2)));
                stationJob = new StationJob("smithing_table", "smithing_table", ContainerType.SMITHING, in, 3,
                    st -> matchesName(st, r.out()), countWindow(st -> matchesName(st, r.out())) + remaining, 1, r.out(), false);
            }
            stationReturn = State.CRAFT;
            if (openContainerId() != 0) closeContainer();
            go(State.STATION);
            timer = cfg.actionDelayTicks;
            return;
        }

        Map<Integer, String> want = new LinkedHashMap<>();
        for (int i = 0; i < r.cells().length; i++) {
            String it = s.cellItem(i);
            if (it != null) want.put(r.gridSlot(i, useTable), it);
        }
        for (int g = 1; g <= gridN; g++) {
            ItemStack gs = c.getItemStack(g);
            if (!real(gs)) continue;
            String w = want.get(g);
            if (w == null || !matchesName(gs, w) || !plain(gs)) { submit(new ShiftClick(cid, g, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        }


        int batch = remaining;
        for (String it : want.values()) batch = Math.min(batch, stackSize(it));
        Map<String, List<Integer>> low = new LinkedHashMap<>();
        int minHave = Integer.MAX_VALUE;
        for (var e : want.entrySet()) {
            ItemStack gs = c.getItemStack(e.getKey());
            int have = real(gs) ? gs.getAmount() : 0;
            minHave = Math.min(minHave, have);
            if (have < batch) low.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }
        if (!low.isEmpty()) {
            var first = low.entrySet().iterator().next();
            String item = first.getKey();
            int src = -1, best = 0;
            for (int i = invStart(c); i <= invEnd(c); i++) {
                ItemStack w = c.getItemStack(i);
                if (plain(w) && matchesName(w, item) && w.getAmount() > best) { best = w.getAmount(); src = i; }
            }
            if (src == -1) {
                if (minHave > 0) { remaining = Math.min(remaining, minHave); batch = remaining; low.clear(); }
                else { abort("ran out of " + item + " for " + r.out()); return; }
            } else {
                List<Integer> cells = first.getValue();
                int need = 0;
                for (int g : cells) {
                    ItemStack gs = c.getItemStack(g);
                    int d = batch - (real(gs) ? gs.getAmount() : 0);
                    need += d;
                }
                // a whole source stack into each empty cell it doesn't overfill: 2 clicks a cell, and a full
                // grid of 64s crafts a whole stack at once (a drag over 9 cells only puts 7 in each)
                List<InventoryAction> whole = new ArrayList<>();
                java.util.Set<Integer> used = new java.util.HashSet<>();
                for (int g : cells) {
                    if (real(c.getItemStack(g))) continue;
                    int pick = -1, pickAmt = 0;
                    for (int i = invStart(c); i <= invEnd(c); i++) {
                        ItemStack w = c.getItemStack(i);
                        if (used.contains(i) || !plain(w) || !matchesName(w, item)) continue;
                        if (w.getAmount() <= batch && w.getAmount() > pickAmt) { pickAmt = w.getAmount(); pick = i; }
                    }
                    if (pick == -1 || pickAmt * 2 < batch) continue;   // only stacks that fill most of the cell
                    used.add(pick);
                    whole.add(new ClickItem(cid, pick, ClickItemAction.LEFT_CLICK));
                    whole.add(new ClickItem(cid, g, ClickItemAction.LEFT_CLICK));
                }
                if (!whole.isEmpty()) {
                    dbg("fill {} whole stacks of {} into empty cells, batch {}", whole.size() / 2, item, batch);
                    submit(whole.toArray(new InventoryAction[0]));
                    timer = predictedWait();
                    return;
                }
                List<InventoryAction> acts = new ArrayList<>();
                acts.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                if (need <= 12) {
                    int budget = best;
                    for (int g : cells) {
                        ItemStack gs = c.getItemStack(g);
                        int d = batch - (real(gs) ? gs.getAmount() : 0);
                        for (int k = 0; k < d && budget > 0; k++, budget--) acts.add(new ClickItem(cid, g, ClickItemAction.RIGHT_CLICK));
                    }
                } else {
                    if (cells.size() > best) cells = cells.subList(0, best);
                    // even one cell gets a drag: its merge is predicted right
                    for (InventoryAction a : SpreadItems.evenly(cid, cells)) acts.add(a);
                }
                acts.add(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                dbg("fill {} from slot {} ({}) into {} cells, batch {}", item, src, best, cells.size(), batch);
                submit(acts.toArray(new InventoryAction[0]));
                timer = predictedWait();
                return;
            }
        }

        ItemStack res = c.getItemStack(0);
        if (!real(res)) {
            if (++attempts > 10) { abort("no crafting result for " + r.id() + " (grid " + gridDump(c, gridN) + ")"); return; }
            timer = cfg.settleTicks; return;
        }
        attempts = 0;
        outBefore = countOut(c, r.out());
        int gridMin = minHave;
        boolean equal = true;
        for (int g : want.keySet()) { ItemStack gs = c.getItemStack(g); if (!real(gs) || gs.getAmount() != gridMin) equal = false; }
        dbg("craft {}: grid {} min {} equal {} remaining {}", r.id(), gridDump(c, gridN), gridMin, equal, remaining);
        if (equal && gridMin <= remaining) {
            submit(new ShiftClick(cid, 0, ShiftClickItemAction.LEFT_CLICK));
            resultClicks = 1;
        } else {
            int per = Math.max(1, stackSize(r.out()) / r.count());
            int n = Math.min(Math.min(remaining, gridMin), per);
            InventoryAction[] acts = new InventoryAction[n];
            for (int i = 0; i < n; i++) acts[i] = new ResultClick(cid);
            submit(acts);
            resultClicks = n;
        }
        timer = cfg.settleTicks;
    }

    private int countOut(Container c, String item) {
        int n = 0;
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack w = c.getItemStack(i);
            if (real(w) && matchesName(w, item)) n += w.getAmount();
        }
        ItemStack cur = mouseStack();
        if (real(cur) && matchesName(cur, item)) n += cur.getAmount();
        return n;
    }

    private int cursorHome(Container c, ItemStack cursor) {
        int st = stackSize(itemName(cursor));
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack w = c.getItemStack(i);
            if (real(w) && sameStack(w, cursor) && w.getAmount() + cursor.getAmount() <= st) return i;
        }
        for (int i = invStart(c); i <= invEnd(c); i++) if (!real(c.getItemStack(i))) return i;
        return -1;
    }

    private boolean clearGrid(Container c, int gridN) {
        for (int g = 1; g <= gridN; g++) {
            if (real(c.getItemStack(g))) { submit(new ShiftClick(c.getContainerId(), g, ShiftClickItemAction.LEFT_CLICK)); return true; }
        }
        return false;
    }

    private String gridDump(Container c, int gridN) {
        StringBuilder sb = new StringBuilder();
        for (int g = 1; g <= gridN; g++) {
            ItemStack s = c.getItemStack(g);
            sb.append(g).append('=').append(real(s) ? itemName(s) + "x" + s.getAmount() : "-").append(' ');
        }
        return sb.toString().trim();
    }

    private static final class ResultClick implements InventoryAction {
        private final int cid;
        ResultClick(int cid) { this.cid = cid; }
        @Override public int containerId() { return cid; }
        @Override public org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket packet() {
            var inv = CACHE.getPlayerCache().getInventoryCache();
            Container c = inv.getOpenContainer();
            ItemStack res = c.getItemStack(0);
            ItemStack cur = inv.getMouseStack();
            if (res == Container.EMPTY_STACK) return null;
            ItemStack carried;
            if (cur == Container.EMPTY_STACK) carried = res;
            else if (cur.getId() == res.getId()) carried = new ItemStack(cur.getId(), cur.getAmount() + res.getAmount(), cur.getDataComponents());
            else return null;
            var changed = new it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap<ItemStack>();
            return new org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket(
                cid, c.getStateId(), 0,
                org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerActionType.CLICK_ITEM,
                ClickItemAction.LEFT_CLICK, carried, changed);
        }
    }

    private void afterCraft() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (brewJob != null) {
            if (openContainerId() != 0) closeContainer();
            go(State.BREW);
            return;
        }
        if (!pendingStations.isEmpty()) {
            if (openContainerId() != 0) closeContainer();
            stationJob = pendingStations.remove(0);
            stationReturn = null;
            go(State.STATION);
            return;
        }
        if (!gridQueue.isEmpty()) {
            if (openContainerId() != 0 && !(gridQueue.get(0).table && openContainer() != null && openContainer().getType() == ContainerType.CRAFTING)) closeContainer();
            go(State.GRID);
            return;
        }
        if (job != null && job.phase < 3) {
            if (openContainerId() != 0) closeContainer();
            if (job.phase == 0) { job.phase = 1; if (job.needLoom) { go(State.LOOM); return; } }
            if (job.phase == 1) { job.phase = 2; go(State.DUP); return; }
            if (job.phase == 2) { job.phase = 3; if (job.shield) { go(State.SHIELD); return; } }
        }
        if (recolorAfter) {
            recolorAfter = false;
            if (openContainerId() != 0) closeContainer();
            go(State.SELECT);
            return;
        }
        replans = 0;
        info("AutoCrafter: cycle {} done ({} now has {}).", cycles, target, destHave(target));
        switch (cfg.output) {
            case "chest" -> { if (openContainerId() != 0) closeContainer(); go(State.DEPOSIT); }
            case "shulker" -> { if (openContainerId() != 0) closeContainer(); go(State.SHULKER_PLACE); }
            default -> { if (openContainerId() != 0) closeContainer(); go(State.SELECT); }
        }
    }

    // ---------------------------------------------------------------- deposit (chest)

    private Predicate<ItemStack> depositPred() {
        String o = CONFIG.client.extra.autoCrafter.output;
        String t = target;
        if (o.equals("shulker")) return s -> isFilledShulker(s) && countTargetIn(List.of(s), t, true) > 0;
        return s -> real(s) && isTarget(s, t);
    }

    private void tickDeposit() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(outputPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(outputPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(outputPos); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() != 0) { step = 2; attempts = 0; }
                else if (++attempts >= 6) abort("output chest wouldn't open");
                else { open(outputPos); timer = cfg.settleTicks; }
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                List<ItemStack> l = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) l.add(c.getItemStack(i));
                snapshot.put(outputPos, l);
                Predicate<ItemStack> pred = depositPred();
                // only what this run made goes in: as many of the target as the bot carried at the start stay
                // (its own pickaxe is not output)
                int allow = Integer.MAX_VALUE;
                if (cfg.output.equals("chest")) {
                    int carried = 0;
                    for (int i = invStart(c); i <= invEnd(c); i++) if (pred.test(c.getItemStack(i))) carried += c.getItemStack(i).getAmount();
                    allow = carried - original.getOrDefault(target, 0);
                }
                // all outputs in one burst, as many as the chest's empty slots take (merges come on top)
                int emptyTop = 0;
                for (int i = 0; i < invStart(c); i++) if (!real(c.getItemStack(i))) emptyTop++;
                List<InventoryAction> puts = new ArrayList<>();
                int left = allow;
                for (int i = invStart(c); i <= invEnd(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!pred.test(s) || s.getAmount() > left) continue;
                    if (emptyTop <= 0) break;
                    emptyTop--;
                    left -= s.getAmount();
                    puts.add(new ShiftClick(c.getContainerId(), i, ShiftClickItemAction.LEFT_CLICK));
                }
                if (!puts.isEmpty()) {
                    submit(puts.toArray(new InventoryAction[0]));
                    timer = predictedWait();
                    return;
                }
                for (int i = invStart(c); i <= invEnd(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!pred.test(s) || s.getAmount() > allow) continue;
                    if (!chestTakes(c, s)) { closeContainer(); finish("output chest is full"); return; }
                    shiftClick(c, i);
                    timer = cfg.clickDelayTicks + 1;
                    return;
                }
                closeContainer();
                go(State.SELECT);
                timer = cfg.actionDelayTicks;
            }
        }
    }

    private boolean chestTakes(Container c, ItemStack s) {
        int st = stackSize(itemName(s));
        for (int i = 0; i < invStart(c); i++) {
            ItemStack w = c.getItemStack(i);
            if (!real(w)) return true;
            if (sameStack(w, s) && w.getAmount() < st) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- shulker filling

    private void tickShulkerGet() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (openContainerId() == 0 && findInInv(this::isEmptyShulker) != -1) { go(State.SHULKER_PLACE); return; }
                srcIdx = -1;
                for (int i = 0; i < sources.size(); i++) {
                    for (ItemStack s : snapshot.getOrDefault(sources.get(i), List.of())) if (isEmptyShulker(s)) { srcIdx = i; break; }
                    if (srcIdx != -1) break;
                }
                if (srcIdx == -1) { finish("no empty shulker boxes left"); return; }
                step = 1;
            }
            case 1 -> {
                BlockPos src = sources.get(srcIdx);
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            case 2 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort("shulker source wouldn't open"); return; }
                    open(sources.get(srcIdx)); timer = cfg.settleTicks; return;
                }
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null) return;
                int slot = findContainerSlotUpTo(c, this::isEmptyShulker);
                if (slot == -1) { closeContainer(); snapshotRemoveShulkers(); step = 0; return; }
                if (findEmptyPlayerWindowSlot(c) == -1) { abort("inventory full - no room for an empty shulker"); return; }
                shiftClick(c, slot);
                timer = cfg.settleTicks; step = 3;
            }
            default -> {
                Container c = openContainer();
                if (c == null) return;
                List<ItemStack> l = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) l.add(c.getItemStack(i));
                snapshot.put(sources.get(srcIdx), l);
                closeContainer();
                go(State.SHULKER_PLACE);
                timer = cfg.actionDelayTicks;
            }
        }
    }

    private int findContainerSlotUpTo(Container c, Predicate<ItemStack> pred) {
        for (int i = 0; i < invStart(c); i++) if (pred.test(c.getItemStack(i))) return i;
        return -1;
    }

    private void snapshotRemoveShulkers() {
        if (srcIdx >= 0 && srcIdx < sources.size()) {
            List<ItemStack> l = new ArrayList<>(snapshot.getOrDefault(sources.get(srcIdx), List.of()));
            l.removeIf(this::isEmptyShulker);
            snapshot.put(sources.get(srcIdx), l);
        }
    }

    private void tickShulkerPlace() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
        if (findInInv(s -> real(s) && isTarget(s, target) && !isShulkerBox(s)) == -1) {
            go(outputPos != null && findInInv(depositPred()) != -1 ? State.DEPOSIT : State.SELECT);
            return;
        }
        switch (step) {
            case 0 -> {
                int slot = findInInv(this::isEmptyShulker);
                if (slot == -1) { go(State.SHULKER_GET); return; }
                BlockPos spot = selectSpotBeside(placedShulker);
                if (spot == null) { if (++attempts > 8) abort("no spot to place a shulker"); timer = cfg.actionDelayTicks; return; }
                place(spot, itemDataAt(slot));
                placedShulker = spot;
                timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            default -> {
                if (placed(placedShulker) && World.getBlock(placedShulker.x(), placedShulker.y(), placedShulker.z()).name().endsWith("shulker_box")) {
                    go(State.SHULKER_FILL); return;
                }
                if (++attempts > 10) { step = 0; return; }
                timer = 2;
            }
        }
    }

    private void tickShulkerFill() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (BARITONE.isActive()) BARITONE.stop();
                open(placedShulker); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                Container c = openContainer();
                if (openContainerId() == 0 || c == null || c.getType() != ContainerType.SHULKER_BOX) {
                    if (++attempts >= 6) { abort("placed shulker wouldn't open"); return; }
                    open(placedShulker); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                for (int i = invStart(c); i <= invEnd(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!real(s) || !isTarget(s, target) || isShulkerBox(s)) continue;
                    if (!chestTakes(c, s)) break;
                    shiftClick(c, i);
                    timer = cfg.clickDelayTicks + 1;
                    return;
                }
                closeContainer();
                go(State.SHULKER_BREAK);
                timer = cfg.actionDelayTicks;
            }
        }
    }

    private void tickShulkerBreak() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (step == 0) { setBreakingAllowed(true); step = 1; attempts = 0; }
        if (placed(placedShulker)) {
            if (++attempts > 200) { setBreakingAllowed(false); abort("couldn't break the filled shulker"); return; }
            breakAt(placedShulker, true);
            return;
        }
        if (!BARITONE.isActive()) BARITONE.pickup();
        boolean got = openContainerId() == 0 && findInInv(depositPred()) != -1;
        if (got || ++step > 80) {
            if (BARITONE.isActive()) BARITONE.stop();
            setBreakingAllowed(false);
            placedShulker = null;
            if (!got) { abort("filled shulker wasn't picked up"); return; }
            go(State.SHULKER_PLACE);
        } else timer = cfg.clickDelayTicks + 1;
    }

    // ---------------------------------------------------------------- return leftovers + pick up the table

    private void tickReturn() {
        var cfg = CONFIG.client.extra.autoCrafter;
        switch (step) {
            case 0 -> {
                if (!cfg.useSources || sources.isEmpty() || !hasExcess()) { go(State.TABLE_PICKUP); return; }
                // the chests the ingredients came from first, so leftovers go back where they were
                List<BlockPos> order = new ArrayList<>();
                for (BlockPos b : pulledFrom) if (sources.contains(b)) order.add(b);
                for (BlockPos b : sources) if (!order.contains(b)) order.add(b);
                sources.clear(); sources.addAll(order);
                srcIdx = 0; step = 1; returnPass = 0;
            }
            case 1 -> {
                // first pass: each leftover only into a chest it came from; second pass: anywhere with room
                if (srcIdx >= sources.size() && returnPass == 0 && hasExcess()) { returnPass = 1; srcIdx = 0; }
                if (srcIdx >= sources.size() || !hasExcess()) { if (openContainerId() != 0) closeContainer(); go(State.TABLE_PICKUP); return; }
                BlockPos src = sources.get(srcIdx);
                if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(src); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            default -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 1; return; }
                    open(sources.get(srcIdx)); timer = cfg.settleTicks; return;
                }
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null) return;
                Map<String, Integer> inv = invCounts();
                for (int i = invStart(c); i <= invEnd(c); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!plain(s)) continue;
                    String n = itemName(s);
                    if (n.equals(target) && !cfg.output.equals("inventory")) continue;
                    if (cfg.targets.containsKey(n)) continue;
                    if (!touched.contains(n)) continue;
                    var from = pulledItemFrom.get(n);
                    if (returnPass == 0 && from != null && !from.isEmpty() && !from.contains(sources.get(srcIdx))) continue;
                    int excess = inv.getOrDefault(n, 0) - original.getOrDefault(n, 0);
                    if (excess < s.getAmount()) continue;
                    if (!chestTakes(c, s)) continue;
                    shiftClick(c, i);
                    timer = cfg.clickDelayTicks + 1;
                    return;
                }
                closeContainer();
                srcIdx++; step = 1; timer = cfg.actionDelayTicks;
            }
        }
    }

    private boolean hasExcess() {
        Map<String, Integer> inv = invCounts();
        var cfg = CONFIG.client.extra.autoCrafter;
        for (String n : touched) {
            if (cfg.targets.containsKey(n)) continue;
            if (inv.getOrDefault(n, 0) > original.getOrDefault(n, 0)) return true;
        }
        return false;
    }

    private void tickTablePickup() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (!placedStations.isEmpty() && cfg.pickupTable) {
            BlockPos sp = placedStations.get(0);
            String bn = World.getBlock(sp.x(), sp.y(), sp.z()).name();
            if (step == 0) { setBreakingAllowed(true); step = 1; attempts = 0; }
            boolean isStation = bn.equals("stonecutter") || bn.equals("smithing_table") || bn.equals("cartography_table") || bn.equals("brewing_stand");
            if (isStation && (bn.equals("stonecutter") || bn.equals("brewing_stand")) && findInInv(st -> { String n = itemName(st); return n != null && n.endsWith("_pickaxe"); }) == -1) {
                info("AutoCrafter: leaving the {} at {} (it only drops when mined with a pickaxe).", bn.replace('_', ' '), sp);
                placedStations.remove(0); step = 0;
                return;
            }
            if (isStation) {
                if (++attempts > 300) { placedStations.remove(0); step = 0; return; }
                breakAt(sp, true);
                return;
            }
            if (!BARITONE.isActive()) BARITONE.pickup();
            if (++step > 40) {
                if (BARITONE.isActive()) BARITONE.stop();
                placedStations.remove(0); step = 0; attempts = 0;
            } else timer = cfg.clickDelayTicks + 1;
            return;
        }
        if (loomOurs && cfg.pickupTable && loomPos != null) {
            if (step == 0) { setBreakingAllowed(true); step = 1; attempts = 0; }
            if (isBlock(loomPos, "loom")) {
                if (++attempts > 300) { loomOurs = false; step = 0; return; }
                breakAt(loomPos, true);
                return;
            }
            if (!BARITONE.isActive()) BARITONE.pickup();
            if (findInInv(st -> matchesName(st, "loom")) != -1 || ++step > 60) {
                if (BARITONE.isActive()) BARITONE.stop();
                loomOurs = false; step = 0; attempts = 0;
            } else timer = cfg.clickDelayTicks + 1;
            return;
        }
        if (!tableOurs || !cfg.pickupTable || tablePos == null) { go(State.DONE); return; }
        if (step == 0) { setBreakingAllowed(true); step = 1; attempts = 0; }
        if (isTable(tablePos)) {
            if (++attempts > 300) { setBreakingAllowed(false); tableOurs = false; go(State.DONE); return; }
            breakAt(tablePos, true);
            return;
        }
        if (!BARITONE.isActive()) BARITONE.pickup();
        if (findInInv(s -> matchesName(s, "crafting_table")) != -1 || ++step > 60) {
            if (BARITONE.isActive()) BARITONE.stop();
            setBreakingAllowed(false);
            tableOurs = false;
            go(State.DONE);
        } else timer = cfg.clickDelayTicks + 1;
    }

    // ---------------------------------------------------------------- banners

    private @Nullable BannerDesign design(String key) {
        String name = key.substring(key.indexOf(':') + 1);
        String enc = CONFIG.client.extra.autoCrafter.bannerDesigns.get(name);
        if (enc == null) return null;
        try { return BannerDesign.parse(enc); } catch (Exception ex) { return null; }
    }

    private @Nullable List<BannerDesign.Layer> layersOf(@Nullable ItemStack s) {
        if (!real(s)) return null;
        var comp = s.getDataComponentsOrEmpty().get(DataComponentTypes.BANNER_PATTERNS);
        List<BannerDesign.Layer> out = new ArrayList<>();
        if (comp == null) return out;
        for (var layer : comp) {
            String name;
            var h = layer.getPattern();
            if (h.isId()) name = CACHE.getRegistriesCache().entryKey("minecraft:banner_pattern", h.id());
            else {
                String asset = String.valueOf(h.custom().getAssetId());
                name = asset.contains(":") ? asset.substring(asset.indexOf(':') + 1) : asset;
            }
            int cid = layer.getColorId();
            out.add(new BannerDesign.Layer(cid >= 0 && cid < 16 ? BannerDesign.COLORS.get(cid) : "?", name));
        }
        return out;
    }

    public @Nullable String heldKey(String kind) {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        List<Integer> order = new ArrayList<>();
        order.add(36 + CACHE.getPlayerCache().getHeldItemSlot());
        order.add(45);
        for (int i = 9; i <= 44; i++) order.add(i);
        for (int i : order) {
            ItemStack st = inv.get(i);
            switch (kind) {
                case "map" -> {
                    Integer id = real(st) && matchesName(st, "filled_map") ? st.getDataComponentsOrEmpty().get(DataComponentTypes.MAP_ID) : null;
                    if (id != null) return "map:" + id;
                }
                case "book" -> {
                    String t = matchesName(st, "written_book") ? bookTitle(st) : null;
                    if (t != null) return "book:" + t;
                }
                case "tipped" -> {
                    if (matchesName(st, "lingering_potion") && potionId(st) >= 0) return "tipped:" + potionId(st);
                }
                default -> { }
            }
        }
        return null;
    }

    public @Nullable String copyDesign() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        int held = 36 + CACHE.getPlayerCache().getHeldItemSlot();
        List<Integer> order = new ArrayList<>();
        order.add(held);
        order.add(45);
        for (int i = 9; i <= 44; i++) order.add(i);
        for (int i : order) {
            ItemStack st = inv.get(i);
            String n = itemName(st);
            if (n == null) continue;
            boolean shield = n.equals("shield");
            if (!n.endsWith("_banner") && !shield) continue;
            List<BannerDesign.Layer> l = layersOf(st);
            if (l == null || l.isEmpty()) continue;
            String base;
            if (shield) {
                Integer bc = st.getDataComponentsOrEmpty().get(DataComponentTypes.BASE_COLOR);
                if (bc == null) continue;
                base = BannerDesign.COLORS.get(bc);
            } else base = n.substring(0, n.length() - 7);
            return new BannerDesign(base, List.copyOf(l)).encode();
        }
        return null;
    }

    private boolean matchesDesign(@Nullable ItemStack s, BannerDesign d, boolean shield, int prefix) {
        if (!real(s)) return false;
        if (shield) {
            if (!matchesName(s, "shield")) return false;
            Integer bc = s.getDataComponentsOrEmpty().get(DataComponentTypes.BASE_COLOR);
            if (bc == null || bc < 0 || bc > 15 || !BannerDesign.COLORS.get(bc).equals(d.base())) return false;
        } else if (!matchesName(s, d.bannerItem())) return false;
        if (s.getDataComponentsOrEmpty().get(DataComponentTypes.CUSTOM_NAME) != null) return false;
        List<BannerDesign.Layer> l = layersOf(s);
        return l != null && l.equals(d.layers().subList(0, prefix));
    }

    private boolean plainShield(@Nullable ItemStack s) {
        return plain(s) && matchesName(s, "shield") && s.getDataComponentsOrEmpty().get(DataComponentTypes.BASE_COLOR) == null
            && (s.getDataComponentsOrEmpty().get(DataComponentTypes.BANNER_PATTERNS) == null || s.getDataComponentsOrEmpty().get(DataComponentTypes.BANNER_PATTERNS).isEmpty());
    }

    private int countWindow(Predicate<ItemStack> pred) {
        Container c = window();
        if (c == null) return 0;
        int n = 0;
        for (int i = invStart(c); i <= invEnd(c); i++) { ItemStack w = c.getItemStack(i); if (pred.test(w)) n += w.getAmount(); }
        return n;
    }

    private int findWindow(Container c, Predicate<ItemStack> pred) {
        int best = -1, bestN = -1;
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack w = c.getItemStack(i);
            if (pred.test(w) && w.getAmount() > bestN) { best = i; bestN = w.getAmount(); }
        }
        return best;
    }

    private boolean selectBanner(String key, int n, StringBuilder why) {
        var cfg = CONFIG.client.extra.autoCrafter;
        BannerDesign d = design(key);
        if (d == null) { why.append(key).append(": no saved design (.banner save)"); return false; }
        boolean shield = key.startsWith("shield:");
        int designInv = countWindow(s -> matchesDesign(s, d, false, d.layers().size()));
        boolean blankIsDesign = d.layers().isEmpty();
        int newBanners = shield ? Math.max(0, n - designInv) : n;
        boolean needLoom = !blankIsDesign && newBanners > 0 && designInv == 0;
        List<CraftPlanner.Req> reqs = new ArrayList<>();
        reqs.add(new CraftPlanner.Req(d.bannerItem(), newBanners));
        if (needLoom) {
            d.dyes().forEach((k, v) -> reqs.add(new CraftPlanner.Req(k, v)));
            for (String pi : d.patternItems()) reqs.add(new CraftPlanner.Req(pi, 1));
            if (loomPos == null || !isBlock(loomPos, "loom")) reqs.add(new CraftPlanner.Req("loom", 1));
        }
        if (shield) reqs.add(new CraftPlanner.Req("shield", n));
        Map<String, Integer> avail = new HashMap<>(invCounts());
        avail.merge(d.bannerItem(), -countWindow(s -> matchesName(s, d.bannerItem()) && !plain(s)), Integer::sum);
        sourceCounts().forEach((k, v) -> avail.merge(k, v, Integer::sum));
        CraftPlanner.Plan p = CraftPlanner.chain(reqs, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
        if (p.produced <= 0) { why.append(key).append(": missing ").append(p.missing); return false; }
        gridQueue.clear(); pendingStations.clear(); brewJob = null;
        job = new BannerJob(key, d, shield, n, needLoom);
        job.designTarget = shield ? n : designInv + n;
        job.shieldTarget = countWindow(s -> matchesDesign(s, d, true, d.layers().size())) + (shield ? n : 0);
        target = key; plan = p; stepIdx = 0; remaining = p.steps.isEmpty() ? 0 : p.steps.get(0).crafts();
        useTable = p.needsTable();
        pullNeed.clear();
        Map<String, Integer> invNow = invCounts();
        for (var ce : p.consumed().entrySet()) if (ce.getValue() > invNow.getOrDefault(ce.getKey(), 0)) pullNeed.put(ce.getKey(), ce.getValue());
        touched.addAll(p.consumed().keySet());
        for (CraftPlanner.Step st : p.steps) touched.add(st.recipe().out());
        info("AutoCrafter: {} x{} ({} layers{}) -> {} craft steps, pulling {}.", key, n, d.layers().size(),
            needLoom ? ", loom" : ", copies only", p.steps.size(), pullNeed.isEmpty() ? "nothing" : shortfall());
        srcIdx = 0;
        go(State.GATHER);
        return true;
    }

    private boolean isBlock(@Nullable BlockPos p, String name) {
        return p != null && World.getBlock(p.x(), p.y(), p.z()).name().equals(name);
    }

    private void tickLoom() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (job == null) { go(State.SELECT); return; }
        BannerDesign d = job.d;
        switch (step) {
            case 0 -> {
                if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
                if (isBlock(loomPos, "loom")) { step = 2; return; }
                BlockPos pf = playerFeet();
                loomPos = nearestBlock(Math.min(32, cfg.scanRadius), pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, n -> n.equals("loom"));
                if (loomPos != null) { loomOurs = false; step = 2; return; }
                int slot = findInInv(st -> matchesName(st, "loom"));
                if (slot == -1) { abort("no loom nearby and none carried"); return; }
                BlockPos spot = selectSpotBeside(tablePos);
                if (spot == null) { if (++attempts > 8) abort("no spot to place a loom"); timer = cfg.actionDelayTicks; return; }
                place(spot, itemDataAt(slot));
                loomPos = spot; loomOurs = true;
                timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (isBlock(loomPos, "loom")) { step = 2; return; }
                if (++attempts > 10) { loomPos = null; step = 0; attempts = 0; return; }
                timer = 2;
            }
            case 2 -> {
                if (!arrivedAt(new GoalNear(loomPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(loomPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(loomPos); timer = cfg.settleTicks; step = 3; attempts = 0;
            }
            case 3 -> {
                Container c = openContainer();
                if (openContainerId() != 0 && c != null && c.getType() == ContainerType.LOOM) { step = 4; lastButtonLayer = -1; attempts = 0; return; }
                if (++attempts >= 6) { abort("loom wouldn't open"); return; }
                open(loomPos); timer = cfg.settleTicks;
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0 || c.getType() != ContainerType.LOOM) { step = 2; return; }
                int cid = c.getContainerId();
                ItemStack cursor = mouseStack();
                if (real(cursor)) {
                    int put = cursorHome(c, cursor);
                    if (put == -1) { abort("inventory full at the loom"); return; }
                    submit(new ClickItem(cid, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                int full = d.layers().size();
                boolean done = countWindow(st -> matchesDesign(st, d, false, full)) > 0;
                if (done) {
                    for (int sl = 0; sl <= 3; sl++) if (real(c.getItemStack(sl))) { submit(new ShiftClick(cid, sl, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                    closeContainer();
                    info("AutoCrafter: loom finished the {} master banner.", job.key);
                    go(State.DUP);
                    job.phase = 2;
                    timer = cfg.actionDelayTicks;
                    return;
                }
                if (real(c.getItemStack(3))) { submit(new ShiftClick(cid, 3, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                int k = -1;
                ItemStack s0 = c.getItemStack(0);
                for (int pre = full - 1; pre >= 0 && k < 0; pre--) {
                    final int pp = pre;
                    if (matchesDesign(s0, d, false, pp) || countWindow(st -> matchesDesign(st, d, false, pp)) > 0) k = pre;
                }
                if (k < 0) { abort("no " + d.bannerItem() + " to work on at the loom"); return; }
                final int kk = k;
                if (real(s0) && (!matchesDesign(s0, d, false, kk) || s0.getAmount() > 1)) { submit(new ShiftClick(cid, 0, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                if (!real(s0)) {
                    int src = findWindow(c, st -> matchesDesign(st, d, false, kk));
                    submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, 0, ClickItemAction.RIGHT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    timer = cfg.settleTicks; return;
                }
                BannerDesign.Layer layer = d.layers().get(k);
                String dye = layer.color() + "_dye";
                ItemStack s1 = c.getItemStack(1);
                if (real(s1) && !matchesName(s1, dye)) { submit(new ShiftClick(cid, 1, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                if (!real(s1)) {
                    int src = findWindow(c, st -> plain(st) && matchesName(st, dye));
                    if (src == -1) { abort("out of " + dye + " for layer " + (k + 1)); return; }
                    submit(new ShiftClick(cid, src, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                String pi = BannerDesign.PATTERN_ITEM.get(layer.pattern());
                ItemStack s2 = c.getItemStack(2);
                if (real(s2) && (pi == null || !matchesName(s2, pi))) { submit(new ShiftClick(cid, 2, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                if (pi != null && !real(s2)) {
                    int src = findWindow(c, st -> matchesName(st, pi));
                    if (src == -1) { abort("missing " + pi + " for the " + layer.pattern() + " layer"); return; }
                    submit(new ShiftClick(cid, src, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                if (lastButtonLayer == k && ++attempts > 8) { abort("loom gave no result for layer " + (k + 1) + " (" + layer.pattern() + ")"); return; }
                if (lastButtonLayer != k) attempts = 0;
                lastButtonLayer = k;
                dbg("loom layer {}: {} {} button {}", k + 1, layer.color(), layer.pattern(), pi == null ? BannerDesign.loomButton(layer.pattern()) : 0);
                submit(new com.aquarius.feature.inventory.actions.ContainerButtonClick(cid, pi == null ? BannerDesign.loomButton(layer.pattern()) : 0));
                timer = cfg.settleTicks;
            }
        }
    }

    private void tickDup() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (job == null) { go(State.SELECT); return; }
        if (openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
        if (inventoryBusy()) return;
        Container c = openContainer();
        if (c == null) return;
        BannerDesign d = job.d;
        int full = d.layers().size();
        Predicate<ItemStack> isDesign = st -> matchesDesign(st, d, false, full);
        Predicate<ItemStack> isBlank = st -> plain(st) && matchesName(st, d.bannerItem()) && (layersOf(st) == null || layersOf(st).isEmpty());
        ItemStack cursor = mouseStack();
        if (real(cursor)) {
            int put = cursorHome(c, cursor);
            if (put == -1) { abort("inventory full while copying banners"); return; }
            submit(new ClickItem(0, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
        }
        int have = countWindow(isDesign) + (isDesign.test(c.getItemStack(1)) ? 1 : 0);
        if (full == 0 || have >= job.designTarget) {
            if (clearGrid(c, 4)) { timer = cfg.settleTicks; return; }
            job.phase = 3;
            if (job.shield) { go(State.SHIELD); return; }
            cycles++;
            afterCraft();
            return;
        }
        ItemStack g1 = c.getItemStack(1), g2 = c.getItemStack(2);
        if (real(c.getItemStack(3)) || real(c.getItemStack(4))) { clearGrid(c, 4); timer = cfg.settleTicks; return; }
        if (real(g1) && !isDesign.test(g1)) { submit(new ShiftClick(0, 1, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        if (real(g2) && !isBlank.test(g2)) { submit(new ShiftClick(0, 2, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        if (!real(g1)) {
            int src = findWindow(c, isDesign);
            if (src == -1) { abort("lost the master banner"); return; }
            submit(new ClickItem(0, src, ClickItemAction.LEFT_CLICK), new ClickItem(0, 1, ClickItemAction.RIGHT_CLICK), new ClickItem(0, src, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks; return;
        }
        if (!real(g2)) {
            int src = findWindow(c, isBlank);
            if (src == -1) { abort("out of blank " + d.bannerItem() + "s for copies"); return; }
            submit(new ClickItem(0, src, ClickItemAction.LEFT_CLICK), new ClickItem(0, 2, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks; return;
        }
        if (!real(c.getItemStack(0))) {
            if (++attempts > 10) { abort("banner copy recipe gave no result (grid " + gridDump(c, 4) + ")"); return; }
            timer = cfg.settleTicks; return;
        }
        attempts = 0;
        int need = job.designTarget - have;
        if (g2.getAmount() <= need) submit(new ShiftClick(0, 0, ShiftClickItemAction.LEFT_CLICK));
        else submit(new ResultClick(0));
        timer = cfg.settleTicks;
    }

    private void tickShield() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (job == null) { go(State.SELECT); return; }
        if (openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
        if (inventoryBusy()) return;
        Container c = openContainer();
        if (c == null) return;
        BannerDesign d = job.d;
        int full = d.layers().size();
        Predicate<ItemStack> isDesign = st -> matchesDesign(st, d, false, full);
        ItemStack cursor = mouseStack();
        if (real(cursor)) {
            int put = cursorHome(c, cursor);
            if (put == -1) { abort("inventory full while decorating shields"); return; }
            submit(new ClickItem(0, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
        }
        int done = countWindow(st -> matchesDesign(st, d, true, full));
        if (done >= job.shieldTarget) {
            if (clearGrid(c, 4)) { timer = cfg.settleTicks; return; }
            cycles++;
            afterCraft();
            return;
        }
        ItemStack g1 = c.getItemStack(1), g2 = c.getItemStack(2);
        if (real(c.getItemStack(3)) || real(c.getItemStack(4))) { clearGrid(c, 4); timer = cfg.settleTicks; return; }
        if (real(g1) && !plainShield(g1)) { submit(new ShiftClick(0, 1, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        if (real(g2) && !isDesign.test(g2)) { submit(new ShiftClick(0, 2, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        if (!real(g1)) {
            int src = findWindow(c, this::plainShield);
            if (src == -1) { abort("out of plain shields"); return; }
            submit(new ClickItem(0, src, ClickItemAction.LEFT_CLICK), new ClickItem(0, 1, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks; return;
        }
        if (!real(g2)) {
            int src = findWindow(c, isDesign);
            if (src == -1) { abort("out of " + job.key + " banners for shields"); return; }
            submit(new ClickItem(0, src, ClickItemAction.LEFT_CLICK), new ClickItem(0, 2, ClickItemAction.RIGHT_CLICK), new ClickItem(0, src, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks; return;
        }
        if (!real(c.getItemStack(0))) {
            if (++attempts > 10) { abort("shield decoration gave no result"); return; }
            timer = cfg.settleTicks; return;
        }
        attempts = 0;
        submit(new ResultClick(0));
        timer = cfg.settleTicks;
    }

    // ---------------------------------------------------------------- special recipes

    private static final List<String> SPECIAL_PREFIX = List.of("firework:", "map:", "book:", "dyed:", "pot:", "tipped:", "trim:", "mapzoom:", "maplock:", "potion:", "repair:", "recolor:");

    public static final Map<String, String> TRIM_MATERIAL_ITEM = Map.ofEntries(
        Map.entry("iron", "iron_ingot"), Map.entry("copper", "copper_ingot"), Map.entry("gold", "gold_ingot"),
        Map.entry("lapis", "lapis_lazuli"), Map.entry("emerald", "emerald"), Map.entry("diamond", "diamond"),
        Map.entry("netherite", "netherite_ingot"), Map.entry("redstone", "redstone"), Map.entry("amethyst", "amethyst_shard"),
        Map.entry("quartz", "quartz"), Map.entry("resin", "resin_brick"));
    public static final List<String> TRIM_PATTERNS = List.of("sentry", "dune", "coast", "wild", "ward", "eye", "vex", "tide",
        "snout", "rib", "spire", "wayfinder", "shaper", "silence", "raiser", "host", "flow", "bolt");

    private @Nullable String trimKey(@Nullable ItemStack st, boolean material) {
        if (!real(st)) return null;
        var t = st.getDataComponentsOrEmpty().get(DataComponentTypes.TRIM);
        if (t == null) return null;
        var h = material ? (org.geysermc.mcprotocollib.protocol.data.game.Holder<?>) t.material() : t.pattern();
        if (h.isId()) return CACHE.getRegistriesCache().entryKey(material ? "minecraft:trim_material" : "minecraft:trim_pattern", h.id());
        return null;
    }

    private static boolean isSpecialKey(String k) {
        for (String p : SPECIAL_PREFIX) if (k.startsWith(p)) return true;
        return false;
    }

    private static final java.util.Set<String> HEADS = java.util.Set.of("creeper_head", "skeleton_skull", "wither_skeleton_skull",
        "zombie_head", "player_head", "dragon_head", "piglin_head");

    private Predicate<ItemStack> itemIs(String name) {
        if (name.equals("creeper_head")) return st -> plain(st) && HEADS.contains(itemName(st));
        return st -> plain(st) && matchesName(st, name);
    }

    private Predicate<ItemStack> specialMatch(String key) {
        String v = key.substring(key.indexOf(':') + 1);
        if (key.startsWith("firework:")) {
            String enc = CONFIG.client.extra.autoCrafter.fireworkDesigns.get(v);
            if (enc == null) return st -> false;
            Specials.Firework f = Specials.parseFirework(enc);
            return st -> rocketMatches(st, f);
        }
        if (key.startsWith("map:")) {
            int id = Integer.parseInt(v);
            return st -> matchesName(st, "filled_map") && Integer.valueOf(id).equals(st.getDataComponentsOrEmpty().get(DataComponentTypes.MAP_ID));
        }
        if (key.startsWith("book:")) return st -> matchesName(st, "written_book") && v.equals(bookTitle(st));
        if (key.startsWith("dyed:")) {
            String[] p = v.split(":", 2);
            int rgb = Specials.leatherColor(List.of(p[1].split(",")));
            return st -> {
                if (!matchesName(st, p[0])) return false;
                var dc = st.getDataComponentsOrEmpty().get(DataComponentTypes.DYED_COLOR);
                return dc != null && (dc.getRgb() & 0xFFFFFF) == rgb;
            };
        }
        if (key.startsWith("pot:")) {
            List<String> want = List.of(v.split(","));
            return st -> matchesName(st, "decorated_pot") && want.equals(potFaces(st));
        }
        if (key.startsWith("tipped:")) {
            int pid = Integer.parseInt(v);
            return st -> matchesName(st, "tipped_arrow") && potionId(st) == pid;
        }
        if (key.startsWith("potion:")) {
            String[] p = v.split(":");
            String item = Brewing.itemFor(p[0]);
            int pid = Brewing.id(p[1]);
            return st -> matchesName(st, item) && potionId(st) == pid;
        }
        if (key.startsWith("trim:")) {
            String[] p = v.split(":");
            return st -> matchesName(st, p[0]) && p[1].equals(trimKey(st, false)) && p[2].equals(trimKey(st, true));
        }
        return st -> false;
    }

    private @Nullable String bookTitle(@Nullable ItemStack st) {
        if (!real(st)) return null;
        var w = st.getDataComponentsOrEmpty().get(DataComponentTypes.WRITTEN_BOOK_CONTENT);
        return w == null || w.getTitle() == null ? null : w.getTitle().getRaw();
    }

    private int bookGen(ItemStack st) {
        var w = st.getDataComponentsOrEmpty().get(DataComponentTypes.WRITTEN_BOOK_CONTENT);
        return w == null ? 0 : w.getGeneration();
    }

    private int potionId(@Nullable ItemStack st) {
        if (!real(st)) return -1;
        var pc = st.getDataComponentsOrEmpty().get(DataComponentTypes.POTION_CONTENTS);
        return pc == null ? -1 : pc.getPotionId();
    }

    private List<String> potFaces(ItemStack st) {
        var deco = st.getDataComponentsOrEmpty().get(DataComponentTypes.POT_DECORATIONS);
        List<String> out = new ArrayList<>();
        if (deco == null) { for (int i = 0; i < 4; i++) out.add("brick"); return out; }
        for (Object o : deco) {
            int id = ((Number) o).intValue();
            ItemData d = ItemRegistry.REGISTRY.get(id);
            out.add(d == null ? "?" : d.name());
        }
        while (out.size() < 4) out.add("brick");
        return out;
    }

    private boolean rocketMatches(@Nullable ItemStack st, Specials.Firework f) {
        if (!matchesName(st, "firework_rocket")) return false;
        var fw = st.getDataComponentsOrEmpty().get(DataComponentTypes.FIREWORKS);
        int flight = fw == null ? 1 : fw.getFlightDuration();
        if (flight != f.flight()) return false;
        var ex = fw == null ? List.<org.geysermc.mcprotocollib.protocol.data.game.item.component.Fireworks.FireworkExplosion>of() : fw.getExplosions();
        if (ex.size() != f.stars().size()) return false;
        List<Specials.Star> left = new ArrayList<>(f.stars());
        for (var e : ex) {
            boolean hit = false;
            for (int i = 0; i < left.size(); i++) {
                if (Specials.sameExplosion(e.getShapeId(), e.getColors(), e.getFadeColors(), e.isHasTrail(), e.isHasTwinkle(), left.get(i))) { left.remove(i); hit = true; break; }
            }
            if (!hit) return false;
        }
        return true;
    }

    private boolean starMatches(@Nullable ItemStack st, Specials.Star s) {
        if (!matchesName(st, "firework_star")) return false;
        var e = st.getDataComponentsOrEmpty().get(DataComponentTypes.FIREWORK_EXPLOSION);
        return e != null && Specials.sameExplosion(e.getShapeId(), e.getColors(), e.getFadeColors(), e.isHasTrail(), e.isHasTwinkle(), s);
    }

    private static List<Integer> gridSlots(int n, boolean table) {
        List<Integer> l = new ArrayList<>();
        for (int i = 1; i <= n; i++) l.add(i);
        return l;
    }

    private boolean selectSpecial(String key, int n, StringBuilder why) {
        var cfg = CONFIG.client.extra.autoCrafter;
        String v = key.substring(key.indexOf(':') + 1);
        if (key.startsWith("repair:")) return selectRepair(key, v, why);
        if (key.startsWith("recolor:")) return selectRecolor(key, v, n, why);
        List<CraftPlanner.Req> reqs = new ArrayList<>();
        List<GridJob> jobs = new ArrayList<>();
        stationAdd = null;
        brewAdd = null;
        Predicate<ItemStack> result = specialMatch(key);
        int haveNow = countWindow(result);
        try {
            if (key.startsWith("firework:")) {
                String enc = cfg.fireworkDesigns.get(v);
                if (enc == null) { why.append(key).append(": no saved firework (.firework save)"); return false; }
                Specials.Firework f = Specials.parseFirework(enc);
                int clicks = (n + 2) / 3;
                Map<String, Integer> starCount = new LinkedHashMap<>();
                for (Specials.Star st : f.stars()) starCount.merge(st.encode(), 1, Integer::sum);
                for (var e : starCount.entrySet()) {
                    Specials.Star st = Specials.parseFirework("1|" + e.getKey()).stars().get(0);
                    int need = clicks * e.getValue();
                    int have = countWindow(x -> starMatches(x, st));
                    int make = Math.max(0, need - have);
                    if (make == 0) continue;
                    Specials.Star base = st.base();
                    List<String> items = base.starItems();
                    List<GCell> cells = new ArrayList<>();
                    for (int i = 0; i < items.size(); i++) { cells.add(new GCell(i + 1, itemIs(items.get(i)), false, items.get(i))); reqs.add(new CraftPlanner.Req(items.get(i), make)); }
                    int baseHave = countWindow(x -> starMatches(x, base));
                    jobs.add(new GridJob("star " + base.encode(), items.size() > 4, cells, x -> starMatches(x, base), baseHave + make));
                    if (!st.fade().isEmpty()) {
                        List<GCell> fc = new ArrayList<>();
                        fc.add(new GCell(1, x -> starMatches(x, base), true, "star"));
                        for (int i = 0; i < st.fade().size(); i++) { fc.add(new GCell(i + 2, itemIs(st.fade().get(i) + "_dye"), false, st.fade().get(i) + "_dye")); reqs.add(new CraftPlanner.Req(st.fade().get(i) + "_dye", make)); }
                        jobs.add(new GridJob("fade " + st.encode(), fc.size() > 4, fc, x -> starMatches(x, st), have + make));
                    }
                }
                List<GCell> rc = new ArrayList<>();
                int slot = 1;
                rc.add(new GCell(slot++, itemIs("paper"), false, "paper"));
                reqs.add(new CraftPlanner.Req("paper", clicks));
                for (int i = 0; i < f.flight(); i++) rc.add(new GCell(slot++, itemIs("gunpowder"), false, "gunpowder"));
                reqs.add(new CraftPlanner.Req("gunpowder", clicks * f.flight()));
                for (Specials.Star st : f.stars()) rc.add(new GCell(slot++, x -> starMatches(x, st), true, "star"));
                jobs.add(new GridJob("rocket " + v, rc.size() > 4, rc, result, haveNow + clicks * 3));
            } else if (key.startsWith("map:")) {
                int id = Integer.parseInt(v);
                Predicate<ItemStack> master = x -> matchesName(x, "filled_map") && Integer.valueOf(id).equals(x.getDataComponentsOrEmpty().get(DataComponentTypes.MAP_ID));
                if (haveNow == 0) { why.append(key).append(": carry one copy of map #").append(id); return false; }
                List<GCell> cells = new ArrayList<>();
                cells.add(new GCell(1, master, true, "map #" + id));
                for (int i = 2; i <= 4; i++) cells.add(new GCell(i, itemIs("map"), false, "map"));
                reqs.add(new CraftPlanner.Req("map", n));
                jobs.add(new GridJob("copy map #" + id, false, cells, result, haveNow + n));
            } else if (key.startsWith("book:")) {
                Predicate<ItemStack> orig = x -> matchesName(x, "written_book") && v.equals(bookTitle(x)) && bookGen(x) < 2;
                if (countWindow(orig) == 0) { why.append(key).append(": carry the original (or a first copy) of \"").append(v).append('"'); return false; }
                List<GCell> cells = new ArrayList<>();
                cells.add(new GCell(1, orig, true, "book"));
                for (int i = 2; i <= 4; i++) cells.add(new GCell(i, itemIs("writable_book"), true, "book and quill"));
                reqs.add(new CraftPlanner.Req("writable_book", n));
                jobs.add(new GridJob("copy book " + v, false, cells, result, haveNow + n));
            } else if (key.startsWith("dyed:")) {
                String[] p = v.split(":", 2);
                List<String> dyes = List.of(p[1].split(","));
                Predicate<ItemStack> bare = x -> plain(x) && matchesName(x, p[0]) && x.getDataComponentsOrEmpty().get(DataComponentTypes.DYED_COLOR) == null;
                List<GCell> cells = new ArrayList<>();
                cells.add(new GCell(1, bare, true, p[0]));
                reqs.add(new CraftPlanner.Req(p[0], n));
                for (int i = 0; i < dyes.size(); i++) { cells.add(new GCell(i + 2, itemIs(dyes.get(i) + "_dye"), false, dyes.get(i) + "_dye")); reqs.add(new CraftPlanner.Req(dyes.get(i) + "_dye", n)); }
                jobs.add(new GridJob("dye " + p[0], cells.size() > 4, cells, result, haveNow + n));
            } else if (key.startsWith("pot:")) {
                List<String> faces = List.of(v.split(","));
                int[] slots = {2, 4, 6, 8};
                List<GCell> cells = new ArrayList<>();
                for (int i = 0; i < 4; i++) { cells.add(new GCell(slots[i], itemIs(faces.get(i)), false, faces.get(i))); reqs.add(new CraftPlanner.Req(faces.get(i), n)); }
                jobs.add(new GridJob("pot", true, cells, result, haveNow + n));
            } else if (key.startsWith("trim:")) {
                String[] p = v.split(":");
                String tmpl = p[1] + "_armor_trim_smithing_template";
                String mat = TRIM_MATERIAL_ITEM.get(p[2]);
                reqs.add(new CraftPlanner.Req(tmpl, n));
                reqs.add(new CraftPlanner.Req(mat, n));
                reqs.add(new CraftPlanner.Req(p[0], n));
                List<GCell> in = List.of(new GCell(0, itemIs(tmpl), true, tmpl), new GCell(1, gearIs(p[0]), true, p[0]), new GCell(2, itemIs(mat), true, mat));
                stationAdd = new StationJob("smithing_table", "smithing_table", ContainerType.SMITHING, in, 3, result, haveNow + n, 1, key, false);
            } else if (key.startsWith("mapzoom:") || key.startsWith("maplock:")) {
                int id = Integer.parseInt(v);
                Predicate<ItemStack> master = x -> matchesName(x, "filled_map") && Integer.valueOf(id).equals(x.getDataComponentsOrEmpty().get(DataComponentTypes.MAP_ID));
                if (countWindow(master) == 0) { why.append(key).append(": carry map #").append(id); return false; }
                String add = key.startsWith("mapzoom:") ? "paper" : "glass_pane";
                reqs.add(new CraftPlanner.Req(add, 1));
                List<GCell> in = List.of(new GCell(0, master, true, "map #" + id), new GCell(1, itemIs(add), true, add));
                stationAdd = new StationJob("cartography_table", "cartography_table", ContainerType.CARTOGRAPHY, in, 2, x -> false, 1, 1, key, true);
            } else if (key.startsWith("potion:")) {
                String[] p = v.split(":");
                String form = p[0], pot = p[1];
                int k = Math.min(n, Math.max(0, emptyMainSlots() - cfg.reserveSlots - 6));
                if (k <= 0) { why.append(key).append(": not enough inventory room"); return false; }
                int waterHave = countWindow(this::isWaterBottle);
                Map<String, Integer> avail0 = new HashMap<>(invCounts());
                sourceCounts().forEach((kk, val) -> avail0.merge(kk, val, Integer::sum));
                List<String> chosen = null;
                String lastMissing = "no brewing recipe";
                for (List<String> path : Brewing.paths(pot)) {
                    CraftPlanner.Plan tp = CraftPlanner.chain(brewReqs(path, form, k, waterHave), avail0, cfg.keep, cfg.fireworkFlight, cfg.recursive);
                    if (tp.produced > 0) { chosen = path; break; }
                    lastMissing = tp.missing;
                }
                if (chosen == null) { why.append(key).append(": missing ").append(lastMissing); return false; }
                if (k > waterHave && findWater() == null) { why.append(key).append(": no water source in range to fill bottles (or carry water bottles)"); return false; }
                reqs.addAll(brewReqs(chosen, form, k, waterHave));
                if (!isBlock(nearestStation("brewing_stand"), "brewing_stand") && countWindow(itemIs("brewing_stand")) == 0)
                    reqs.add(new CraftPlanner.Req("brewing_stand", 1));
                brewAdd = new BrewJob(key, form, pot, Brewing.stages(chosen, form), Brewing.ingredients(chosen, form), haveNow + k);
                dbg("brew {} x{} via {}", key, k, Brewing.ingredients(chosen, form));
            } else if (key.startsWith("tipped:")) {
                int pid = Integer.parseInt(v);
                Predicate<ItemStack> potion = x -> matchesName(x, "lingering_potion") && potionId(x) == pid;
                int clicks = (n + 7) / 8;
                if (countWindow(potion) + sourceMatching(potion) < clicks) { why.append(key).append(": need ").append(clicks).append(" matching lingering potions"); return false; }
                List<GCell> cells = new ArrayList<>();
                for (int i = 1; i <= 9; i++) cells.add(i == 5 ? new GCell(5, potion, true, "lingering potion") : new GCell(i, itemIs("arrow"), false, "arrow"));
                reqs.add(new CraftPlanner.Req("arrow", clicks * 8));
                jobs.add(new GridJob("tip arrows", true, cells, result, haveNow + clicks * 8));
            }
        } catch (Exception ex) {
            why.append(key).append(": ").append(ex.getMessage());
            return false;
        }
        Map<String, Integer> avail = new HashMap<>(invCounts());
        sourceCounts().forEach((k, val) -> avail.merge(k, val, Integer::sum));
        CraftPlanner.Plan p = CraftPlanner.chain(reqs, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
        if (p.produced <= 0) { why.append(key).append(": missing ").append(p.missing); return false; }
        if (stationAdd != null && !isBlock(nearestStation(stationAdd.block()), stationAdd.block()) && countWindow(itemIs(stationAdd.item())) == 0)
            reqs.add(new CraftPlanner.Req(stationAdd.item(), 1));
        p = CraftPlanner.chain(reqs, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
        if (p.produced <= 0) { why.append(key).append(": missing ").append(p.missing); return false; }
        job = null;
        gridQueue.clear(); pendingStations.clear(); brewJob = null;
        gridQueue.addAll(jobs);
        if (stationAdd != null) pendingStations.add(stationAdd);
        brewJob = brewAdd;
        target = key; plan = p; stepIdx = 0; remaining = p.steps.isEmpty() ? 0 : p.steps.get(0).crafts();
        useTable = p.needsTable();
        pullNeed.clear();
        Map<String, Integer> invNow = invCounts();
        for (var ce : p.consumed().entrySet()) if (ce.getValue() > invNow.getOrDefault(ce.getKey(), 0)) pullNeed.put(ce.getKey(), ce.getValue());
        touched.addAll(p.consumed().keySet());
        for (CraftPlanner.Step st : p.steps) touched.add(st.recipe().out());
        info("AutoCrafter: {} x{} -> {} craft steps + {} special step(s), pulling {}.", key, n, p.steps.size(), jobs.size(),
            pullNeed.isEmpty() ? "nothing" : shortfall());
        srcIdx = 0;
        go(State.GATHER);
        return true;
    }

    private @Nullable StationJob stationAdd;
    private @Nullable BrewJob brewAdd;

    private @Nullable BlockPos nearestStation(String block) {
        BlockPos known = stationPos.get(block);
        if (isBlock(known, block)) return known;
        var cfg = CONFIG.client.extra.autoCrafter;
        BlockPos pf = playerFeet();
        BlockPos f = nearestBlock(Math.min(32, cfg.scanRadius), pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, n -> n.equals(block));
        if (f != null) stationPos.put(block, f);
        return f;
    }

    private CraftPlanner.Plan withStations(CraftPlanner.Plan p, String item, Map<String, Integer> avail) {
        var cfg = CONFIG.client.extra.autoCrafter;
        List<CraftPlanner.Req> extra = new ArrayList<>();
        for (String st : p.stations()) {
            String block = st.equals("smithing") ? "smithing_table" : st;
            if (nearestStation(block) == null && countWindow(itemIs(block)) == 0) extra.add(new CraftPlanner.Req(block, 1));
        }
        if (extra.isEmpty()) return p;
        extra.add(new CraftPlanner.Req(item, p.produced));
        CraftPlanner.Plan q = CraftPlanner.chain(extra, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
        return q.produced > 0 ? q : p;
    }

    private int sourceMatching(Predicate<ItemStack> pred) {
        int n = 0;
        for (BlockPos b : sources) for (ItemStack st : snapshot.getOrDefault(b, List.of())) if (pred.test(st)) n += st.getAmount();
        return n;
    }

    private void tickGrid() {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (gridQueue.isEmpty()) { cycles++; afterCraft(); return; }
        GridJob g = gridQueue.get(0);
        if (inventoryBusy()) return;
        Container c = openContainer();
        if (c == null) return;
        if (g.table && (openContainerId() == 0 || c.getType() != ContainerType.CRAFTING)) { afterTable = State.GRID; go(State.TABLE); return; }
        if (!g.table && openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
        int cid = c.getContainerId();
        int gridN = g.table ? 9 : 4;
        ItemStack cursor = mouseStack();
        if (real(cursor)) {
            int put = cursorHome(c, cursor);
            if (put == -1) { abort("inventory full during " + g.label); return; }
            submit(new ClickItem(cid, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
        }
        int gridHits = 0;
        for (int sl = 1; sl <= gridN; sl++) { ItemStack gs = c.getItemStack(sl); if (g.result.test(gs)) gridHits += gs.getAmount(); }
        if (countWindow(g.result) + gridHits >= g.target) {
            if (clearGrid(c, gridN)) { timer = cfg.settleTicks; return; }
            info("AutoCrafter: {} done.", g.label);
            gridQueue.remove(0);
            attempts = 0;
            return;
        }
        int inGrid = 0;
        for (int sl = 1; sl <= gridN; sl++) { ItemStack gs = c.getItemStack(sl); if (g.result.test(gs)) inGrid += gs.getAmount(); }
        int left = g.target - countWindow(g.result) - inGrid;
        List<GCell> active = new ArrayList<>();
        int extras = 0;
        for (GCell gc : g.cells) {
            boolean extra = gc.desc().equals("map") || gc.desc().equals("book and quill");
            if (extra && extras++ >= left) continue;
            active.add(gc);
        }
        Map<Integer, GCell> bySlot = new HashMap<>();
        for (GCell gc : active) bySlot.put(gc.slot(), gc);
        for (int sl = 1; sl <= gridN; sl++) {
            ItemStack gs = c.getItemStack(sl);
            GCell gc = bySlot.get(sl);
            if (real(gs) && (gc == null || !gc.match().test(gs))) { submit(new ShiftClick(cid, sl, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        }
        for (GCell gc : active) {
            if (real(c.getItemStack(gc.slot()))) continue;
            int src = findWindow(c, gc.match());
            if (src == -1) { abort("missing " + gc.desc() + " for " + g.label); return; }
            boolean shared = g.cells.stream().filter(o -> o.desc().equals(gc.desc())).count() > 1;
            if (gc.one() || shared) submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, gc.slot(), ClickItemAction.RIGHT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
            else submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, gc.slot(), ClickItemAction.LEFT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks;
            return;
        }
        if (!real(c.getItemStack(0))) {
            if (++attempts > 10) { abort("no result for " + g.label + " (grid " + gridDump(c, gridN) + ")"); return; }
            timer = cfg.settleTicks; return;
        }
        attempts = 0;
        dbg("{}: craft ({} of {})", g.label, countWindow(g.result), g.target);
        submit(new ResultClick(cid));
        timer = cfg.settleTicks;
    }

    // ---------------------------------------------------------------- stations: stonecutter, smithing table, cartography table

    private int stonecutterButton(String input, String out) {
        ItemData in = ItemRegistry.REGISTRY.get(input);
        ItemData o = ItemRegistry.REGISTRY.get(out);
        if (in == null || o == null) return -1;
        int idx = 0;
        List<org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundUpdateRecipesPacket.SelectableRecipe> list;
        synchronized (CACHE.getRecipeCache()) { list = new ArrayList<>(CACHE.getRecipeCache().getStoneCutterRecipes()); }
        for (var sr : list) {
            int[] h = sr.input().getValues().getHolders();
            boolean match = false;
            if (h != null) for (int x : h) if (x == in.id()) { match = true; break; }
            if (!match) continue;
            int rid = -1;
            if (sr.recipe() instanceof org.geysermc.mcprotocollib.protocol.data.game.recipe.display.slot.ItemStackSlotDisplay isd && isd.itemStack() != null) rid = isd.itemStack().getId();
            else if (sr.recipe() instanceof org.geysermc.mcprotocollib.protocol.data.game.recipe.display.slot.ItemSlotDisplay id) rid = id.item();
            if (rid == o.id()) return idx;
            idx++;
        }
        return -1;
    }

    private void tickStation() {
        var cfg = CONFIG.client.extra.autoCrafter;
        StationJob j = stationJob;
        if (j == null) { if (stationReturn == null) afterCraft(); else go(stationReturn); return; }
        BlockPos pos = stationPos.get(j.block());
        switch (step) {
            case 0 -> {
                if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
                if (isBlock(pos, j.block())) { step = 2; return; }
                BlockPos pf = playerFeet();
                BlockPos found = nearestBlock(Math.min(32, cfg.scanRadius), pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, n -> n.equals(j.block()));
                if (found != null) { stationPos.put(j.block(), found); step = 2; return; }
                int slot = findInInv(st -> matchesName(st, j.item()));
                if (slot == -1) { abort("no " + j.block() + " nearby and none carried"); return; }
                BlockPos spot = selectSpotBeside(tablePos);
                if (spot == null) { if (++attempts > 8) abort("no spot to place a " + j.block()); timer = cfg.actionDelayTicks; return; }
                place(spot, itemDataAt(slot));
                stationPos.put(j.block(), spot);
                if (!placedStations.contains(spot)) placedStations.add(spot);
                timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (isBlock(pos, j.block())) { step = 2; return; }
                if (++attempts > 10) { stationPos.remove(j.block()); step = 0; attempts = 0; return; }
                timer = 2;
            }
            case 2 -> {
                if (!arrivedAt(new GoalNear(pos, REACH_RANGE_SQ))) { pathGoal = pathToNear(pos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(pos); timer = cfg.settleTicks; step = 3; attempts = 0;
            }
            case 3 -> {
                Container c = openContainer();
                if (openContainerId() != 0 && c != null && c.getType() == j.type()) { step = 4; attempts = 0; lastStationButton = -1; return; }
                if (++attempts >= 6) { abort(j.block() + " wouldn't open"); return; }
                open(pos); timer = cfg.settleTicks;
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0 || c.getType() != j.type()) { step = 2; return; }
                int cid = c.getContainerId();
                ItemStack cursor = mouseStack();
                if (real(cursor)) {
                    int put = cursorHome(c, cursor);
                    if (put == -1) { abort("inventory full at the " + j.block()); return; }
                    submit(new ClickItem(cid, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                int have = countWindow(j.result());
                boolean done = j.oneShot() ? resultClicks > 0 : have >= j.target();
                if (done) {
                    for (GCell gc : j.inputs()) if (real(c.getItemStack(gc.slot()))) { submit(new ShiftClick(cid, gc.slot(), ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                    closeContainer();
                    info("AutoCrafter: {} done at the {}.", j.out(), j.block());
                    stationJob = null;
                    resultClicks = 0;
                    if (j.oneShot()) {
                        CONFIG.client.extra.autoCrafter.targets.remove(target);
                        info("AutoCrafter: one-shot {} finished - target removed.", target);
                    }
                    if (stationReturn == State.CRAFT) remaining = 0;
                    if (stationReturn == null) { cycles++; afterCraft(); return; }
                    go(stationReturn);
                    timer = cfg.actionDelayTicks;
                    return;
                }
                for (GCell gc : j.inputs()) {
                    ItemStack gs = c.getItemStack(gc.slot());
                    if (real(gs) && !gc.match().test(gs)) { submit(new ShiftClick(cid, gc.slot(), ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                    if (real(gs)) continue;
                    int src = findWindow(c, gc.match());
                    if (src == -1) { abort("missing " + gc.desc() + " at the " + j.block()); return; }
                    if (gc.one()) submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, gc.slot(), ClickItemAction.RIGHT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    else submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, gc.slot(), ClickItemAction.LEFT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
                    lastStationButton = -1;
                    timer = cfg.settleTicks;
                    return;
                }
                ItemStack res = c.getItemStack(j.resultSlot());
                if (!real(res)) {
                    if (j.type() == ContainerType.STONECUTTER && lastStationButton < 0) {
                        int b = stonecutterButton(j.inputs().get(0).desc(), j.out());
                        if (b < 0) { abort("the stonecutter has no " + j.inputs().get(0).desc() + " -> " + j.out() + " recipe"); return; }
                        lastStationButton = b;
                        dbg("stonecutter {} -> {} button {}", j.inputs().get(0).desc(), j.out(), b);
                        submit(new com.aquarius.feature.inventory.actions.ContainerButtonClick(cid, b));
                        timer = cfg.settleTicks; return;
                    }
                    if (++attempts > 10) { abort("no result at the " + j.block() + " for " + j.out()); return; }
                    timer = cfg.settleTicks; return;
                }
                attempts = 0;
                if (j.oneShot()) { submit(new ShiftClick(cid, j.resultSlot(), ShiftClickItemAction.LEFT_CLICK)); resultClicks = 1; timer = cfg.settleTicks; return; }
                int clicksLeft = (j.target() - have + j.perClick() - 1) / j.perClick();
                ItemStack in0 = c.getItemStack(j.inputs().get(0).slot());
                if (j.type() == ContainerType.STONECUTTER && real(in0) && in0.getAmount() <= clicksLeft) submit(new ShiftClick(cid, j.resultSlot(), ShiftClickItemAction.LEFT_CLICK));
                else submit(new StationResultClick(cid, j.resultSlot()));
                timer = cfg.settleTicks;
            }
        }
    }

    private static final class StationResultClick implements InventoryAction {
        private final int cid, slot;
        StationResultClick(int cid, int slot) { this.cid = cid; this.slot = slot; }
        @Override public int containerId() { return cid; }
        @Override public org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket packet() {
            var inv = CACHE.getPlayerCache().getInventoryCache();
            Container c = inv.getOpenContainer();
            ItemStack res = c.getItemStack(slot);
            ItemStack cur = inv.getMouseStack();
            if (res == Container.EMPTY_STACK) return null;
            ItemStack carried;
            if (cur == Container.EMPTY_STACK) carried = res;
            else if (cur.getId() == res.getId()) carried = new ItemStack(cur.getId(), cur.getAmount() + res.getAmount(), cur.getDataComponents());
            else return null;
            return new org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket(
                cid, c.getStateId(), slot,
                org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerActionType.CLICK_ITEM,
                ClickItemAction.LEFT_CLICK, carried, new it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap<>());
        }
    }

    // ---------------------------------------------------------------- repair-combining (2x2 grid, unenchanted gear only)

    private @Nullable String repairKind;
    private final List<String> repairDrop = new ArrayList<>();
    private int repairPhase, repairMerged;
    private final Map<BlockPos, Integer> repairPulled = new LinkedHashMap<>();
    private final Map<String, Integer> repairOrig = new HashMap<>();

    private static int maxDamage(@Nullable ItemData d) {
        if (d == null) return 0;
        Integer m = d.components().get(DataComponentTypes.MAX_DAMAGE);
        return m == null ? 0 : m;
    }

    private boolean cleanGear(@Nullable ItemStack st) {
        if (!real(st)) return false;
        ItemData d = ItemRegistry.REGISTRY.get(st.getId());
        if (maxDamage(d) <= 0) return false;
        var c = st.getDataComponentsOrEmpty();
        var e = c.get(DataComponentTypes.ENCHANTMENTS);
        if (e != null && !e.getEnchantments().isEmpty()) return false;
        return c.get(DataComponentTypes.CUSTOM_NAME) == null && c.get(DataComponentTypes.TRIM) == null
            && c.get(DataComponentTypes.DYED_COLOR) == null && c.get(DataComponentTypes.UNBREAKABLE) == null
            && (c.get(DataComponentTypes.BANNER_PATTERNS) == null || c.get(DataComponentTypes.BANNER_PATTERNS).isEmpty());
    }

    private int damageOf(ItemStack st) {
        Integer dmg = st.getDataComponentsOrEmpty().get(DataComponentTypes.DAMAGE);
        return dmg == null ? 0 : dmg;
    }

    private boolean repairable(@Nullable ItemStack st, String kind) {
        return cleanGear(st) && damageOf(st) > 0 && (kind.equals("all") || kind.equals(itemName(st)));
    }

    private int remaining(ItemStack st) { return maxDamage(ItemRegistry.REGISTRY.get(st.getId())) - damageOf(st); }

    private @Nullable int[] bestPair(List<ItemStack> stacks, int base, String kind) {
        Map<String, List<Integer>> by = new HashMap<>();
        for (int i = 0; i < stacks.size(); i++) if (repairable(stacks.get(i), kind)) by.computeIfAbsent(itemName(stacks.get(i)), k -> new ArrayList<>()).add(i);
        for (List<Integer> l : by.values()) {
            if (l.size() < 2) continue;
            l.sort((a, b) -> Integer.compare(remaining(stacks.get(a)), remaining(stacks.get(b))));
            ItemStack a = stacks.get(l.get(0)), b = stacks.get(l.get(1));
            int max = maxDamage(ItemRegistry.REGISTRY.get(a.getId()));
            if (remaining(a) + remaining(b) <= max) return new int[]{base + l.get(0), base + l.get(1)};
        }
        return null;
    }

    private int repairPairs(List<ItemStack> all, String kind) {
        Map<String, List<Integer>> rem = new HashMap<>();
        for (ItemStack st : all) if (repairable(st, kind)) rem.computeIfAbsent(itemName(st), k -> new ArrayList<>()).add(remaining(st));
        int n = 0;
        for (var e : rem.entrySet()) {
            int max = maxDamage(ItemRegistry.REGISTRY.get(e.getKey()));
            List<Integer> l = new ArrayList<>(e.getValue());
            while (l.size() >= 2) {
                l.sort(Integer::compare);
                if (l.get(0) + l.get(1) > max) break;
                int m = Math.min(max, l.get(0) + l.get(1) + max * 5 / 100);
                l.remove(0); l.remove(0); l.add(m);
                n++;
            }
        }
        return n;
    }

    private boolean selectRepair(String key, String kind, StringBuilder why) {
        List<ItemStack> all = new ArrayList<>(invStacks());
        if (CONFIG.client.extra.autoCrafter.useSources) for (BlockPos b : sources) all.addAll(snapshot.getOrDefault(b, List.of()));
        int pairs = repairPairs(all, kind);
        if (pairs == 0) {
            repairDrop.add(key);
            info("AutoCrafter: {} - nothing worth combining (needs two unenchanted damaged copies whose durability fits in one). Target removed.", key);
            why.append(key).append(": nothing to combine");
            return false;
        }
        target = key; repairKind = kind; repairPhase = 0; repairMerged = 0;
        repairPulled.clear(); repairOrig.clear();
        job = null; gridQueue.clear(); pendingStations.clear(); brewJob = null; plan = null;
        for (ItemStack st : invStacks()) if (cleanGear(st)) repairOrig.merge(itemName(st), 1, Integer::sum);
        info("AutoCrafter: {} - {} combine(s) planned.", key, pairs);
        srcIdx = 0;
        go(State.REPAIR);
        return true;
    }

    private void tickRepair() {
        var cfg = CONFIG.client.extra.autoCrafter;
        String kind = repairKind == null ? "all" : repairKind;
        switch (repairPhase) {
            case 0 -> {
                if (!cfg.useSources) { repairPhase = 1; return; }
                while (srcIdx < sources.size()) {
                    List<ItemStack> l = snapshot.getOrDefault(sources.get(srcIdx), List.of());
                    if (l.stream().anyMatch(st -> repairable(st, kind))) break;
                    srcIdx++;
                }
                if (srcIdx >= sources.size() || emptyMainSlots() <= cfg.reserveSlots) {
                    if (openContainerId() != 0) closeContainer();
                    repairPhase = 1; step = 0; timer = cfg.settleTicks; return;
                }
                BlockPos src = sources.get(srcIdx);
                if (step == 0) {
                    if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(src); timer = cfg.settleTicks; step = 1; attempts = 0; return;
                }
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 0; return; }
                    open(src); timer = cfg.settleTicks; return;
                }
                if (inventoryBusy()) return;
                Container c = openContainer();
                List<ItemStack> live = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) live.add(c.getItemStack(i));
                snapshot.put(src, live);
                for (int i = 0; i < invStart(c); i++) {
                    if (!repairable(c.getItemStack(i), kind)) continue;
                    if (emptyMainSlots() <= cfg.reserveSlots) break;
                    shiftClick(c, i);
                    repairPulled.merge(src, 1, Integer::sum);
                    timer = cfg.clickDelayTicks + 1;
                    return;
                }
                closeContainer();
                srcIdx++; step = 0; timer = cfg.actionDelayTicks;
            }
            case 1 -> {
                if (openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null) return;
                ItemStack cursor = mouseStack();
                if (real(cursor)) {
                    int put = cursorHome(c, cursor);
                    if (put == -1) { abort("inventory full while repairing"); return; }
                    submit(new ClickItem(0, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                ItemStack res = c.getItemStack(0);
                boolean g1 = real(c.getItemStack(1)), g2 = real(c.getItemStack(2));
                if (g1 && g2 && real(res)) {
                    dbg("repair {} {}+{} -> {} left", itemName(res), remaining(c.getItemStack(1)), remaining(c.getItemStack(2)), remaining(res));
                    submit(new ShiftClick(0, 0, ShiftClickItemAction.LEFT_CLICK));
                    repairMerged++; crafted++;
                    timer = cfg.settleTicks; attempts = 0; return;
                }
                for (int sl = 1; sl <= 4; sl++) {
                    if ((sl == 1 || sl == 2) && real(c.getItemStack(sl)) && repairable(c.getItemStack(sl), kind) && attempts < 6) continue;
                    if (real(c.getItemStack(sl))) { submit(new ShiftClick(0, sl, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                }
                if (g1 && g2) { if (++attempts > 6) abort("the grid gave no repair result"); timer = cfg.settleTicks; return; }
                if (g1 || g2) {
                    attempts++;
                    ItemStack in = c.getItemStack(g1 ? 1 : 2);
                    int partner = -1, best = Integer.MAX_VALUE;
                    int max = maxDamage(ItemRegistry.REGISTRY.get(in.getId()));
                    for (int i = 9; i <= 44; i++) {
                        ItemStack st = c.getItemStack(i);
                        if (!repairable(st, kind) || st.getId() != in.getId()) continue;
                        if (remaining(st) + remaining(in) <= max && remaining(st) < best) { best = remaining(st); partner = i; }
                    }
                    if (partner == -1) { submit(new ShiftClick(0, g1 ? 1 : 2, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
                    submit(new ClickItem(0, partner, ClickItemAction.LEFT_CLICK), new ClickItem(0, g1 ? 2 : 1, ClickItemAction.LEFT_CLICK));
                    timer = cfg.settleTicks; return;
                }
                List<ItemStack> inv = new ArrayList<>();
                for (int i = 9; i <= 44; i++) inv.add(c.getItemStack(i));
                int[] pr = bestPair(inv, 9, kind);
                if (pr == null) { repairPhase = 2; srcIdx = 0; step = 0; return; }
                attempts = 0;
                submit(new ClickItem(0, pr[0], ClickItemAction.LEFT_CLICK), new ClickItem(0, 1, ClickItemAction.LEFT_CLICK),
                    new ClickItem(0, pr[1], ClickItemAction.LEFT_CLICK), new ClickItem(0, 2, ClickItemAction.LEFT_CLICK));
                timer = cfg.settleTicks;
            }
            default -> {
                List<BlockPos> back = new ArrayList<>(repairPulled.keySet());
                if (srcIdx >= back.size() || repairExcess(kind) <= 0) {
                    if (openContainerId() != 0) closeContainer();
                    cfg.targets.remove(target);
                    info("AutoCrafter: {} done - {} combine(s); target removed.", target, repairMerged);
                    cycles++;
                    repairKind = null;
                    go(State.SELECT);
                    timer = cfg.actionDelayTicks;
                    return;
                }
                BlockPos dst = back.get(srcIdx);
                if (step == 0) {
                    if (!arrivedAt(new GoalNear(dst, REACH_RANGE_SQ))) { pathGoal = pathToNear(dst); timer = cfg.actionDelayTicks; return; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(dst); timer = cfg.settleTicks; step = 1; attempts = 0; return;
                }
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 0; return; }
                    open(dst); timer = cfg.settleTicks; return;
                }
                if (inventoryBusy()) return;
                Container c = openContainer();
                for (int i = invStart(c); i <= invEnd(c); i++) {
                    ItemStack st = c.getItemStack(i);
                    if (!cleanGear(st) || !(kind.equals("all") || kind.equals(itemName(st)))) continue;
                    String nm = itemName(st);
                    long now = invStacks().stream().filter(x -> cleanGear(x) && nm.equals(itemName(x))).count();
                    if (now <= repairOrig.getOrDefault(nm, 0)) continue;
                    if (!chestTakes(c, st)) break;
                    shiftClick(c, i);
                    timer = cfg.clickDelayTicks + 1;
                    return;
                }
                closeContainer();
                srcIdx++; step = 0; timer = cfg.actionDelayTicks;
            }
        }
    }

    private int repairExcess(String kind) {
        Map<String, Integer> now = new HashMap<>();
        for (ItemStack st : invStacks()) if (cleanGear(st) && (kind.equals("all") || kind.equals(itemName(st)))) now.merge(itemName(st), 1, Integer::sum);
        int ex = 0;
        for (var e : now.entrySet()) ex += Math.max(0, e.getValue() - repairOrig.getOrDefault(e.getKey(), 0));
        return ex;
    }

    // ---------------------------------------------------------------- shulker recolouring (2x2 grid; contents and name are kept)

    private @Nullable String recolorColor;
    private int recolorPhase, recolorLeft, recolorDone, recolorBefore, recolorDyeOrig, recolorDyeCrafts;
    private boolean recolorAfter;
    private @Nullable BlockPos recolorCur;
    private boolean recolorLeftover;
    private @Nullable BlockPos recolorDyeSrc;
    private final Map<BlockPos, Integer> recolorPulled = new LinkedHashMap<>();
    private final List<ItemStack> recolorOwn = new ArrayList<>();

    private boolean otherShulker(@Nullable ItemStack st, String color) { return real(st) && isShulkerBox(st) && !matchesName(st, color + "_shulker_box"); }

    private boolean recolored(@Nullable ItemStack st, String color) { return real(st) && matchesName(st, color + "_shulker_box"); }

    private boolean isDye(@Nullable ItemStack st, String color) { return real(st) && matchesName(st, color + "_dye"); }

    private int carriedDye(String color) {
        int n = 0;
        for (ItemStack st : invStacks()) if (isDye(st, color)) n += st.getAmount();
        return n;
    }

    private boolean ownShulker(ItemStack st, List<ItemStack> pool) {
        for (int i = 0; i < pool.size(); i++) if (sameStack(pool.get(i), st)) { pool.remove(i); return true; }
        return false;
    }

    private int pickableSlot(Container c, java.util.function.Predicate<ItemStack> want) {
        List<ItemStack> pool = new ArrayList<>(recolorOwn);
        for (int i = invStart(c); i <= invEnd(c); i++) {
            ItemStack st = c.getItemStack(i);
            if (!real(st) || !isShulkerBox(st)) continue;
            if (ownShulker(st, pool)) continue;
            if (want.test(st)) return i;
        }
        return -1;
    }

    private boolean selectRecolor(String key, String color, int n, StringBuilder why) {
        if (!BannerDesign.COLORS.contains(color)) { repairDrop.add(key); why.append(key).append(": unknown colour"); return false; }
        int avail = 0, dye = carriedDye(color);
        if (CONFIG.client.extra.autoCrafter.useSources) for (BlockPos b : sources) for (ItemStack st : snapshot.getOrDefault(b, List.of())) {
            if (otherShulker(st, color)) avail++;
            if (isDye(st, color)) dye += st.getAmount();
        }
        if (avail == 0) {
            repairDrop.add(key);
            info("AutoCrafter: {} - no shulker boxes of another colour in the source chests. Target removed.", key);
            why.append(key).append(": no shulker boxes to recolour");
            return false;
        }
        int want = Math.min(n, avail);
        if (dye < want && recolorDyeCrafts < 2) {
            var cfg = CONFIG.client.extra.autoCrafter;
            Map<String, Integer> av = new HashMap<>(invCounts());
            sourceCounts().forEach((k, val) -> av.merge(k, val, Integer::sum));
            CraftPlanner.Plan p = CraftPlanner.chain(List.of(new CraftPlanner.Req(color + "_dye", want)), av, cfg.keep, cfg.fireworkFlight, cfg.recursive);
            if (!p.steps.isEmpty()) {
                recolorDyeCrafts++;
                job = null; gridQueue.clear(); pendingStations.clear(); brewJob = null;
                target = key; plan = p; stepIdx = 0; remaining = p.steps.get(0).crafts();
                useTable = p.needsTable();
                pullNeed.clear();
                Map<String, Integer> invNow = invCounts();
                for (var ce : p.consumed().entrySet()) if (ce.getValue() > invNow.getOrDefault(ce.getKey(), 0)) pullNeed.put(ce.getKey(), ce.getValue());
                touched.addAll(p.consumed().keySet());
                recolorAfter = true;
                info("AutoCrafter: {} - crafting {}_dye first ({} craft steps), pulling {}.", key, color, p.steps.size(), pullNeed.isEmpty() ? "nothing" : shortfall());
                srcIdx = 0;
                go(State.GATHER);
                return true;
            }
        }
        if (dye == 0) { why.append(key).append(": missing ").append(color).append("_dye"); return false; }
        recolorDyeCrafts = 0;
        target = key; recolorColor = color; recolorPhase = 0; recolorDone = 0;
        recolorLeft = Math.min(n, Math.min(avail, dye));
        recolorPulled.clear(); recolorOwn.clear(); recolorDyeSrc = null; recolorCur = null; recolorLeftover = false;
        recolorDyeOrig = carriedDye(color);
        for (ItemStack st : invStacks()) if (real(st) && isShulkerBox(st)) recolorOwn.add(st);
        job = null; gridQueue.clear(); pendingStations.clear(); brewJob = null; plan = null;
        info("AutoCrafter: {} - recolouring {} shulker box(es).", key, recolorLeft);
        srcIdx = 0;
        go(State.RECOLOR);
        return true;
    }

    private int carriedOthers(String color) {
        Container w = window();
        if (w == null) return 0;
        int n = 0;
        List<ItemStack> pool = new ArrayList<>(recolorOwn);
        for (int i = invStart(w); i <= invEnd(w); i++) {
            ItemStack st = w.getItemStack(i);
            if (!real(st) || !isShulkerBox(st) || ownShulker(st, pool)) continue;
            if (otherShulker(st, color)) n++;
        }
        return n;
    }

    private void tickRecolor() {
        var cfg = CONFIG.client.extra.autoCrafter;
        String color = recolorColor == null ? "white" : recolorColor;
        switch (recolorPhase) {
            case 0 -> {
                if (!cfg.useSources) { recolorPhase = 1; return; }
                boolean needBoxes = carriedOthers(color) < recolorLeft;
                boolean needDye = carriedDye(color) < recolorLeft - recolorDone;
                while (srcIdx < sources.size()) {
                    List<ItemStack> l = snapshot.getOrDefault(sources.get(srcIdx), List.of());
                    if (l.stream().anyMatch(st -> (needBoxes && otherShulker(st, color)) || (needDye && isDye(st, color)))) break;
                    srcIdx++;
                }
                if (srcIdx >= sources.size() || (!needBoxes && !needDye) || emptyMainSlots() <= cfg.reserveSlots) {
                    if (recolorCur != null && openContainerId() != 0) {
                        if (step == 2) { step = 3; timer = cfg.settleTicks; return; }
                        int got = carriedOthers(color) - recolorBefore;
                        if (got > 0) recolorPulled.merge(recolorCur, got, Integer::sum);
                    }
                    recolorCur = null;
                    if (openContainerId() != 0) closeContainer();
                    recolorPhase = 1; step = 0; attempts = 0; timer = cfg.settleTicks; return;
                }
                BlockPos src = sources.get(srcIdx);
                if (recolorCur != null && !recolorCur.equals(src) && openContainerId() != 0) {
                    if (step == 2) { step = 3; timer = cfg.settleTicks; return; }
                    int got = carriedOthers(color) - recolorBefore;
                    if (got > 0) recolorPulled.merge(recolorCur, got, Integer::sum);
                    recolorCur = null;
                    closeContainer();
                    step = 0; timer = cfg.actionDelayTicks;
                    return;
                }
                if (step == 0) {
                    if (!arrivedAt(new GoalNear(src, REACH_RANGE_SQ))) { pathGoal = pathToNear(src); timer = cfg.actionDelayTicks; return; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(src); timer = cfg.settleTicks; step = 1; attempts = 0; return;
                }
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 0; return; }
                    open(src); timer = cfg.settleTicks; return;
                }
                if (inventoryBusy()) return;
                if (step == 1) { recolorBefore = carriedOthers(color); recolorCur = src; step = 2; }
                Container c = openContainer();
                List<ItemStack> live = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) live.add(c.getItemStack(i));
                snapshot.put(src, live);
                for (int i = 0; i < invStart(c); i++) {
                    ItemStack st = c.getItemStack(i);
                    boolean box = needBoxes && otherShulker(st, color);
                    boolean d = needDye && isDye(st, color);
                    if (!box && !d) continue;
                    if (emptyMainSlots() <= cfg.reserveSlots) break;
                    shiftClick(c, i);
                    if (d) recolorDyeSrc = src;
                    timer = cfg.settleTicks;
                    return;
                }
                if (step == 2) { step = 3; timer = cfg.settleTicks; return; }
                int got = carriedOthers(color) - recolorBefore;
                if (got > 0) recolorPulled.merge(recolorCur != null ? recolorCur : src, got, Integer::sum);
                recolorCur = null;
                closeContainer();
                srcIdx++; step = 0; timer = cfg.actionDelayTicks;
            }
            case 1 -> {
                if (openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null) return;
                ItemStack cursor = mouseStack();
                if (real(cursor)) {
                    int put = cursorHome(c, cursor);
                    if (put == -1) { abort("inventory full while recolouring shulkers"); return; }
                    submit(new ClickItem(0, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                ItemStack res = c.getItemStack(0);
                boolean box = otherShulker(c.getItemStack(1), color), dye = isDye(c.getItemStack(2), color);
                if (box && dye && recolored(res, color)) {
                    submit(new ShiftClick(0, 0, ShiftClickItemAction.LEFT_CLICK));
                    recolorDone++; crafted++;
                    timer = cfg.settleTicks; attempts = 0; return;
                }
                for (int sl = 1; sl <= 4; sl++) {
                    ItemStack st = c.getItemStack(sl);
                    if (!real(st)) continue;
                    if (sl == 1 && box && recolorDone < recolorLeft) continue;
                    if (sl == 2 && dye && recolorDone < recolorLeft) continue;
                    submit(new ShiftClick(0, sl, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                }
                if (recolorDone >= recolorLeft) { recolorPhase = 2; srcIdx = 0; step = 0; return; }
                if (!dye) {
                    int ds = -1;
                    for (int i = 9; i <= 44; i++) if (isDye(c.getItemStack(i), color)) { ds = i; break; }
                    if (ds == -1) { info("AutoCrafter: {} ran out of {}_dye.", target, color); recolorLeft = recolorDone; return; }
                    submit(new ClickItem(0, ds, ClickItemAction.LEFT_CLICK), new ClickItem(0, 2, ClickItemAction.LEFT_CLICK));
                    timer = cfg.settleTicks; return;
                }
                if (!box) {
                    int bs = pickableSlot(c, st -> otherShulker(st, color));
                    if (bs == -1) { recolorLeft = recolorDone; return; }
                    submit(new ClickItem(0, bs, ClickItemAction.LEFT_CLICK), new ClickItem(0, 1, ClickItemAction.LEFT_CLICK));
                    timer = cfg.settleTicks; attempts = 0; return;
                }
                if (++attempts > 6) abort("the grid gave no " + color + "_shulker_box");
                timer = cfg.settleTicks;
            }
            default -> {
                boolean toOutput = !cfg.output.equals("inventory") && outputPos != null;
                List<BlockPos> back = toOutput ? List.of(outputPos) : new ArrayList<>(recolorPulled.keySet());
                Container w = window();
                boolean any = w != null && pickableSlot(w, st -> recolored(st, color)) != -1;
                if ((srcIdx >= back.size() || !any) && recolorDyeSrc != null && carriedDye(color) > recolorDyeOrig) {
                    BlockPos ds = recolorDyeSrc;
                    if (step < 10) { if (openContainerId() != 0) closeContainer(); timer = cfg.actionDelayTicks; step = 10; return; }
                    if (step == 10) {
                        if (!arrivedAt(new GoalNear(ds, REACH_RANGE_SQ))) { pathGoal = pathToNear(ds); timer = cfg.actionDelayTicks; step = 10; return; }
                        if (BARITONE.isActive()) BARITONE.stop();
                        open(ds); timer = cfg.settleTicks; step = 11; attempts = 0; return;
                    }
                    if (openContainerId() == 0) { if (++attempts >= 6) { recolorDyeSrc = null; return; } open(ds); timer = cfg.settleTicks; return; }
                    if (inventoryBusy()) return;
                    Container dc = openContainer();
                    for (int i = invStart(dc); i <= invEnd(dc); i++) {
                        if (isDye(dc.getItemStack(i), color) && chestTakes(dc, dc.getItemStack(i))) { shiftClick(dc, i); timer = cfg.settleTicks; return; }
                    }
                    recolorDyeSrc = null;
                    return;
                }
                if (srcIdx >= back.size() && any && !toOutput && !recolorLeftover && !back.isEmpty()) {
                    recolorLeftover = true;
                    for (BlockPos b : back) recolorPulled.put(b, Integer.MAX_VALUE);
                    srcIdx = 0; step = 0;
                    return;
                }
                if (srcIdx >= back.size() || !any) {
                    if (openContainerId() != 0) closeContainer();
                    cfg.targets.remove(target);
                    info("AutoCrafter: {} done - {} shulker box(es) recoloured; target removed.", target, recolorDone);
                    cycles++;
                    recolorColor = null;
                    go(State.SELECT);
                    timer = cfg.actionDelayTicks;
                    return;
                }
                BlockPos dst = back.get(srcIdx);
                if (step == 0) {
                    if (!arrivedAt(new GoalNear(dst, REACH_RANGE_SQ))) { pathGoal = pathToNear(dst); timer = cfg.actionDelayTicks; return; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(dst); timer = cfg.settleTicks; step = 1; attempts = 0; return;
                }
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { srcIdx++; step = 0; return; }
                    open(dst); timer = cfg.settleTicks; return;
                }
                if (inventoryBusy()) return;
                Container c = openContainer();
                int slot = pickableSlot(c, st -> recolored(st, color));
                int quota = toOutput ? Integer.MAX_VALUE : recolorPulled.getOrDefault(dst, 0);
                if (slot != -1 && quota > 0 && chestTakes(c, c.getItemStack(slot))) {
                    shiftClick(c, slot);
                    if (!toOutput) recolorPulled.put(dst, quota - 1);
                    timer = cfg.clickDelayTicks + 1;
                    return;
                }
                List<ItemStack> live = new ArrayList<>();
                for (int i = 0; i < invStart(c); i++) live.add(c.getItemStack(i));
                snapshot.put(dst, live);
                closeContainer();
                srcIdx++; step = 0; timer = cfg.actionDelayTicks;
            }
        }
    }

    // ---------------------------------------------------------------- brewing

    private boolean isWaterBottle(@Nullable ItemStack st) { return matchesName(st, "potion") && potionId(st) == 0; }

    private List<CraftPlanner.Req> brewReqs(List<String> path, String form, int k, int waterHave) {
        int batches = (k + 2) / 3;
        List<String> ing = Brewing.ingredients(path, form);
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String i : ing) m.merge(i, batches, Integer::sum);
        List<CraftPlanner.Req> r = new ArrayList<>();
        m.forEach((i, q) -> r.add(new CraftPlanner.Req(i, q)));
        int brews = batches * ing.size();
        int kf = isBlock(stationPos.get("brewing_stand"), "brewing_stand") ? Math.max(0, knownFuel) : 0;
        int fuelNeed = kf >= brews ? 0 : (brews - kf + 19) / 20;
        if (fuelNeed > 0) r.add(new CraftPlanner.Req("blaze_powder", fuelNeed));
        if (k > waterHave) r.add(new CraftPlanner.Req("glass_bottle", k - waterHave));
        return r;
    }

    private @Nullable String bottleStage(@Nullable ItemStack st) {
        if (!real(st)) return null;
        String f = Brewing.formOf(itemName(st));
        return f == null ? null : f + "/" + Brewing.name(potionId(st));
    }

    private @Nullable BlockPos waterPos;

    private @Nullable BlockPos findWater() {
        if (waterPos != null && waterSource(waterPos)) return waterPos;
        var cfg = CONFIG.client.extra.autoCrafter;
        BlockPos pf = playerFeet();
        BlockPos best = null;
        long bestD = Long.MAX_VALUE;
        for (BlockPos b : findBlocks(Math.min(32, cfg.scanRadius), pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, n -> n.equals("water"))) {
            if (!waterSource(b) || !World.getBlock(b.x(), b.y() + 1, b.z()).isAir()) continue;
            long d = (long) (b.x() - pf.x()) * (b.x() - pf.x()) + (long) (b.y() - pf.y()) * (b.y() - pf.y()) + (long) (b.z() - pf.z()) * (b.z() - pf.z());
            if (d < bestD) { bestD = d; best = b; }
        }
        waterPos = best;
        return best;
    }

    private static boolean waterSource(BlockPos b) {
        var blk = World.getBlock(b.x(), b.y(), b.z());
        if (!blk.name().equals("water")) return false;
        String lvl = com.aquarius.feature.litematica.TargetState.propOf(World.getBlockStateId(b.x(), b.y(), b.z()), blk, "level");
        return lvl == null || lvl.equals("0");
    }

    private void useHeld(boolean press, float yaw, float pitch) {
        INPUTS.submit(InputRequest.builder().owner(this)
            .input(Input.builder().pressingForward(false).pressingBack(false).sneaking(false).sprinting(false)
                .rightClick(press).hand(Hand.MAIN_HAND).clickTarget(ClickTarget.None.INSTANCE).clickRequiresRotation(false).build())
            .yaw(yaw).pitch(pitch).priority(ACTION_PRIORITY).build());
    }

    private void tickWaterFill(BrewJob b, int want) {
        var cfg = CONFIG.client.extra.autoCrafter;
        if (openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; return; }
        BlockPos w = findWater();
        if (w == null) { abort("no water source in range to fill bottles"); return; }
        if (!arrivedAt(new GoalNear(w, REACH_RANGE_SQ))) { pathGoal = pathToNear(w); timer = cfg.actionDelayTicks; return; }
        if (BARITONE.isActive()) { BARITONE.stop(); timer = 2; return; }
        if (inventoryBusy()) return;
        var pc = CACHE.getPlayerCache();
        ItemStack held = pc.getPlayerInventory().get(36 + pc.getHeldItemSlot());
        if (!matchesName(held, "glass_bottle")) {
            int slot = findInInv(st -> plain(st) && matchesName(st, "glass_bottle"));
            if (slot == -1) { abort("out of glass bottles while filling water"); return; }
            holdItemAt(slot);
            timer = cfg.settleTicks;
            return;
        }
        int have = countWindow(this::isWaterBottle);
        if (b.lastWater >= 0 && have <= b.lastWater) { if (++b.fills > 12) { abort("water bottles aren't filling at " + w); return; } }
        else b.fills = 0;
        b.lastWater = have;
        double ex = pc.getX(), ey = pc.getY() + 1.62, ez = pc.getZ();
        double dx = w.x() + 0.5 - ex, dy = w.y() + 0.85 - ey, dz = w.z() + 0.5 - ez;
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        if (step % 2 == 0) useHeld(true, yaw, pitch); else useHeld(false, yaw, pitch);
        step++;
        timer = 2;
    }

    private boolean openStationBlock(String block, String item, ContainerType type) {
        var cfg = CONFIG.client.extra.autoCrafter;
        BlockPos pos = stationPos.get(block);
        switch (step) {
            case 0 -> {
                if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return false; }
                if (isBlock(pos, block)) { step = 2; return false; }
                BlockPos found = nearestStation(block);
                if (found != null) { step = 2; return false; }
                int slot = findInInv(st -> matchesName(st, item));
                if (slot == -1) { abort("no " + block + " nearby and none carried"); return false; }
                BlockPos spot = selectSpotBeside(tablePos);
                if (spot == null) { if (++attempts > 8) abort("no spot to place a " + block); timer = cfg.actionDelayTicks; return false; }
                place(spot, itemDataAt(slot));
                stationPos.put(block, spot);
                if (block.equals("brewing_stand")) knownFuel = -1;
                if (!placedStations.contains(spot)) placedStations.add(spot);
                timer = cfg.settleTicks; step = 1; attempts = 0;
                return false;
            }
            case 1 -> {
                if (isBlock(pos, block)) { step = 2; return false; }
                if (++attempts > 10) { stationPos.remove(block); step = 0; attempts = 0; return false; }
                timer = 2;
                return false;
            }
            case 2 -> {
                if (!arrivedAt(new GoalNear(pos, REACH_RANGE_SQ))) { pathGoal = pathToNear(pos); timer = cfg.actionDelayTicks; return false; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(pos); timer = cfg.settleTicks; step = 3; attempts = 0;
                return false;
            }
            case 3 -> {
                Container c = openContainer();
                if (openContainerId() != 0 && c != null && c.getType() == type) { step = 4; attempts = 0; return true; }
                if (++attempts >= 6) { abort(block + " wouldn't open"); return false; }
                open(pos); timer = cfg.settleTicks;
                return false;
            }
            default -> {
                Container c = openContainer();
                if (c == null || openContainerId() == 0 || c.getType() != type) { step = 2; return false; }
                return true;
            }
        }
    }

    private void tickBrew() {
        var cfg = CONFIG.client.extra.autoCrafter;
        BrewJob b = brewJob;
        if (b == null) { afterCraft(); return; }
        Predicate<ItemStack> result = specialMatch(b.key);
        int have = countWindow(result);
        if (!b.loaded) {
            int want = Math.min(3, b.target - have);
            if (want <= 0) {
                if (openContainerId() != 0) {
                    Container c = openContainer();
                    if (c != null && c.getType() == ContainerType.BREWING_STAND && real(c.getItemStack(4)) && !inventoryBusy()) {
                        submit(new ShiftClick(c.getContainerId(), 4, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
                    }
                    closeContainer();
                }
                info("AutoCrafter: brewed {} ({} now).", b.key, have);
                brewJob = null;
                cycles++;
                afterCraft();
                return;
            }
            if (countWindow(this::isWaterBottle) < want && !(openContainerId() != 0 && openContainer() != null && openContainer().getType() == ContainerType.BREWING_STAND && standBottles(openContainer()) > 0)) {
                if (step >= 4 && openContainerId() != 0) { closeContainer(); timer = cfg.settleTicks; step = 0; return; }
                if (step < 100) step = 100;
                tickWaterFill(b, want);
                return;
            }
            if (step >= 100) { useHeld(false, CACHE.getPlayerCache().getYaw(), CACHE.getPlayerCache().getPitch()); step = 0; b.lastWater = -1; b.fills = 0; timer = cfg.settleTicks; return; }
        }
        if (!openStationBlock("brewing_stand", "brewing_stand", ContainerType.BREWING_STAND)) return;
        if (inventoryBusy()) return;
        Container c = openContainer();
        int cid = c.getContainerId();
        ItemStack cursor = mouseStack();
        if (real(cursor)) {
            int put = cursorHome(c, cursor);
            if (put == -1) { abort("inventory full at the brewing stand"); return; }
            submit(new ClickItem(cid, put, ClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return;
        }
        String last = b.stages.get(b.stages.size() - 1);
        if (!b.loaded) {
            int want = Math.min(3, b.target - have);
            int in = standBottles(c);
            for (int sl = 0; sl < 3; sl++) {
                ItemStack st = c.getItemStack(sl);
                if (real(st) && !b.stages.contains(bottleStage(st))) { submit(new ShiftClick(cid, sl, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
            }
            if (in < want) {
                for (int sl = 0; sl < 3; sl++) {
                    if (real(c.getItemStack(sl))) continue;
                    int src = findWindow(c, this::isWaterBottle);
                    if (src == -1) break;
                    submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, sl, ClickItemAction.LEFT_CLICK));
                    timer = cfg.settleTicks;
                    return;
                }
            }
            if (standBottles(c) == 0) { step = 0; closeContainer(); timer = cfg.settleTicks; return; }
            b.loaded = true;
            b.wait = 0;
        }
        String stage = null;
        for (int sl = 0; sl < 3; sl++) {
            String s = bottleStage(c.getItemStack(sl));
            if (s == null) continue;
            if (stage != null && !stage.equals(s)) { abort("brewing stand holds mixed potions (" + stage + " / " + s + ")"); return; }
            stage = s;
        }
        if (stage == null) {
            if (standCount >= 0) { crafted += standCount; info("AutoCrafter: batch of {} done ({} of {} {}).", standCount, countWindow(result), b.target, b.key); }
            standCount = -1;
            b.loaded = false;
            return;
        }
        int idx = b.stages.indexOf(stage);
        if (idx < 0) { abort("unexpected potion in the brewing stand: " + stage); return; }
        ItemStack ingSlot = c.getItemStack(3);
        if (stage.equals(last)) {
            if (standCount < 0) standCount = standBottles(c);
            if (real(ingSlot)) { submit(new ShiftClick(cid, 3, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
            for (int sl = 0; sl < 3; sl++) if (real(c.getItemStack(sl))) { submit(new ShiftClick(cid, sl, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
            return;
        }
        String need = b.ingredients.get(idx);
        if (fuelCid == cid && standFuel >= 0) knownFuel = standFuel;
        if (fuelCid != cid || standFuel < 0) { if (++b.wait > 100) { abort("brewing stand sent no fuel level"); return; } timer = 2; return; }
        if (standFuel == 0 && !real(c.getItemStack(4))) {
            int reserve = need.equals("blaze_powder") && !real(ingSlot) ? 1 : 0;
            if (countWindow(itemIs("blaze_powder")) <= reserve) { abort("out of blaze powder to fuel the brewing stand"); return; }
            int src = findWindow(c, itemIs("blaze_powder"));
            dbg("brewing stand fuel 0 - adding 1 blaze powder");
            submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, 4, ClickItemAction.RIGHT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
            timer = cfg.settleTicks + 4;
            return;
        }
        if (real(ingSlot) && !matchesName(ingSlot, need)) { submit(new ShiftClick(cid, 3, ShiftClickItemAction.LEFT_CLICK)); timer = cfg.settleTicks; return; }
        if (!real(ingSlot)) {
            int src = -1;
            for (int i = invStart(c); i <= invEnd(c); i++) if (plain(c.getItemStack(i)) && matchesName(c.getItemStack(i), need)) { src = i; break; }
            if (src == -1) { abort("missing " + need + " for " + b.key); return; }
            dbg("brew stage {} + {}", stage, need);
            submit(new ClickItem(cid, src, ClickItemAction.LEFT_CLICK), new ClickItem(cid, 3, ClickItemAction.RIGHT_CLICK), new ClickItem(cid, src, ClickItemAction.LEFT_CLICK));
            b.wait = 0;
            timer = cfg.settleTicks;
            return;
        }
        if ((b.wait += 10) > 700) { abort("the brewing stand isn't brewing " + stage + " + " + need + " (fuel?)"); return; }
        timer = 10;
    }

    private int standCount = -1;

    private int standBottles(@Nullable Container c) {
        if (c == null) return 0;
        int n = 0;
        for (int sl = 0; sl < 3; sl++) if (real(c.getItemStack(sl))) n++;
        return n;
    }

    // ---------------------------------------------------------------- status / dry run

    /** Stopped on a problem (needs a person), as opposed to finished. */
    public boolean isPausedOnProblem() { return paused; }

    public String statusLine() {
        if (complete) return "done: " + doneReason + " (" + crafted + " crafted)";
        if (paused) return "paused";
        if (state == State.IDLE) return "idle";
        String t = target == null ? "" : " " + target;
        String p = plan != null && state == State.CRAFT ? " step " + Math.min(stepIdx + 1, plan.steps.size()) + "/" + plan.steps.size() : "";
        return state.name().toLowerCase() + t + p + " (" + crafted + " crafted, " + cycles + " cycles)";
    }

    public String dryRun(String item, int qty) {
        var cfg = CONFIG.client.extra.autoCrafter;
        Map<String, Integer> avail = new HashMap<>(invCounts());
        sourceCounts().forEach((k, v) -> avail.merge(k, v, Integer::sum));
        CraftPlanner.Plan p = CraftPlanner.plan(item, qty, avail, cfg.keep, cfg.fireworkFlight, cfg.recursive);
        StringBuilder sb = new StringBuilder();
        sb.append("Makes ").append(p.produced).append(" of ").append(qty).append(p.needsTable() ? " (needs a crafting table)\n" : " (inventory grid only)\n");
        for (CraftPlanner.Step s : p.steps) {
            sb.append("- ").append(s.crafts()).append("x ").append(s.recipe().id()).append(" <- ").append(s.perCraft()).append('\n');
        }
        sb.append("Uses: ").append(p.consumed());
        if (sources.isEmpty()) sb.append("\n(inventory only - sources are read when the module runs)");
        return sb.toString();
    }
}
