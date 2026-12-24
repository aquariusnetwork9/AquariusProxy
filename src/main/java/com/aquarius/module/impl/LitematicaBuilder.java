package com.aquarius.module.impl;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.discord.Embed;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.bridge.BridgeProtocol;
import com.aquarius.feature.bridge.BridgeWaypoint;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.InventoryAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.litematica.BuildPlan;
import com.aquarius.feature.litematica.EscapeCheck;
import com.aquarius.feature.litematica.BuildPlan.Placement;
import com.aquarius.feature.litematica.PlacementSolver;
import com.aquarius.feature.litematica.PlacementSolver.Recipe;
import com.aquarius.feature.litematica.Schematic;
import com.aquarius.feature.litematica.SchematicFormat;
import com.aquarius.feature.litematica.TargetState;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import com.aquarius.network.server.ServerSession;
import com.aquarius.util.config.Config;
import com.github.rfresh2.EventConsumer;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BLOCK_DATA;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;
import static com.aquarius.Globals.MODULE;
import static com.github.rfresh2.EventConsumer.of;

/**
 * Litematica auto-builder (v2). Loads a {@code .litematic} / {@code .nbt} schematic and rebuilds it block for block,
 * in the schematic's exact block states.
 *
 * <p><b>Order:</b> layer by layer from the bottom, each layer swept from one corner ({@link BuildPlan}).
 *
 * <p><b>Placing:</b> every block is airplaced (2b2t allows it) into its cell. {@link PlacementSolver} works out the
 * face, cursor and look direction that give the target state (stairs facing, slab half, log axis, ...); the bot turns
 * (one tick) then places. After a short settle the cell is checked: right state = done; right block in the wrong
 * state = broken and retried with the next way of placing it (the way that worked is remembered per state); a
 * right-click property (door open, repeater delay) is set by clicking the placed block.
 *
 * <p><b>Climbing:</b> the bot places whatever is in reach; for anything out of reach it paths to within reach with the
 * pathfinder, which walks on the finished layers and — where there is no floor — pillars / bridges with the scaffold
 * block (only that item is allowed as throwaway, and the pathfinder may never break a finished build block). Scaffold
 * left in and around the build box is removed when the build is done.
 *
 * <p><b>Out of material:</b> restock from nearby containers; when nothing has it, pause and alert with what's missing,
 * or (setting) keep going and report the gaps. A paused build offers {@code litematica skip <n>}: skip the next n
 * missing blocks and carry on.
 */
public class LitematicaBuilder extends AbstractFieldModule {

    public enum Phase { IDLE, BUILD, RESTOCK, SUPPLY, EXTRAS, MISSING, PAUSED, CLEANUP, COMPLETE, RETURN }

    private enum RestockPhase { FIND, PATH, OPEN, WITHDRAW, CLOSE }

    /** Steps of one placement. */
    private enum Step { SELECT, ROTATE, PLACE, SETTLE, TOGGLE, BREAK }

    public static final String WP_GROUP = "litematica.blocks";
    public static final String TOPIC_START = "litematica/start";

    private static final int RECONNECT_GRACE_TICKS = 100;
    private static final int PATH_TIMEOUT_TICKS = 20 * 30;
    private static final int OPEN_TIMEOUT_TICKS = 40;
    private static final int BREAK_TIMEOUT_TICKS = 20 * 10;
    private static final int MAX_WAYPOINTS = 64;
    private static final double EYE = 1.62;
    private static final double SNEAK_EYE = 1.27;

    private volatile @Nullable Schematic schematic;
    private volatile @Nullable BuildPlan plan;
    private volatile Phase phase = Phase.IDLE;
    private volatile String pauseReason = "";

    private int reconnectGrace = 0;
    private boolean placingPushed = false;
    private @Nullable Set<String> savedThrowaway;

    // current placement
    private @Nullable Placement current;
    private List<Recipe> recipes = List.of();
    private int recipeIdx = 0;
    private Step step = Step.SELECT;
    private int stepTicks = 0;
    private int clicksDone = 0;
    private int attempts = 0;
    private int turns = 0;
    // cells that came out in the wrong state once: placed with a single look (no separate facing turn) from then on
    private final Set<Placement> singleLook = new HashSet<>();
    private final Map<Placement, Integer> breaks = new java.util.HashMap<>();
    private final Set<Placement> trapRefused = new HashSet<>();
    private final Set<Long> strays = new HashSet<>();          // misplaced blocks to break in cleanup
    private int clearTicks = 0;
    // cells skipped because no spot to place them from was found: retried once when the rest is done
    private final Set<Placement> unreachableSkipped = new HashSet<>();
    private boolean secondPassDone = false;
    private boolean escaping = false;
    private long escapeRetryMs = 0;
    // pipelined placing (fastPlace): sent places waiting for the server's answer -> tick sent; budget like 2b2t's
    private final Map<Placement, Integer> fastPending = new java.util.LinkedHashMap<>();
    private final Map<Placement, String> fastHow = new java.util.HashMap<>();
    private final Map<Placement, Integer> fastFails = new java.util.HashMap<>();
    private final Set<Placement> slowOnly = new HashSet<>();
    private double fastTokens = 0;
    private int fastLastSend = -1000;
    private int fastHeldKey = 0, fastHeldSince = 0;
    private double fastLastX, fastLastY, fastLastZ;
    private int fastClock = 0;
    int fastSent = 0, fastOk = 0, fastLate = 0;
    private int scaffoldWarned = 0;

    private int countItem(String name) {
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 45; i++) if (matchesName(inv.get(i), name)) n += inv.get(i).getAmount();
        return n;
    }
    private int toggles = 0;
    private PlacementSolver.@Nullable Click click;
    // cells that couldn't be placed from where the bot stood -> how many times; skipped when that keeps happening
    private final Map<Placement, Integer> unplaceableFrom = new java.util.HashMap<>();

    // moving
    private @Nullable GoalNear moveGoal;
    private @Nullable Placement moveWant;     // the cell moveGoal is for
    private int moveTicks = 0;

    // scaffold bookkeeping: scaffold-item blocks near the build box that were there before the build started
    private final Set<Long> preexistingScaffold = new HashSet<>();
    private final List<BlockPos> cleanupQueue = new ArrayList<>();
    private @Nullable BlockPos cleaning;
    private int cleanTicks = 0;

    // missing-material state
    private volatile Map<String, Integer> missing = Map.of();

    // restock sub-state (nearby chests / placed shulkers; shulkers-in-chests restock is the next stage)
    private RestockPhase restockPhase = RestockPhase.FIND;
    private @Nullable BlockPos restockContainer;
    private @Nullable GoalNear restockGoal;
    private int restockStepTicks = 0;
    private final Set<BlockPos> visitedContainers = new HashSet<>();
    private Set<String> neededItems = Set.of();

    private int placedCount = 0, fixedCount = 0, splitPlaced = 0, neighbourPlaced = 0, airPlaced = 0;
    // shulkers-in-chests supply: storage index, trips, unpacking carried shulkers at the build
    private final LitematicaSupply supply = new LitematicaSupply(this);
    private final LitematicaExtras extras = new LitematicaExtras(this);
    final LitematicaSeries series = new LitematicaSeries(this);
    final PlaceProbe probe = new PlaceProbe(this);
    private final BuildFlight flight = new BuildFlight(this, ACTION_PRIORITY, this::ensureHeld, this::submitInv, m -> info(m));
    private long flyAgainAt = 0;
    { flight.trace = this::dbg; }
    private boolean extrasDone = false;
    private @Nullable Step lastStep;
    private long lastDbgMs = 0;
    private String lastDbg = "";

    /** Trace for `litematica debug on`: step changes, plus repeated messages at most every 2 s. */
    void dbg(String m) {
        if (!CONFIG.client.extra.litematica.debug) return;
        long now = System.currentTimeMillis();
        if (m.equals(lastDbg) && now - lastDbgMs < 2000) return;
        lastDbg = m;
        lastDbgMs = now;
        info("[debug] " + m);
    }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.litematica.enabled;
    }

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
            .setId("litematica")
            .setPriority(-5)
            .state(org.geysermc.mcprotocollib.protocol.data.ProtocolState.GAME, com.aquarius.network.codec.PacketHandlerStateCodec.clientBuilder()
                .inbound(org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundOpenSignEditorPacket.class,
                    (com.aquarius.network.codec.ClientEventLoopPacketHandler<org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundOpenSignEditorPacket, com.aquarius.network.client.ClientSession>)
                        (pk, session) -> {
                            if (plan != null && phase != Phase.IDLE) extras.onOpenSignEditor(pk.getX(), pk.getY(), pk.getZ(), pk.isFrontText());
                            return true;
                        })
                .build())
            .build();
    }

    @Override
    public void onEnable() {
        Bridge bridge = MODULE.get(Bridge.class);
        if (bridge != null) {
            bridge.registerWaypointSource(WP_GROUP, this::waypoints);
            bridge.registerInboundHandler(TOPIC_START, this::onBridgeStart);
        }
        setPlacingAllowed(true);
        placingPushed = true;
        resetRuntime();
        phase = (plan != null && CONFIG.client.extra.litematica.originSet) ? Phase.BUILD : Phase.IDLE;
        if (phase == Phase.BUILD) armPathing();
        reconnectGrace = 0;
    }

    @Override
    public void onDisable() {
        Bridge bridge = MODULE.get(Bridge.class);
        if (bridge != null) bridge.unregisterWaypointSource(WP_GROUP);
        if (BARITONE.isActive()) BARITONE.stop();
        if (placingPushed) { restorePlacing(); placingPushed = false; }
        disarmPathing();
        resetRuntime();
    }

    private void resetRuntime() {
        clearCurrent();
        if (flight.active()) flight.cancel();
        moveGoal = null;
        moveTicks = 0;
        restockPhase = RestockPhase.FIND;
        restockContainer = null;
        restockGoal = null;
        restockStepTicks = 0;
        visitedContainers.clear();
        cleaning = null;
        cleanupQueue.clear();
        singleLook.clear();
        breaks.clear();
        trapRefused.clear();
        strays.clear();
        escaping = false;
        cleanupSweeps = 0;
        finalPassDone = false;
        floorAt = null;
        unreachableSkipped.clear();
        secondPassDone = false;
        fastPending.clear();
        fastFails.clear();
        slowOnly.clear();
        fastTokens = 0;
        supply.cancel();
        supply.reset();
        extras.reset();
        extrasDone = false;
    }

    private void clearCurrent() {
        skipAfterBreak = false;
        current = null;
        recipes = List.of();
        recipeIdx = 0;
        step = Step.SELECT;
        stepTicks = 0;
        clicksDone = 0;
        attempts = 0;
        turns = 0;
        toggles = 0;
        click = null;
    }

    private void onStarting(ClientBotTick.Starting event) {
        reconnectGrace = RECONNECT_GRACE_TICKS;
        if (BARITONE.isActive()) BARITONE.stop();
        BuildPlan p = plan;
        if (p != null) p.rewind();          // anything may have changed while we were away
        clearCurrent();
        moveGoal = null;
    }

    // ---------------------------------------------------------------- pathing rules while building

    /** Only the scaffold item is throwaway, and finished build blocks / storage are never broken by the pathfinder. */
    private void armPathing() {
        var pf = CONFIG.client.extra.pathfinder.acceptableThrowawayItems;
        if (savedThrowaway == null) savedThrowaway = new HashSet<>(pf);
        pf.clear();
        pf.add(CONFIG.client.extra.litematica.scaffoldItem);
        if (savedFall < 0) savedFall = CONFIG.client.extra.pathfinder.maxFallHeightNoWater;
        CONFIG.client.extra.pathfinder.maxFallHeightNoWater = Math.max(savedFall, CONFIG.client.extra.litematica.maxFallHeight);
        MovementHelper.BREAK_VETO = this::vetoBreak;
        MovementHelper.PLACE_VETO = this::vetoPlace;
    }

    private int savedFall = -1;

    private void disarmPathing() {
        if (savedFall >= 0) { CONFIG.client.extra.pathfinder.maxFallHeightNoWater = savedFall; savedFall = -1; }
        if (savedThrowaway != null) {
            var pf = CONFIG.client.extra.pathfinder.acceptableThrowawayItems;
            pf.clear();
            pf.addAll(savedThrowaway);
            savedThrowaway = null;
        }
        MovementHelper.BREAK_VETO = null;
        MovementHelper.PLACE_VETO = null;
    }

    private boolean vetoPlace(int x, int y, int z) {
        BuildPlan p = plan;
        if (p == null) return false;
        Placement c = p.at(x, y, z);
        if (extras.isVetoCell(x, y, z)) return true;
        return c != null && c.target() != null && !c.target().blockName().equals(CONFIG.client.extra.litematica.scaffoldItem);
    }

    private boolean vetoBreak(int x, int y, int z) {
        BuildPlan p = plan;
        if (p == null) return false;
        BlockPos cl = cleaning;
        if (cl != null && cl.x() == x && cl.y() == y && cl.z() == z) return false;
        String name = World.getBlock(x, y, z).name();
        if (!p.inBox(x, y, z) && series.active() && series.protects(x, y, z, name)) return !name.equals(CONFIG.client.extra.litematica.scaffoldItem);
        if (!p.inBox(x, y, z)) return isContainerBlockName(name) || name.endsWith("shulker_box");   // keep storage intact
        if (p.at(x, y, z) != null) return true;                       // a build cell: never break it
        if (series.active() && series.isExcluded(name)) return false;
        return !name.equals(CONFIG.client.extra.litematica.scaffoldItem);
    }

    // ---------------------------------------------------------------- public control API

    public List<String> listSchematics() {
        File dir = new File(CONFIG.client.extra.litematica.schematicsDir);
        String[] names = dir.list((d, n) -> SchematicFormat.isSupported(n)
            || new File(d, n + "/" + com.aquarius.feature.litematica.io.BuildSeries.MANIFEST).exists());
        if (names == null) return List.of();
        Arrays.sort(names);
        List<String> out = new ArrayList<>();
        for (String n : names) out.add(new File(dir, n).isDirectory() ? n + "/ (series)" : n);
        return out;
    }

    public synchronized @Nullable String load(String file) {
        if (series.active()) series.off();
        String err = loadInternal(Path.of(CONFIG.client.extra.litematica.schematicsDir, file));
        if (err == null) CONFIG.client.extra.litematica.schematicFile = file;
        return err;
    }

    public synchronized @Nullable String startNextPart() {
        plan = null;
        phase = Phase.IDLE;
        return start();
    }

    public String seriesSelect(String dir) { return series.select(dir); }
    public void seriesOff() { series.off(); }
    public String seriesStatus() { return series.status(); }
    /** Placement probe (reach / rate): null if started, else why not. Arms the module (its tick drives the probe). */
    public synchronized @Nullable String probeStart(String kind, String item, int arg, String flag) {
        if (phase != Phase.IDLE && phase != Phase.PAUSED && phase != Phase.COMPLETE) return "Stop the build first";
        String err = probe.start(kind, item, arg, flag);
        if (err == null) { CONFIG.client.extra.litematica.enabled = true; syncEnabledFromConfig(); }
        return err;
    }
    public void probeStop() { probe.stop(); }
    public String probeSummary() { return probe.summary(); }
    public java.util.List<String> probeResults() { return probe.results(); }
    public @Nullable String seriesResetClaims() { return series.resetClaims(); }
    public boolean seriesActive() { return series.active(); }
    java.nio.file.Path seriesDir() { return series.dir(); }
    String fleetName() { return series.botName(); }
    public @Nullable String seriesOrigin(int x, int y, int z) { return series.setOrigin(x, y, z); }
    public @Nullable String split(String args) { return series.split(args); }
    public @Nullable String convert(String args) { return series.convert(args); }
    public String toolStatus() { return series.toolStatus(); }
    public @Nullable String seriesMaterials() { return series.materials(); }

    // ---------------------------------------------------------------- crafting (AutoCrafter as a helper)

    private java.util.@Nullable Map<String, Object> craftSaved;
    private boolean craftVetoHeld = false;

    /**
     * Have AutoCrafter make {@code item} until the inventory holds {@code target} of it, from what the bot carries
     * (no chests), placing and picking up its own crafting table. {@code keep}: counts it must not use up. False if
     * AutoCrafter is already busy with something of the user's.
     */
    boolean startCraft(String item, int target, Map<String, Integer> keep, boolean stations) {
        var ac = CONFIG.client.extra.autoCrafter;
        if (ac.enabled || craftSaved != null) return false;
        Map<String, Object> sv = new java.util.HashMap<>();
        sv.put("targets", new java.util.LinkedHashMap<>(ac.targets));
        sv.put("keep", new java.util.LinkedHashMap<>(ac.keep));
        sv.put("output", ac.output); sv.put("outputSet", ac.outputSet); sv.put("useSources", ac.useSources);
        sv.put("placeTable", ac.placeTable); sv.put("pickupTable", ac.pickupTable); sv.put("recursive", ac.recursive);
        sv.put("recheckSeconds", ac.recheckSeconds); sv.put("stations", ac.stations); sv.put("reserveSlots", ac.reserveSlots);
        craftSaved = sv;
        ac.targets.clear();
        ac.targets.put(item, target);
        ac.keep.clear();
        ac.keep.putAll(keep);
        ac.output = "inventory"; ac.outputSet = false; ac.useSources = false;
        ac.placeTable = true; ac.pickupTable = true; ac.recursive = true; ac.recheckSeconds = 0; ac.stations = stations; ac.reserveSlots = 0;
        if (BARITONE.isActive()) BARITONE.stop();
        MovementHelper.BREAK_VETO = null;                // its own crafting table has to come back up
        craftVetoHeld = true;
        ac.enabled = true;
        MODULE.get(AutoCrafter.class).syncEnabledFromConfig();
        return true;
    }

    /** 0 still crafting, 1 finished, -1 stopped on a problem. */
    int craftState() {
        var ac = CONFIG.client.extra.autoCrafter;
        if (craftSaved == null) return 1;
        if (!ac.enabled) return 1;
        if (MODULE.get(AutoCrafter.class).isPausedOnProblem()) return -1;
        return 0;
    }

    /** Put AutoCrafter back the way the user had it. */
    @SuppressWarnings("unchecked")
    void endCraft() {
        var ac = CONFIG.client.extra.autoCrafter;
        if (ac.enabled) { ac.enabled = false; MODULE.get(AutoCrafter.class).syncEnabledFromConfig(); }
        Map<String, Object> sv = craftSaved;
        craftSaved = null;
        if (sv != null) {
            ac.targets.clear(); ac.targets.putAll((Map<String, Integer>) sv.get("targets"));
            ac.keep.clear(); ac.keep.putAll((Map<String, Integer>) sv.get("keep"));
            ac.output = (String) sv.get("output"); ac.outputSet = (Boolean) sv.get("outputSet"); ac.useSources = (Boolean) sv.get("useSources");
            ac.placeTable = (Boolean) sv.get("placeTable"); ac.pickupTable = (Boolean) sv.get("pickupTable"); ac.recursive = (Boolean) sv.get("recursive");
            ac.recheckSeconds = (Integer) sv.get("recheckSeconds"); ac.stations = (Boolean) sv.get("stations"); ac.reserveSlots = (Integer) sv.get("reserveSlots");
        }
        if (craftVetoHeld) { MovementHelper.BREAK_VETO = this::vetoBreak; craftVetoHeld = false; }
        armPathing();
    }

    /** Material check: series -> parts left vs the fleet's storage view (async, logged); else the plan vs this bot's index. */
    public String checkMaterials() {
        if (series.active()) {
            String err = series.check(supply.storageTotals());
            return err == null ? "Checking the parts left against the storage… (logged when done; also check.txt in the series folder)" : err;
        }
        BuildPlan p = plan;
        if (p == null) return "No schematic loaded.";
        Map<String, Integer> need = new java.util.TreeMap<>(p.upcomingDemand(Integer.MAX_VALUE));
        Map<String, Integer> have = new java.util.TreeMap<>(supply.storageTotals());
        supply.loose().forEach((k, v) -> have.merge(k, v, Integer::sum));
        supply.carried().forEach((k, v) -> have.merge(k, v, Integer::sum));
        return LitematicaSupply.checkReport(need, have, "this bot's storage index + inventory", "Blocks left");
    }

    synchronized @Nullable String loadInternal(Path path) {
        String file = path.getFileName().toString();
        try {
            Schematic s = SchematicFormat.load(path);
            this.schematic = s;
            this.plan = null;
            info("Loaded schematic '{}' — {}x{}x{}, {} blocks, {} materials ({} unplaceable skipped).",
                s.name(), s.sizeX(), s.sizeY(), s.sizeZ(), s.totalBlocks(), s.materials().size(), s.skipped());
            return null;
        } catch (Exception e) {
            warn("Failed to load schematic '{}': {}", file, e.toString());
            return e.getMessage() != null ? e.getMessage() : e.toString();
        }
    }

    public synchronized @Nullable String start() { return start(true); }

    /** {@code byHand}: a person (re)started it, so the storage may have been refilled; a series retry isn't. */
    synchronized @Nullable String start(boolean byHand) {
        var cfg = CONFIG.client.extra.litematica;
        boolean resume = (phase == Phase.PAUSED || phase == Phase.MISSING) && plan != null;
        if (series.active() && !resume) {
            String err = series.preparePart();
            if ("WAIT".equals(err)) {
                cfg.enabled = true;
                syncEnabledFromConfig();
                plan = null;
                phase = Phase.PAUSED;
                pauseReason = "waiting for a free series part";
                info("No free series part right now (the ones left are under parts still being built); waiting.");
                return null;
            }
            if (err != null) return err;
        }
        if (schematic == null) return "No schematic loaded. Use `load <file>` first.";
        if (!cfg.originSet) return "Origin not set. Use `origin <x y z>` or `origin here`.";
        if (resume) {
            phase = Phase.BUILD;
            missing = Map.of();
            visitedContainers.clear();
            supply.reset(byHand);                // by hand: storage may have been refilled
            armPathing();
            info("Build resumed.");
            return null;
        }
        cfg.enabled = true;
        syncEnabledFromConfig();
        BuildPlan p = new BuildPlan(schematic, cfg.originX, cfg.originY, cfg.originZ);
        plan = p;
        snapshotScaffold(p);
        resetRuntime();
        extras.prepare(schematic, p, cfg.originX, cfg.originY, cfg.originZ);
        placedCount = 0;
        fixedCount = 0;
        splitPlaced = 0;
        neighbourPlaced = 0;
        airPlaced = 0;
        fastSent = fastOk = fastLate = 0;
        missing = Map.of();
        phase = Phase.BUILD;
        armPathing();
        info("Build started at {} {} {} — {} blocks, {} already in place.", cfg.originX, cfg.originY, cfg.originZ,
            p.total(), p.doneCount());
        return null;
    }

    public synchronized void pause() {
        if (phase == Phase.BUILD || phase == Phase.RESTOCK || phase == Phase.SUPPLY || phase == Phase.EXTRAS || phase == Phase.CLEANUP || phase == Phase.RETURN) {
            supply.cancel();
            phase = Phase.PAUSED;
            pauseReason = "paused by command";
            if (BARITONE.isActive()) BARITONE.stop();
            clearCurrent();
            moveGoal = null;
            info("Build paused.");
        }
    }

    public synchronized void stop() {
        series.release();
        CONFIG.client.extra.litematica.enabled = false;
        supply.cancel();
        phase = Phase.IDLE;
        syncEnabledFromConfig();
        info("Build stopped.");
    }

    /** Skip up to {@code n} of the missing blocks (in build order) and carry on. Returns how many were skipped. */
    public synchronized int skipMissing(int n) {
        BuildPlan p = plan;
        if (p == null) return 0;
        int left = n, total = 0;
        for (String item : missingItems(p)) {
            if (left <= 0) break;
            int k = p.skipMissing(item, left);
            left -= k;
            total += k;
        }
        if (phase == Phase.MISSING || phase == Phase.PAUSED) {
            phase = Phase.BUILD;
            missing = Map.of();
            visitedContainers.clear();
        }
        info("Skipping {} missing block(s); build continues.", total);
        return total;
    }

    public Phase phase() { return phase; }
    public String pauseReason() { return pauseReason; }
    public Map<String, Integer> missing() { return missing; }
    public @Nullable Schematic schematic() { return schematic; }
    public @Nullable BuildPlan plan() { return plan; }
    public int placedCount() { return placedCount; }
    public int fixedCount() { return fixedCount; }
    public String supplyStatus() { return supply.status(); }
    public int indexedShulkers() { return supply.indexedShulkers(); }

    // ---------------------------------------------------------------- tick

    private void onTick(ClientBotTick event) {
        var cfg = CONFIG.client.extra.litematica;
        if (notReady()) return;
        if (reconnectGrace > 0) {
            int cx = (int) Math.floor(CACHE.getPlayerCache().getX()) >> 4;
            int cz = (int) Math.floor(CACHE.getPlayerCache().getZ()) >> 4;
            if (!World.isChunkLoadedChunkPos(cx, cz)) return;
            if (--reconnectGrace > 0) return;
        }
        if (probe.active()) { probe.tick(); return; }
        fastClock++;
        fastTokens = Math.min(cfg.fastBurst, fastTokens + cfg.fastRefill);   // the server's budget refills all the time
        { BuildPlan sp = plan; series.tick(phase, sp == null ? 0 : sp.doneCount()); }
        if (phase == Phase.IDLE || phase == Phase.PAUSED || phase == Phase.MISSING || phase == Phase.COMPLETE) return;
        BuildPlan p = plan;
        if (p == null) { phase = Phase.IDLE; return; }

        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) {
            if (BARITONE.isActive()) BARITONE.stop();
            return;
        }
        if (inventoryBusy()) { dbg("inventory busy"); return; }

        switch (phase) {
            case BUILD -> buildTick(cfg, p);
            case RESTOCK -> restockTick(cfg, p);
            case SUPPLY -> { if (!supply.tick(p)) phase = Phase.BUILD; }
            case RETURN -> { if (!supply.tick(p)) { phase = Phase.COMPLETE; disarmPathing(); } }
            case EXTRAS -> {
                int r = extras.tick(p, supply);
                if (r == 1) { extrasDone = true; phase = Phase.BUILD; }
                else if (r == 2) phase = Phase.SUPPLY;
            }
            case CLEANUP -> cleanupTick(p);
            default -> { }
        }
    }

    // ---------------------------------------------------------------- build

    private void buildTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        if (current != null) { placementTick(cfg, p); return; }
        if (escaping) {                          // digging out: the pathfinder may break build blocks until we're out
            BlockPos f = playerFeet();
            boolean still = EscapeCheck.trapped(p, f.x(), f.y(), f.z(), false, 0, 0, 0);
            if (!still || !BARITONE.isActive() && ++moveTicks > 40 || moveTicks > PATH_TIMEOUT_TICKS) {
                if (BARITONE.isActive()) BARITONE.stop();
                escaping = false;
                MovementHelper.BREAK_VETO = this::vetoBreak;
                moveGoal = null;
                p.rewind();                      // what it broke on the way out gets placed again
                // a failed dig-out isn't retried for a while (it would loop every couple of seconds otherwise)
                escapeRetryMs = still ? System.currentTimeMillis() + 30_000 : 0;
                info(still ? "Couldn't dig out; carrying on from here." : "Out again; carrying on.");
            }
            return;
        }

        if (floorAt != null) { floorTick(cfg, p); return; }

        if (flight.active()) {                   // elytra hop to a far / high standing spot
            flight.tick();
            if (!flight.active()) {
                moveGoal = null;
                if (flight.state == BuildFlight.State.FAILED) flyAgainAt = System.currentTimeMillis() + 15_000;
            }
            return;
        }

        // walking to get within reach of something
        if (moveGoal != null) {
            if (BARITONE.isActive() && !arrivedAt(moveGoal)) {
                if (cfg.fastPlace) fastTick(cfg, p, true);      // places what comes into reach without stopping
                if (!cfg.fastPlace && pickReachable(cfg, p) != null && moveTicks > 10) {               // reach on the way
                    BARITONE.stop();
                    moveGoal = null;
                    // not a failed attempt at the cell we were walking to: don't count it toward skipping that cell
                    if (moveWant != null) unplaceableFrom.computeIfPresent(moveWant, (k, v) -> v > 1 ? v - 1 : null);
                }
                else if (++moveTicks > PATH_TIMEOUT_TICKS / 2) {
                    BARITONE.stop();
                    moveGoal = null;
                    if (moveWant != null) unplaceableFrom.merge(moveWant, 1, Integer::sum);
                    dbg("couldn't get within reach of " + moveWant + "; trying another spot");
                }
                return;
            }
            if (BARITONE.isActive()) BARITONE.stop();
            moveGoal = null;
        }

        if (p.isComplete()) {
            if (p.nextStage()) {                 // redstone order: power sources / waiting observers come now
                info("Placing the deferred redstone parts (stage {}).", p.stage());
                return;
            }
            if (!secondPassDone && !unreachableSkipped.isEmpty()) {   // the rest of the build may have made them reachable
                secondPassDone = true;
                info("Second pass over {} block(s) it couldn't get to the first time.", unreachableSkipped.size());
                for (Placement c : unreachableSkipped) p.unskip(c);
                unreachableSkipped.clear();
                unplaceableFrom.clear();
                return;
            }
            if (!extrasDone) {
                if (extras.begin(p)) {
                    if (phase != Phase.EXTRAS) info("Blocks placed; now signs, item frames and water ({} to check).", extras.total());
                    phase = Phase.EXTRAS;
                    return;
                }
                extrasDone = true;
            }
            beginCleanup(p);
            return;
        }

        if (cfg.fastPlace && fastTick(cfg, p, false)) return;

        Placement next = pickReachable(cfg, p);
        if (next != null) { begin(next); return; }

        Placement want = p.next(this::haveItem);
        if (want == null && fastClock - fastLastSend < 20) return;     // offhand-swap slot updates still coming in
        if (want == null) { dbg("nothing placeable with current items"); outOfMaterial(cfg, p); return; }
        dbg("nothing in reach; pathing near " + want.x() + "," + want.y() + "," + want.z());
        if (supply.beginScaffold(p)) {
            if (BARITONE.isActive()) BARITONE.stop();
            phase = Phase.SUPPLY;
            return;
        }
        if (countItem(cfg.scaffoldItem) < 4 && scaffoldWarned++ % 200 == 0) {
            warn("Out of scaffold ({}); it can't climb to the higher parts. Put some in storage or the bot's inventory.", cfg.scaffoldItem);
        }
        BlockPos feet = playerFeet();
        if (System.currentTimeMillis() >= escapeRetryMs && EscapeCheck.trapped(p, feet.x(), feet.y(), feet.z(), false, 0, 0, 0)) {
            // boxed in (by us or by a player): let the pathfinder break build blocks to get out, then re-place them
            warn("Boxed in at {} {} {}; breaking out (anything broken gets placed again).", feet.x(), feet.y(), feet.z());
            escaping = true;
            moveTicks = 0;
            MovementHelper.BREAK_VETO = (x, y, z) -> !p.inBox(x, y, z)
                && (isContainerBlockName(World.getBlock(x, y, z).name()) || World.getBlock(x, y, z).name().endsWith("shulker_box"));
            int ox = Math.abs(feet.x() - p.minX()) < Math.abs(feet.x() - p.maxX()) ? p.minX() - 3 : p.maxX() + 3;
            moveGoal = new GoalNear(ox, feet.y(), feet.z(), 4);
            BARITONE.pathTo(moveGoal);
            return;
        }
        // nothing in reach: go stand within reach of the next cell (the pathfinder walks on the build, and pillars /
        // bridges with the scaffold block where there's no floor)
        int tries = unplaceableFrom.merge(want, 1, Integer::sum);
        if (tries >= 2 && tries <= 6 && planFloor(cfg, p, want)) return;
        if (tries > 6) {                              // stood in the right place several times and still can't
            warn("Can't find a spot to place {} at {} {} {} from; skipping it for now.", want.entry(), want.x(), want.y(), want.z());
            p.skip(want);
            unreachableSkipped.add(want);
            unplaceableFrom.remove(want);
            return;
        }
        GoalNear fs = cfg.fastPlace && tries <= 2 && fastEligible(want) ? fastStand(cfg, p, want) : null;
        moveGoal = fs != null ? fs : standGoal(cfg, want, tries);
        moveWant = want;
        if (cfg.elytraTravel && tries <= 3 && tryFly(cfg, p, want, moveGoal)) return;
        BARITONE.pathTo(moveGoal);
        moveTicks = 0;
    }

    private @Nullable BlockPos floorAt, standAt;
    private @Nullable Placement floorFor;
    private int floorTicks = 0;

    private boolean planFloor(Config.Client.Extra.Litematica cfg, BuildPlan p, Placement want) {
        Recipe r = firstRecipe(want);
        if (r == null || countItem(cfg.scaffoldItem) == 0) return false;
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        double ex = px, ey = py + EYE, ez = pz;
        BlockPos f = playerFeet();
        double reach = cfg.reach - 0.3;
        BlockPos bestS = null, bestF = null;
        double bd = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) for (int dy = -2; dy <= 1; dy++) for (int dz = -4; dz <= 4; dz++) {
            int sx = want.x() + dx, sy = want.y() + dy, sz = want.z() + dz;
            if (Math.abs(sx - f.x()) > 2 || Math.abs(sz - f.z()) > 2 || sy < f.y() - 1 || sy > f.y()) continue;
            if (p.at(sx, sy, sz) != null || p.at(sx, sy + 1, sz) != null || p.at(sx, sy - 1, sz) != null) continue;
            if (!open(sx, sy, sz) || !open(sx, sy + 1, sz) || !open(sx, sy - 1, sz)) continue;
            double fx = sx + 0.5, fy = sy - 0.5, fz = sz + 0.5;
            if (Math.sqrt((fx - ex) * (fx - ex) + (fy - ey) * (fy - ey) + (fz - ez) * (fz - ez)) > reach) continue;
            if (insideBot(sx, sy - 1, sz)) continue;
            if (aimFrom(r, want, sx + 0.5, sy, sz + 0.5) == null || aimFrom(r, want, sx + 0.3, sy, sz + 0.3) == null
                || aimFrom(r, want, sx + 0.7, sy, sz + 0.7) == null) continue;
            double d = (sx - px) * (sx - px) + (sz - pz) * (sz - pz) + Math.abs(sy - f.y()) * 2;
            if (d < bd) { bd = d; bestS = new BlockPos(sx, sy, sz); bestF = new BlockPos(sx, sy - 1, sz); }
        }
        if (bestS == null) return false;
        if (BARITONE.isActive()) BARITONE.stop();
        floorAt = bestF;
        standAt = bestS;
        floorFor = want;
        floorTicks = 0;
        info("No way to reach {} at {} {} {}; putting a scaffold block at {} {} {} to stand on.", want.entry(), want.x(), want.y(), want.z(),
            bestF.x(), bestF.y(), bestF.z());
        return true;
    }

    private static boolean open(int x, int y, int z) {
        int id = World.getBlockStateId(x, y, z);
        return id == 0 || World.getBlock(x, y, z).isAir() || BLOCK_DATA.isReplaceable(id) && !World.isFluid(World.getBlock(x, y, z));
    }

    private void floorTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        BlockPos fl = floorAt, st = standAt;
        if (fl == null || st == null) { floorAt = null; return; }
        if (!open(fl.x(), fl.y(), fl.z())) {
            moveGoal = new GoalNear(st.x(), st.y(), st.z(), 0);
            moveWant = floorFor;
            BARITONE.pathTo(moveGoal);
            moveTicks = 0;
            floorAt = null;
            return;
        }
        if (++floorTicks > 80) { warn("Couldn't put the scaffold block down at {} {} {}.", fl.x(), fl.y(), fl.z()); floorAt = null; return; }
        if (BARITONE.isActive()) BARITONE.stop();
        ItemData sc = com.aquarius.mc.item.ItemRegistry.REGISTRY.get(cfg.scaffoldItem);
        if (sc == null || !ensureHeld(sc.id())) return;
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        Direction face = null;
        for (Direction d : Direction.values()) {
            int nx = fl.x() - d.x(), ny = fl.y() - d.y(), nz = fl.z() - d.z();
            if (!clickable(nx, ny, nz, d) || interactive(nx, ny, nz)) continue;
            double cx = fl.x() + 0.5 - d.x() * 0.5, cy = fl.y() + 0.5 - d.y() * 0.5, cz = fl.z() + 0.5 - d.z() * 0.5;
            if ((ex - cx) * d.x() + (ey - cy) * d.y() + (ez - cz) * d.z() <= 0.05) continue;
            face = d;
            break;
        }
        double tx = fl.x() + 0.5 - (face != null ? face.x() * 0.5 : 0), ty = fl.y() + 0.5 - (face != null ? face.y() * 0.5 : 0),
            tz = fl.z() + 0.5 - (face != null ? face.z() * 0.5 : 0);
        float yaw = (float) Math.toDegrees(Math.atan2(-(tx - ex), tz - ez));
        float pitch = (float) -Math.toDegrees(Math.atan2(ty - ey, Math.hypot(tx - ex, tz - ez)));
        boolean ok = INPUTS.submit(InputRequest.builder().owner(this).priority(ACTION_PRIORITY).yaw(yaw).pitch(pitch).build())
            != com.aquarius.feature.player.InputRequestFuture.rejected;
        if (!ok || floorTicks < 3 || floorTicks % 10 != 3) return;
        if (Math.abs(BOT.getLastYaw() - yaw) % 360 > 2 && Math.abs(Math.abs(BOT.getLastYaw() - yaw) % 360 - 360) > 2) return;
        if (face != null) {
            BOT.getInteractions().placeAgainst(fl.x() - face.x(), fl.y() - face.y(), fl.z() - face.z(), face,
                (float) (0.5 + face.x() * 0.5), (float) (0.5 + face.y() * 0.5), (float) (0.5 + face.z() * 0.5));
        } else {
            BOT.getInteractions().emitAirPlace(fl.x(), fl.y(), fl.z(), Direction.UP, 0.5f, 0.5f, 0.5f);
        }
    }

    /**
     * Pipelined placing: plain blocks go out without a turn or a settle each, as many in a tick as the budget allows
     * (2b2t: about 9 at once, then 1 a tick; neither checks the look), and are checked when the server answers.
     * True when it's busy (placed, waiting for answers, switching item); false to let the one-at-a-time path run.
     */
    private boolean fastTick(Config.Client.Extra.Litematica cfg, BuildPlan p, boolean walking) {
        int timeout = Math.max(cfg.settleTicks, 4) + 12;
        for (var it = fastPending.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Placement c = e.getKey();
            if (p.done(c)) { it.remove(); fastHow.remove(c); placedCount++; fastOk++; unplaceableFrom.remove(c); continue; }
            if (p.wrongBlock(c) || p.needsToggle(c)) { it.remove(); slowOnly.add(c); continue; }   // the careful path fixes it
            if (fastClock - e.getValue() > timeout) {                                            // rejected / lost
                it.remove();
                fastLate++;
                fastTokens = Math.min(fastTokens, -2);    // the server turned one down: let its budget recover
                dbg("fast: no answer for " + c.entry() + " @" + c.x() + "," + c.y() + "," + c.z() + " (" + fastHow.remove(c) + ")");
                if (fastFails.merge(c, 1, Integer::sum) >= 2) slowOnly.add(c);
            }
        }
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        double reachSq = (cfg.reach + 0.9) * (cfg.reach + 0.9);       // rough cut; the click distance is checked below
        // the server measures from where it last saw us: keep a margin, more while still moving
        double moved = Math.abs(ex - fastLastX) + Math.abs(ey - fastLastY) + Math.abs(ez - fastLastZ);
        fastLastX = ex; fastLastY = ey; fastLastZ = ez;
        boolean moving = walking || moved > 0.03;
        double fastReach = cfg.reach - 0.15;
        // a held-item change (hotbar pick / inventory click) can still be on its way: places with it would go out
        // with the old item, so wait until the hand has been the same for a few ticks
        var hs = CACHE.getPlayerCache().getPlayerInventory().get(36 + CACHE.getPlayerCache().getHeldItemSlot());
        int heldKey = CACHE.getPlayerCache().getHeldItemSlot() * 100_000 + (hs == null ? 0 : hs.getId());
        if (heldKey != fastHeldKey) { fastHeldKey = heldKey; fastHeldSince = fastClock; }
        boolean handSettled = fastClock - fastHeldSince >= cfg.fastHandTicks && !INVENTORY.hasActiveRequest();
        boolean deferred = false;
        var heldStack = CACHE.getPlayerCache().getPlayerInventory().get(36 + CACHE.getPlayerCache().getHeldItemSlot());
        List<Placement> batch = new ArrayList<>();
        List<PlacementSolver.Click> clicks = new ArrayList<>();
        ItemData other = null;
        int room = (int) Math.floor(fastTokens);
        int inHand = heldStack == null || heldStack == Container.EMPTY_STACK ? 0 : heldStack.getAmount();
        room = Math.min(room, inHand);           // a place past the end of the stack does nothing
        for (Placement c : p.layerCells()) {
            if (batch.size() >= Math.max(room, 1)) break;
            if (fastPending.containsKey(c) || slowOnly.contains(c)) continue;
            ItemData it = c.entry().placeItem();
            if (it == null || !haveItem(it)) continue;
            double dx = c.x() + 0.5 - ex, dy = c.y() + 0.5 - ey, dz = c.z() + 0.5 - ez;
            if (dx * dx + dy * dy + dz * dz > reachSq) continue;
            Recipe r = firstRecipe(c);
            if (r == null || r.rule() != PlacementSolver.LookRule.NONE || r.mode() != PlacementSolver.FaceMode.ANY || r.clicks() != 1) continue;
            if (recipesFor(c).size() != 1 || p.wrongBlock(c)) continue;
            if (insideBot(c.x(), c.y(), c.z())) continue;
            PlacementSolver.Click k = aim(r, c);
            if (k == null || needsSneak(c, k)) continue;
            double cd = clickDistance(k, c, ex, ey, ez);
            if (cd > fastReach) continue;
            if (moving && cd > cfg.reach - 0.6) { deferred = true; continue; }   // moving: only the nearer ones
            if (!isItem(heldStack, it.id())) { if (other == null) other = it; continue; }
            if (closesUsIn(p, c)) continue;
            batch.add(c);
            clicks.add(k);
        }
        if (!batch.isEmpty() && !handSettled) return true;
        if (!batch.isEmpty()) dbg("fast: batch " + batch.size() + " (budget " + String.format("%.1f", fastTokens) + ", in hand " + inHand
            + ", hand settled " + (fastClock - fastHeldSince) + "t)" + (moving ? " moving" : ""));
        if (walking) { if (batch.isEmpty() || room < 1) return false; }
        else if (batch.isEmpty() && deferred) { if (BARITONE.isActive()) BARITONE.stop(); return true; }
        if (batch.isEmpty()) {
            if (other != null && fastPending.isEmpty()) {           // nothing for the held item: switch, then go on
                if (BARITONE.isActive()) BARITONE.stop();
                ensureHeld(other.id());
                return true;
            }
            return !fastPending.isEmpty();       // wait for the answers before walking off / the careful path
        }
        if (room < 1) return true;               // over budget this tick: wait for it to refill
        if (!walking && BARITONE.isActive()) BARITONE.stop();
        look(clicks.get(0));
        for (int i = 0; i < batch.size(); i++) {
            Placement c = batch.get(i);
            PlacementSolver.Click k = clicks.get(i);
            if (k.neighbour()) {
                BOT.getInteractions().placeAgainst(c.x() - k.face().x(), c.y() - k.face().y(), c.z() - k.face().z(),
                    k.face(), k.cx(), k.cy(), k.cz());
                neighbourPlaced++;
            } else if (BOT.getInteractions().emitAirPlace(c.x(), c.y(), c.z(), k.face(), k.cx(), k.cy(), k.cz())) {
                airPlaced++;
            } else break;                        // yielded to auto-totem: the rest next tick
            fastPending.put(c, fastClock);
            fastLastSend = fastClock;
            if (CONFIG.client.extra.litematica.debug) {
                double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
                fastHow.put(c, String.format("%s %s batch %d/%d, %.2f away, feet %.2f,%.2f,%.2f%s", k.neighbour() ? "neighbour" : "air",
                    k.face(), i + 1, batch.size(), clickDistance(k, c, px, py + EYE, pz), px, py, pz, BOT.isOnGround() ? "" : " airborne"));
            }
            fastTokens -= 1;
            fastSent++;
        }
        return true;
    }

    /** A plain block the pipelined path places: any face, no facing, one click, one way to place it. */
    private static boolean fastEligible(Placement c) {
        Recipe r = firstRecipe(c);
        return r != null && r.rule() == PlacementSolver.LookRule.NONE && r.mode() == PlacementSolver.FaceMode.ANY && r.clicks() == 1
            && recipesFor(c).size() == 1;
    }

    /**
     * Where to stand for pipelined placing: a spot near {@code want} (floor under it, room for the bot, not an open build
     * cell) that has {@code want} and as many other open plain cells of this layer in reach as possible, so each stop
     * places a big batch instead of walking cell to cell. Null if there's no such spot (the usual stand goal then).
     */
    private @Nullable GoalNear fastStand(Config.Client.Extra.Litematica cfg, BuildPlan p, Placement want) {
        List<Placement> open = new ArrayList<>();
        for (Placement c : p.layerCells()) {
            if (slowOnly.contains(c) || fastPending.containsKey(c) || !fastEligible(c)) continue;
            ItemData it = c.entry().placeItem();
            if (it == null || !haveItem(it)) continue;
            if (Math.abs(c.x() - want.x()) > 9 || Math.abs(c.z() - want.z()) > 9) continue;
            open.add(c);
        }
        double r = cfg.reach - 0.5, rSq = r * r;
        BlockPos f = playerFeet();
        int bx = 0, by = 0, bz = 0, best = 0;
        double bestD = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) for (int dy = -3; dy <= 2; dy++) {
            int sx = want.x() + dx, sy = want.y() + dy, sz = want.z() + dz;
            if (!clickable(sx, sy - 1, sz) || !open(sx, sy, sz) || !open(sx, sy + 1, sz)) continue;
            Placement here = p.at(sx, sy, sz), above = p.at(sx, sy + 1, sz);
            if (here != null && !p.done(here) || above != null && !p.done(above)) continue;
            double ex = sx + 0.5, ey = sy + EYE, ez = sz + 0.5;
            double wx = want.x() + 0.5 - ex, wy = want.y() + 0.5 - ey, wz = want.z() + 0.5 - ez;
            if (wx * wx + wy * wy + wz * wz > rSq) continue;
            int n = 0;
            for (Placement c : open) {
                double cx = c.x() + 0.5 - ex, cy = c.y() + 0.5 - ey, cz = c.z() + 0.5 - ez;
                if (cx * cx + cy * cy + cz * cz > rSq) continue;
                if (c.x() == sx && c.z() == sz && (c.y() == sy || c.y() == sy + 1)) continue;   // where it'd stand
                n++;
            }
            double d = Math.abs(sx - f.x()) + Math.abs(sz - f.z()) + Math.abs(sy - f.y()) * 2;
            if (n > best || n == best && d < bestD) { best = n; bestD = d; bx = sx; by = sy; bz = sz; }
        }
        if (best == 0) return null;
        dbg("fast: standing at " + bx + "," + by + "," + bz + " for " + best + " cell(s)");
        return new GoalNear(bx, by, bz, 0);
    }

    /**
     * Elytra travel: when the spot to stand at is well above (or far from) the bot, fly there instead of pillaring /
     * bridging with scaffold. Picks a landing spot near {@code want} with open sky above it.
     */
    private boolean tryFly(Config.Client.Extra.Litematica cfg, BuildPlan p, Placement want, GoalNear goal) {
        if (System.currentTimeMillis() < flyAgainAt || !BuildFlight.canFly()) return false;
        BlockPos f = playerFeet();
        int rise = goal.y() - f.y();
        double h = Math.hypot(goal.x() - f.x(), goal.z() - f.z());
        if (rise < cfg.elytraMinRise && rise > -cfg.elytraMinRise - 2 && h < cfg.elytraMinDistance) return false;
        if (!skyAbove(f, goal.y() + 6)) return false;                                         // room to take off
        int[] spot = landSpot(cfg, p, want.x(), want.y(), want.z(), goal.x(), goal.y(), goal.z(), true);
        if (spot == null) { dbg("elytra: no open spot to land near " + want.x() + "," + want.y() + "," + want.z()); return false; }
        boolean floor = !clickable(spot[0], spot[1] - 1, spot[2]);
        if (floor && countItem(cfg.scaffoldItem) == 0) return false;
        if (BARITONE.isActive()) BARITONE.stop();
        moveGoal = null;
        info("Flying to {} {} {} ({} up, {} across{}).", spot[0], spot[1], spot[2], rise, (int) h, floor ? ", landing on a scaffold block" : "");
        flight.begin(spot[0], spot[1], spot[2], floor, cfg.scaffoldItem, cfg.elytraSwapBack);
        return true;
    }

    /** Cleanup: fly to within reach of a scaffold block that's well above / below / far away (no new scaffold for it). */
    private boolean flyToRemove(BuildPlan p, BlockPos b) {
        var cfg = CONFIG.client.extra.litematica;
        if (System.currentTimeMillis() < flyAgainAt || !BuildFlight.canFly()) return false;
        BlockPos f = playerFeet();
        int rise = b.y() - f.y();
        double h = Math.hypot(b.x() - f.x(), b.z() - f.z());
        if (Math.abs(rise) < cfg.elytraMinRise && h < cfg.elytraMinDistance) return false;
        if (!skyAbove(f, b.y() + 6)) return false;
        int[] spot = landSpot(cfg, p, b.x(), b.y(), b.z(), b.x(), b.y(), b.z(), false);
        if (spot == null) return false;
        if (BARITONE.isActive()) BARITONE.stop();
        info("Flying to {} {} {} to remove the scaffold at {} {} {}.", spot[0], spot[1], spot[2], b.x(), b.y(), b.z());
        flight.begin(spot[0], spot[1], spot[2], false, cfg.scaffoldItem, cfg.elytraSwapBack);
        return true;
    }

    // ---- elytra travel for the storage legs (LitematicaSupply)

    boolean flying() { return flight.active(); }

    void flightTick() { flight.tick(); }

    /**
     * Fly to near {@code t} (a storage area / chest) when it's far away; true if a flight started. Lands on open
     * ground with a floor, within a few blocks of it.
     */
    boolean flyNear(BlockPos t) {
        var cfg = CONFIG.client.extra.litematica;
        if (!cfg.elytraTravel || flight.active() || System.currentTimeMillis() < flyAgainAt || !BuildFlight.canFly()) return false;
        BlockPos f = playerFeet();
        double h = Math.hypot(t.x() - f.x(), t.z() - f.z());
        if (h < cfg.elytraMinDistance && Math.abs(t.y() - f.y()) < cfg.elytraMinRise) return false;
        int[] best = null;
        double bd = Double.MAX_VALUE;
        for (int r = 2; r <= 6 && best == null; r++)
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                int sx = t.x() + dx, sz = t.z() + dz;
                if (!World.isChunkLoadedBlockPos(sx, sz)) continue;
                for (int sy = t.y() + 3; sy >= t.y() - 6; sy--) {
                    if (!clickable(sx, sy - 1, sz) || !open(sx, sy, sz) || !open(sx, sy + 1, sz)) continue;
                    // not a one-block pit (between chests, say): a glide lands within about half a block
                    if (!open(sx + 1, sy, sz) || !open(sx - 1, sy, sz) || !open(sx, sy, sz + 1) || !open(sx, sy, sz - 1)) continue;
                    boolean sky = true;
                    for (int up = 2; up <= 14 && sky; up++) if (!open(sx, sy + up, sz)) sky = false;
                    if (!sky) break;
                    double d = Math.abs(dx) + Math.abs(dz) + Math.abs(sy - t.y());
                    if (d < bd) { bd = d; best = new int[]{sx, sy, sz}; }
                    break;
                }
            }
        // not loaded yet (far away): fly to above it and come down on whatever is there
        if (best == null && !World.isChunkLoadedBlockPos(t.x(), t.z())) best = new int[]{t.x() + 2, t.y(), t.z() + 2};
        if (best == null || !skyAbove(f, Math.max(f.y(), best[1]) + 6)) return false;
        if (BARITONE.isActive()) BARITONE.stop();
        info("Flying to {} {} {} ({} blocks away).", best[0], best[1], best[2], (int) h);
        flight.begin(best[0], best[1], best[2], false, cfg.scaffoldItem, cfg.elytraSwapBack);
        return true;
    }

    /** Open column over the bot from head height up to {@code toY} (the climb goes nearly straight up). */
    private static boolean skyAbove(BlockPos f, int toY) {
        for (int y = f.y() + 2; y <= Math.max(toY, f.y() + 4); y++) if (!open(f.x(), y, f.z())) return false;
        return true;
    }

    /** A feet block near {@code want}, within reach of it, with two open cells, open sky above and either a floor or room for one. */
    private int @Nullable [] landSpot(Config.Client.Extra.Litematica cfg, BuildPlan p, int wantX, int wantY, int wantZ,
                                      int goalX, int goalY, int goalZ, boolean allowFloor) {
        double r = cfg.reach - 0.5, rSq = r * r;
        int[] best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) for (int dy = -3; dy <= 2; dy++) {
            int sx = wantX + dx, sy = wantY + dy, sz = wantZ + dz;
            if (!open(sx, sy, sz) || !open(sx, sy + 1, sz)) continue;
            Placement here = p.at(sx, sy, sz), above = p.at(sx, sy + 1, sz);
            if (here != null && !p.done(here) || above != null && !p.done(above)) continue;
            boolean hasFloor = clickable(sx, sy - 1, sz);
            if (!hasFloor && !allowFloor) continue;
            if (sx == wantX && sz == wantZ && sy - 1 == wantY) continue;     // standing on the block it's here to break
            if (!hasFloor) {
                Placement fl = p.at(sx, sy - 1, sz);
                if (fl != null || !open(sx, sy - 1, sz)) continue;           // don't put scaffold in a build cell
            }
            boolean sky = true;
            for (int up = 2; up <= 7 && sky; up++) {
                Placement c = p.at(sx, sy + up, sz);
                if (!open(sx, sy + up, sz) || c != null && !p.done(c) && up <= 3) sky = false;
            }
            if (!sky) continue;
            double ex = sx + 0.5, ey = sy + EYE, ez = sz + 0.5;
            double wx = wantX + 0.5 - ex, wy = wantY + 0.5 - ey, wz = wantZ + 0.5 - ez;
            if (wx * wx + wy * wy + wz * wz > rSq) continue;
            if (wantX == sx && wantZ == sz && (wantY == sy || wantY == sy + 1)) continue;
            double score = (hasFloor ? 0 : 6) + Math.abs(sx - goalX) + Math.abs(sz - goalZ) + Math.abs(sy - goalY)
                - (sy >= wantY ? 1 : 0);
            if (score < bestScore) { bestScore = score; best = new int[]{sx, sy, sz}; }
        }
        return best;
    }

    /** Pipelined-placing counters for status: sent, confirmed, timed out (rejected), waiting. */
    public String fastStats() {
        return fastSent + " sent, " + fastOk + " confirmed, " + fastLate + " rejected, " + fastPending.size() + " waiting";
    }

    /** First open cell of the current layer (sweep order) we hold the item for and can reach from here. */
    private @Nullable Placement pickReachable(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        double reachSq = cfg.reach * cfg.reach;
        for (Placement c : p.layerCells()) {
            ItemData it = c.entry().placeItem();
            if (it == null || !haveItem(it)) continue;
            double dx = c.x() + 0.5 - ex, dy = c.y() + 0.5 - ey, dz = c.z() + 0.5 - ez;
            if (dx * dx + dy * dy + dz * dz > reachSq) continue;
            if (insideBot(c.x(), c.y(), c.z())) continue;          // can't place into our own hitbox
            if (fastPending.containsKey(c)) continue;              // sent, waiting for the server's answer
            Recipe fr = firstRecipe(c);
            if (fr != null && aimFrom(fr, c, ex, ey - EYE, ez) == null) continue;   // not from here
            if (closesUsIn(p, c)) continue;                         // it'd box the bot in: place it from outside later
            return c;
        }
        return null;
    }

    /**
     * Lesson from the autocrafter (the bot walled itself in with glass and had to be dug out): refuse a placement
     * that leaves the bot with no way out of the build — unless it's already boxed in (then refusing only stalls).
     */
    private boolean closesUsIn(BuildPlan p, Placement c) {
        BlockPos f = playerFeet();
        if (Math.abs(c.x() - f.x()) > 6 || Math.abs(c.z() - f.z()) > 6 || c.y() < f.y() - 1) return false;   // can't enclose us
        if (EscapeCheck.trapped(p, f.x(), f.y(), f.z(), false, 0, 0, 0)) return false;
        boolean trap = EscapeCheck.trapped(p, f.x(), f.y(), f.z(), true, c.x(), c.y(), c.z());
        if (trap) {
            dbg("not placing " + c.entry() + " @" + c.x() + "," + c.y() + "," + c.z() + ": it would box us in");
            trapRefused.add(c);
        }
        return trap;
    }

    /**
     * Where to stand to place {@code c}. The orientation comes from a separate rotation, so any side works; only the
     * clicked face has to face the bot (Grim PositionPlace). That matters for blocks whose state comes from the clicked
     * face (shulker boxes / rods / hoppers / wall mounts: that face's side; sideways logs: east-west or north-south of
     * it; trapdoor bottoms: above it). {@code tries} widens the search and alternates sides.
     */
    private GoalNear standGoal(Config.Client.Extra.Litematica cfg, Placement c, int tries) {
        Recipe r = firstRecipe(c);
        int range = cfg.approachRange + (tries > 2 ? 1 : 0);
        BuildPlan bp = plan;
        if (trapRefused.contains(c) && bp != null && tries % 2 == 1) {
            return new GoalNear(c.x(), Math.min(bp.maxY() + 1, c.y() + 4), c.z(), 4);   // from on top, outside the pocket
        }
        if (r != null && singleLook.contains(c)) {
            // single-look fallback: stand where looking at it gives the facing (a furnace facing east: from its east)
            int back = 2 + (tries > 2 ? 1 : 0);
            Direction look = switch (r.rule()) {
                case HORIZONTAL, NEAREST, DOWNWARD, UPWARD -> r.dir();
                case ROTATION16 -> {
                    double yaw = Math.toRadians(r.seg() * 22.5 - r.segOffset());
                    double dx = -Math.sin(yaw), dz = Math.cos(yaw);
                    yield Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? Direction.EAST : Direction.WEST) : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
                }
                default -> null;
            };
            if (r.rule() == PlacementSolver.LookRule.DOWNWARD || r.rule() == PlacementSolver.LookRule.ROTATION16) {
                return new GoalNear(c.x() - (look != null && look.getAxis().isHorizontal() ? look.x() : 0), c.y() + 1,
                    c.z() - (look != null && look.getAxis().isHorizontal() ? look.z() : 0), 1);    // above it, looking down
            }
            if (look != null && look.getAxis().isHorizontal()) return new GoalNear(c.x() - look.x() * back, c.y(), c.z() - look.z() * back, 2);
            if (look == Direction.UP || r.rule() == PlacementSolver.LookRule.UPWARD) return new GoalNear(c.x(), c.y() - 3, c.z(), 4);
            if (look == Direction.DOWN) return new GoalNear(c.x(), c.y() + 1, c.z(), 2);
        }
        if (r != null) {
            Direction need = switch (r.mode()) {
                case EXACT -> r.face();
                case AXIS -> r.face().getAxis().isHorizontal() ? (tries % 2 == 0 ? r.face().invert() : r.face())
                    : (tries % 2 == 0 ? Direction.DOWN : Direction.UP);     // upright: click its top or bottom
                case UP_ONLY -> Direction.UP;
                default -> null;
            };
            if (need != null) {
                if (need.getAxis().isHorizontal()) {
                    int dy = switch (tries % 4) { case 2 -> 2; case 3 -> 3; case 0 -> -1; default -> 0; };
                    return new GoalNear(c.x() + need.x() * 2, c.y() + dy, c.z() + need.z() * 2, 3);
                }
                if (need == Direction.UP) return new GoalNear(c.x(), c.y() + 1, c.z(), 2);   // eyes above its top
                return new GoalNear(c.x(), c.y() - 3, c.z(), 2);                            // eyes below its bottom
            }
        }
        // anywhere the cell is within reach: feet within ~3.5 of the block under it (eyes level with it); later
        // tries move the centre up / down in case the pathfinder can't get to that height
        int dy = switch (tries) { case 2 -> 0; case 3 -> 2; case 4 -> 3; default -> -1; };
        return new GoalNear(c.x(), c.y() + dy, c.z(), Math.max(range * range, 12));
    }

    /** Ways to place {@code c}; a double-chest half whose partner is already down joins exactly that chest. */
    private static List<Recipe> recipesFor(Placement c) {
        TargetState t = c.target();
        if (t == null) return List.of();
        Direction pd = BuildPlan.chestPartnerDir(t);
        if (pd != null && singleChestAt(c.x() + pd.x(), c.y(), c.z() + pd.z(), t) && !chestAutoJoin(c)) {
            return List.of(PlacementSolver.chestPair(pd));
        }
        return PlacementSolver.recipes(t);
    }

    private static boolean singleChestAt(int x, int y, int z, TargetState t) {
        int id = BuildPlan.worldState(x, y, z);
        Block b = BuildPlan.worldBlock(id);
        return b != null && b.name().equals(t.blockName()) && "single".equals(TargetState.propOf(id, b, "type"))
            && t.prop("facing").equals(TargetState.propOf(id, b, "facing"));
    }

    /**
     * Second half of a pair placed WITHOUT sneaking, letting vanilla join it on its own: it looks clockwise of its
     * facing first (that's where a left half's partner is), then counter-clockwise (a right half's). Safe when that
     * search can only find our partner — far fewer constraints on where the bot stands than the sneak-click join.
     */
    private static boolean chestAutoJoin(Placement c) {
        TargetState t = c.target();
        if (t == null) return false;
        Direction pd = BuildPlan.chestPartnerDir(t);
        if (pd == null || !singleChestAt(c.x() + pd.x(), c.y(), c.z() + pd.z(), t)) return false;
        if ("left".equals(t.prop("type"))) return true;
        Direction cw = pd.invert();               // a right half's clockwise side is opposite its partner
        return !singleChestAt(c.x() + cw.x(), c.y(), c.z() + cw.z(), t);
    }

    private static @Nullable Recipe firstRecipe(Placement c) {
        TargetState t = c.target();
        if (t == null) return null;
        List<Recipe> rs = recipesFor(c);
        Integer learned = CONFIG.client.extra.litematica.learnedRecipes.get(t.toString());
        int i = learned != null && learned < rs.size() ? learned : 0;
        return rs.isEmpty() ? null : rs.get(i);
    }

    private static boolean insideBot(int x, int y, int z) {
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        return x + 1 > px - 0.3 && x < px + 0.3 && y + 1 > py && y < py + 1.8 && z + 1 > pz - 0.3 && z < pz + 0.3;
    }

    private void begin(Placement c) {
        clearCurrent();
        current = c;
        TargetState t = c.target();
        recipes = recipesFor(c);
        Integer learned = t != null ? CONFIG.client.extra.litematica.learnedRecipes.get(t.toString()) : null;
        recipeIdx = learned != null && learned < recipes.size() ? learned : 0;
        step = Step.SELECT;
    }

    private void placementTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        Placement c = current;
        if (c == null) return;
        if (recipes.isEmpty()) { p.skip(c); clearCurrent(); return; }
        Recipe r = recipes.get(recipeIdx);
        stepTicks++;
        if (step != lastStep) {
            dbg(step + " " + c.entry() + " @" + c.x() + "," + c.y() + "," + c.z() + " recipe#" + recipeIdx + " " + r);
            lastStep = step;
        }
        switch (step) {
            case SELECT -> {
                if (p.done(c)) { finish(c, true); return; }
                if (p.wrongBlock(c) && !p.needsToggle(c)) {
                    String there = World.getBlock(c.x(), c.y(), c.z()).name();
                    if (there.equals(cfg.scaffoldItem)) warn("Scaffold found in build cell {} {} {} (wants {}); breaking it.", c.x(), c.y(), c.z(), c.entry());
                    startBreak(c);
                    return;
                }
                ItemData it = c.entry().placeItem();
                if (it == null || !haveItem(it)) { clearCurrent(); return; }   // ran out mid-way: back to planning
                if (!ensureHeld(it.id())) {
                    dbg("waiting to hold " + it.name() + " for " + c.entry() + " @" + c.x() + "," + c.y() + "," + c.z());
                    if (stepTicks > 60) clearCurrent();
                    return;
                }
                if (BARITONE.isActive()) BARITONE.stop();
                click = aim(r, c);
                if (click == null) {             // picked as reachable but no way to click it: don't loop on it forever
                    dbg("no click for " + c.entry() + " from here");
                    if (unplaceableFrom.merge(c, 1, Integer::sum) > 12) {
                        warn("Can't find a way to place {} at {} {} {}; skipping it for now.", c.entry(), c.x(), c.y(), c.z());
                        p.skip(c);
                        unreachableSkipped.add(c);
                    }
                    clearCurrent();
                    return;
                }
                orient(click);
                step = Step.ROTATE;
                stepTicks = 0;
            }
            case ROTATE -> {                     // the turn reaches the server with the next movement packet
                if (click == null) { clearCurrent(); return; }
                orient(click);
                if (stepTicks >= 2) { step = Step.PLACE; stepTicks = 0; }
            }
            case PLACE -> {
                // face + cursor come from where we stand now (PositionPlace); the orientation from the rotation the
                // server already has, which must satisfy the recipe's look rule
                PlacementSolver.Click k = aim(r, c);
                if (k == null) { clearCurrent(); return; }
                if (!r.rotationOk(BOT.getLastYaw(), BOT.getLastPitch())) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    if (++turns > 6) {
                        dbg("orientation rotation not applied; re-planning");
                        if (unplaceableFrom.merge(c, 1, Integer::sum) > 8) { p.skip(c); unreachableSkipped.add(c); }
                        clearCurrent();
                        return;
                    }
                    click = k;                   // drifted / turn didn't go out: turn again first
                    orient(k);
                    step = Step.ROTATE;
                    stepTicks = 0;
                    return;
                }
                if (needsSneak(c, k) != needsSneak(c, click)) {
                    if (++turns > 6) { clearCurrent(); return; }
                    click = k;
                    orient(k);
                    step = Step.ROTATE;
                    stepTicks = 0;
                    return;
                }
                click = k;
                // the look at what we click must go out in this tick's movement packet (Grim RotationPlace checks the
                // rotation right after the place): if another module owns this tick's input, don't place yet
                if (!look(k)) { dbg("look request rejected; holding the place"); return; }
                dbg(String.format("place face=%s cur=%.2f,%.2f,%.2f sent=%.1f/%.1f look=%.1f/%.1f split=%s %s",
                    k.face(), k.cx(), k.cy(), k.cz(), BOT.getLastYaw(), BOT.getLastPitch(), k.yaw(), k.pitch(), k.split(),
                    k.neighbour() ? "neighbour" : "air"));
                if (k.neighbour()) {             // click the block behind, like a normal client
                    BOT.getInteractions().placeAgainst(c.x() - k.face().x(), c.y() - k.face().y(), c.z() - k.face().z(),
                        k.face(), k.cx(), k.cy(), k.cz());
                    neighbourPlaced++;
                } else if (!BOT.getInteractions().emitAirPlace(c.x(), c.y(), c.z(), k.face(), k.cx(), k.cy(), k.cz())) {
                    dbg("airplace yielded");
                    return;
                } else {
                    airPlaced++;
                }
                if (k.split()) splitPlaced++;
                clicksDone++;
                fastTokens -= 1;                 // the server's budget is shared with the pipelined path
                step = Step.SETTLE;
                stepTicks = 0;
            }
            case SETTLE -> {
                if (click != null) look(click);
                if (stepTicks < cfg.settleTicks) return;
                TargetState t = c.target();
                int id = BuildPlan.worldState(c.x(), c.y(), c.z());
                Block b = BuildPlan.worldBlock(id);
                if (t == null || p.done(c)) { finish(c, true); return; }
                if (b != null && b.id() == t.block().id() && clicksDone < r.clicks()) {
                    step = Step.PLACE;           // double slab, snow layers, pickles...: click into it again
                    stepTicks = 0;
                    return;
                }
                if (click != null && !click.neighbour()) noteStray(c, click);
                if (t.matches(id, b, false)) {
                    step = Step.TOGGLE;
                    stepTicks = 0;
                    return;
                }
                if (b != null && b.id() == t.block().id()) {
                    dbg("got facing=" + TargetState.propOf(id, b, "facing") + " half=" + TargetState.propOf(id, b, "half")
                        + " axis=" + TargetState.propOf(id, b, "axis") + " type=" + TargetState.propOf(id, b, "type")
                        + " rotation=" + TargetState.propOf(id, b, "rotation"));
                    // right block, wrong state (orientation): break it and place it again. First the same way but with a
                    // single look that itself gives the facing (walking to the side it needs, the conservative way);
                    // only if that is wrong too, the next way of placing it
                    if (cfg.fixMistakes && !singleLook.contains(c)) {
                        singleLook.add(c);
                        dbg("wrong state; retrying with a single look");
                        startBreak(c);
                        return;
                    }
                    if (cfg.fixMistakes && recipeIdx + 1 < recipes.size()) {
                        recipeIdx++;
                        startBreak(c);
                        return;
                    }
                    warn("Placed {} at {} {} {} but couldn't get its exact state; taking it out and leaving the cell empty.", t, c.x(), c.y(), c.z());
                    breakAndSkip(c);
                    return;
                }
                if (b == null || b.isAir() || BLOCK_DATA.isReplaceable(id)) {    // rejected / lagged
                    // An airplace into a cell the SERVER already holds a block in lands on the far side (cell + face):
                    // don't fire a retry until we're sure the first one didn't go through late.
                    if (stepTicks < cfg.settleTicks + 20) return;
                    if (click != null && !click.neighbour()) noteStray(c, click);
                    if (++attempts > cfg.maxPlaceRetries) {
                        warn("Skipping {} at {} {} {} after {} attempts.", t, c.x(), c.y(), c.z(), attempts);
                        p.skip(c);
                        clearCurrent();
                        return;
                    }
                    clicksDone = 0;
                    step = Step.SELECT;
                    stepTicks = 0;
                    return;
                }
                startBreak(c);                   // something else is there: clear it, then place
            }
            case TOGGLE -> {
                click = null;                    // a toggle is a plain right-click: never sneaking (that would skip it)
                TargetState t = c.target();
                int id = BuildPlan.worldState(c.x(), c.y(), c.z());
                Block b = BuildPlan.worldBlock(id);
                if (t == null || b == null || t.pendingToggle(id, b) == null) { finish(c, true); return; }
                if (stepTicks < cfg.settleTicks) return;
                if (++toggles > ("note".equals(t.pendingToggle(id, b)) ? 26 : 6)) {
                    warn("Couldn't set {} on {} at {} {} {}; leaving it.", t.pendingToggle(id, b), t, c.x(), c.y(), c.z());
                    p.accept(c);
                    finish(c, false);
                    return;
                }
                // right-click the placed block with the MAIN hand (vanilla only runs a block's own click action for it)
                PlacementSolver.Click k = new PlacementSolver.Recipe(Direction.UP, PlacementSolver.FaceMode.ANY,
                    PlacementSolver.LookRule.NONE, null, 0, 0f, 1).clickFrom(
                    CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY() + EYE, CACHE.getPlayerCache().getZ(), c.x(), c.y(), c.z());
                if (k == null) { p.accept(c); finish(c, false); return; }
                look(k);
                if (stepTicks < cfg.settleTicks + 2) { toggles--; return; }
                BOT.getInteractions().ghostUseItemOn(c.x(), c.y(), c.z(), k.face(), org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand.MAIN_HAND);
                stepTicks = 0;
            }
            case BREAK -> {
                int id = BuildPlan.worldState(c.x(), c.y(), c.z());
                Block b = BuildPlan.worldBlock(id);
                boolean clear = b == null || b.isAir() || BLOCK_DATA.isReplaceable(id);
                if (clear) {
                    if (clearTicks++ == 3 && !BARITONE.isActive()) BARITONE.pickup();   // get the dropped block back
                    if (clearTicks < 6 || clearTicks < 40 && BARITONE.isActive()) return;
                    if (BARITONE.isActive()) BARITONE.stop();
                    if (skipAfterBreak) {
                        skipAfterBreak = false;
                        p.skip(c);
                        unreachableSkipped.add(c);
                        clearCurrent();
                        return;
                    }
                    fixedCount++;
                    clicksDone = 0;
                    step = Step.SELECT;
                    stepTicks = 0;
                    return;
                }
                if (BARITONE.isActive() && stepTicks < BREAK_TIMEOUT_TICKS) return;
                if (stepTicks >= BREAK_TIMEOUT_TICKS) {
                    warn("Couldn't clear {} {} {}; skipping.", c.x(), c.y(), c.z());
                    p.skip(c);
                    clearCurrent();
                } else if (!BARITONE.isActive() && stepTicks % 40 == 0) {
                    breakAt(new BlockPos(c.x(), c.y(), c.z()), true);   // the break request ended without clearing it
                }
            }
        }
    }

    /**
     * Lesson from the autocrafter: an airplace whose cell the server sees as occupied (a late earlier place, our cache
     * behind) puts the block in the next cell over, on the side of the clicked face. Check that cell: if it now holds
     * what we were placing and the schematic wants something else there, remember it — it's broken at the end.
     */
    private void noteStray(Placement c, PlacementSolver.Click k) {
        int x = c.x() + k.face().x(), y = c.y() + k.face().y(), z = c.z() + k.face().z();
        TargetState t = c.target();
        if (t == null) return;
        Block there = World.getBlock(x, y, z);
        if (there.id() != t.block().id()) return;
        BuildPlan p = plan;
        Placement at = p != null ? p.at(x, y, z) : null;
        if (at != null && at.target() != null && at.target().block().id() == there.id()) return;   // belongs there
        long key = ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
        if (strays.add(key)) warn("Misplaced {} at {} {} {} (airplace landed a cell over); it'll be removed.", t.blockName(), x, y, z);
    }

    private boolean skipAfterBreak = false;

    private void breakAndSkip(Placement c) {
        int id = BuildPlan.worldState(c.x(), c.y(), c.z());
        Block b = BuildPlan.worldBlock(id);
        BuildPlan p = plan;
        if (b == null || b.isAir() || BLOCK_DATA.isReplaceable(id)) {
            if (p != null) { p.skip(c); unreachableSkipped.add(c); }
            clearCurrent();
            return;
        }
        skipAfterBreak = true;
        clicksDone = 0;
        clearTicks = 0;
        step = Step.BREAK;
        stepTicks = 0;
        MovementHelper.BREAK_VETO = null;
        breakAt(new BlockPos(c.x(), c.y(), c.z()), true);
        MovementHelper.BREAK_VETO = this::vetoBreak;
    }

    private void startBreak(Placement c) {
        if (breaks.merge(c, 1, Integer::sum) > 3) {      // never grind through materials on one stubborn cell
            warn("Broke and re-placed {} at {} {} {} three times; taking it out and leaving the cell empty.", c.entry(), c.x(), c.y(), c.z());
            breakAndSkip(c);
            return;
        }
        clicksDone = 0;
        clearTicks = 0;
        step = Step.BREAK;
        stepTicks = 0;
        MovementHelper.BREAK_VETO = null;    // the break target is a build cell; the veto is for pathing only
        breakAt(new BlockPos(c.x(), c.y(), c.z()), true);
        MovementHelper.BREAK_VETO = this::vetoBreak;
    }

    private void finish(Placement c, boolean ok) {
        TargetState t = c.target();
        if (ok && t != null && recipeIdx > 0) CONFIG.client.extra.litematica.learnedRecipes.put(t.toString(), recipeIdx);
        if (ok) placedCount++;
        unplaceableFrom.remove(c);
        clearCurrent();
    }

    private PlacementSolver.@Nullable Click aim(Recipe r, Placement c) {
        return aimFrom(r, c, CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY(), CACHE.getPlayerCache().getZ());
    }

    /**
     * The click for {@code c} from feet (px,py,pz). Two things Grim measures that the plain solver doesn't know about:
     * a sneaking player's eyes are lower (1.27, so aim and reach are worked out from there, or the look misses
     * — RotationPlace — / the click is too far — FarPlace), and a neighbour click is measured to the block behind,
     * which can be a block further away than the cell (fall back to airplace when that's out of reach).
     */
    private PlacementSolver.@Nullable Click aimFrom(Recipe r, Placement c, double px, double py, double pz) {
        double reach = CONFIG.client.extra.litematica.reach;
        boolean single = singleLook.contains(c);
        PlacementSolver.Click k = r.clickFrom(px, py + EYE, pz, c.x(), c.y(), c.z(), single, probe());
        double eye = EYE;
        if (k != null && needsSneak(c, k)) {
            eye = SNEAK_EYE;
            k = r.clickFrom(px, py + eye, pz, c.x(), c.y(), c.z(), single, probe());
            if (k != null && !needsSneak(c, k)) k = r.clickFrom(px, py + EYE, pz, c.x(), c.y(), c.z(), single, null);
        }
        if (k != null && clickDistance(k, c, px, py + eye, pz) > reach) {
            k = r.clickFrom(px, py + eye, pz, c.x(), c.y(), c.z(), single, null);              // airplace, nearer
            if (k != null && clickDistance(k, c, px, py + eye, pz) > reach) k = null;
        }
        return k;
    }

    /** Eyes to the clicked point (on the cell, or on the block behind it for a neighbour click). */
    private static double clickDistance(PlacementSolver.Click k, Placement c, double ex, double ey, double ez) {
        int qx = c.x(), qy = c.y(), qz = c.z();
        if (k.neighbour()) { qx -= k.face().x(); qy -= k.face().y(); qz -= k.face().z(); }
        double dx = qx + k.cx() - ex, dy = qy + k.cy() - ey, dz = qz + k.cz() - ez;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Neighbour-click candidates for the solver (null = airplace only). */
    private PlacementSolver.@Nullable NeighbourProbe probe() {
        return CONFIG.client.extra.litematica.neighbourClick ? (x, y, z, f) -> clickable(x, y, z, f) && !interactive(x, y, z) : null;
    }

    /** A block it can place against: a solid full cube that isn't replaced when clicked (ones that open / toggle on
     *  a click — barrels, crafters, dispensers... — are clicked while sneaking, so vanilla places instead). */
    static boolean clickable(int x, int y, int z) { return clickable(x, y, z, Direction.UP); }

    /**
     * Face {@code face} of the block at (x,y,z) can be placed against: the block isn't replaced by a click, and its
     * collision shape reaches that face of the cell (so Grim's PositionPlace plane and our cursor are where we think:
     * a hopper's top, any face of a full cube — not a chest's inset sides or lowered lid).
     */
    static boolean clickable(int x, int y, int z, Direction face) {
        int id = World.getBlockStateId(x, y, z);
        Block b = BuildPlan.worldBlock(id);
        if (b == null || b.isAir() || BLOCK_DATA.isReplaceable(id) || World.isFluid(b)) return false;
        if (BLOCK_DATA.isShapeFullBlock(id)) return true;
        var boxes = BLOCK_DATA.getCollisionBoxesFromBlockStateId(id);
        if (boxes == null || boxes.isEmpty()) return false;
        double minX = 1, minY = 1, minZ = 1, maxX = 0, maxY = 0, maxZ = 0;
        for (var cb : boxes) {
            minX = Math.min(minX, cb.minX()); minY = Math.min(minY, cb.minY()); minZ = Math.min(minZ, cb.minZ());
            maxX = Math.max(maxX, cb.maxX()); maxY = Math.max(maxY, cb.maxY()); maxZ = Math.max(maxZ, cb.maxZ());
        }
        boolean full = minX <= 1e-4 && minY <= 1e-4 && minZ <= 1e-4 && maxX >= 1 - 1e-4 && maxY >= 1 - 1e-4 && maxZ >= 1 - 1e-4;
        return full;                       // union spans the whole cell: every face plane is the cell's
    }

    /** True if clicking the block at (x,y,z) would open / toggle it (so the click must be made sneaking). */
    static boolean interactive(int x, int y, int z) {
        Block b = World.getBlock(x, y, z);
        String n = b.name();
        for (String i : INTERACTIVE) if (n.contains(i)) return true;
        return false;
    }

    private static final String[] INTERACTIVE = {
        "chest", "barrel", "hopper", "furnace", "smoker", "dispenser", "dropper", "shulker_box", "crafter", "crafting_table",
        "door", "gate", "lever", "button", "repeater", "comparator", "note_block", "_bed", "anvil", "enchanting", "grindstone",
        "loom", "stonecutter", "cartography", "smithing", "lectern", "bell", "cake", "beacon", "brewing", "daylight",
        "jukebox", "respawn_anchor", "sign", "campfire", "composter", "cauldron", "bookshelf", "decorated_pot", "flower_pot",
        "redstone_wire", "command_block", "structure_block", "jigsaw", "vault", "trial_spawner", "beehive", "bee_nest"};

    /** Look at the click point (Grim's RotationPlace checks the rotation right after a place hits the block). */
    private boolean look(PlacementSolver.Click k) {
        return INPUTS.submit(InputRequest.builder().owner(this).priority(ACTION_PRIORITY).input(sneakInput()).yaw(k.yaw()).pitch(k.pitch()).build())
            != com.aquarius.feature.player.InputRequestFuture.rejected;
    }

    /** Turn to the orientation rotation (the server orients the placed block by the rotation it has at the place). */
    private void orient(PlacementSolver.Click k) {
        INPUTS.submit(InputRequest.builder().owner(this).priority(ACTION_PRIORITY).input(sneakInput()).yaw(k.oyaw()).pitch(k.opitch()).build());
    }

    /** Chests are placed sneaking, so they only ever join the chest we mean them to (see PlacementSolver.chestPair). */
    private com.aquarius.feature.player.@Nullable Input sneakInput() {
        Placement c = current;
        TargetState t = c != null ? c.target() : null;
        if (t == null) return null;
        if (step == Step.TOGGLE) return null;
        return needsSneak(c, click) ? com.aquarius.feature.player.Input.builder().sneaking(true).build() : null;
    }

    private static boolean needsSneak(Placement c, PlacementSolver.@Nullable Click k) {
        TargetState t = c.target();
        if (t != null && (t.blockName().equals("chest") || t.blockName().equals("trapped_chest"))) return !chestAutoJoin(c);
        return k != null && k.neighbour() && interactive(c.x() - k.face().x(), c.y() - k.face().y(), c.z() - k.face().z());
    }

    boolean haveItemNamed(String name) {
        return findInInv(s -> matchesName(s, name)) != -1;
    }

    void startBreakAt(BlockPos pos) {
        var veto = MovementHelper.BREAK_VETO;
        MovementHelper.BREAK_VETO = null;
        breakAt(pos, true);
        MovementHelper.BREAK_VETO = veto;
    }

    private boolean haveItem(ItemData it) {
        return findInInv(s -> matchesName(s, it.name())) != -1;
    }

    /** Get item {@code itemId} into the main hand. True once it's held; false while a swap is in flight. */
    boolean ensureHeld(int itemId) {
        var pc = CACHE.getPlayerCache();
        var inv = pc.getPlayerInventory();
        int heldSlot = 36 + pc.getHeldItemSlot();
        if (isItem(inv.get(heldSlot), itemId)) return true;
        if (INVENTORY.hasActiveRequest()) return false;
        for (int s = 36; s <= 44; s++) {
            if (isItem(inv.get(s), itemId)) { submitInv(new SetHeldItem(s - 36)); return false; }
        }
        for (int s = 9; s <= 35; s++) {
            if (isItem(inv.get(s), itemId)) {
                int button = hotbarButtonForSwap();
                submitInv(new MoveToHotbarSlot(s, MoveToHotbarAction.from(button)), new SetHeldItem(button));
                return false;
            }
        }
        return false;
    }

    /** A hotbar slot to pull a material into: an empty one, else 1-5 (0/6/8 are the pathfinder's tool + scaffold). */
    private int hotbarButtonForSwap() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 37; s <= 41; s++) if (inv.get(s) == Container.EMPTY_STACK) return s - 36;
        for (int s = 36; s <= 44; s++) if (inv.get(s) == Container.EMPTY_STACK) return s - 36;
        int held = CACHE.getPlayerCache().getHeldItemSlot();
        return held >= 1 && held <= 5 ? held : 1;
    }

    private static boolean isItem(@Nullable ItemStack s, int id) {
        return s != null && s != Container.EMPTY_STACK && s.getId() == id;
    }

    void submitInv(InventoryAction... actions) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(actions).priority(ACTION_PRIORITY).build());
    }

    // ---------------------------------------------------------------- out of material

    private void outOfMaterial(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        // first: a carried shulker that has it, else a trip to the storage chests
        if (supply.begin(p)) {
            if (BARITONE.isActive()) BARITONE.stop();
            moveGoal = null;
            phase = Phase.SUPPLY;
            return;
        }
        Map<String, Integer> need = new LinkedHashMap<>();
        Set<String> layer = p.layerItems();
        for (Schematic.MaterialEntry m : p.remainingMaterials()) {
            if (layer.contains(m.item()) && countInInv(s -> matchesName(s, m.item())) == 0) need.put(m.item(), m.count());
        }
        if (need.isEmpty()) { visitedContainers.clear(); return; }      // nothing actually missing: re-plan
        if ("continue".equalsIgnoreCase(cfg.onMissing)) {
            int n = 0;
            for (String item : need.keySet()) n += p.skipMissing(item, Integer.MAX_VALUE);
            alertMissing(need, "kept building without them (" + n + " blocks left as gaps)");
            visitedContainers.clear();
            return;
        }
        missing = need;
        phase = Phase.MISSING;
        pauseReason = "out of materials";
        if (BARITONE.isActive()) BARITONE.stop();
        alertMissing(need, "paused. `litematica skip <n>` skips the next n missing blocks and keeps going, "
            + "`litematica skip all` skips all of them, `litematica start` resumes after a refill");
    }

    private Set<String> missingItems(BuildPlan p) {
        if (!missing.isEmpty()) return missing.keySet();
        Set<String> out = new HashSet<>();
        for (String item : p.layerItems()) if (countInInv(s -> matchesName(s, item)) == 0) out.add(item);
        return out;
    }

    private void alertMissing(Map<String, Integer> need, String what) {
        StringBuilder sb = new StringBuilder();
        need.forEach((k, v) -> sb.append(k).append(" ×").append(v).append('\n'));
        warn("Out of {} — {}", String.join(", ", need.keySet()), what);
        inGameAlertActivePlayer("<yellow>Litematica out of materials: " + String.join(", ", need.keySet()));
        discordNotification(Embed.builder()
            .title("Out of materials")
            .description("Still needed for the rest of the build:\n" + sb + "\nThe bot " + what + ".")
            .errorColor());
    }

    // ---------------------------------------------------------------- cleanup + complete

    private final Set<Long> preexistingOther = new HashSet<>();
    private final Set<String> buildMaterials = new HashSet<>();

    private void snapshotScaffold(BuildPlan p) {
        preexistingScaffold.clear();
        preexistingOther.clear();
        buildMaterials.clear();
        Schematic sc = schematic;
        if (sc != null) for (Schematic.MaterialEntry m : sc.materials()) buildMaterials.add(m.item());
        boolean fresh = p.doneCount() == 0;
        for (int x = p.minX(); x <= p.maxX(); x++)
            for (int y = p.minY(); y <= p.maxY(); y++)
                for (int z = p.minZ(); z <= p.maxZ(); z++) {
                    if (p.at(x, y, z) != null) continue;
                    Block b = World.getBlock(x, y, z);
                    if (b.isAir() || World.isFluid(b)) continue;
                    if (fresh || !buildMaterials.contains(b.name())) preexistingOther.add(pack(x, y, z));
                }
        if (p.doneCount() > 0) return;
        String scaffold = CONFIG.client.extra.litematica.scaffoldItem;
        for (int x = p.minX() - 2; x <= p.maxX() + 2; x++)
            for (int y = p.minY() - 2; y <= p.maxY() + 3; y++)
                for (int z = p.minZ() - 2; z <= p.maxZ() + 2; z++)
                    if (World.getBlock(x, y, z).name().equals(scaffold)) preexistingScaffold.add(pack(x, y, z));
    }

    private static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private final Set<Long> schematicOther = new HashSet<>();

    private void beginCleanup(BuildPlan p) {
        schematicOther.clear();
        Schematic sc = schematic;
        if (sc != null) for (var o : sc.extras().others()) schematicOther.add(pack(p.minX() + o.x(), p.minY() + o.y(), p.minZ() + o.z()));
        cleanupQueue.clear();
        for (long k : strays) {                  // misplaced blocks first (they may matter to the circuit)
            int x = (int) (k >> 38), z = (int) ((k << 26) >> 38), y = (int) ((k << 52) >> 52);
            if (!World.getBlock(x, y, z).isAir()) cleanupQueue.add(new BlockPos(x, y, z));
        }
        queueScaffold(p);
        for (int y = p.maxY(); y >= p.minY(); y--)
            for (int x = p.minX(); x <= p.maxX(); x++)
                for (int z = p.minZ(); z <= p.maxZ(); z++) {
                    if (p.at(x, y, z) != null || preexistingOther.contains(pack(x, y, z)) || schematicOther.contains(pack(x, y, z))) continue;
                    Block b = World.getBlock(x, y, z);
                    if (b.isAir() || World.isFluid(b) || !buildMaterials.contains(b.name())) continue;
                    BlockPos bp = new BlockPos(x, y, z);
                    if (!cleanupQueue.contains(bp)) { cleanupQueue.add(bp); warn("Removing stray {} at {} {} {}.", b.name(), x, y, z); }
                }
        if (cleanupQueue.isEmpty()) { finishOrFinalPass(p); return; }
        info("Build placed; removing {} scaffold block(s).", cleanupQueue.size());
        phase = Phase.CLEANUP;
        cleaning = null;
    }

    private int cleanupSweeps = 0;
    private boolean finalPassDone = false;

    private void queueScaffold(BuildPlan p) {
        String scaffold = CONFIG.client.extra.litematica.scaffoldItem;
        boolean all = CONFIG.client.extra.litematica.removeScaffold;
        for (int y = p.maxY() + 3; y >= p.minY() - 2; y--)
            for (int x = p.minX() - 2; x <= p.maxX() + 2; x++)
                for (int z = p.minZ() - 2; z <= p.maxZ() + 2; z++) {
                    if (preexistingScaffold.contains(pack(x, y, z))) continue;
                    if (!World.getBlock(x, y, z).name().equals(scaffold)) continue;
                    Placement at = p.at(x, y, z);
                    boolean inCell = at != null && at.target() != null && !at.target().blockName().equals(scaffold);
                    if (inCell || all && at == null) cleanupQueue.add(new BlockPos(x, y, z));
                }
    }

    private void finishOrFinalPass(BuildPlan p) {
        if (++cleanupSweeps < 4) {
            queueScaffold(p);
            if (!cleanupQueue.isEmpty()) { info("Removing {} more scaffold block(s).", cleanupQueue.size()); phase = Phase.CLEANUP; return; }
        }
        if (!finalPassDone && p.doneCount() < p.total()) {
            finalPassDone = true;
            info("Final pass over {} block(s) still not right.", p.total() - p.doneCount());
            extrasDone = false;
            p.unskipAll();
            unplaceableFrom.clear();
            breaks.clear();
            MovementHelper.PLACE_VETO = this::vetoPlace;
            phase = Phase.BUILD;
            return;
        }
        complete(p);
    }

    private boolean approaching = false;

    private void cleanupTick(BuildPlan p) {
        if (flight.active()) {                   // flying to scaffold that's high up / far away
            flight.tick();
            if (!flight.active()) {
                cleanTicks = 0;
                if (flight.state == BuildFlight.State.FAILED) flyAgainAt = System.currentTimeMillis() + 15_000;
            }
            return;
        }
        if (cleaning != null && approaching) {
            cleanTicks++;
            double dx = cleaning.x() + 0.5 - CACHE.getPlayerCache().getX(), dy = cleaning.y() + 0.5 - CACHE.getPlayerCache().getY() - EYE,
                dz = cleaning.z() + 0.5 - CACHE.getPlayerCache().getZ();
            boolean near = BOT.isOnGround() && Math.sqrt(dx * dx + dy * dy + dz * dz) <= CONFIG.client.extra.litematica.reach - 0.5;
            if (!near && BARITONE.isActive() && cleanTicks < PATH_TIMEOUT_TICKS) return;
            if (BARITONE.isActive()) BARITONE.stop();
            approaching = false;
            cleanTicks = 0;
            if (!near) { warn("Couldn't get to {} {} {} to remove it.", cleaning.x(), cleaning.y(), cleaning.z()); cleaning = null; return; }
            var veto = MovementHelper.BREAK_VETO;
            MovementHelper.BREAK_VETO = null;
            breakAt(cleaning, true);
            MovementHelper.BREAK_VETO = veto;
            return;
        }
        if (cleaning != null) {
            boolean gone = World.getBlock(cleaning.x(), cleaning.y(), cleaning.z()).isAir();
            cleanTicks++;
            if (!gone && (BARITONE.isActive() || cleanTicks < 40) && cleanTicks < BREAK_TIMEOUT_TICKS * 2) return;
            cleaning = null;
            if (BARITONE.isActive()) BARITONE.stop();
        }
        if (BOT.isOnGround()) {
            BlockPos f = playerFeet();
            String sc = CONFIG.client.extra.litematica.scaffoldItem;
            int ux = f.x(), uy = f.y() - 1, uz = f.z();
            if (World.getBlock(ux, uy, uz).name().equals(sc) && !preexistingScaffold.contains(pack(ux, uy, uz))
                && p.at(ux, uy, uz) == null && !World.getBlock(ux, uy - 1, uz).isAir()) {
                BlockPos under = new BlockPos(ux, uy, uz);
                cleanupQueue.remove(under);
                cleanupQueue.addFirst(under);
            }
        }
        if (cleanupQueue.isEmpty()) { finishOrFinalPass(p); return; }
        cleaning = cleanupQueue.removeFirst();
        cleanTicks = 0;
        double ddx = cleaning.x() + 0.5 - CACHE.getPlayerCache().getX(), ddy = cleaning.y() + 0.5 - CACHE.getPlayerCache().getY() - EYE,
            ddz = cleaning.z() + 0.5 - CACHE.getPlayerCache().getZ();
        if (Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz) > CONFIG.client.extra.litematica.reach - 0.5) {
            approaching = true;
            if (CONFIG.client.extra.litematica.elytraTravel) {
                if (flyToRemove(p, cleaning)) return;
                // flying builds: don't pillar up from the ground just to take scaffold down
                if (cleaning.y() - playerFeet().y() >= CONFIG.client.extra.litematica.elytraMinRise) {
                    warn("Leaving the scaffold at {} {} {}: too high to walk to and can't fly there from here.", cleaning.x(), cleaning.y(), cleaning.z());
                    approaching = false;
                    cleaning = null;
                    return;
                }
            }
            BARITONE.pathTo(new GoalNear(cleaning.x(), cleaning.y() - 1, cleaning.z(), 4));
            return;
        }
        var veto = MovementHelper.BREAK_VETO;
        MovementHelper.BREAK_VETO = null;
        breakAt(cleaning, true);
        MovementHelper.BREAK_VETO = veto;
    }

    private void complete(BuildPlan p) {
        phase = Phase.COMPLETE;
        if (BARITONE.isActive()) BARITONE.stop();
        disarmPathing();
        int skipped = p.skippedCount();
        info("Placement methods: {} against a neighbour block, {} airplaced ({} with a separate facing turn).",
            neighbourPlaced, airPlaced, splitPlaced);
        if (fastSent > 0) info("Pipelined: {}.", fastStats());
        if (extras.total() > 0) info("Extras: {} sign(s), {} item frame(s), {} water/waterlogged done; {} not right.",
            extras.textDone, extras.frameDone, extras.waterDone, extras.left());
        String msg = "Build complete: " + placedCount + " placed" + (fixedCount > 0 ? ", " + fixedCount + " corrected" : "")
            + (skipped > 0 ? ", " + skipped + " left as gaps (skipped)" : "") + ".";
        info(msg);
        inGameAlertActivePlayer("<green>Litematica " + msg);
        discordNotification(Embed.builder().title("Build complete").description(msg).successColor());
        series.onComplete(placedCount);
        if (series.active() && supply.beginReturn()) {
            phase = Phase.RETURN;
            armPathing();
        }
    }

    // ---------------------------------------------------------------- restock (nearby chests / placed shulkers)

    private void beginRestock(BuildPlan p) {
        Set<String> need = new HashSet<>();
        for (Schematic.MaterialEntry m : p.remainingMaterials()) need.add(m.item());
        neededItems = need;
        if (neededItems.isEmpty()) return;
        phase = Phase.RESTOCK;
        restockPhase = RestockPhase.FIND;
        restockStepTicks = 0;
        restockContainer = null;
        restockGoal = null;
    }

    private void restockTick(Config.Client.Extra.Litematica cfg, BuildPlan p) {
        switch (restockPhase) {
            case FIND -> {
                BlockPos c = nearestUnvisitedContainer(cfg);
                if (c == null) { phase = Phase.BUILD; return; }           // build tick decides: more stock or missing
                restockContainer = c;
                visitedContainers.add(c);
                restockGoal = pathToNear(c);
                restockPhase = RestockPhase.PATH;
                restockStepTicks = 0;
            }
            case PATH -> {
                if (arrivedAt(restockGoal)) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(restockContainer);
                    restockPhase = RestockPhase.OPEN;
                    restockStepTicks = 0;
                } else if (++restockStepTicks > PATH_TIMEOUT_TICKS) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    restockPhase = RestockPhase.FIND;
                }
            }
            case OPEN -> {
                if (openContainer() != null) {
                    restockPhase = RestockPhase.WITHDRAW;
                    restockStepTicks = 0;
                } else if (++restockStepTicks > OPEN_TIMEOUT_TICKS) {
                    restockPhase = RestockPhase.FIND;
                }
            }
            case WITHDRAW -> {
                Container c = openContainer();
                if (c == null) { restockPhase = RestockPhase.FIND; return; }
                if (emptyMainSlots() <= 1) { closeContainer(); restockPhase = RestockPhase.CLOSE; restockStepTicks = 0; return; }
                int slot = findContainerSlot(c, this::isNeeded);
                if (slot < 0) { closeContainer(); restockPhase = RestockPhase.CLOSE; restockStepTicks = 0; return; }
                shiftClick(c, slot);
            }
            case CLOSE -> {
                if (openContainer() == null) {
                    phase = Phase.BUILD;
                    restockPhase = RestockPhase.FIND;
                } else if (++restockStepTicks > OPEN_TIMEOUT_TICKS) {
                    closeContainer();
                }
            }
        }
    }

    private @Nullable BlockPos nearestUnvisitedContainer(Config.Client.Extra.Litematica cfg) {
        int fy = playerFeet().y();
        List<BlockPos> all = findBlocks(cfg.restockRadius, fy - cfg.restockVerticalRange, fy + cfg.restockVerticalRange,
            n -> isRestockContainerName(cfg, n));
        BuildPlan p = plan;
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos b : all) {
            if (visitedContainers.contains(b)) continue;
            if (p != null && p.at(b.x(), b.y(), b.z()) != null) continue;   // part of the build itself
            double d = distToBot(b);
            if (d < bestD) { bestD = d; best = b; }
        }
        return best;
    }

    private boolean isRestockContainerName(Config.Client.Extra.Litematica cfg, String name) {
        if (cfg.restockFromChests && isContainerBlockName(name)) return true;
        return cfg.restockFromShulkers && name.endsWith("shulker_box");
    }

    private boolean isNeeded(ItemStack s) {
        String n = itemName(s);
        return n != null && (neededItems.contains(n) || n.equals(CONFIG.client.extra.litematica.scaffoldItem));
    }

    // ---------------------------------------------------------------- ProxyBridge "open apps"

    private List<BridgeWaypoint> waypoints() {
        BuildPlan p = plan;
        if (p == null || phase == Phase.IDLE) return List.of();
        var cfg = CONFIG.client.extra.litematica;
        String dim = World.getCurrentDimension().name();
        List<BridgeWaypoint> out = new ArrayList<>();
        out.add(new BridgeWaypoint("lite_origin", "Build Origin", dim,
            cfg.originX, cfg.originY, cfg.originZ, BridgeWaypoint.COLOR_GREEN, 0));
        for (Placement pl : p.upcoming(MAX_WAYPOINTS)) {
            out.add(new BridgeWaypoint("lite_" + pl.x() + "_" + pl.y() + "_" + pl.z(), "Block", dim,
                pl.x(), pl.y(), pl.z(), BridgeWaypoint.COLOR_AQUA, 0));
        }
        return out;
    }

    private void onBridgeStart(ServerSession session, BridgeProtocol.Reader r) {
        try {
            String file = r.readString();
            if (r.hasRemaining()) {
                var cfg = CONFIG.client.extra.litematica;
                cfg.originX = r.readInt();
                cfg.originY = r.readInt();
                cfg.originZ = r.readInt();
                cfg.originSet = true;
            }
            String err = load(file);
            if (err == null) err = start();
            if (err != null) warn("Bridge litematica/start rejected: {}", err);
        } catch (Exception e) {
            warn("Failed to handle bridge litematica/start", e);
        }
    }
}
