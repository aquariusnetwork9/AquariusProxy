package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.CloseContainer;
import com.aquarius.feature.inventory.actions.DropItem;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.inventory.actions.ShiftClick;
import com.aquarius.feature.inventory.util.InventoryUtil;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.miner.LightMap;
import com.aquarius.feature.miner.Weapon;
import com.aquarius.feature.pathfinder.Baritone;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.util.RotationUtils;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.feature.sorter.PackPlan;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.food.FoodData;
import com.aquarius.mc.food.FoodRegistry;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.Module;
import com.aquarius.util.config.ConfigLoans;
import com.aquarius.util.math.MathHelper;
import com.aquarius.util.timer.Timer;
import com.aquarius.util.timer.Timers;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.DropItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;
import static com.aquarius.Globals.MODULE;
import com.aquarius.util.RequestFuture;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.AreaAnchor;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.AreaMode;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.MineMode;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.OreTool;

public class AquariusMiner extends Module implements Job {
    private static final int ACTION_PRIORITY = 3000;

    private final Timer mineTimer = Timers.tickTimer();
    private final Timer junkTimer = Timers.tickTimer();
    private final Timer depositTimer = Timers.tickTimer();

    private int startCX, startCZ;
    private int sx, sz, sdx, sdz, segLen, segRemaining, segsDone;
    private int curCX, curCZ;

    private boolean areaLimited = false;
    private int areaMinX, areaMaxX, areaMinZ, areaMaxZ;
    private int gridCxMin, gridCxMax, gridCzMin, gridCzMax;
    private int areaChunksTotal, areaChunksDone;
    private int curLayerTopY = 0;
    private boolean finishAfterStore = false;

    private final java.util.Set<String> oreKeepSet = new java.util.HashSet<>();
    private int oreEmptyStreak = 0;
    private static final int ORE_DONE_STREAK = 3;
    private boolean wasAlive = true;

    private boolean cavePushed = false;
    private int savedMaxFall;
    private boolean savedParkour, savedParkourPlace, savedDiagDescend, savedDiagAscend, savedSprint;

    private volatile boolean reanchorRequested = false;

    private boolean areaActive = false;
    private boolean sawActive = false;
    private int clearTicks = 0;

    private final java.util.List<int[]> subBoxes = new java.util.ArrayList<>();
    private int subBoxIdx = 0;
    private int subBoxRetries = 0;

    private boolean legitActive = false;
    private @Nullable BlockPos legitBreakPos = null;
    private int legitBreakTicks = 0;
    private int legitRepathTicks = 0;
    private long legitRepathTarget = Long.MIN_VALUE;
    private final java.util.Set<Long> legitSkip = new java.util.HashSet<>();
    private static final int LEGIT_BREAK_TICKS = 20 * 12;
    private static final int LEGIT_REPATH_TICKS = 20 * 8;
    private static final int LEGIT_SCAN_REACH_CHECKS = 32;
    private boolean paused = false;
    private boolean hazardPaused = false;
    private boolean complete = false;

    private boolean collecting = false;
    private int collectTargetId = -1;
    private int collectTargetTicks = 0;
    private int collectIdleTicks = 0;
    private boolean collectSteppedCloser = false;
    private static final int COLLECT_IDLE_TICKS = 20;
    private int collectTotalTicks = 0;
    private final java.util.Set<Integer> collectSkip = new java.util.HashSet<>();
    private static final int COLLECT_ITEM_TICKS = 20 * 8;

    private boolean lighting = false;
    private boolean lightThenNextBox = false;
    private LightMap.@Nullable Box lightBox = null;
    private @Nullable BlockPos lightSpot = null;
    private int lightTicks = 0;
    private int lightStood = 0;
    private int lightHandTicks = 0;
    private int lightsInBox = 0;
    private int lightFails = 0;
    private int lightCheckTicks = 0;
    private boolean saidNoLights = false;
    private final java.util.Set<Long> lightSkip = new java.util.HashSet<>();
    private final java.util.Set<Long> ownLights = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int LIGHT_TIMEOUT_TICKS = 20 * 6;
    private static final int LIGHT_SETTLE_TICKS = 10;
    private static final int MAX_LIGHTS_PER_BOX = 8;
    private static final int MAX_LIGHT_FAILS = 6;

    private static final java.util.Set<EntityType> SKELETONS = java.util.EnumSet.of(EntityType.SKELETON, EntityType.STRAY, EntityType.BOGGED);
    private static final int FIGHT_TIMEOUT_TICKS = 20 * 30;
    private static final int FIGHT_IGNORE_TICKS = 20 * 60;
    private static final int FIGHT_OUT_OF_SIGHT_TICKS = 20 * 2;
    private static final double FIGHT_LEASH = 4;
    private static final double AIM_HEIGHT = 0.6;
    private Weapon weapon = Weapon.NONE;
    private int fightTargetId = -1;
    private int fightTicks = 0;
    private int fightUnseenTicks = 0;
    private int chaseTicks = 0;
    private boolean fightPathPushed = false;
    private boolean savedFightBreak, savedFightPlace, savedFightParkourPlace;
    private int savedFightFall;
    private int ticks = 0;
    private boolean saidNoWeapon = false;
    private final java.util.Map<Integer, Integer> fightIgnore = new java.util.HashMap<>();

    private boolean armed = false;
    private int swapWaitTicks = 0;
    private static final int SWAP_ANSWER_TICKS = 10;
    private ItemStack @Nullable [] hotbarBefore = null;
    private boolean hotbarRestoring = false;
    private int hotbarRestoreTicks = 0;
    private boolean nextBoxAfterRestore = false;

    private boolean tidying = false;
    private int tidyTicks = 0;
    private int tidyCooldown = 0;
    private @Nullable RequestFuture tidyRequest = null;
    private static final int TIDY_COOLDOWN_TICKS = 20 * 5;
    private static final int TIDY_RETRY_TICKS = 20;
    private static final int TIDY_TIMEOUT_TICKS = 40;

    private String restockKeyword = "pickaxe";

    private java.util.List<String> scanLines = new java.util.ArrayList<>();

    private enum StorePhase { FIND_SPOT, PLACE, OPEN, DEPOSIT, CLOSE, BREAK, PICKUP, RESUME }
    private boolean storing = false;
    private StorePhase storePhase = StorePhase.FIND_SPOT;
    private int storeStepTicks = 0;
    private int storeStartEmpty = 0;
    private @Nullable BlockPos storePos = null;
    private @Nullable ItemData storeItem = null;
    private int lastKeepTotal = -1;
    private int depositStall = 0;

    private enum RestockPhase {
        PLACE_ECHEST, OPEN_ECHEST, TAKE_SHULKER, CLOSE_ECHEST,
        PLACE_SHULKER, OPEN_SHULKER, TAKE_TOOL, CLOSE_SHULKER, BREAK_SHULKER, PICKUP_SHULKER,
        REOPEN_ECHEST, RETURN_SHULKER, CLOSE_ECHEST2, BREAK_ECHEST, PICKUP_ECHEST, DONE
    }
    private boolean restocking = false;
    private boolean restockAnyPick = false;
    private boolean toolsUsedUp = false;
    private RestockPhase restockPhase = RestockPhase.PLACE_ECHEST;
    private int restockStepTicks = 0;
    private @Nullable BlockPos restockEchestPos = null;
    private @Nullable BlockPos restockShulkerPos = null;
    private @Nullable ItemData restockEchestItem = null;
    private @Nullable ItemData restockShulkerItem = null;

    private @Nullable BlockPos digPos = null;
    private @Nullable BlockPos digBlock = null;
    private Runnable digThen = () -> { };
    private int digTicks = 0;
    private int digRestTicks = 0;
    private boolean digGaveUp = false;
    private final java.util.Set<Long> digTried = new java.util.HashSet<>();
    private static final int DIG_TIMEOUT_TICKS = 20 * 8;
    private static final int DIG_REST_TICKS = 5;
    private static final int PLACE_AGAIN_TICKS = 40;
    private static final List<String> DIG_NEVER = List.of("shulker_box", "chest", "barrel", "furnace", "smoker", "dispenser",
        "dropper", "crafter", "spawner", "bookshelf", "jukebox", "beacon");

    private enum Supply {
        FOOD("food"), LIGHTS("light");
        private final String label;
        Supply(String label) { this.label = label; }
    }
    private Supply supply = Supply.FOOD;

    private enum SupplyPhase {
        PLACE_ECHEST, OPEN_ECHEST, TAKE_SHULKER, CLOSE_ECHEST,
        PLACE_SHULKER, OPEN_SHULKER, TAKE_ITEMS, CLOSE_SHULKER, BREAK_SHULKER, PICKUP_SHULKER,
        REOPEN_ECHEST, RETURN_SHULKER, CLOSE_ECHEST2, BREAK_ECHEST, PICKUP_ECHEST, DONE
    }
    private boolean supplyRestocking = false;
    private SupplyPhase supplyPhase = SupplyPhase.PLACE_ECHEST;
    private int supplyStepTicks = 0;
    private final java.util.Set<Supply> suppliesUsedUp = java.util.EnumSet.noneOf(Supply.class);
    private int supplyTakeStall = 0;
    private int supplyRetryAt = 0;
    private static final int SUPPLY_RETRY_TICKS = 20 * 30;
    private int lastSupplyCount = -1;
    private @Nullable BlockPos supplyEchestPos = null;
    private @Nullable BlockPos supplyShulkerPos = null;
    private @Nullable ItemData supplyEchestItem = null;
    private @Nullable ItemData supplyShulkerItem = null;

    private enum EchestPhase {
        RELOCATE, PLACE_ECHEST, OPEN_ECHEST, STOCK_EMPTIES, TAKE_EMPTY, CLOSE_ECHEST,
        PLACE_SHULKER, OPEN_SHULKER, FILL_SHULKER, CLOSE_SHULKER, BREAK_SHULKER, PICKUP_SHULKER,
        REOPEN_ECHEST, STORE_FILLED, CLOSE_ECHEST2, BREAK_ECHEST, PICKUP_ECHEST, DONE
    }
    private boolean echestCycle = false;
    private EchestPhase echestPhase = EchestPhase.PLACE_ECHEST;
    private int echestStepTicks = 0;
    private int echestReopens = 0;
    private static final int MAX_ECHEST_REOPENS = 5;
    private boolean dryRunActive = false;
    private boolean echActionPending = false;
    private boolean echBreakIssued = false;
    private int echPlaceRetries = 0;
    private static final int MAX_PLACE_RETRIES = 3;
    private @Nullable BlockPos echAvoidSpot = null;
    private boolean echRelocateForShulker = false;
    private @Nullable GoalNear echRelocateGoal = null;
    private int echRelocateTries = 0;
    private boolean echBreakOverridden = false;
    private boolean echBreakSaved = true;
    private static final int MAX_RELOCATES = 3;
    private static final int RELOCATE_RADIUS = 8;
    private static final int RELOCATE_TIMEOUT_TICKS = 200;
    private boolean echStowOnly = false;
    private int reconnectGrace = 0;
    private static final int RECONNECT_GRACE_TICKS = 100;
    private @Nullable BlockPos echPos = null;
    private @Nullable BlockPos shulkPos = null;
    private @Nullable ItemData echItem = null;
    private @Nullable ItemData shulkItem = null;
    private boolean echestExhausted = false;
    private boolean finishAfterEchest = false;
    private int echFillStall = 0;
    private boolean packChosen = false;
    private @Nullable String packItem = null;
    private boolean packStarted = false;
    private int packedThisStop = 0;
    private static final int MAX_PACKS_PER_STOP = 12;
    private int lastEchCount = -1;

    private enum DepositPhase {
        PATH_TO_DEPOSIT,
        PULL_PLACE, PULL_OPEN, PULL_FILLED, PULL_CLOSE, PULL_BREAK, PULL_PICKUP,
        OPEN_DEPOSIT, DEPOSIT_FILLED, CLOSE_DEPOSIT,
        PATH_TO_SUPPLY, OPEN_SUPPLY, TAKE_EMPTIES, CLOSE_SUPPLY,
        STOCK_PLACE, STOCK_OPEN, STOCK_EMPTIES, STOCK_CLOSE, STOCK_BREAK, STOCK_PICKUP,
        DONE
    }
    private boolean depositing = false;
    private DepositPhase depositPhase = DepositPhase.PATH_TO_DEPOSIT;
    private @Nullable BlockPos depositChest = null;
    private @Nullable GoalNear depositGoal = null;
    private int depositTripTicks = 0;
    private boolean nextDepositLeg = false;
    private boolean nextSupplyLeg = false;
    private boolean finishAfterDeposit = false;
    private boolean tripExtracted = false;
    private boolean tripRefilled = false;
    private int echestFreeAfterExtract = 0;
    private @Nullable BlockPos tripEchPos = null;
    private @Nullable ItemData tripEchItem = null;
    private @Nullable String pendingDepositPause = null;
    private final java.util.List<BlockPos> triedChests = new java.util.ArrayList<>();
    private int depositTripStall = 0;
    private int lastTripCount = -1;

    @Override
    public String jobName() { return "Miner"; }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.aquariusMiner.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, this::onStarting),
            of(ClientBotTick.Stopped.class, e -> { endFight(); dropHotbarRestore(); })
        );
    }

    @Override
    public void onEnable() {
        syncOreConfig();
        pushCaveSettings();
        ownLights.clear();
        saidNoLights = false; saidNoWeapon = false; lightFails = 0;
        resetToStart();
    }

    @Override
    public void onDisable() {
        endFight();
        endLighting();
        dropHotbarRestore();
        stopDigging();
        if (BARITONE.isActive()) BARITONE.stop();
        BARITONE.getMineProcess().cancel();
        oreEmptyStreak = 0;
        wasAlive = true;
        areaActive = false;
        sawActive = false;
        legitActive = false;
        legitBreakPos = null;
        legitSkip.clear();
        storing = false;
        echestCycle = false;
        echestExhausted = false;
        restocking = false;
        supplyRestocking = false;
        suppliesUsedUp.clear();
        supplyRetryAt = 0;
        toolsUsedUp = false;
        depositing = false;
        collecting = false;
        finishAfterDeposit = false;
        finishAfterEchest = false;
        paused = false;
        hazardPaused = false;
        complete = false;
        finishAfterStore = false;
        restoreCaveSettings();
        restoreEchBreak();
    }

    private void pushCaveSettings() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (cavePushed) return;
        var pf = CONFIG.client.extra.pathfinder;
        ConfigLoans.take("miner", "client.extra.pathfinder", pf, "allowSprint", "maxFallHeightNoWater", "allowParkour", "allowParkourPlace", "allowDiagonalDescend", "allowDiagonalAscend");
        savedSprint = pf.allowSprint;
        savedMaxFall = pf.maxFallHeightNoWater;
        savedParkour = pf.allowParkour;
        savedParkourPlace = pf.allowParkourPlace;
        savedDiagDescend = pf.allowDiagonalDescend;
        savedDiagAscend = pf.allowDiagonalAscend;
        if (cfg.sprint) pf.allowSprint = true;
        if (cfg.caveHandling) {
            pf.maxFallHeightNoWater = cfg.maxFallHeight;
            pf.allowParkour = cfg.allowParkour;
            pf.allowParkourPlace = cfg.allowParkourPlace;
            pf.allowDiagonalDescend = cfg.allowDiagonalDescend;
            pf.allowDiagonalAscend = cfg.allowDiagonalAscend;
        }
        cavePushed = true;
        info("Movement: sprint={}, caveHandling={} (maxFall={} parkourPlace={})",
            cfg.sprint, cfg.caveHandling, cfg.maxFallHeight, cfg.allowParkourPlace);
    }

    private void restoreCaveSettings() {
        if (!cavePushed) return;
        var pf = CONFIG.client.extra.pathfinder;
        pf.allowSprint = savedSprint;
        pf.maxFallHeightNoWater = savedMaxFall;
        pf.allowParkour = savedParkour;
        pf.allowParkourPlace = savedParkourPlace;
        pf.allowDiagonalDescend = savedDiagDescend;
        pf.allowDiagonalAscend = savedDiagAscend;
        ConfigLoans.giveBack("miner");
        cavePushed = false;
    }

    private void onStarting(ClientBotTick.Starting event) {
        resetToStart();
        reconnectGrace = RECONNECT_GRACE_TICKS;
        if (BARITONE.isActive()) BARITONE.stop();
    }

    private void resetToStart() {
        Jobs.started(this);
        endFight();
        endLighting();
        fightIgnore.clear();
        int px = MathHelper.floorI(CACHE.getPlayerCache().getX());
        int pz = MathHelper.floorI(CACHE.getPlayerCache().getZ());
        BARITONE.getMineProcess().cancel();
        oreEmptyStreak = 0;
        resolveArea(px >> 4, pz >> 4);
        seedSpiral();
        areaActive = false; sawActive = false; clearTicks = 0; subBoxRetries = 0;
        legitActive = false; legitBreakPos = null; legitBreakTicks = 0; legitRepathTicks = 0; legitRepathTarget = Long.MIN_VALUE; legitSkip.clear();
        storing = false; restocking = false; storePos = null; storeItem = null;
        supplyRestocking = false; suppliesUsedUp.clear(); toolsUsedUp = false; stopDigging(); supplyEchestPos = null; supplyShulkerPos = null;
        echestCycle = false; echestExhausted = false; finishAfterEchest = false; echPos = null; shulkPos = null;
        depositing = false; finishAfterDeposit = false; tripExtracted = false; tripRefilled = false; triedChests.clear();
        collecting = false; collectTargetId = -1; collectSkip.clear();
        restockKeyword = CONFIG.client.extra.aquariusMiner.restockToolKeyword;
        paused = false; hazardPaused = false; complete = false; finishAfterStore = false;
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (areaLimited) {
            info("Starting quarry: {} chunks, X[{}..{}] Z[{}..{}], Y {}..{}",
                areaChunksTotal, areaMinX, areaMaxX, areaMinZ, areaMaxZ, cfg.minY, cfg.maxY);
        } else {
            info("Starting quarry at chunk [{}, {}] (unlimited), Y {}..{}",
                startCX, startCZ, cfg.minY, cfg.maxY);
        }
        runChunkScan();
    }

    private void resolveArea(int startChunkCX, int startChunkCZ) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (cfg.areaMode == AreaMode.LoadedAtStart) {
            int vd = Proxy.getInstance().isConnected() ? CACHE.getChunkCache().getServerViewDistance() : -1;
            if (vd <= 0) {
                areaLimited = false; startCX = startChunkCX; startCZ = startChunkCZ;
                return;
            }
            cfg.corner1X = (startChunkCX - vd) << 4;
            cfg.corner1Z = (startChunkCZ - vd) << 4;
            cfg.corner2X = ((startChunkCX + vd) << 4) + 15;
            cfg.corner2Z = ((startChunkCZ + vd) << 4) + 15;
            cfg.areaMode = AreaMode.Corners;
            com.aquarius.Globals.saveConfigAsync();
            info("Captured loaded area: {} chunks (view distance {}) -> Corners X[{}..{}] Z[{}..{}].",
                (2 * vd + 1) * (2 * vd + 1), vd, cfg.corner1X, cfg.corner2X, cfg.corner1Z, cfg.corner2Z);
        }
        if (cfg.areaMode == AreaMode.ChunksFromStart) {
            areaLimited = true;
            int w = Math.max(1, cfg.areaWidthChunks);
            int l = Math.max(1, cfg.areaLengthChunks);
            if (cfg.areaAnchor == AreaAnchor.Corner) {
                int[] dir = facingExtend();
                if (dir[0] >= 0) { gridCxMin = startChunkCX; gridCxMax = startChunkCX + w - 1; }
                else             { gridCxMax = startChunkCX; gridCxMin = startChunkCX - (w - 1); }
                if (dir[1] >= 0) { gridCzMin = startChunkCZ; gridCzMax = startChunkCZ + l - 1; }
                else             { gridCzMax = startChunkCZ; gridCzMin = startChunkCZ - (l - 1); }
            } else {
                gridCxMin = startChunkCX - (w - 1) / 2; gridCxMax = gridCxMin + w - 1;
                gridCzMin = startChunkCZ - (l - 1) / 2; gridCzMax = gridCzMin + l - 1;
            }
            areaMinX = gridCxMin << 4; areaMaxX = (gridCxMax << 4) + 15;
            areaMinZ = gridCzMin << 4; areaMaxZ = (gridCzMax << 4) + 15;
            startCX = (gridCxMin + gridCxMax) >> 1;
            startCZ = (gridCzMin + gridCzMax) >> 1;
        } else if (cfg.areaMode == AreaMode.Corners) {
            areaLimited = true;
            areaMinX = Math.min(cfg.corner1X, cfg.corner2X);
            areaMaxX = Math.max(cfg.corner1X, cfg.corner2X);
            areaMinZ = Math.min(cfg.corner1Z, cfg.corner2Z);
            areaMaxZ = Math.max(cfg.corner1Z, cfg.corner2Z);
            gridCxMin = areaMinX >> 4; gridCxMax = areaMaxX >> 4;
            gridCzMin = areaMinZ >> 4; gridCzMax = areaMaxZ >> 4;
            startCX = (gridCxMin + gridCxMax) >> 1;
            startCZ = (gridCzMin + gridCzMax) >> 1;
        } else {
            areaLimited = false;
            startCX = startChunkCX; startCZ = startChunkCZ;
        }
    }

    private void resetSpiralStepper() {
        sx = 0; sz = 0; sdx = 1; sdz = 0;
        segLen = 1; segRemaining = 1; segsDone = 0;
        curCX = startCX; curCZ = startCZ;
        subBoxes.clear(); subBoxIdx = 0;
        areaChunksDone = 0;
    }

    private void seedSpiral() {
        resetSpiralStepper();
        curLayerTopY = CONFIG.client.extra.aquariusMiner.maxY;
        areaChunksTotal = areaLimited
            ? (gridCxMax - gridCxMin + 1) * (gridCzMax - gridCzMin + 1)
            : 0;
    }

    private int layerThickness() { return Math.max(1, CONFIG.client.extra.aquariusMiner.layerHeight); }

    private int curLayerBottomY() { return Math.max(CONFIG.client.extra.aquariusMiner.minY, curLayerTopY - layerThickness() + 1); }

    private void runChunkScan() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int topY = cfg.maxY, botY = cfg.minY;
        int x1, z1, x2, z2;
        if (areaLimited) { x1 = areaMinX; z1 = areaMinZ; x2 = areaMaxX; z2 = areaMaxZ; }
        else { int bx = startCX << 4, bz = startCZ << 4; x1 = bx; z1 = bz; x2 = bx + 15; z2 = bz + 15; }

        java.util.HashMap<String, Integer> counts = new java.util.HashMap<>();
        int chunks = 0;
        long budget = 0;
        final long BUDGET_MAX = 16_000_000L;
        for (int cx = (x1 >> 4); cx <= (x2 >> 4); cx++) {
            for (int cz = (z1 >> 4); cz <= (z2 >> 4); cz++) {
                if (!World.isChunkLoadedChunkPos(cx, cz)) continue;
                chunks++;
                int bxMin = Math.max(x1, cx << 4), bxMax = Math.min(x2, (cx << 4) + 15);
                int bzMin = Math.max(z1, cz << 4), bzMax = Math.min(z2, (cz << 4) + 15);
                for (int bx = bxMin; bx <= bxMax; bx++)
                    for (int bz = bzMin; bz <= bzMax; bz++)
                        for (int by = botY; by <= topY; by++) {
                            if (++budget > BUDGET_MAX) { buildScanLines(counts, chunks, botY, topY); return; }
                            var block = World.getBlock(bx, by, bz);
                            if (block.isAir()) continue;
                            counts.merge(block.name(), 1, Integer::sum);
                        }
            }
        }
        buildScanLines(counts, chunks, botY, topY);
    }

    private void buildScanLines(java.util.Map<String, Integer> counts, int chunks, int botY, int topY) {
        java.util.List<java.util.Map.Entry<String, Integer>> blocks = new java.util.ArrayList<>();
        java.util.List<java.util.Map.Entry<String, Integer>> ores = new java.util.ArrayList<>();
        for (var e : counts.entrySet()) (isOreName(e.getKey()) ? ores : blocks).add(e);
        java.util.Comparator<java.util.Map.Entry<String, Integer>> byDesc = (a, b) -> Integer.compare(b.getValue(), a.getValue());
        blocks.sort(byDesc);
        ores.sort(byDesc);

        scanLines = new java.util.ArrayList<>();
        scanLines.add(String.format("Resource scan: %d chunk%s, y%d..%d", chunks, chunks == 1 ? "" : "s", botY, topY));
        scanLines.add("Top blocks:");
        if (blocks.isEmpty()) scanLines.add("  (none)");
        else for (int i = 0; i < Math.min(3, blocks.size()); i++)
            scanLines.add("  " + blocks.get(i).getKey() + "  " + fmtCount(blocks.get(i).getValue()));
        scanLines.add("Top ores:");
        if (ores.isEmpty()) scanLines.add("  (none)");
        else for (int i = 0; i < Math.min(5, ores.size()); i++)
            scanLines.add("  " + ores.get(i).getKey() + "  " + fmtCount(ores.get(i).getValue()));
        printScan();
    }

    public void printScan() {
        if (scanLines.isEmpty()) { info("No scan yet - enable the miner to scan the area."); return; }
        for (String l : scanLines) info(l);
        inGameAlertActivePlayer("<aqua>" + String.join("  |  ", scanLines));
    }

    private boolean isOreName(String n) { return n.contains("_ore") || n.equals("ancient_debris"); }

    private String fmtCount(int n) { return n > 999999 ? "999999+" : Integer.toString(n); }

    private int[] facingExtend() {
        double yaw = Math.toRadians(CACHE.getPlayerCache().getYaw());
        double lx = -Math.sin(yaw);
        double lz = Math.cos(yaw);
        return new int[] { lx >= 0 ? 1 : -1, lz >= 0 ? 1 : -1 };
    }

    private boolean chunkInGrid(int cx, int cz) {
        return cx >= gridCxMin && cx <= gridCxMax && cz >= gridCzMin && cz <= gridCzMax;
    }

    private void onTick(ClientBotTick event) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        ticks++;
        if (!CACHE.getPlayerCache().isAlive()) {
            endFight();
            endLighting();
            dropHotbarRestore();
            stopDigging();
            if (wasAlive && cfg.mineMode == MineMode.OreSearch && !complete && !paused) {
                if (BARITONE.isActive()) BARITONE.stop();
                cancelOreMine();
                complete = true;
                Jobs.failed(this, "the bot died", "");
                endRun("bot died");
            }
            wasAlive = false;
            return;
        }
        wasAlive = true;
        // Wait for the world to load after a reconnect, or a storage cycle finds no blocks and aborts.
        if (reconnectGrace > 0) {
            int cx = MathHelper.floorI(CACHE.getPlayerCache().getX()) >> 4;
            int cz = MathHelper.floorI(CACHE.getPlayerCache().getZ()) >> 4;
            if (!World.isChunkLoadedChunkPos(cx, cz)) return;
            if (--reconnectGrace > 0) return;
            info("World loaded after (re)connect - resuming mining.");
            if (cfg.areaMode == AreaMode.LoadedAtStart) requestReanchor();
        }
        if (reanchorRequested && !storing && !echestCycle && !restocking && !supplyRestocking && !depositing) {
            reanchorRequested = false;
            if (BARITONE.isActive()) BARITONE.stop();
            info("Re-anchoring to a new area (command).");
            resetToStart();
            return;
        }
        if (complete || paused) return;

        // otherwise AntiAFK pushes the bot around next to its containers, also in the ticks the pathfinder leaves free
        if (digPos != null || storing || echestCycle || restocking || supplyRestocking) standStill();
        if (digPos != null) {
            digTick();
            return;
        }
        if (storing) {
            storeTick();
            return;
        }
        if (echestCycle) {
            echestTick();
            return;
        }
        if (restocking) {
            restockTick();
            return;
        }
        if (supplyRestocking) {
            supplyTick();
            return;
        }
        if (depositing) {
            depositTripTick();
            return;
        }
        if (fightTick()) return;
        if (hotbarRestoring) {
            restoreHotbarTick();
            return;
        }
        if (lighting) {
            lightTick();
            return;
        }
        if (collecting) {
            collectTick();
            return;
        }

        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) {
            if (!hazardPaused) {
                hazardPaused = true;
                if (BARITONE.isActive()) BARITONE.stop();
                cancelOreMine();
                areaActive = false; sawActive = false;
                warn("Player within {} blocks - pausing mining.", (int) cfg.playerPauseRange);
                inGameAlertActivePlayer("<yellow>Aquarius Miner paused: player nearby");
                Jobs.waiting(this, "a player is nearby");
            }
            return;
        }
        if (hazardPaused) {
            hazardPaused = false;
            Jobs.started(this);
            info("Clear - resuming mining.");
        }

        boolean invFull = emptyPlayerSlots() <= STORE_RESERVE_SLOTS
            || (cfg.requireFullStacks
                ? !canHoldMoreKeep()
                : emptyMainSlots() <= cfg.freeSlotsBeforeFull);
        if (tidyTick(invFull)) return;
        if (invFull && hasKeepItems()) {
            if (cfg.dropJunk && hotbarHasJunk()) return;
            if (hasEnderChest()) {
                beginEchestCycle();
            } else if (cfg.depositToChests) {
                pauseInvFull("no ender chest (the deposit buffer)");
            } else if (cfg.storageEnabled && hasStorageItem()) {
                beginStore();
            } else {
                pauseInvFull(!cfg.storageEnabled ? "storage disabled" : "no ender chest or storage item");
            }
            return;
        }

        if (cfg.storageEnabled && hasEnderChest() && countInInv(this::isShulkerBox) > 0) {
            beginStowCycle();
            return;
        }

        if (cfg.restockTools && supplyRetryAt <= ticks && toolNeedsRestock() && hasRestockSource() && beginRestock()) return;

        for (Supply what : Supply.values()) {
            if (supplyRetryAt > ticks || suppliesUsedUp.contains(what) || !supplyLow(what) || !hasRestockSource()) continue;
            if (beginSupplyRestock(what)) return;
        }

        if (cfg.mineMode == MineMode.OreSearch) {
            oreMineTick();
            return;
        }
        if (cfg.legitMine) {
            if (legitActive) { legitClearTick(); return; }
            if (!mineTimer.tick(cfg.delayTicks)) return;
            startClear(curCX, curCZ);
            return;
        }
        if (areaActive) {
            if (!sawActive) {
                if (BARITONE.isActive()) {
                    sawActive = true;
                } else if (++clearTicks > 40) {
                    areaActive = false;
                }
                return;
            }
            if (BARITONE.isActive()) {
                if (++clearTicks > cfg.maxClearTicks) {
                    warn("Chunk [{}, {}] sub-box {}/{} timed out after {} ticks.",
                        curCX, curCZ, subBoxIdx + 1, subBoxes.size(), clearTicks);
                    BARITONE.stop();
                    if (retrySubBoxIfDirty(true)) return;
                    afterSubBox();
                }
                return;
            }
            if (retrySubBoxIfDirty(false)) return;
            beginCollect();
            return;
        }

        if (!mineTimer.tick(cfg.delayTicks)) return;
        startClear(curCX, curCZ);
    }

    private void afterSubBox() {
        if (beginLighting(subBoxLightBox(), true)) return;
        nextSubBox();
    }

    private void nextSubBox() {
        subBoxRetries = 0;
        if (subBoxIdx + 1 < subBoxes.size()) {
            subBoxIdx++;
            issueSubBox();
        } else {
            finishChunkAndAdvance();
        }
    }

    private void beginCollect() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (!cfg.collectDrops || !canHoldMoreKeep() || nearestDrop() == null) { afterSubBox(); return; }
        collecting = true;
        collectTargetId = -1;
        collectTargetTicks = 0;
        collectTotalTicks = 0;
        collectSkip.clear();
        areaActive = false; sawActive = false; legitActive = false;
        info("Vacuuming drops in sub-box {}/{}.", subBoxIdx + 1, subBoxes.size());
    }

    private void collectTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (!canHoldMoreKeep()) { finishCollect(); return; }
        if (++collectTotalTicks > cfg.collectMaxSeconds * 20) { finishCollect(); return; }

        if (collectTargetId != -1) {
            Entity e = CACHE.getEntityCache().getEntities().get(collectTargetId);
            if (e != null && !e.isRemoved() && e.getEntityType() == EntityType.ITEM) {
                collectIdleTicks = BARITONE.isActive() ? 0 : collectIdleTicks + 1;
                if (collectIdleTicks > 0) standStill();
                boolean stuck = collectIdleTicks > COLLECT_IDLE_TICKS;
                if (stuck && !collectSteppedCloser && ++collectTargetTicks <= COLLECT_ITEM_TICKS) {
                    // next to it wasn't close enough
                    collectSteppedCloser = true;
                    collectIdleTicks = 0;
                    BlockPos p = e.blockPos();
                    BARITONE.pathTo(new GoalNear(p.x(), p.y(), p.z(), 0));
                    return;
                }
                if (stuck || ++collectTargetTicks > COLLECT_ITEM_TICKS) { collectSkip.add(collectTargetId); collectTargetId = -1; }
                else return;
            } else collectTargetId = -1;
        }

        Entity next = nearestDrop();
        if (next == null) { finishCollect(); return; }
        collectTargetId = next.getEntityId();
        collectTargetTicks = 0;
        collectIdleTicks = 0;
        collectSteppedCloser = false;
        BlockPos p = next.blockPos();
        BARITONE.pathTo(new GoalNear(p.x(), p.y(), p.z(), 1));
    }

    private @Nullable Entity nearestDrop() {
        if (subBoxes.isEmpty()) return null;
        int[] sb = subBoxes.get(subBoxIdx);
        int x1 = sb[0] - 2, x2 = sb[2] + 2, z1 = sb[1] - 2, z2 = sb[3] + 2;
        int yLo = (areaLimited ? curLayerBottomY() : CONFIG.client.extra.aquariusMiner.minY) - 2;
        int yHi = (areaLimited ? curLayerTopY : CONFIG.client.extra.aquariusMiner.maxY) + 2;
        Entity best = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : CACHE.getEntityCache().getEntities().values()) {
            if (e.isRemoved() || e.getEntityType() != EntityType.ITEM) continue;
            if (collectSkip.contains(e.getEntityId())) continue;
            BlockPos p = e.blockPos();
            if (p.x() < x1 || p.x() > x2 || p.z() < z1 || p.z() > z2 || p.y() < yLo || p.y() > yHi) continue;
            if (!isKeepDrop(e) && !isOwnLightDrop(e)) continue;
            double d = CACHE.getPlayerCache().distanceSqToSelf(e);
            if (d < bestD) { bestD = d; best = e; }
        }
        return best;
    }

    private boolean isKeepDrop(Entity e) {
        ItemStack stack = e.getMetadataValue(8, MetadataTypes.ITEM, ItemStack.class);
        return stack != null && isKeep(stack);
    }

    private boolean isOwnLightDrop(Entity e) {
        return CONFIG.client.extra.aquariusMiner.placeLights && isLight(e.getMetadataValue(8, MetadataTypes.ITEM, ItemStack.class));
    }

    private void finishCollect() {
        if (BARITONE.isActive()) BARITONE.stop();
        collecting = false;
        collectTargetId = -1;
        afterSubBox();
    }

    private void finishChunkAndAdvance() {
        areaActive = false;
        sawActive = false;
        clearTicks = 0;
        info("Chunk [{}, {}] cleared.", curCX, curCZ);
        if (areaLimited && ++areaChunksDone >= areaChunksTotal) {
            if (curLayerBottomY() <= CONFIG.client.extra.aquariusMiner.minY) {
                onAreaComplete();
                return;
            }
            curLayerTopY -= layerThickness();
            resetSpiralStepper();
            info("Layer cleared - dropping to y[{}..{}] and sweeping the area.", curLayerBottomY(), curLayerTopY);
            return;
        }
        advanceSpiral();
    }

    private void onAreaComplete() {
        if (BARITONE.isActive()) BARITONE.stop();
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (cfg.depositToChests && hasEnderChest() && !depositChestList().isEmpty()) {
            finishAfterDeposit = true;
            info("Area cleared - delivering the last of the haul from the ender chest.");
            beginDepositTrip();
            return;
        }
        if (hasEnderChest() && hasKeepItems()) {
            finishAfterEchest = true;
            info("Area cleared - packing the last of the haul into the ender chest.");
            beginEchestCycle();
            return;
        }
        if (cfg.storageEnabled && hasStorageItem() && hasKeepItems()) {
            finishAfterStore = true;
            info("Area cleared - storing the last of the haul.");
            beginStore();
            return;
        }
        completeRun();
    }

    private void completeRun() {
        complete = true;
        Jobs.finished(this, "area cleared", areaChunksTotal + " chunks");
        endRun("area cleared");
    }

    private void oreMineTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        var mine = BARITONE.getMineProcess();
        if (++lightCheckTicks >= 20) {
            lightCheckTicks = 0;
            BlockPos feet = BARITONE.getPlayerContext().playerFeet();
            if (!isAir(feet) || World.getBlock(feet.x(), feet.y() - 1, feet.z()).isAir()) { /* in the air or climbing */ }
            else if (beginLighting(new LightMap.Box(feet.x() - 2, feet.y() - 1, feet.z() - 2, feet.x() + 2, feet.y() + 1, feet.z() + 2), false)) return;
        }
        if (mine.isActive()) return;
        if (cfg.oreTargets.isEmpty()) {
            pauseInvFull("no ore targets set (.aqm ore add <block>)");
            return;
        }
        if (areaLimited && mine.isExhausted()) {
            if (++oreEmptyStreak >= ORE_DONE_STREAK) {
                info("Ore search: no targets left in the area - finishing.");
                onAreaComplete();
                return;
            }
        } else {
            oreEmptyStreak = 0;
        }
        if (!mineTimer.tick(cfg.delayTicks)) return;
        issueOreMine();
    }

    private void issueOreMine() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        Boolean silk = cfg.oreTool == OreTool.SilkTouch ? Boolean.TRUE : Boolean.FALSE;
        String[] targets = cfg.oreTargets.toArray(new String[0]);
        BARITONE.getMineProcess().mineConstrained(
            areaLimited, areaMinX, areaMaxX, areaMinZ, areaMaxZ,
            true, cfg.minY, cfg.maxY,
            silk, targets);
        if (areaLimited) {
            info("Ore search ({}): X[{}..{}] Z[{}..{}] Y[{}..{}], {} target type(s).",
                cfg.oreTool, areaMinX, areaMaxX, areaMinZ, areaMaxZ, cfg.minY, cfg.maxY, targets.length);
        } else {
            info("Ore search ({}): unlimited, Y[{}..{}], {} target type(s).",
                cfg.oreTool, cfg.minY, cfg.maxY, targets.length);
        }
    }

    private void cancelOreMine() {
        if (CONFIG.client.extra.aquariusMiner.mineMode != MineMode.OreSearch) return;
        BARITONE.getMineProcess().cancel();
        oreEmptyStreak = 0;
    }

    public void syncOreConfig() {
        oreKeepSet.clear();
        var cfg = CONFIG.client.extra.aquariusMiner;
        boolean silk = cfg.oreTool == OreTool.SilkTouch;
        for (String ore : cfg.oreTargets) {
            oreKeepSet.add(silk ? ore : oreDrop(ore));
        }
    }

    public java.util.Set<String> oreKeepNames() {
        return new java.util.TreeSet<>(oreKeepSet);
    }

    private static String oreDrop(String ore) {
        return switch (ore) {
            case "coal_ore", "deepslate_coal_ore" -> "coal";
            case "iron_ore", "deepslate_iron_ore" -> "raw_iron";
            case "copper_ore", "deepslate_copper_ore" -> "raw_copper";
            case "gold_ore", "deepslate_gold_ore" -> "raw_gold";
            case "nether_gold_ore" -> "gold_nugget";
            case "redstone_ore", "deepslate_redstone_ore" -> "redstone";
            case "lapis_ore", "deepslate_lapis_ore" -> "lapis_lazuli";
            case "diamond_ore", "deepslate_diamond_ore" -> "diamond";
            case "emerald_ore", "deepslate_emerald_ore" -> "emerald";
            case "nether_quartz_ore" -> "quartz";
            case "ancient_debris" -> "ancient_debris";
            default -> ore;
        };
    }

    private boolean hasKeepItems() {
        return InventoryUtil.searchPlayerInventory(this::isKeep) != -1;
    }

    private void endRun(String reason) {
        if (CONFIG.client.extra.aquariusMiner.autoDisconnect && !Routines.isRunning()) {
            info("Auto-disconnect ({}).", reason);
            Proxy.getInstance().disconnect("Aquarius Miner: " + reason);
        }
    }

    private boolean playerNearby(double range) {
        double r2 = range * range;
        return CACHE.getEntityCache().getEntities().values().stream()
            .anyMatch(e -> e instanceof EntityPlayer p && !p.isSelfPlayer()
                && CACHE.getPlayerCache().distanceSqToSelf(p) <= r2);
    }

    private void startClear(int cx, int cz) {
        int x1 = cx << 4, z1 = cz << 4, x2 = x1 + 15, z2 = z1 + 15;
        if (areaLimited) {
            x1 = Math.max(x1, areaMinX); x2 = Math.min(x2, areaMaxX);
            z1 = Math.max(z1, areaMinZ); z2 = Math.min(z2, areaMaxZ);
        }
        buildSubBoxes(x1, z1, x2, z2);
        subBoxIdx = 0;
        issueSubBox();
    }

    private void buildSubBoxes(int x1, int z1, int x2, int z2) {
        subBoxes.clear();
        subBoxRetries = 0;
        int s = Math.max(1, CONFIG.client.extra.aquariusMiner.clearBoxSize);
        for (int bx = x1; bx <= x2; bx += s) {
            for (int bz = z1; bz <= z2; bz += s) {
                subBoxes.add(new int[]{ bx, bz, Math.min(bx + s - 1, x2), Math.min(bz + s - 1, z2) });
            }
        }
        if (subBoxes.isEmpty()) subBoxes.add(new int[]{ x1, z1, x2, z2 });
    }

    private void issueSubBox() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int[] sb = subBoxes.get(subBoxIdx);
        int y1 = areaLimited ? curLayerBottomY() : cfg.minY;
        int y2 = areaLimited ? curLayerTopY      : cfg.maxY;
        if (cfg.legitMine) {
            legitActive = true;
            legitBreakPos = null; legitBreakTicks = 0; legitRepathTicks = 0; legitRepathTarget = Long.MIN_VALUE;
            legitSkip.clear();
            clearTicks = 0;
            info("Clearing (legit) chunk [{}, {}] sub-box {}/{} y[{}..{}]", curCX, curCZ, subBoxIdx + 1, subBoxes.size(), y1, y2);
            return;
        }
        BlockPos a = new BlockPos(sb[0], y1, sb[1]);
        BlockPos b = new BlockPos(sb[2], y2, sb[3]);
        areaActive = true;
        sawActive = false;
        clearTicks = 0;
        info("Clearing chunk [{}, {}] sub-box {}/{} y[{}..{}] {} -> {}", curCX, curCZ, subBoxIdx + 1, subBoxes.size(), y1, y2, a, b);
        BARITONE.clearArea(a, b);
    }

    private void legitClearTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        clearTicks++;

        if (clearTicks > cfg.maxClearTicks) {
            warn("Chunk [{}, {}] sub-box {}/{} (legit) timed out after {} ticks.",
                curCX, curCZ, subBoxIdx + 1, subBoxes.size(), clearTicks);
            endLegitSubBox();
            if (retrySubBoxIfDirty(true)) return;
            afterSubBox();
            return;
        }

        if (legitBreakPos != null) {
            if (isAir(legitBreakPos)) {
                legitBreakPos = null; legitBreakTicks = 0;
            } else if (++legitBreakTicks > LEGIT_BREAK_TICKS) {
                legitSkip.add(packPos(legitBreakPos));
                legitBreakPos = null; legitBreakTicks = 0;
                if (BARITONE.isActive()) BARITONE.stop();
            } else {
                return;
            }
        }

        BlockPos los = nearestLineOfSightBlock();
        if (los != null) {
            // Auto-tool off so it can't grab the silk pick; break on the tick after switching or the old tool is used.
            int tool = bestNonSilkToolSlot(los);
            if (tool >= 0 && tool != CACHE.getPlayerCache().getHeldItemSlot()) {
                if (!INVENTORY.hasActiveRequest())
                    INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                        .actions(new SetHeldItem(tool)).priority(ACTION_PRIORITY).build());
                return;
            }
            legitBreakPos = los;
            legitBreakTicks = 0;
            legitRepathTicks = 0;
            legitRepathTarget = Long.MIN_VALUE;
            BARITONE.breakBlock(los.x(), los.y(), los.z(), tool < 0);
            return;
        }

        BlockPos remaining = nearestSolidBlock();
        if (remaining == null) {
            endLegitSubBox();
            if (retrySubBoxIfDirty(false)) return;
            beginCollect();
            return;
        }
        long rkey = packPos(remaining);
        if (rkey != legitRepathTarget) {
            legitRepathTarget = rkey;
            legitRepathTicks = 0;
            int rsq = Math.max(4, (int) (cfg.miningReach * cfg.miningReach));
            BARITONE.pathTo(new GoalNear(remaining.x(), remaining.y(), remaining.z(), rsq));
            return;
        }
        if (BARITONE.isActive()) {
            if (++legitRepathTicks > LEGIT_REPATH_TICKS) {
                legitSkip.add(rkey);
                legitRepathTarget = Long.MIN_VALUE; legitRepathTicks = 0;
                BARITONE.stop();
            }
            return;
        }
        legitSkip.add(rkey);
        legitRepathTarget = Long.MIN_VALUE; legitRepathTicks = 0;
    }

    private void endLegitSubBox() {
        legitActive = false;
        legitBreakPos = null;
        legitBreakTicks = 0;
        legitRepathTicks = 0;
        legitRepathTarget = Long.MIN_VALUE;
        legitSkip.clear();
        if (BARITONE.isActive()) BARITONE.stop();
    }

    private @Nullable BlockPos nearestLineOfSightBlock() {
        var ctx = BARITONE.getPlayerContext();
        double reach = CONFIG.client.extra.aquariusMiner.miningReach;
        java.util.List<BlockPos> solids = collectSubBoxSolids();
        int checks = 0;
        for (BlockPos p : solids) {
            if (++checks > LEGIT_SCAN_REACH_CHECKS) break;
            if (RotationUtils.reachable(ctx, p, reach).isPresent()) return p;
        }
        return null;
    }

    private @Nullable BlockPos nearestSolidBlock() {
        java.util.List<BlockPos> solids = collectSubBoxSolids();
        return solids.isEmpty() ? null : solids.get(0);
    }

    private java.util.List<BlockPos> collectSubBoxSolids() {
        java.util.List<BlockPos> out = new java.util.ArrayList<>();
        if (subBoxes.isEmpty() || !World.isChunkLoadedChunkPos(curCX, curCZ)) return out;
        int[] sb = subBoxes.get(subBoxIdx);
        int y1 = areaLimited ? curLayerBottomY() : CONFIG.client.extra.aquariusMiner.minY;
        int y2 = areaLimited ? curLayerTopY      : CONFIG.client.extra.aquariusMiner.maxY;
        for (int x = sb[0]; x <= sb[2]; x++)
            for (int z = sb[1]; z <= sb[3]; z++)
                for (int y = y1; y <= y2; y++) {
                    var b = World.getBlock(x, y, z);
                    if (b.isAir() || World.isFluid(b) || b.destroySpeed() < 0 || isOwnLight(b.name(), x, y, z)) continue;
                    if (legitSkip.contains(packPos(x, y, z))) continue;
                    out.add(new BlockPos(x, y, z));
                }
        BlockPos feet = BARITONE.getPlayerContext().playerFeet();
        out.sort((p, q) -> Long.compare(distSq(feet, p), distSq(feet, q)));
        return out;
    }

    private static long distSq(BlockPos a, BlockPos b) {
        long dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static long packPos(BlockPos p) { return packPos(p.x(), p.y(), p.z()); }
    private static long packPos(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private boolean retrySubBoxIfDirty(boolean stalled) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (!cfg.verifyClears || subBoxRetries >= cfg.clearRetries) return false;
        if (!subBoxHasLeftovers()) return false;
        subBoxRetries++;
        warn("Sub-box {}/{} of chunk [{}, {}] still has blocks after {} - retry {}/{}.",
            subBoxIdx + 1, subBoxes.size(), curCX, curCZ, stalled ? "a stall" : "clearing",
            subBoxRetries, cfg.clearRetries);
        issueSubBox();
        return true;
    }

    private boolean subBoxHasLeftovers() {
        if (subBoxes.isEmpty()) return false;
        if (!World.isChunkLoadedChunkPos(curCX, curCZ)) return false;
        int[] sb = subBoxes.get(subBoxIdx);
        int y1 = areaLimited ? curLayerBottomY() : CONFIG.client.extra.aquariusMiner.minY;
        int y2 = areaLimited ? curLayerTopY      : CONFIG.client.extra.aquariusMiner.maxY;
        BlockPos feet = BARITONE.getPlayerContext().playerFeet();
        long budget = 0;
        final long BUDGET = 8192;
        for (int x = sb[0]; x <= sb[2]; x++)
            for (int z = sb[1]; z <= sb[3]; z++)
                for (int y = y1; y <= y2; y++) {
                    if (++budget > BUDGET) return false;
                    var b = World.getBlock(x, y, z);
                    if (b.isAir() || World.isFluid(b)) continue;
                    if (b.name().equals("bedrock") || isOwnLight(b.name(), x, y, z)) continue;
                    if (x == feet.x() && z == feet.z() && (y == feet.y() || y == feet.y() - 1)) continue;
                    return true;
                }
        return false;
    }

    private void advanceSpiral() {
        if (areaLimited) {
            int guard = 0;
            do { stepSpiral(); } while (!chunkInGrid(startCX + sx, startCZ + sz) && ++guard < 100000);
        } else {
            stepSpiral();
        }
        curCX = startCX + sx;
        curCZ = startCZ + sz;
    }

    private void stepSpiral() {
        sx += sdx;
        sz += sdz;
        if (--segRemaining == 0) {
            int ndx = -sdz;
            int ndz = sdx;
            sdx = ndx;
            sdz = ndz;
            if (++segsDone % 2 == 0) segLen++;
            segRemaining = segLen;
        }
    }

    private void beginStore() {
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false;
        sawActive = false;
        storing = true;
        storeStartEmpty = emptyMainSlots();
        storePos = null;
        storeItem = null;
        setStorePhase(StorePhase.FIND_SPOT);
        info("Inventory full - starting storage cycle.");
    }

    private void setStorePhase(StorePhase phase) {
        storePhase = phase;
        storeStepTicks = 0;
        switch (phase) {
            case PLACE -> {
                if (storePos != null && storeItem != null) {
                    BARITONE.placeBlock(storePos.x(), storePos.y(), storePos.z(), storeItem);
                }
            }
            case OPEN -> {
                if (storePos != null) {
                    BARITONE.rightClickBlock(storePos.x(), storePos.y(), storePos.z());
                }
            }
            case DEPOSIT -> {
                lastKeepTotal = -1;
                depositStall = 0;
            }
            case CLOSE -> INVENTORY.submit(InventoryActionRequest.builder()
                .owner(this)
                .actions(new CloseContainer())
                .priority(ACTION_PRIORITY)
                .build());
            case BREAK -> {
                if (storePos != null) {
                    BARITONE.breakBlock(storePos.x(), storePos.y(), storePos.z(), true);
                }
            }
            case PICKUP -> BARITONE.pickup();
            default -> { }
        }
    }

    private void storeTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        storeStepTicks++;

        switch (storePhase) {
            case FIND_SPOT -> {
                int slot = InventoryUtil.searchPlayerInventory(this::isStorageItem);
                if (slot == -1) {
                    abortStore("ran out of storage items");
                    return;
                }
                ItemStack stack = CACHE.getPlayerCache().getPlayerInventory().get(slot);
                storeItem = ItemRegistry.REGISTRY.get(stack.getId());
                storePos = selectStorageSpot();
                if (storePos == null || storeItem == null) {
                    abortStore("no valid spot to place a container");
                    return;
                }
                info("Placing {} at {}", storeItem.name(), storePos);
                setStorePhase(StorePhase.PLACE);
            }
            case PLACE -> {
                if (storePos != null && !World.getBlock(storePos.x(), storePos.y(), storePos.z()).isAir()) {
                    info("Container placed; opening.");
                    setStorePhase(StorePhase.OPEN);
                } else if (storeStepTicks > cfg.storeStepTimeoutTicks) {
                    abortStore("place timed out");
                }
            }
            case OPEN -> {
                if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) {
                    info("Container open; depositing kept items.");
                    setStorePhase(StorePhase.DEPOSIT);
                } else if (storeStepTicks > cfg.storeStepTimeoutTicks) {
                    abortStore("open timed out");
                }
            }
            case DEPOSIT -> depositTick();
            case CLOSE -> {
                if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() == 0) {
                    setStorePhase(cfg.breakAndCollect ? StorePhase.BREAK : StorePhase.RESUME);
                } else if (storeStepTicks > cfg.storeStepTimeoutTicks) {
                    if (storeStepTicks == cfg.storeStepTimeoutTicks + 1) {
                        INVENTORY.submit(InventoryActionRequest.builder()
                            .owner(this).actions(new CloseContainer()).priority(ACTION_PRIORITY).build());
                    } else if (storeStepTicks > cfg.storeStepTimeoutTicks * 2) {
                        abortStore("close timed out");
                    }
                }
            }
            case BREAK -> {
                if (storePos != null && World.getBlock(storePos.x(), storePos.y(), storePos.z()).isAir()) {
                    setStorePhase(StorePhase.PICKUP);
                } else if (storeStepTicks > cfg.storeStepTimeoutTicks) {
                    abortStore("break timed out");
                }
            }
            case PICKUP -> {
                if (!BARITONE.isActive() && storeStepTicks > 20) {
                    setStorePhase(StorePhase.RESUME);
                } else if (storeStepTicks > cfg.storeStepTimeoutTicks) {
                    setStorePhase(StorePhase.RESUME);
                }
            }
            case RESUME -> resumeFromStore();
        }
    }

    private void depositTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) {
            setStorePhase(StorePhase.RESUME);
            return;
        }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;

        Container container = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int size = container.getSize();
        int playerStart = Math.max(0, size - 36);

        int srcSlot = -1;
        for (int i = playerStart; i < size; i++) {
            if (isKeep(container.getItemStack(i))) {
                srcSlot = i;
                break;
            }
        }
        if (srcSlot == -1) {
            setStorePhase(StorePhase.CLOSE);
            return;
        }

        int keepTotal = keepTotalInPlayer(container, playerStart, size);
        if (keepTotal == lastKeepTotal) {
            if (++depositStall > 6) {
                info("Container full (kept items remain); closing.");
                setStorePhase(StorePhase.CLOSE);
                return;
            }
        } else {
            depositStall = 0;
            lastKeepTotal = keepTotal;
        }

        INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this)
            .actions(new ShiftClick(container.getContainerId(), srcSlot, ShiftClickItemAction.LEFT_CLICK))
            .priority(ACTION_PRIORITY)
            .build());
    }

    private void resumeFromStore() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        storing = false;
        if (finishAfterStore) {
            finishAfterStore = false;
            completeRun();
            return;
        }
        int nowEmpty = emptyMainSlots();
        if (nowEmpty <= cfg.freeSlotsBeforeFull) {
            boolean progress = nowEmpty > storeStartEmpty;
            if (progress && hasStorageItem()) {
                beginStore();
                return;
            }
            paused = true;
            if (BARITONE.isActive()) BARITONE.stop();
            Jobs.failed(this, "storage is used up (out of containers, or all full)", "");
            endRun("storage exhausted");
            return;
        }
        areaActive = false;
        sawActive = false;
        info("Storage done ({} slots free); resuming mining.", nowEmpty);
    }

    private void abortStore(String reason) {
        storing = false;
        paused = true;
        if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) {
            INVENTORY.submit(InventoryActionRequest.builder()
                .owner(this).actions(new CloseContainer()).priority(ACTION_PRIORITY).build());
        }
        if (BARITONE.isActive()) BARITONE.stop();
        Jobs.failed(this, "storing the haul failed: " + reason, "");
    }

    private @Nullable BlockPos selectStorageSpot() {
        BlockPos gated = selectStorageSpot(true);
        return gated != null ? gated : selectStorageSpot(false);
    }

    private @Nullable BlockPos selectStorageSpot(boolean gateY) {
        int minEchestY = CONFIG.client.extra.aquariusMiner.minEchestY;
        BlockPos pf = BARITONE.getPlayerContext().playerFeet();
        int[][] dirs = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        for (int dy = 0; dy <= 1; dy++) {
            for (int[] d : dirs) {
                BlockPos cand = pf.add(d[0], dy, d[1]);
                if (gateY && cand.y() < minEchestY) continue;
                if (cand.equals(pf) || cand.equals(pf.above())) continue;
                if (echAvoidSpot != null && cand.equals(echAvoidSpot)) continue;
                if (!World.getBlock(cand.x(), cand.y(), cand.z()).isAir()) continue;
                var floor = World.getBlock(cand.x(), cand.y() - 1, cand.z());
                if (floor.isAir() || World.isFluid(floor) || !hasRoomToOpen(cand)) continue;
                if (playerBoxIntersects(cand)) continue;
                if (entityOccupies(cand)) continue;
                return cand;
            }
        }
        return null;
    }

    /** Ender chests and shulkers don't open below a solid block. */
    private boolean hasRoomToOpen(BlockPos p) { return !World.getBlockState(p.x(), p.y() + 1, p.z()).isShapeFullBlock(); }

    /**
     * In a narrow tunnel there can be nowhere to put a container. Digs out a spot next to the bot, two high so that the
     * container opens, and goes on with {@code then} once there is one, or after everything around failed. False when
     * there is nothing to dig.
     */
    private boolean digSpot(Runnable then) {
        if (digGaveUp) return false;
        BlockPos p = spotToDig();
        if (p == null) return false;
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        digTried.add(packPos(p));
        digPos = p;
        digBlock = null;
        digThen = then;
        digTicks = 0;
        digRestTicks = 0;
        info("No room for a container here - digging out {}.", p);
        return true;
    }

    private void digTick() {
        boolean found = selectStorageSpot() != null;
        BlockPos block = !isAir(digPos) ? digPos : !hasRoomToOpen(digPos) ? digPos.above() : null;
        if (found || block == null) {
            // dug out. The bot may still slide into the spot, and then another one is needed
            if (BARITONE.isActive()) {
                BARITONE.stop();
                return;
            }
            if (++digRestTicks < DIG_REST_TICKS) return;
        } else if (++digTicks <= DIG_TIMEOUT_TICKS) {
            digRestTicks = 0;
            if (!block.equals(digBlock)) {
                digBlock = block;
                BARITONE.breakBlock(block.x(), block.y(), block.z(), true);
            }
            return;
        }
        if (BARITONE.isActive()) BARITONE.stop();
        Runnable then = digThen;
        digPos = null;
        if (!found && digSpot(then)) return;
        digGaveUp = !found;
        then.run();
        digGaveUp = false;
        if (digPos == null) digTried.clear();
    }

    private void stopDigging() {
        digPos = null;
        digTried.clear();
    }

    private void digSpotForEchest(boolean forShulker) {
        String what = forShulker ? "shulker" : "ender chest";
        boolean digs = digSpot(() -> {
            BlockPos spot = selectStorageSpot();
            if (spot == null) { abortEchest("no spot to place the " + what); return; }
            if (forShulker) { shulkPos = spot; setEchestPhase(EchestPhase.PLACE_SHULKER); }
            else { echPos = spot; setEchestPhase(EchestPhase.PLACE_ECHEST); }
        });
        if (!digs) abortEchest("no spot to place the " + what);
    }

    private @Nullable BlockPos spotToDig() {
        BlockPos pf = BARITONE.getPlayerContext().playerFeet();
        int[][] dirs = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        for (int[] d : dirs) {
            BlockPos p = pf.add(d[0], 0, d[1]);
            var floor = World.getBlock(p.x(), p.y() - 1, p.z());
            if (floor.isAir() || World.isFluid(floor) || digTried.contains(packPos(p)) || playerBoxIntersects(p)) continue;
            if (isAir(p) && hasRoomToOpen(p)) continue;
            if ((isAir(p) || canDigOut(p)) && (hasRoomToOpen(p) || canDigOut(p.above()))) return p;
        }
        return null;
    }

    private boolean canDigOut(BlockPos p) {
        var b = World.getBlock(p.x(), p.y(), p.z());
        if (b.isAir() || World.isFluid(b) || b.destroySpeed() < 0 || !World.getBlockState(p.x(), p.y(), p.z()).isShapeFullBlock()) return false;
        for (String keep : DIG_NEVER) if (b.name().contains(keep)) return false;
        var above = World.getBlock(p.x(), p.y() + 1, p.z()).name();
        if (above.equals("gravel") || above.endsWith("sand") || above.endsWith("concrete_powder")) return false;
        int[][] around = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}};
        for (int[] a : around) if (World.isFluid(World.getBlock(p.x() + a[0], p.y() + a[1], p.z() + a[2]))) return false;
        return true;
    }

    private boolean entityOccupies(BlockPos p) {
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (e == null) continue;
            var data = e.getEntityData();
            if (data != null && !data.blocksBuilding()) continue; // a dropped item, for example
            if ((int) Math.floor(e.getX()) != p.x() || (int) Math.floor(e.getZ()) != p.z()) continue;
            double feetY = e.getY();
            if (feetY < p.y() + 1 && feetY + 2.0 > p.y()) return true;
        }
        return false;
    }

    private boolean playerBoxIntersects(BlockPos p) {
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        double half = 0.3;
        double height = 1.8;
        boolean xo = p.x() < px + half && p.x() + 1 > px - half;
        boolean zo = p.z() < pz + half && p.z() + 1 > pz - half;
        boolean yo = p.y() < py + height && p.y() + 1 > py;
        return xo && yo && zo;
    }

    private boolean relocateForStorage(boolean forShulker) {
        if (echRelocateTries >= MAX_RELOCATES) return false;
        BlockPos stand = findOpenStand(RELOCATE_RADIUS);
        if (stand == null) return false;
        echRelocateTries++;
        echRelocateForShulker = forShulker;
        if (!echBreakOverridden) { echBreakSaved = CONFIG.client.extra.pathfinder.allowBreak; echBreakOverridden = true; }
        CONFIG.client.extra.pathfinder.allowBreak = false;
        echRelocateGoal = new GoalNear(stand.x(), stand.y(), stand.z(), 1);
        BARITONE.pathTo(echRelocateGoal);
        info("No clear spot for the {} here - walking to open ground at {}.", forShulker ? "shulker" : "ender chest", stand);
        setEchestPhase(EchestPhase.RELOCATE);
        return true;
    }

    private void restoreEchBreak() {
        if (echBreakOverridden) { CONFIG.client.extra.pathfinder.allowBreak = echBreakSaved; echBreakOverridden = false; }
    }

    private @Nullable BlockPos findOpenStand(int radius) {
        BlockPos gated = findOpenStand(radius, true);
        return gated != null ? gated : findOpenStand(radius, false);
    }

    private @Nullable BlockPos findOpenStand(int radius, boolean gateY) {
        int minEchestY = CONFIG.client.extra.aquariusMiner.minEchestY;
        BlockPos pf = BARITONE.getPlayerContext().playerFeet();
        BlockPos best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos stand = pf.add(dx, dy, dz);
                    if (gateY && stand.y() < minEchestY) continue;
                    if (!isStandable(stand) || !hasPlaceableNeighbor(stand)) continue;
                    int dist = dx * dx + dy * dy + dz * dz;
                    if (dist < bestDist) { bestDist = dist; best = stand; }
                }
            }
        }
        return best;
    }

    private boolean isStandable(BlockPos stand) {
        if (!World.getBlock(stand.x(), stand.y(), stand.z()).isAir()) return false;
        if (!World.getBlock(stand.x(), stand.y() + 1, stand.z()).isAir()) return false;
        var floor = World.getBlock(stand.x(), stand.y() - 1, stand.z());
        if (floor.isAir() || World.isFluid(floor)) return false;
        return !entityOccupies(stand) && !entityOccupies(stand.above());
    }

    private boolean hasPlaceableNeighbor(BlockPos stand) {
        int[][] dirs = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        for (int[] d : dirs) {
            BlockPos cand = stand.add(d[0], 0, d[1]);
            if (!World.getBlock(cand.x(), cand.y(), cand.z()).isAir()) continue;
            var floor = World.getBlock(cand.x(), cand.y() - 1, cand.z());
            if (floor.isAir() || World.isFluid(floor) || !hasRoomToOpen(cand)) continue;
            if (entityOccupies(cand)) continue;
            return true;
        }
        return false;
    }

    private void retryPlaceOrAbort(boolean echest) {
        int window = Math.min(80, CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks);
        if (echestStepTicks <= window) return;
        String what = echest ? "ender chest" : "shulker";
        if (++echPlaceRetries > MAX_PLACE_RETRIES) {
            if (relocateForStorage(!echest)) return;
            abortEchest("place " + what + " failed after " + MAX_PLACE_RETRIES + " retries");
            return;
        }
        echAvoidSpot = echest ? echPos : shulkPos;
        BlockPos spot = selectStorageSpot();
        echAvoidSpot = null;
        if (spot == null) { abortEchest("no clear spot to place " + what); return; }
        info("Re-trying {} placement at a different spot ({}/{}).", what, echPlaceRetries, MAX_PLACE_RETRIES);
        if (echest) { echPos = spot; setEchestPhase(EchestPhase.PLACE_ECHEST); }
        else { shulkPos = spot; setEchestPhase(EchestPhase.PLACE_SHULKER); }
    }

    private static boolean cfgHasNoOres() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        return cfg.mineMode == MineMode.OreSearch && cfg.oreTargets.isEmpty();
    }

    private void pauseInvFull(String why) {
        paused = true;
        if (BARITONE.isActive()) BARITONE.stop();
        areaActive = false; sawActive = false;
        Jobs.failed(this, cfgHasNoOres() ? why : "inventory full: " + why, "");
        if (CONFIG.client.extra.aquariusMiner.storageEnabled) endRun("storage exhausted (" + why + ")");
    }

    private void beginEchestCycle() { beginEchestCycle(false); }

    private void beginEchestCycle(boolean stowOnly) {
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        echestCycle = true;
        echStowOnly = stowOnly;
        echestExhausted = false;
        echestReopens = 0;
        packChosen = false; packItem = null; packStarted = false; packedThisStop = 0;
        echActionPending = false; echBreakIssued = false; echPlaceRetries = 0; echAvoidSpot = null;
        echRelocateTries = 0; echRelocateForShulker = false; echRelocateGoal = null; restoreEchBreak();
        shulkPos = null; shulkItem = null;
        int echSlot = InventoryUtil.searchPlayerInventory(this::isEnderChestItem);
        echItem = echSlot == -1 ? null
            : ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(echSlot).getId());
        if (echItem == null) { abortEchest("no ender chest to place"); return; }
        info(stowOnly ? "Stowing carried shulker(s) back into the ender chest buffer."
                      : "Inventory full - storing into the ender chest buffer.");
        echPos = selectStorageSpot();
        if (echPos == null) {
            if (!relocateForStorage(false)) digSpotForEchest(false);
            return;
        }
        setEchestPhase(EchestPhase.PLACE_ECHEST);
    }

    private void beginStowCycle() { beginEchestCycle(true); }

    private void setEchestPhase(EchestPhase phase) {
        echestPhase = phase;
        echestStepTicks = 0;
        switch (phase) {
            case PLACE_ECHEST, OPEN_ECHEST, REOPEN_ECHEST, PLACE_SHULKER, OPEN_SHULKER,
                 BREAK_SHULKER, PICKUP_SHULKER, PICKUP_ECHEST -> echActionPending = true;
            case BREAK_ECHEST -> echBreakIssued = false;
            case STOCK_EMPTIES, FILL_SHULKER, STORE_FILLED -> { echFillStall = 0; lastEchCount = -1; }
            case CLOSE_ECHEST, CLOSE_SHULKER, CLOSE_ECHEST2 -> closeContainer();
            default -> { }
        }
    }

    private void fireEchestAction() {
        echActionPending = false;
        switch (echestPhase) {
            case PLACE_ECHEST -> { if (echPos != null && echItem != null) BARITONE.placeBlock(echPos.x(), echPos.y(), echPos.z(), echItem); }
            case OPEN_ECHEST, REOPEN_ECHEST -> { if (echPos != null) BARITONE.rightClickBlock(echPos.x(), echPos.y(), echPos.z()); }
            case PLACE_SHULKER -> { if (shulkPos != null && shulkItem != null) BARITONE.placeBlock(shulkPos.x(), shulkPos.y(), shulkPos.z(), shulkItem); }
            case OPEN_SHULKER -> { if (shulkPos != null) BARITONE.rightClickBlock(shulkPos.x(), shulkPos.y(), shulkPos.z()); }
            case BREAK_SHULKER -> { if (shulkPos != null) BARITONE.breakBlock(shulkPos.x(), shulkPos.y(), shulkPos.z(), true); }
            case PICKUP_SHULKER, PICKUP_ECHEST -> BARITONE.pickup();
            default -> { }
        }
    }

    /** With silk touch if the bot has it, or the ender chest turns into obsidian. */
    private void breakRestockEchest(BlockPos pos) {
        if (echBreakIssued) return;
        int silk = findSilkPick();
        if (silk != -1 && !isSilkPick(CACHE.getPlayerCache().getPlayerInventory().get(36 + CACHE.getPlayerCache().getHeldItemSlot()))) {
            if (standStill() && !INVENTORY.hasActiveRequest()) holdItemAt(silk);
            return;
        }
        BARITONE.breakBlock(pos.x(), pos.y(), pos.z(), silk == -1);
        echBreakIssued = true;
    }

    private void breakEchestTick() {
        if (echPos == null || isAir(echPos)) { setEchestPhase(EchestPhase.PICKUP_ECHEST); return; }
        boolean wantSilk = CONFIG.client.extra.aquariusMiner.silkTouchEchest;
        if (wantSilk) {
            int silk = findSilkPick();
            if (silk == -1) { abortEchest("no silk-touch pickaxe to recover the ender chest - add one (or turn silk-echest off)"); return; }
            List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
            ItemStack held = inv.get(36 + CACHE.getPlayerCache().getHeldItemSlot());
            if (!isSilkPick(held)) {
                if (!INVENTORY.hasActiveRequest()) holdItemAt(silk);
                echTimeout("select silk pickaxe");
                return;
            }
        }
        if (!echBreakIssued) {
            BARITONE.breakBlock(echPos.x(), echPos.y(), echPos.z(), !wantSilk);
            echBreakIssued = true;
        }
        echTimeout("break ender chest");
    }

    private int bestNonSilkToolSlot(BlockPos p) {
        var block = World.getBlock(p.x(), p.y(), p.z());
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int best = -1;
        double bestSpeed = -1;
        for (int i = 36; i <= 44; i++) {
            ItemStack s = inv.get(i);
            if (s == Container.EMPTY_STACK || isSilkPick(s)) continue;
            double speed = BOT.getInteractions().blockBreakSpeed(block, s);
            if (speed > bestSpeed) { bestSpeed = speed; best = i - 36; }
        }
        return best;
    }

    private int findSilkPick() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (isSilkPick(inv.get(i))) return i;
        return -1;
    }

    private boolean isSilkPick(@Nullable ItemStack s) {
        String n = itemName(s);
        if (n == null || !n.endsWith("pickaxe")) return false;
        var ench = s.getDataComponentsOrEmpty().get(DataComponentTypes.ENCHANTMENTS);
        return ench != null && ench.getEnchantments().containsKey(com.aquarius.mc.enchantment.EnchantmentRegistry.SILK_TOUCH.get().id());
    }

    private void holdItemAt(int slot) {
        if (slot >= 36 && slot <= 44) {
            INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(new SetHeldItem(slot - 36)).priority(ACTION_PRIORITY).build());
        } else if (slot >= 9 && slot <= 35) {
            INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(new MoveToHotbarSlot(slot, MoveToHotbarAction.from(0)), new SetHeldItem(0)).priority(ACTION_PRIORITY).build());
        }
    }

    private void echestTick() {
        echestStepTicks++;
        if (echActionPending) {
            if (echestStepTicks >= CONFIG.client.extra.aquariusMiner.storeStepSettleTicks) fireEchestAction();
            return;
        }
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        switch (echestPhase) {
            case RELOCATE -> {
                BlockPos feet = BARITONE.getPlayerContext().playerFeet();
                boolean reached = echRelocateGoal != null && echRelocateGoal.isInGoal(feet.x(), feet.y(), feet.z());
                boolean gaveUp = echestStepTicks >= 10 && !BARITONE.isActive();
                boolean arrived = echRelocateGoal == null || reached || gaveUp;
                if (!arrived && echestStepTicks < RELOCATE_TIMEOUT_TICKS) return;
                if (BARITONE.isActive()) BARITONE.stop();
                restoreEchBreak();
                echAvoidSpot = null; echPlaceRetries = 0;
                BlockPos spot = selectStorageSpot();
                if (spot == null) {
                    if (relocateForStorage(echRelocateForShulker)) return;
                    digSpotForEchest(echRelocateForShulker);
                    return;
                }
                if (echRelocateForShulker) { shulkPos = spot; setEchestPhase(EchestPhase.PLACE_SHULKER); }
                else { echPos = spot; setEchestPhase(EchestPhase.PLACE_ECHEST); }
            }
            case PLACE_ECHEST -> { if (placed(echPos)) { echPlaceRetries = 0; setEchestPhase(EchestPhase.OPEN_ECHEST); } else retryPlaceOrAbort(true); }
            case OPEN_ECHEST -> {
                if (openId != 0) {
                    if (CONFIG.client.extra.aquariusMiner.dryRunStorage) {
                        dumpEchestShulkers();
                        dryRunActive = true;
                        setEchestPhase(EchestPhase.CLOSE_ECHEST2);
                        return;
                    }
                    if (echStowOnly) { setEchestPhase(EchestPhase.STORE_FILLED); return; }
                    setEchestPhase(EchestPhase.STOCK_EMPTIES);
                } else { openAgain(echPos, echItem, echestStepTicks); echTimeout("open ender chest"); }
            }
            case STOCK_EMPTIES -> {
                if (openId == 0) { reopenEchestOrAbort("ender chest closed early"); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                int src = c == null ? -1 : findPlayerWindowSlot(c, this::isEmptyShulker);
                if (src != -1 && containerHasRoom(c)) { shiftClick(c, src); return; }
                setEchestPhase(EchestPhase.TAKE_EMPTY);
            }
            case TAKE_EMPTY -> {
                if (openId == 0) { reopenEchestOrAbort("ender chest closed early"); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                if (c == null) { echTimeout("open ender chest"); return; }
                if (CONFIG.client.extra.aquariusMiner.sortShulkers) { takeForPackTick(c); return; }
                if (findPlayerWindowSlot(c, this::isEmptyShulker) != -1) { setEchestPhase(EchestPhase.CLOSE_ECHEST); return; }
                if (!containerLoaded(c)) { echTimeout("load ender chest contents"); return; }
                int src = findContainerSlot(c, this::isEmptyShulker);
                if (src != -1) { shiftClick(c, src); return; }
                abortEchest("out of empty shulkers - load empties or stock a supply chest");
            }
            case CLOSE_ECHEST -> {
                if (openId == 0) {
                    int s = InventoryUtil.searchPlayerInventory(this::isPackShulker);
                    if (s == -1) { reopenEchestOrAbort("empty shulker lost after pull"); return; }
                    shulkItem = ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(s).getId());
                    shulkPos = selectStorageSpot();
                    if (shulkPos == null) {
                        if (!relocateForStorage(true)) digSpotForEchest(true);
                        return;
                    }
                    setEchestPhase(EchestPhase.PLACE_SHULKER);
                } else { resendClose(); echTimeout("close ender chest"); }
            }
            case PLACE_SHULKER -> { if (placed(shulkPos)) { echPlaceRetries = 0; setEchestPhase(EchestPhase.OPEN_SHULKER); } else retryPlaceOrAbort(false); }
            case OPEN_SHULKER -> { if (openId != 0) setEchestPhase(EchestPhase.FILL_SHULKER); else { openAgain(shulkPos, shulkItem, echestStepTicks); echTimeout("open shulker"); } }
            case FILL_SHULKER -> echFillTick();
            case CLOSE_SHULKER -> {
                if (openId == 0) { setEchestPhase(EchestPhase.BREAK_SHULKER); return; }
                resendClose();
                echTimeout("close shulker");
            }
            case BREAK_SHULKER -> { if (isAir(shulkPos)) setEchestPhase(EchestPhase.PICKUP_SHULKER); else echTimeout("break shulker"); }
            case PICKUP_SHULKER -> { if (countInInv(this::isFilledShulker) > 0 || echestStepTicks > 60) setEchestPhase(EchestPhase.REOPEN_ECHEST); }
            case REOPEN_ECHEST -> {
                if (openId != 0) { setEchestPhase(EchestPhase.STORE_FILLED); return; }
                if (echestStepTicks > CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks) {
                    if (echPos != null && !isAir(echPos) && ++echestReopens <= MAX_ECHEST_REOPENS) { setEchestPhase(EchestPhase.REOPEN_ECHEST); return; }
                    abortEchest("reopen ender chest to store the filled shulker timed out");
                }
            }
            case STORE_FILLED -> echStoreTick();
            case CLOSE_ECHEST2 -> {
                if (openId == 0) { setEchestPhase(EchestPhase.BREAK_ECHEST); return; }
                resendClose();
                echTimeout("close ender chest");
            }
            case BREAK_ECHEST -> breakEchestTick();
            case PICKUP_ECHEST -> { if (echestStepTicks > 60 || !BARITONE.isActive()) setEchestPhase(EchestPhase.DONE); }
            case DONE -> {
                echestCycle = false;
                if (dryRunActive) {
                    dryRunActive = false;
                    paused = true;
                    warn("[dry-run] Storage dry-run complete - NOTHING pulled or stored, ender chest recovered. Read the [dry-run] shulker scan above, then set dry-run-storage off and re-enable to store for real.");
                    return;
                }
                resumeFromEchest();
            }
        }
    }

    private void echFillTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { setEchestPhase(EchestPhase.CLOSE_SHULKER); return; }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int src = c == null ? -1 : findWindowHotbarFirst(c, s -> isKeep(s) && (packItem == null || matchesName(s, packItem)));
        if (src == -1) { setEchestPhase(EchestPhase.CLOSE_SHULKER); return; }
        int total = keepTotalInWindow(c);
        if (total == lastEchCount) {
            if (++echFillStall > 6) { setEchestPhase(EchestPhase.CLOSE_SHULKER); return; }
        } else { echFillStall = 0; lastEchCount = total; }
        shiftClick(c, src);
    }

    private void echStoreTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { setEchestPhase(EchestPhase.CLOSE_ECHEST2); return; }
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int src = c == null ? -1 : (echStowOnly ? findPlayerWindowSlot(c, this::isShulkerBox)
                                                : findPlayerWindowSlot(c, this::isFilledShulker));
        if (src == -1 && packChosen) {
            packChosen = false;
            packedThisStop++;
            setEchestPhase(EchestPhase.TAKE_EMPTY);
            return;
        }
        if (src == -1) {
            if (!echStowOnly && c != null && findContainerSlot(c, this::isEmptyShulker) == -1 && countInInv(this::isEmptyShulker) == 0) {
                echestExhausted = true;
                info("Used the last empty shulker - ender chest is full of filled shulkers.");
            }
            setEchestPhase(EchestPhase.CLOSE_ECHEST2);
            return;
        }
        if (c != null && !containerHasRoom(c)) {
            echestExhausted = true;
            info("Ender chest is full of filled shulkers.");
            setEchestPhase(EchestPhase.CLOSE_ECHEST2);
            return;
        }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;
        shiftClick(c, src);
    }

    /** One kind of block per shulker: picks what to pack next and takes a shulker for it, until nothing is worth packing. */
    private void takeForPackTick(Container c) {
        if (packChosen) {
            if (findPlayerWindowSlot(c, this::isPackShulker) != -1) { setEchestPhase(EchestPhase.CLOSE_ECHEST); return; }
            int src = packStarted ? fullestStarted(c, packItem) : findContainerSlot(c, this::isEmptyShulker);
            if (src == -1) { packChosen = false; echTimeout("take a shulker"); return; }
            shiftClick(c, src);
            return;
        }
        boolean carriesEmpty = findPlayerWindowSlot(c, this::isEmptyShulker) != -1;
        if (packedThisStop == 0 && !carriesEmpty && !containerLoaded(c)) { echTimeout("load ender chest contents"); return; }
        boolean hasEmpty = carriesEmpty || findContainerSlot(c, this::isEmptyShulker) != -1;
        if (packedThisStop < MAX_PACKS_PER_STOP) {
            var loose = looseKeep(c);
            int min = finishAfterEchest ? 1 : Math.max(1, CONFIG.client.extra.aquariusMiner.sortMinStacks);
            if (choosePack(c, loose, min, hasEmpty)) return;
            // nothing reaches the minimum, but the bot is full, so smaller amounts have to do
            if (packedThisStop == 0 && choosePack(c, loose, 1, hasEmpty)) return;
            boolean onlyScraps = PackPlan.choices(loose, java.util.Map.of(), 1, 0, java.util.Set.of()).isEmpty();
            if (!loose.isEmpty() && hasEmpty && onlyScraps && (packedThisStop == 0 || finishAfterEchest)) {
                choose(null, false);
                info("Packing the odds and ends into one shulker.");
                return;
            }
        }
        if (packedThisStop == 0 && !finishAfterEchest) {
            if (findContainerSlot(c, this::isLootFilledShulker) == -1) { abortEchest("out of empty shulkers - load empties or stock a supply chest"); return; }
            echestExhausted = true;
            info("No empty shulker left, and none that is started has room for what the bot carries.");
        }
        setEchestPhase(EchestPhase.CLOSE_ECHEST2);
    }

    private boolean choosePack(Container c, List<PackPlan.Loose> loose, int minStacks, boolean hasEmpty) {
        var started = new java.util.HashMap<String, Integer>();
        for (var l : loose) {
            int slot = fullestStarted(c, l.item());
            if (slot != -1) started.put(l.item(), startedCount(c.getItemStack(slot), l.item()));
        }
        var worthIt = loose.stream().filter(l -> l.amount() >= minStacks * l.stackSize()).toList();
        for (var choice : PackPlan.choices(worthIt, started, 1, 0, java.util.Set.of())) {
            if (choice.started() == 0 && !hasEmpty) continue;
            choose(choice.item(), choice.started() > 0);
            info("Packing {} stacks of {} into {} shulker.", choice.stacks(), choice.item(), packStarted ? "a started" : "an empty");
            return true;
        }
        return false;
    }

    private void choose(@Nullable String item, boolean started) {
        packChosen = true;
        packItem = item;
        packStarted = started;
        echestStepTicks = 0;
    }

    private List<PackPlan.Loose> looseKeep(Container c) {
        var amounts = new java.util.LinkedHashMap<String, PackPlan.Loose>();
        for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) {
            ItemStack s = c.getItemStack(i);
            if (!isKeep(s)) continue;
            String name = itemName(s);
            amounts.merge(name, new PackPlan.Loose(name, maxStackSize(s), s.getAmount()),
                (a, b) -> new PackPlan.Loose(name, a.stackSize(), a.amount() + b.amount()));
        }
        return List.copyOf(amounts.values());
    }

    private boolean isPackShulker(@Nullable ItemStack s) {
        return packStarted ? startedCount(s, packItem) > 0 : isEmptyShulker(s);
    }

    private int fullestStarted(Container c, String item) {
        int best = -1, most = 0;
        for (int i = 0; i < c.getSize() - 36; i++) {
            int n = startedCount(c.getItemStack(i), item);
            if (n > most) { most = n; best = i; }
        }
        return best;
    }

    /** How many of the item a shulker holds that has nothing else in it and isn't full, or 0. */
    private int startedCount(@Nullable ItemStack shulker, String item) {
        if (!isShulkerBox(shulker)) return 0;
        int n = 0, size = 64;
        for (ItemStack inner : containerContents(shulker)) {
            String name = itemName(inner);
            if (name == null || inner.getAmount() <= 0) continue;
            if (!name.equals(item)) return 0;
            n += inner.getAmount();
            size = maxStackSize(inner);
        }
        return n < PackPlan.SLOTS * size ? n : 0;
    }

    private void resumeFromEchest() {
        echestCycle = false;
        echStowOnly = false;
        if (finishAfterEchest) {
            finishAfterEchest = false;
            completeRun();
            return;
        }
        if (echestExhausted) {
            echestExhausted = false;
            if (CONFIG.client.extra.aquariusMiner.depositToChests && !depositChestList().isEmpty()) {
                beginDepositTrip();
            } else {
                complete = true;
                String full = "the ender chest is full of filled shulkers (set deposit chests to go on without an end)";
                if (areaLimited) Jobs.failed(this, full, "");
                else Jobs.finished(this, full, "");
                endRun("ender chest full");
            }
            return;
        }
        areaActive = false; sawActive = false;
        info("Stored into the ender chest; resuming mining.");
    }

    private void reopenEchestOrAbort(String reason) {
        if (echPos != null && !isAir(echPos) && ++echestReopens <= MAX_ECHEST_REOPENS) {
            info("Ender chest closed early ({}) - re-opening, retry {}/{}.", reason, echestReopens, MAX_ECHEST_REOPENS);
            setEchestPhase(EchestPhase.OPEN_ECHEST);
            return;
        }
        abortEchest(reason);
    }

    private void abortEchest(String reason) {
        echestCycle = false;
        echStowOnly = false;
        paused = true;
        restoreEchBreak();
        if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) closeContainer();
        if (BARITONE.isActive()) BARITONE.stop();
        if (shulkPos != null && !isAir(shulkPos)) BARITONE.breakBlock(shulkPos.x(), shulkPos.y(), shulkPos.z(), true);
        Jobs.failed(this, "storing the haul failed: " + reason, "");
    }

    private void echTimeout(String what) {
        if (echestStepTicks > CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks) abortEchest(what + " timed out");
    }

    private void resendClose() {
        if (!INVENTORY.hasActiveRequest() && echestStepTicks % 5 == 0) closeContainer();
    }

    private void dumpEchestShulkers() {
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (c == null) { warn("[dry-run] ender chest container is null - cannot read contents"); return; }
        int chestSlots = Math.max(0, c.getSize() - 36);
        info("[dry-run] ===== Ender chest shulker scan ({} container slots) =====", chestSlots);
        int shulkers = 0, readEmpty = 0;
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (s == Container.EMPTY_STACK) continue;
            String name = itemName(s);
            if (name == null || !name.endsWith("shulker_box")) {
                info("[dry-run]  slot {}: {} (not a shulker)", i, name);
                continue;
            }
            shulkers++;
            int inner = containerContents(s).size();
            boolean empty = isEmptyShulker(s);
            if (empty) readEmpty++;
            String cn = customName(s);
            info("[dry-run]  slot {}: {}{} -> {} inner stacks, isEmpty={}{}",
                i, name, cn == null ? "" : " \"" + cn + "\"", inner, empty,
                empty ? "  <-- would use as buffer" : "");
        }
        info("[dry-run] ===== {} shulkers, {} read as EMPTY (buffer candidates) =====", shulkers, readEmpty);
        info("[dry-run] If any NAMED/full shulker above shows 0 inner stacks + isEmpty=true, content-reading is BROKEN - do NOT store.");
    }

    private @Nullable String customName(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return null;
        var comp = s.getDataComponentsOrEmpty().get(DataComponentTypes.CUSTOM_NAME);
        return comp == null ? null : com.aquarius.util.ComponentSerializer.serializePlain(comp);
    }

    private boolean containerLoaded(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (c.getItemStack(i) != Container.EMPTY_STACK) return true;
        return false;
    }

    private boolean containerHasRoom(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (c.getItemStack(i) == Container.EMPTY_STACK) return true;
        return false;
    }

    private int echestFreeSlots(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        int free = 0;
        for (int i = 0; i < chestSlots; i++) if (c.getItemStack(i) == Container.EMPTY_STACK) free++;
        return free;
    }

    private int keepTotalInWindow(Container c) {
        return keepTotalInPlayer(c, Math.max(0, c.getSize() - 36), c.getSize());
    }

    private int countFilledShulkers() { return countInInv(this::isFilledShulker); }
    private boolean hasEmptyShulker() { return InventoryUtil.searchPlayerInventory(this::isEmptyShulker) != -1; }

    private int countInInv(java.util.function.Predicate<ItemStack> pred) {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int i = 9; i <= 44; i++) if (pred.test(inv.get(i))) n++;
        return n;
    }

    private int tripEmptiesTarget() {
        return Math.min(CONFIG.client.extra.aquariusMiner.emptiesPerTrip, echestFreeAfterExtract);
    }

    private java.util.List<BlockPos> depositChestList() { return parseChests(CONFIG.client.extra.aquariusMiner.depositChests); }
    private java.util.List<BlockPos> supplyChestList()  { return parseChests(CONFIG.client.extra.aquariusMiner.supplyChests); }

    private java.util.List<BlockPos> parseChests(List<String> raw) {
        java.util.List<BlockPos> out = new java.util.ArrayList<>();
        for (String s : raw) {
            String[] p = s.trim().split("\\s+");
            if (p.length != 3) continue;
            try { out.add(new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]))); }
            catch (NumberFormatException ignored) {}
        }
        return out;
    }

    private @Nullable BlockPos nearestChest(java.util.List<BlockPos> list) {
        BlockPos feet = BARITONE.getPlayerContext().playerFeet();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos c : list) {
            if (triedChests.contains(c)) continue;
            double dx = c.x() - feet.x(), dy = c.y() - feet.y(), dz = c.z() - feet.z();
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bestD) { bestD = d; best = c; }
        }
        int max = CONFIG.client.extra.aquariusMiner.maxDepositDistance;
        if (best != null && max > 0 && bestD > (double) max * max) return null;
        return best;
    }

    private void beginDepositTrip() {
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false; storing = false; echestCycle = false;
        triedChests.clear();
        nextDepositLeg = false; nextSupplyLeg = false; pendingDepositPause = null;
        tripExtracted = false; tripRefilled = false; echestFreeAfterExtract = 0;
        tripEchPos = null;
        int echSlot = InventoryUtil.searchPlayerInventory(this::isEnderChestItem);
        if (echSlot == -1) { depositPauseMsg("no ender chest to open the shulker buffer"); return; }
        tripEchItem = ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(echSlot).getId());
        BlockPos c = nearestChest(depositChestList());
        if (c == null) { depositPause(depositChestList(), "deposit"); return; }
        depositChest = c;
        depositing = true;
        startTravel(c, DepositPhase.PATH_TO_DEPOSIT);
        info("Deposit trip: heading to deposit chest {} (filled shulkers stay in the ender chest until I'm there).", depositChest);
    }

    private void startTravel(BlockPos chest, DepositPhase phase) {
        depositPhase = phase;
        depositTripTicks = 0;
        depositGoal = new GoalNear(chest.x(), chest.y(), chest.z(), 9);
        BARITONE.pathTo(depositGoal);
    }

    private void startSupplyLeg() {
        triedChests.clear();
        BlockPos c = nearestChest(supplyChestList());
        if (c == null) {
            if (countInInv(this::isEmptyShulker) > 0) gotoStockOrDone();
            else depositPause(supplyChestList(), "supply");
            return;
        }
        depositChest = c;
        startTravel(c, DepositPhase.PATH_TO_SUPPLY);
    }

    private void beginExtract() {
        tripEchPos = selectStorageSpot();
        if (tripEchPos == null || tripEchItem == null) { depositPauseMsg("no spot to place the ender chest at the deposit chest"); return; }
        BARITONE.placeBlock(tripEchPos.x(), tripEchPos.y(), tripEchPos.z(), tripEchItem);
        depositPhase = DepositPhase.PULL_PLACE; depositTripTicks = 0;
    }

    private void afterDeposit() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (!finishAfterDeposit && cfg.refillEmpties
                && tripEmptiesTarget() > 0
                && countInInv(this::isEmptyShulker) < tripEmptiesTarget()) {
            startSupplyLeg();
        } else {
            gotoStockOrDone();
        }
    }

    private void gotoStockOrDone() {
        if (countInInv(this::isEmptyShulker) > 0 && isEnderChestInInv()) {
            tripEchPos = selectStorageSpot();
            if (tripEchPos != null && tripEchItem != null) {
                tripRefilled = true;
                BARITONE.placeBlock(tripEchPos.x(), tripEchPos.y(), tripEchPos.z(), tripEchItem);
                depositPhase = DepositPhase.STOCK_PLACE; depositTripTicks = 0;
                return;
            }
        }
        depositPhase = DepositPhase.DONE;
    }

    private void depositPause(java.util.List<BlockPos> list, String kind) {
        depositPauseMsg(list.isEmpty() ? "no " + kind + " chests set" : "no reachable " + kind + " chest");
    }

    private void depositPauseMsg(String msg) {
        depositing = false; paused = true;
        if (BARITONE.isActive()) BARITONE.stop();
        warn("Deposit trip: {}. Mining paused - toggle /aquariusminer off/on to retry.", msg);
        inGameAlertActivePlayer("<red>Aquarius Miner: " + msg);
    }

    private void depositTripTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        depositTripTicks++;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        switch (depositPhase) {
            case PATH_TO_DEPOSIT, PATH_TO_SUPPLY -> {
                boolean supply = depositPhase == DepositPhase.PATH_TO_SUPPLY;
                BlockPos feet = BARITONE.getPlayerContext().playerFeet();
                if (depositGoal != null && depositGoal.isInGoal(feet.x(), feet.y(), feet.z())) {
                    if (BARITONE.isActive()) BARITONE.stop();
                    if (supply) { open(depositChest); depositPhase = DepositPhase.OPEN_SUPPLY; depositTripTicks = 0; }
                    else if (!tripExtracted) beginExtract();
                    else { open(depositChest); depositPhase = DepositPhase.OPEN_DEPOSIT; depositTripTicks = 0; }
                } else if (!BARITONE.isActive() || depositTripTicks > cfg.maxClearTicks) {
                    warn("Couldn't reach {} chest {} - trying another.", supply ? "supply" : "deposit", depositChest);
                    tryNextChest(supply);
                }
            }
            case PULL_PLACE -> { if (placed(tripEchPos)) { depositPhase = DepositPhase.PULL_OPEN; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) depositPauseMsg("couldn't place the ender chest to collect filled shulkers"); }
            case PULL_OPEN -> { if (openId != 0) { depositPhase = DepositPhase.PULL_FILLED; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) depositPauseMsg("ender chest didn't open (collecting filled shulkers)"); }
            case PULL_FILLED -> pullFilledTick();
            case PULL_CLOSE -> { if (openId == 0) { breakAt(tripEchPos); depositPhase = DepositPhase.PULL_BREAK; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) closeContainer(); }
            case PULL_BREAK -> { if (isAir(tripEchPos)) { BARITONE.pickup(); depositPhase = DepositPhase.PULL_PICKUP; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) breakAt(tripEchPos); }
            case PULL_PICKUP -> {
                if (depositTripTicks > 30 || !BARITONE.isActive()) {
                    tripExtracted = true; tripEchPos = null;
                    if (countInInv(this::isLootFilledShulker) > 0) { open(depositChest); depositPhase = DepositPhase.OPEN_DEPOSIT; depositTripTicks = 0; }
                    else afterDeposit();
                }
            }
            case OPEN_DEPOSIT -> {
                if (openId != 0) { depositPhase = DepositPhase.DEPOSIT_FILLED; depositTripTicks = 0; depositTripStall = 0; lastTripCount = -1; }
                else if (depositTripTicks > cfg.storeStepTimeoutTicks) tryNextChest(false);
            }
            case DEPOSIT_FILLED -> depositFilledTick();
            case CLOSE_DEPOSIT -> {
                if (openId == 0) {
                    if (pendingDepositPause != null) { String m = pendingDepositPause; pendingDepositPause = null; depositPauseMsg(m); }
                    else if (nextDepositLeg) { nextDepositLeg = false; startTravel(depositChest, DepositPhase.PATH_TO_DEPOSIT); }
                    else afterDeposit();
                } else if (depositTripTicks > cfg.storeStepTimeoutTicks) closeContainer();
            }
            case OPEN_SUPPLY -> {
                if (openId != 0) { depositPhase = DepositPhase.TAKE_EMPTIES; depositTripTicks = 0; }
                else if (depositTripTicks > cfg.storeStepTimeoutTicks) tryNextChest(true);
            }
            case TAKE_EMPTIES -> takeEmptiesTick();
            case CLOSE_SUPPLY -> {
                if (openId == 0) {
                    if (nextSupplyLeg) { nextSupplyLeg = false; startTravel(depositChest, DepositPhase.PATH_TO_SUPPLY); }
                    else gotoStockOrDone();
                } else if (depositTripTicks > cfg.storeStepTimeoutTicks) closeContainer();
            }
            case STOCK_PLACE -> { if (placed(tripEchPos)) { depositPhase = DepositPhase.STOCK_OPEN; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) depositPauseMsg("couldn't place the ender chest to stock empties"); }
            case STOCK_OPEN -> { if (openId != 0) { depositPhase = DepositPhase.STOCK_EMPTIES; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) depositPauseMsg("ender chest didn't open (stocking empties)"); }
            case STOCK_EMPTIES -> stockEmptiesTick();
            case STOCK_CLOSE -> { if (openId == 0) { breakAt(tripEchPos); depositPhase = DepositPhase.STOCK_BREAK; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) closeContainer(); }
            case STOCK_BREAK -> { if (isAir(tripEchPos)) { BARITONE.pickup(); depositPhase = DepositPhase.STOCK_PICKUP; depositTripTicks = 0; } else if (depositTripTicks > cfg.storeStepTimeoutTicks) breakAt(tripEchPos); }
            case STOCK_PICKUP -> { if (depositTripTicks > 30 || !BARITONE.isActive()) { tripEchPos = null; finishTrip(); } }
            case DONE -> finishTrip();
        }
    }

    private void pullFilledTick() {
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { depositPhase = DepositPhase.PULL_CLOSE; return; }
        if (!depositTimer.tick(CONFIG.client.extra.aquariusMiner.depositDelayTicks)) return;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int src = c == null ? -1 : findContainerSlot(c, this::isLootFilledShulker);
        if (src == -1 || emptyMainSlots() == 0) {
            echestFreeAfterExtract = c == null ? 0 : echestFreeSlots(c);
            closeContainer(); depositPhase = DepositPhase.PULL_CLOSE; depositTripTicks = 0; return;
        }
        shiftClick(c, src);
    }

    private void stockEmptiesTick() {
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { depositPhase = DepositPhase.STOCK_CLOSE; return; }
        if (!depositTimer.tick(CONFIG.client.extra.aquariusMiner.depositDelayTicks)) return;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int src = c == null ? -1 : findPlayerWindowSlot(c, this::isEmptyShulker);
        if (src == -1 || (c != null && !containerHasRoom(c))) {
            closeContainer(); depositPhase = DepositPhase.STOCK_CLOSE; depositTripTicks = 0; return;
        }
        shiftClick(c, src);
    }

    private void depositFilledTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { depositPhase = DepositPhase.CLOSE_DEPOSIT; return; }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int src = findPlayerWindowSlot(c, this::isLootFilledShulker);
        if (src == -1) { closeContainer(); depositPhase = DepositPhase.CLOSE_DEPOSIT; depositTripTicks = 0; return; }
        int cnt = countLootFilledInWindow(c);
        if (cnt == lastTripCount) {
            if (++depositTripStall > 6) {
                triedChests.add(depositChest);
                BlockPos next = nearestChest(depositChestList());
                closeContainer();
                depositPhase = DepositPhase.CLOSE_DEPOSIT;
                depositTripTicks = 0;
                if (next != null) { depositChest = next; nextDepositLeg = true; }
                else pendingDepositPause = "all deposit chests full";
                return;
            }
        } else { depositTripStall = 0; lastTripCount = cnt; }
        shiftClick(c, src);
    }

    private void takeEmptiesTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { depositPhase = DepositPhase.CLOSE_SUPPLY; return; }
        if (countInInv(this::isEmptyShulker) >= tripEmptiesTarget() || emptyMainSlots() == 0) {
            closeContainer(); depositPhase = DepositPhase.CLOSE_SUPPLY; depositTripTicks = 0; return;
        }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int src = findContainerSlot(c, this::isEmptyShulker);
        if (src == -1) {
            triedChests.add(depositChest);
            BlockPos next = nearestChest(supplyChestList());
            closeContainer();
            depositPhase = DepositPhase.CLOSE_SUPPLY;
            depositTripTicks = 0;
            if (next != null) { depositChest = next; nextSupplyLeg = true; }
            return;
        }
        shiftClick(c, src);
    }

    private int countLootFilledInWindow(Container c) {
        int size = c.getSize();
        int n = 0;
        for (int i = Math.max(0, size - 36); i < size; i++) if (isLootFilledShulker(c.getItemStack(i))) n++;
        return n;
    }

    private void tryNextChest(boolean supply) {
        if (BARITONE.isActive()) BARITONE.stop();
        triedChests.add(depositChest);
        BlockPos next = nearestChest(supply ? supplyChestList() : depositChestList());
        if (next == null) {
            if (supply) {
                if (countInInv(this::isEmptyShulker) > 0) gotoStockOrDone();
                else depositPauseMsg("no reachable supply chest");
            } else {
                if (tripExtracted && countInInv(this::isLootFilledShulker) == 0) afterDeposit();
                else depositPauseMsg("no reachable deposit chest");
            }
            return;
        }
        depositChest = next;
        startTravel(next, supply ? DepositPhase.PATH_TO_SUPPLY : DepositPhase.PATH_TO_DEPOSIT);
    }

    private void finishTrip() {
        depositing = false;
        if (BARITONE.isActive()) BARITONE.stop();
        if (finishAfterDeposit) { finishAfterDeposit = false; completeRun(); return; }
        if (!tripRefilled) {
            depositPauseMsg(CONFIG.client.extra.aquariusMiner.refillEmpties
                ? "out of empty shulkers (supply chests had none)"
                : "out of empty shulkers (refill is off)");
            return;
        }
        areaActive = false; sawActive = false;
        info("Deposit trip done; resuming mining.");
    }

    private static final int STORE_RESERVE_SLOTS = 2;

    private int emptyMainSlots() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int empty = 0;
        for (int i = 9; i <= 35; i++) {
            if (inv.get(i) == Container.EMPTY_STACK) empty++;
        }
        return empty;
    }

    private int emptyPlayerSlots() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int empty = 0;
        for (int i = 9; i <= 44; i++) if (inv.get(i) == Container.EMPTY_STACK) empty++;
        return empty;
    }

    private boolean canHoldMoreKeep() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 35; i++) {
            ItemStack s = inv.get(i);
            if (s == Container.EMPTY_STACK) return true;
            if (isKeep(s) && s.getAmount() < maxStackSize(s)) return true;
        }
        return false;
    }

    private int maxStackSize(ItemStack s) {
        var data = ItemRegistry.REGISTRY.get(s.getId());
        return data == null ? 64 : data.stackSize();
    }

    private boolean sweepHotbarTargets() {
        if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) return false;
        if (INVENTORY.hasActiveRequest()) return false;
        Container inv = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (inv == null) return false;
        for (int i = 36; i <= 44; i++) {
            ItemStack s = inv.getItemStack(i);
            if (!isKeep(s)) continue;
            if (!mainInvHasRoomFor(inv, s)) continue;
            shiftClick(inv, i);
            return true;
        }
        return false;
    }

    private boolean mainInvHasRoomFor(Container inv, ItemStack s) {
        int max = maxStackSize(s);
        for (int i = 9; i <= 35; i++) {
            ItemStack m = inv.getItemStack(i);
            if (m == Container.EMPTY_STACK) return true;
            if (m.getId() == s.getId()
                && java.util.Objects.equals(m.getDataComponents(), s.getDataComponents())
                && m.getAmount() < max) return true;
        }
        return false;
    }

    private enum Take { WAIT, DONE, NONE_THERE }

    /**
     * Takes one matching item out of the open container. What the bot carries has to be read from the window too:
     * the player inventory isn't updated before the container closes.
     */
    private Take takeFromWindow(java.util.function.Predicate<ItemStack> wanted) {
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (!windowLoaded(c)) return Take.WAIT;
        if (findPlayerWindowSlot(c, wanted) != -1) return Take.DONE;
        int slot = findContainerSlot(c, wanted);
        if (slot == -1) return Take.NONE_THERE;
        if (depositTimer.tick(CONFIG.client.extra.aquariusMiner.depositDelayTicks)) shiftClick(c, slot);
        return Take.WAIT;
    }

    private @Nullable ItemData windowItem(java.util.function.Predicate<ItemStack> wanted) {
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int slot = findPlayerWindowSlot(c, wanted);
        return slot == -1 ? null : ItemRegistry.REGISTRY.get(c.getItemStack(slot).getId());
    }

    /** True once the bot doesn't carry one of these anymore. */
    private boolean returnToWindow(@Nullable ItemData item) {
        if (item == null) return true;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (!windowLoaded(c)) return false;
        int slot = findPlayerWindowSlot(c, s -> matchesName(s, item.name()));
        if (slot == -1) return true;
        if (depositTimer.tick(CONFIG.client.extra.aquariusMiner.depositDelayTicks)) shiftClick(c, slot);
        return false;
    }

    /** The contents arrive after the window opens. The bot always carries something, so an all-empty window hasn't loaded. */
    private boolean windowLoaded(Container c) {
        for (int i = 0; i < c.getSize(); i++) if (c.getItemStack(i) != Container.EMPTY_STACK) return true;
        return false;
    }

    /** What the bot carries, also while a container is open. */
    private List<ItemStack> carried() {
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int first = c.getContainerId() == 0 ? 9 : Math.max(0, c.getSize() - 36);
        var out = new java.util.ArrayList<ItemStack>(36);
        for (int i = first; i < first + 36 && i < c.getSize(); i++) out.add(c.getItemStack(i));
        return out;
    }

    private boolean beginRestock() {
        int echestSlot = InventoryUtil.searchPlayerInventory(this::isEnderChestItem);
        BlockPos spot = selectStorageSpot();
        if (spot == null && digSpot(this::beginRestock)) return true;
        if (echestSlot == -1 || spot == null) {
            supplyRetryAt = ticks + SUPPLY_RETRY_TICKS;
            warn("Cannot restock here: no ender chest or no spot for it. Next try in {}s.", SUPPLY_RETRY_TICKS / 20);
            return false;
        }
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        restockKeyword = currentToolKeyword();
        restockAnyPick = anyPickMines() && !carriesFreshTool(restockKeyword);
        restockShulkerPos = null; restockShulkerItem = null;
        restockEchestItem = ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(echestSlot).getId());
        restockEchestPos = spot;
        restocking = true;
        info("Tool spent - starting restock cycle.");
        setRestockPhase(RestockPhase.PLACE_ECHEST);
        return true;
    }

    private void setRestockPhase(RestockPhase phase) {
        restockPhase = phase;
        restockStepTicks = 0;
        switch (phase) {
            case PLACE_ECHEST -> place(restockEchestPos, restockEchestItem);
            case OPEN_ECHEST, REOPEN_ECHEST -> open(restockEchestPos);
            case PLACE_SHULKER -> place(restockShulkerPos, restockShulkerItem);
            case OPEN_SHULKER -> open(restockShulkerPos);
            case CLOSE_ECHEST, CLOSE_SHULKER, CLOSE_ECHEST2 -> closeContainer();
            case BREAK_SHULKER -> breakAt(restockShulkerPos);
            case BREAK_ECHEST -> echBreakIssued = false;
            case PICKUP_SHULKER, PICKUP_ECHEST -> BARITONE.pickup();
            default -> { }
        }
    }

    private void restockTick() {
        restockStepTicks++;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        switch (restockPhase) {
            case PLACE_ECHEST -> { if (placed(restockEchestPos)) setRestockPhase(RestockPhase.OPEN_ECHEST); else {
                restockEchestPos = placeAgain(restockEchestPos, restockEchestItem, restockStepTicks);
                timeoutRestock("place ender chest");
            } }
            case OPEN_ECHEST -> { if (openId != 0) setRestockPhase(RestockPhase.TAKE_SHULKER); else { openAgain(restockEchestPos, restockEchestItem, restockStepTicks); timeoutRestock("open ender chest"); } }
            case TAKE_SHULKER -> {
                if (openId == 0) { abortRestock("ender chest closed early"); return; }
                switch (takeFromWindow(this::isToolShulker)) {
                    case DONE -> { restockShulkerItem = windowItem(this::isToolShulker); setRestockPhase(RestockPhase.CLOSE_ECHEST); }
                    case NONE_THERE -> {
                        if (mineOnWithoutTool()) setRestockPhase(RestockPhase.CLOSE_ECHEST2);
                        else abortRestock("no tool-shulker in the ender chest");
                    }
                    case WAIT -> timeoutRestock("take tool-shulker");
                }
            }
            case CLOSE_ECHEST -> {
                if (openId == 0) {
                    restockShulkerPos = selectStorageSpot();
                    if (restockShulkerPos == null && digSpot(() -> { if (selectStorageSpot() == null) abortRestock("no spot to place the tool-shulker"); })) return;
                    if (restockShulkerPos == null) { abortRestock("no spot to place the tool-shulker"); return; }
                    setRestockPhase(RestockPhase.PLACE_SHULKER);
                } else timeoutRestock("close ender chest");
            }
            case PLACE_SHULKER -> { if (placed(restockShulkerPos)) setRestockPhase(RestockPhase.OPEN_SHULKER); else {
                restockShulkerPos = placeAgain(restockShulkerPos, restockShulkerItem, restockStepTicks);
                timeoutRestock("place tool-shulker");
            } }
            case OPEN_SHULKER -> { if (openId != 0) setRestockPhase(RestockPhase.TAKE_TOOL); else { openAgain(restockShulkerPos, restockShulkerItem, restockStepTicks); timeoutRestock("open tool-shulker"); } }
            case TAKE_TOOL -> {
                if (openId == 0) { abortRestock("tool-shulker closed early"); return; }
                switch (takeFromWindow(this::isFreshTool)) {
                    case DONE -> setRestockPhase(RestockPhase.CLOSE_SHULKER);
                    case NONE_THERE -> abortRestock("no fresh tool in the tool-shulker");
                    case WAIT -> timeoutRestock("take tool");
                }
            }
            case CLOSE_SHULKER -> { if (openId == 0) setRestockPhase(RestockPhase.BREAK_SHULKER); else timeoutRestock("close tool-shulker"); }
            case BREAK_SHULKER -> { if (isAir(restockShulkerPos)) setRestockPhase(RestockPhase.PICKUP_SHULKER); else timeoutRestock("break tool-shulker"); }
            case PICKUP_SHULKER -> { if (hasShulkerType(restockShulkerItem) || restockStepTicks > 200) setRestockPhase(RestockPhase.REOPEN_ECHEST); }
            case REOPEN_ECHEST -> { if (openId != 0) setRestockPhase(RestockPhase.RETURN_SHULKER); else { openAgain(restockEchestPos, restockEchestItem, restockStepTicks); timeoutRestock("reopen ender chest"); } }
            case RETURN_SHULKER -> {
                if (openId == 0) { abortRestock("ender chest closed early"); return; }
                if (returnToWindow(restockShulkerItem)) setRestockPhase(RestockPhase.CLOSE_ECHEST2);
                else timeoutRestock("return tool-shulker");
            }
            case CLOSE_ECHEST2 -> { if (openId == 0) setRestockPhase(RestockPhase.BREAK_ECHEST); else timeoutRestock("close ender chest"); }
            case BREAK_ECHEST -> { if (isAir(restockEchestPos)) setRestockPhase(RestockPhase.PICKUP_ECHEST); else breakRestockEchest(restockEchestPos); timeoutRestock("break ender chest"); }
            case PICKUP_ECHEST -> { if (restockStepTicks > 60 || !BARITONE.isActive()) setRestockPhase(RestockPhase.DONE); }
            case DONE -> {
                restocking = false;
                areaActive = false; sawActive = false;
                info("Restock done; resuming mining.");
            }
        }
    }

    private void abortRestock(String reason) {
        restocking = false;
        paused = true;
        if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) closeContainer();
        if (BARITONE.isActive()) BARITONE.stop();
        Jobs.failed(this, "restocking tools failed: " + reason, "");
    }

    private void timeoutRestock(String what) {
        if (restockStepTicks > CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks) abortRestock(what + " timed out");
    }

    private boolean beginSupplyRestock(Supply what) {
        int echestSlot = InventoryUtil.searchPlayerInventory(this::isEnderChestItem);
        BlockPos spot = selectStorageSpot();
        if (spot == null && digSpot(() -> beginSupplyRestock(what))) return true;
        if (echestSlot == -1 || spot == null) {
            // no room in a narrow tunnel, for example. There may be some further on
            supplyRetryAt = ticks + SUPPLY_RETRY_TICKS;
            warn("Cannot restock {} here: no ender chest or no spot for it. Mining on, next try in {}s.", what.label, SUPPLY_RETRY_TICKS / 20);
            return false;
        }
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        supply = what;
        supplyShulkerPos = null; supplyShulkerItem = null;
        supplyEchestItem = ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(echestSlot).getId());
        supplyEchestPos = spot;
        supplyRestocking = true;
        info("Running low - starting {} restock cycle.", supply.label);
        setSupplyPhase(SupplyPhase.PLACE_ECHEST);
        return true;
    }

    private void setSupplyPhase(SupplyPhase phase) {
        supplyPhase = phase;
        supplyStepTicks = 0;
        switch (phase) {
            case PLACE_ECHEST -> place(supplyEchestPos, supplyEchestItem);
            case OPEN_ECHEST, REOPEN_ECHEST -> open(supplyEchestPos);
            case PLACE_SHULKER -> place(supplyShulkerPos, supplyShulkerItem);
            case OPEN_SHULKER -> open(supplyShulkerPos);
            case CLOSE_ECHEST, CLOSE_SHULKER, CLOSE_ECHEST2 -> closeContainer();
            case BREAK_SHULKER -> breakAt(supplyShulkerPos);
            case BREAK_ECHEST -> echBreakIssued = false;
            case PICKUP_SHULKER, PICKUP_ECHEST -> BARITONE.pickup();
            case TAKE_ITEMS -> { supplyTakeStall = 0; lastSupplyCount = -1; }
            default -> { }
        }
    }

    private void supplyTick() {
        supplyStepTicks++;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        switch (supplyPhase) {
            case PLACE_ECHEST -> { if (placed(supplyEchestPos)) setSupplyPhase(SupplyPhase.OPEN_ECHEST); else {
                supplyEchestPos = placeAgain(supplyEchestPos, supplyEchestItem, supplyStepTicks);
                timeoutSupply("place ender chest");
            } }
            case OPEN_ECHEST -> { if (openId != 0) setSupplyPhase(SupplyPhase.TAKE_SHULKER); else { openAgain(supplyEchestPos, supplyEchestItem, supplyStepTicks); timeoutSupply("open ender chest"); } }
            case TAKE_SHULKER -> {
                if (openId == 0) { abortSupply("ender chest closed early"); return; }
                switch (takeFromWindow(this::isSupplyShulker)) {
                    case DONE -> { supplyShulkerItem = windowItem(this::isSupplyShulker); setSupplyPhase(SupplyPhase.CLOSE_ECHEST); }
                    case NONE_THERE -> {
                        suppliesUsedUp.add(supply);
                        warn("No {}-shulker in the ender chest - {} restock disabled for this run.", supply.label, supply.label);
                        inGameAlertActivePlayer("<yellow>Aquarius Miner: no " + supply.label + "-shulker to restock");
                        setSupplyPhase(SupplyPhase.CLOSE_ECHEST2);
                    }
                    case WAIT -> timeoutSupply("take " + supply.label + "-shulker");
                }
            }
            case CLOSE_ECHEST -> {
                if (openId == 0) {
                    supplyShulkerPos = selectStorageSpot();
                    if (supplyShulkerPos == null && digSpot(() -> { if (selectStorageSpot() == null) abortSupply("no spot to place the " + supply.label + "-shulker"); })) return;
                    if (supplyShulkerPos == null) { abortSupply("no spot to place the " + supply.label + "-shulker"); return; }
                    setSupplyPhase(SupplyPhase.PLACE_SHULKER);
                } else timeoutSupply("close ender chest");
            }
            case PLACE_SHULKER -> { if (placed(supplyShulkerPos)) setSupplyPhase(SupplyPhase.OPEN_SHULKER); else {
                supplyShulkerPos = placeAgain(supplyShulkerPos, supplyShulkerItem, supplyStepTicks);
                timeoutSupply("place " + supply.label + "-shulker");
            } }
            case OPEN_SHULKER -> { if (openId != 0) setSupplyPhase(SupplyPhase.TAKE_ITEMS); else { openAgain(supplyShulkerPos, supplyShulkerItem, supplyStepTicks); timeoutSupply("open " + supply.label + "-shulker"); } }
            case TAKE_ITEMS -> takeSupplyTick();
            case CLOSE_SHULKER -> { if (openId == 0) setSupplyPhase(SupplyPhase.BREAK_SHULKER); else timeoutSupply("close " + supply.label + "-shulker"); }
            case BREAK_SHULKER -> { if (isAir(supplyShulkerPos)) setSupplyPhase(SupplyPhase.PICKUP_SHULKER); else timeoutSupply("break " + supply.label + "-shulker"); }
            case PICKUP_SHULKER -> { if (hasShulkerType(supplyShulkerItem) || supplyStepTicks > 200) setSupplyPhase(SupplyPhase.REOPEN_ECHEST); }
            case REOPEN_ECHEST -> { if (openId != 0) setSupplyPhase(SupplyPhase.RETURN_SHULKER); else { openAgain(supplyEchestPos, supplyEchestItem, supplyStepTicks); timeoutSupply("reopen ender chest"); } }
            case RETURN_SHULKER -> {
                if (openId == 0) { abortSupply("ender chest closed early"); return; }
                if (returnToWindow(supplyShulkerItem)) setSupplyPhase(SupplyPhase.CLOSE_ECHEST2);
                else timeoutSupply("return " + supply.label + "-shulker");
            }
            case CLOSE_ECHEST2 -> { if (openId == 0) setSupplyPhase(SupplyPhase.BREAK_ECHEST); else timeoutSupply("close ender chest"); }
            case BREAK_ECHEST -> { if (isAir(supplyEchestPos)) setSupplyPhase(SupplyPhase.PICKUP_ECHEST); else breakRestockEchest(supplyEchestPos); timeoutSupply("break ender chest"); }
            case PICKUP_ECHEST -> { if (supplyStepTicks > 60 || !BARITONE.isActive()) setSupplyPhase(SupplyPhase.DONE); }
            case DONE -> {
                supplyRestocking = false;
                areaActive = false; sawActive = false;
                if (supplyLow(supply) && suppliesUsedUp.add(supply)) {
                    warn("Still low after the {} restock - not trying again in this run.", supply.label);
                }
                info("Restock done ({} {} on hand); resuming mining.", supplyOnHand(supply), supply.label);
            }
        }
    }

    private void takeSupplyTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { setSupplyPhase(SupplyPhase.CLOSE_SHULKER); return; }
        if (supplyOnHand(supply) >= (supply == Supply.FOOD ? cfg.foodRestockCount : cfg.lightRestockCount)) { setSupplyPhase(SupplyPhase.CLOSE_SHULKER); return; }
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (!windowLoaded(c)) { timeoutSupply("load " + supply.label + "-shulker contents"); return; }
        int slot = supply == Supply.FOOD ? findBestFoodSlot(c) : findLightSlot(c);
        if (slot == -1) { setSupplyPhase(SupplyPhase.CLOSE_SHULKER); return; }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;
        int cur = supplyOnHand(supply);
        if (cur == lastSupplyCount) {
            if (++supplyTakeStall > 6) { setSupplyPhase(SupplyPhase.CLOSE_SHULKER); return; }
        } else { supplyTakeStall = 0; lastSupplyCount = cur; }
        shiftClick(c, slot);
    }

    private void abortSupply(String reason) {
        supplyRestocking = false;
        paused = true;
        if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) closeContainer();
        if (BARITONE.isActive()) BARITONE.stop();
        warn("{} restock aborted: {}. Mining paused - toggle /aquariusminer off/on to retry.", supply.label, reason);
        inGameAlertActivePlayer("<red>Aquarius Miner " + supply.label + " restock failed: " + reason);
    }

    private void timeoutSupply(String what) {
        if (supplyStepTicks > CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks) abortSupply(what + " timed out");
    }

    private int supplyOnHand(Supply what) { return what == Supply.FOOD ? countGoodFood() : countLights(); }

    private boolean supplyLow(Supply what) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        return switch (what) {
            case FOOD -> cfg.restockFood && countGoodFood() < cfg.minFoodOnHand;
            case LIGHTS -> cfg.placeLights && cfg.restockLights && countLights() < cfg.minLightsOnHand;
        };
    }

    private boolean isSupplyShulker(@Nullable ItemStack s) { return supply == Supply.FOOD ? isFoodShulker(s) : isLightShulker(s); }

    private int countLights() {
        int n = 0;
        for (ItemStack s : carried()) if (isLight(s)) n += s.getAmount();
        return n;
    }

    private int findLightSlot(Container c) {
        for (String name : CONFIG.client.extra.aquariusMiner.lightItems) {
            int slot = findContainerSlot(c, s -> matchesName(s, name));
            if (slot != -1) return slot;
        }
        return -1;
    }

    /** Lights that are being mined for (glowstone) are haul, not a supply. */
    private boolean isLightShulker(@Nullable ItemStack s) {
        if (!isShulkerBox(s)) return false;
        for (ItemStack inner : containerContents(s)) if (isLight(inner) && !isKeep(inner)) return true;
        return false;
    }

    private @Nullable FoodData foodData(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return null;
        return FoodRegistry.REGISTRY.get(s.getId());
    }

    private boolean isGoodFood(@Nullable ItemStack s) {
        FoodData f = foodData(s);
        if (f == null || !f.isSafeFood()) return false;
        return !CONFIG.client.extra.aquariusMiner.riskyFoods.contains(f.name());
    }

    private int countGoodFood() {
        int n = 0;
        for (ItemStack s : carried()) if (isGoodFood(s)) n += s.getAmount();
        return n;
    }

    private int foodPriority(@Nullable ItemStack s) {
        String n = itemName(s);
        if (n == null) return Integer.MAX_VALUE;
        if (n.equals("golden_carrot")) return 1;
        if (n.equals("enchanted_golden_apple")) return 2;
        if (n.equals("golden_apple")) return 3;
        FoodData f = foodData(s);
        if (f != null && f.canAlwaysEat()) return 3;
        if (n.startsWith("cooked_") || n.equals("bread") || n.equals("baked_potato")) return 4;
        return 5;
    }

    private int findBestFoodSlot(Container c) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        int best = -1, bestPri = Integer.MAX_VALUE;
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isGoodFood(s)) continue;
            int pri = foodPriority(s);
            if (pri < bestPri) { bestPri = pri; best = i; }
        }
        return best;
    }

    private boolean isFoodShulker(@Nullable ItemStack s) {
        String n = itemName(s);
        if (n == null || !n.endsWith("shulker_box")) return false;
        for (ItemStack inner : containerContents(s)) if (isGoodFood(inner)) return true;
        return false;
    }

    private void place(@Nullable BlockPos pos, @Nullable ItemData item) {
        if (pos != null && item != null) BARITONE.placeBlock(pos.x(), pos.y(), pos.z(), item);
    }
    /** When the container did not get placed, tries the best spot as of now. Returns where the container goes. */
    private @Nullable BlockPos placeAgain(@Nullable BlockPos pos, @Nullable ItemData item, int stepTicks) {
        if (stepTicks % PLACE_AGAIN_TICKS != 0 || BARITONE.isActive()) return pos;
        BlockPos spot = selectStorageSpot();
        if (spot == null) {
            digSpot(() -> { });
            return pos;
        }
        place(spot, item);
        return spot;
    }
    /** A click can get lost while the server lags, and so can a container that looked placed. */
    private void openAgain(@Nullable BlockPos pos, @Nullable ItemData item, int stepTicks) {
        if (stepTicks % PLACE_AGAIN_TICKS != 0 || BARITONE.isActive()) return;
        if (isAir(pos)) place(pos, item);
        else if (pos != null && !hasRoomToOpen(pos) && canDigOut(pos.above())) breakAt(pos.above()); // the server put it back after the bot dug it out
        else open(pos);
    }
    private void open(@Nullable BlockPos pos) {
        if (pos != null) BARITONE.rightClickBlock(pos.x(), pos.y(), pos.z());
    }
    private void breakAt(@Nullable BlockPos pos) {
        if (pos != null) BARITONE.breakBlock(pos.x(), pos.y(), pos.z(), true);
    }
    private void closeContainer() {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(new CloseContainer()).priority(ACTION_PRIORITY).build());
    }
    private void shiftClick(Container c, int slot) {
        INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this).actions(new ShiftClick(c.getContainerId(), slot, ShiftClickItemAction.LEFT_CLICK)).priority(ACTION_PRIORITY).build());
    }
    private boolean placed(@Nullable BlockPos p) { return p != null && !World.getBlock(p.x(), p.y(), p.z()).isAir(); }
    private boolean isAir(@Nullable BlockPos p) { return p != null && World.getBlock(p.x(), p.y(), p.z()).isAir(); }

    private int findContainerSlot(Container c, java.util.function.Predicate<ItemStack> pred) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (pred.test(c.getItemStack(i))) return i;
        return -1;
    }
    private int findPlayerWindowSlot(Container c, java.util.function.Predicate<ItemStack> pred) {
        int size = c.getSize();
        for (int i = Math.max(0, size - 36); i < size; i++) if (pred.test(c.getItemStack(i))) return i;
        return -1;
    }

    private int findWindowHotbarFirst(Container c, java.util.function.Predicate<ItemStack> wanted) {
        int size = c.getSize();
        int playerStart = Math.max(0, size - 36);
        int hotbarStart = Math.max(playerStart, size - 9);
        for (int i = hotbarStart; i < size; i++) if (wanted.test(c.getItemStack(i))) return i;
        for (int i = playerStart; i < hotbarStart; i++) if (wanted.test(c.getItemStack(i))) return i;
        return -1;
    }

    private boolean matchesName(@Nullable ItemStack s, String name) {
        String n = itemName(s);
        return n != null && n.equals(name);
    }
    private boolean hasShulkerType(@Nullable ItemData type) {
        if (type == null) return false;
        return InventoryUtil.searchPlayerInventory(s -> matchesName(s, type.name())) != -1;
    }
    private boolean hasRestockSource() {
        return InventoryUtil.searchPlayerInventory(s -> matchesName(s, CONFIG.client.extra.aquariusMiner.restockSourceItem)) != -1;
    }

    private boolean isToolShulker(@Nullable ItemStack s) {
        String n = itemName(s);
        if (n == null || !n.endsWith("shulker_box")) return false;
        for (ItemStack inner : containerContents(s)) if (isFreshTool(inner)) return true;
        return false;
    }

    private List<ItemStack> containerContents(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return List.of();
        List<ItemStack> c = s.getDataComponentsOrEmpty().get(DataComponentTypes.CONTAINER);
        return c == null ? List.of() : c;
    }

    private boolean toolNeedsRestock() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (!hasFreshToolKw(cfg.restockToolKeyword)) return true;
        if (cfg.alsoRestockShovel && !cfg.restockToolKeyword.equals("shovel")
            && !hasFreshToolKw("shovel") && hasFreshToolInShulker("shovel")) return true;
        return false;
    }

    private String currentToolKeyword() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        return hasFreshToolKw(cfg.restockToolKeyword) ? "shovel" : cfg.restockToolKeyword;
    }

    private boolean isFreshTool(@Nullable ItemStack s) { return isFreshToolKw(s, restockKeyword) && (restockAnyPick || isForMining(s)); }

    /** The silk touch pickaxe for the ender chest is no replacement for the one that mines, except when ores are mined with silk touch. */
    private boolean isForMining(@Nullable ItemStack s) {
        String n = itemName(s);
        if (n == null || !n.endsWith("pickaxe")) return true;
        var cfg = CONFIG.client.extra.aquariusMiner;
        return isSilkPick(s) == (cfg.mineMode == MineMode.OreSearch && cfg.oreTool == OreTool.SilkTouch);
    }

    /** Fast area mining also works with silk touch, so there the bot can go on without another pickaxe. */
    private boolean anyPickMines() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        return cfg.mineMode != MineMode.OreSearch && !cfg.legitMine;
    }

    private boolean carriesFreshTool(String kw) { return carries(s -> isFreshToolKw(s, kw)); }

    /** No tool to restock, but the bot can do without: closes up and mines on instead of stopping. */
    private boolean mineOnWithoutTool() {
        if (!anyPickMines() || !carriesFreshTool(restockKeyword)) return false;
        toolsUsedUp = true;
        warn("No {} without silk touch left to restock - mining on with the silk touch one.", restockKeyword);
        return true;
    }

    private boolean isFreshToolKw(@Nullable ItemStack s, String kw) {
        String name = itemName(s);
        if (name == null || !name.endsWith(kw)) return false;
        return remainingDurability(s) >= CONFIG.client.extra.aquariusMiner.restockBelowDurability;
    }

    private boolean hasFreshToolKw(String kw) {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (isFreshToolKw(inv.get(i), kw) && isForMining(inv.get(i))) return true;
        return toolsUsedUp && carriesFreshTool(kw);
    }

    private boolean hasFreshToolInShulker(String kw) {
        return InventoryUtil.searchPlayerInventory(s -> {
            String n = itemName(s);
            if (n == null || !n.endsWith("shulker_box")) return false;
            for (ItemStack inner : containerContents(s)) if (isFreshToolKw(inner, kw)) return true;
            return false;
        }) != -1;
    }

    private int remainingDurability(ItemStack s) {
        var data = ItemRegistry.REGISTRY.get(s.getId());
        if (data == null) return 0;
        Integer maxDamage = data.components().get(DataComponentTypes.MAX_DAMAGE);
        if (maxDamage == null) return Integer.MAX_VALUE;
        Integer damage = s.getDataComponentsOrEmpty().get(DataComponentTypes.DAMAGE);
        return maxDamage - (damage == null ? 0 : damage);
    }

    private int keepTotalInPlayer(Container container, int from, int to) {
        int total = 0;
        for (int i = from; i < to; i++) {
            ItemStack st = container.getItemStack(i);
            if (isKeep(st)) total += st.getAmount();
        }
        return total;
    }

    private boolean hasStorageItem() {
        return InventoryUtil.searchPlayerInventory(this::isStorageItem) != -1;
    }

    private boolean hotbarHasJunk() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 36; i <= 44; i++) if (isJunk(inv.get(i))) return true;
        return false;
    }

    /** Drops junk and moves the haul out of the hotbar, all in one go while the bot stands still, because Grim drops clicks made on the move. */
    private boolean tidyTick(boolean urgent) {
        if (!tidying) {
            if (--tidyCooldown > (urgent ? TIDY_COOLDOWN_TICKS - TIDY_RETRY_TICKS : 0)) return false;
            if (!BOT.isOnGround() || BOT.isSneaking() || MODULE.get(AutoEat.class).isEating()) return false;
            if (INVENTORY.hasActiveRequest() || tidyActions().isEmpty()) return false;
            tidying = true;
            tidyTicks = 0;
            tidyRequest = null;
        }
        boolean done = tidyRequest != null && tidyRequest.isDone();
        if (done || ++tidyTicks > TIDY_TIMEOUT_TICKS) {
            tidying = false;
            tidyCooldown = TIDY_COOLDOWN_TICKS;
            return false;
        }
        int priority = Baritone.getPriority() + 10;
        INPUTS.submit(InputRequest.builder().owner(this).input(Input.builder().build()).priority(priority).build());
        if (tidyRequest == null && BOT.keysReleased()) {
            var request = INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(tidyActions()).actionDelayTicks(1).priority(priority).build());
            if (request != RequestFuture.rejected) tidyRequest = request;
        }
        return true;
    }

    private List<InventoryAction> tidyActions() {
        var actions = new java.util.ArrayList<InventoryAction>();
        Container inv = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        if (inv == null || inv.getContainerId() != 0) return actions;
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.getItemStack(i);
            if (CONFIG.client.extra.aquariusMiner.dropJunk && isJunk(s)) actions.add(new DropItem(i, DropItemAction.DROP_SELECTED_STACK));
            else if (i >= 36 && isKeep(s) && mainInvHasRoomFor(inv, s)) actions.add(new ShiftClick(0, i, ShiftClickItemAction.LEFT_CLICK));
        }
        return actions;
    }

    private boolean isJunk(@Nullable ItemStack stack) {
        if (stack == null || stack == Container.EMPTY_STACK) return false;
        String name = itemName(stack);
        if (name == null) return false;
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (isKeep(stack)) return false;
        if (isShulkerBox(stack)) return false;
        if (isEnderChestItem(stack)) return false;
        if (cfg.storageItems.contains(name)) return false;
        if (name.equals("totem_of_undying")) return false;
        if (isWorkingTool(name)) return false;
        if (isGoodFood(stack)) return false;
        if (cfg.placeLights && isLight(stack)) return false;
        if (cfg.skeletonDefense) {
            if (name.equals("arrow") || name.equals("spectral_arrow") || name.equals("tipped_arrow")) return false;
            if (isBow(name)) return !isBowToKeep(stack);
        }
        if (cfg.junkItems.contains(name)) return true;
        if (cfg.dropBadFood && cfg.riskyFoods.contains(name)) return true;
        return cfg.dropNonKeep;
    }

    private boolean isWorkingTool(@Nullable String name) {
        return name != null && (name.endsWith("pickaxe") || name.endsWith("shovel") || name.endsWith("sword"));
    }

    private boolean isKeep(@Nullable ItemStack stack) {
        String name = itemName(stack);
        if (name == null) return false;
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (cfg.mineMode == MineMode.OreSearch && cfg.oreAutoKeep) return oreKeepSet.contains(name);
        return cfg.keepItems.contains(name);
    }

    private boolean isStorageItem(@Nullable ItemStack stack) {
        String name = itemName(stack);
        if (name == null) return false;
        boolean shulker = name.endsWith("shulker_box");
        if (shulker && CONFIG.client.extra.aquariusMiner.depositToChests && !containerContents(stack).isEmpty()) return false;
        return shulker || CONFIG.client.extra.aquariusMiner.storageItems.contains(name);
    }

    private boolean isShulkerBox(@Nullable ItemStack s) {
        String n = itemName(s);
        return n != null && n.endsWith("shulker_box");
    }
    private boolean isEmptyShulker(@Nullable ItemStack s) { return isShulkerBox(s) && containerContents(s).isEmpty(); }
    private boolean isFilledShulker(@Nullable ItemStack s) { return isShulkerBox(s) && !containerContents(s).isEmpty(); }

    private boolean isEnderChestItem(@Nullable ItemStack s) { return matchesName(s, CONFIG.client.extra.aquariusMiner.restockSourceItem); }
    private boolean isEnderChestInInv() { return InventoryUtil.searchPlayerInventory(this::isEnderChestItem) != -1; }
    private boolean hasEnderChest() { return isEnderChestInInv(); }

    private boolean isToolBearingShulker(@Nullable ItemStack s) {
        String n = itemName(s);
        if (n == null || !n.endsWith("shulker_box")) return false;
        for (ItemStack inner : containerContents(s)) {
            String in = itemName(inner);
            if (in != null && in.endsWith(CONFIG.client.extra.aquariusMiner.restockToolKeyword)) return true;
        }
        return false;
    }

    private boolean isLootFilledShulker(@Nullable ItemStack s) {
        return isFilledShulker(s) && !isToolBearingShulker(s) && !isFoodShulker(s)
            && !(CONFIG.client.extra.aquariusMiner.placeLights && isLightShulker(s));
    }

    private @Nullable String itemName(@Nullable ItemStack stack) {
        if (stack == null || stack == Container.EMPTY_STACK) return null;
        var data = ItemRegistry.REGISTRY.get(stack.getId());
        return data == null ? null : data.name();
    }

    private static final LightMap.Blocks WORLD_LIGHT = new LightMap.Blocks() {
        @Override
        public LightMap.Cell cell(int x, int y, int z) {
            var b = World.getBlock(x, y, z);
            if (b.isAir()) return LightMap.Cell.OPEN;
            return World.getBlockState(x, y, z).isShapeFullBlock() ? LightMap.Cell.FULL : LightMap.Cell.PASSES_LIGHT;
        }

        @Override
        public int light(int x, int y, int z) { return LightMap.lightOf(World.getBlock(x, y, z).name()); }
    };

    private boolean isLight(@Nullable ItemStack s) {
        String name = itemName(s);
        return name != null && CONFIG.client.extra.aquariusMiner.lightItems.contains(name);
    }

    private boolean isOwnLight(String block, int x, int y, int z) {
        return !ownLights.isEmpty() && ownLights.contains(packPos(x, y, z)) && LightMap.lightOf(block) > 0;
    }

    private @Nullable ItemData carriedLight() {
        for (String name : CONFIG.client.extra.aquariusMiner.lightItems) {
            int slot = InventoryUtil.searchPlayerInventory(s -> matchesName(s, name));
            if (slot != -1) return ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(slot).getId());
        }
        return null;
    }

    private LightMap.@Nullable Box subBoxLightBox() {
        if (subBoxes.isEmpty()) return null;
        var cfg = CONFIG.client.extra.aquariusMiner;
        int[] sb = subBoxes.get(subBoxIdx);
        return new LightMap.Box(sb[0], areaLimited ? curLayerBottomY() : cfg.minY, sb[1],
            sb[2], areaLimited ? curLayerTopY : cfg.maxY, sb[3]);
    }

    /** True when there is something to light up, which then goes on in {@link #lightTick}. */
    private boolean beginLighting(LightMap.@Nullable Box box, boolean thenNextBox) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (!cfg.placeLights || box == null || lightFails >= MAX_LIGHT_FAILS) return false;
        if (!World.isChunkLoadedBlockPos(box.x1(), box.z1()) || !World.isChunkLoadedBlockPos(box.x2(), box.z2())) return false;
        if (carriedLight() == null) {
            if (!saidNoLights) {
                saidNoLights = true;
                warn("No lights left to place ({}) - mining on in the dark.", String.join(", ", cfg.lightItems));
            }
            return false;
        }
        saidNoLights = false;
        lightSkip.clear();
        lightBox = box;
        if (!pickLightSpot()) { lightBox = null; return false; }
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        rememberHotbar();
        lighting = true;
        lightThenNextBox = thenNextBox;
        lightsInBox = 0;
        return true;
    }

    private boolean pickLightSpot() {
        lightSpot = null;
        lightTicks = 0;
        lightStood = 0;
        lightHandTicks = 0;
        if (lightBox == null) return false;
        var dark = new LightMap(WORLD_LIGHT, lightBox).darkSpots(CONFIG.client.extra.aquariusMiner.minLightLevel);
        if (!dark.isEmpty()) lightSpot = LightMap.middle(dark, p -> !lightSkip.contains(packPos(p)) && !playerBoxIntersects(p));
        return lightSpot != null;
    }

    private void lightTick() {
        if (lightSpot == null && !pickLightSpot()) { finishLighting(); return; }
        ItemData item = carriedLight();
        boolean stands = LightMap.lightOf(World.getBlock(lightSpot.x(), lightSpot.y(), lightSpot.z()).name()) > 0;
        if (stands) {
            // the server takes a block back a moment later if it doesn't agree
            if (++lightStood < LIGHT_SETTLE_TICKS) return;
            ownLights.add(packPos(lightSpot));
            lightFails = 0;
            if (++lightsInBox >= MAX_LIGHTS_PER_BOX || !pickLightSpot()) finishLighting();
            return;
        }
        if (item == null) { finishLighting(); return; }
        if (lightTicks == 0 && ++lightHandTicks < LIGHT_TIMEOUT_TICKS && !takeToHotbar(s -> matchesName(s, item.name()), false)) return;
        if (lightTicks++ == 0) {
            BARITONE.placeBlock(lightSpot.x(), lightSpot.y(), lightSpot.z(), item);
            return;
        }
        if (lightStood == 0 && lightTicks < LIGHT_TIMEOUT_TICKS && (lightTicks < 10 || BARITONE.isActive())) return;
        if (BARITONE.isActive()) BARITONE.stop();
        lightSkip.add(packPos(lightSpot));
        if (++lightFails >= MAX_LIGHT_FAILS) {
            warn("Placing lights failed {} times in a row - no more lights until the miner is switched off and on.", lightFails);
            finishLighting();
            return;
        }
        if (!pickLightSpot()) finishLighting();
    }

    private void finishLighting() {
        boolean next = lightThenNextBox;
        endLighting();
        // the next box starts after the hotbar is in order: breaking blocks asks for the tool slot every tick, and no other click gets through
        nextBoxAfterRestore = next;
        restoreHotbar();
    }

    private void endLighting() {
        if (lighting && BARITONE.isActive()) BARITONE.stop();
        lighting = false;
        lightThenNextBox = false;
        nextBoxAfterRestore = false;
        lightBox = null;
        lightSpot = null;
    }

    private static boolean isBow(String name) { return name.equals("bow") || name.equals("crossbow"); }

    private static boolean isEnchanted(ItemStack s) {
        var ench = s.getDataComponentsOrEmpty().get(DataComponentTypes.ENCHANTMENTS);
        return ench != null && !ench.getEnchantments().isEmpty();
    }

    /** Skeletons drop bows all the time. Enchanted ones stay, and the best plain one if there is no enchanted one. */
    private boolean isBowToKeep(ItemStack bow) {
        if (isEnchanted(bow)) return true;
        ItemStack best = null;
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.get(i);
            String name = itemName(s);
            if (name == null || !isBow(name)) continue;
            if (isEnchanted(s)) return false;
            if (best == null || remainingDurability(s) > remainingDurability(best)) best = s;
        }
        return bow == best;
    }

    private boolean carries(java.util.function.Predicate<ItemStack> wanted) {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.get(i);
            if (s != Container.EMPTY_STACK && wanted.test(s)) return true;
        }
        return false;
    }

    private boolean sees(EntityLiving e) {
        double y = e.getY() + e.dimensions().getY() * AIM_HEIGHT;
        return !RaycastHelper.blockRaycast(BOT.getX(), BOT.getEyeY(), BOT.getZ(), e.getX(), y, e.getZ(), false).hit();
    }

    /** The closest skeleton in range that the bot can see, and so can be shot by. The one it is on may hide for a moment. */
    private @Nullable EntityLiving skeletonToFight() {
        double range = CONFIG.client.extra.aquariusMiner.skeletonRange;
        EntityLiving best = null, current = null;
        double bestSq = Double.MAX_VALUE;
        for (Entity en : CACHE.getEntityCache().getEntities().values()) {
            if (!(en instanceof EntityLiving e) || !SKELETONS.contains(e.getEntityType()) || e.isRemoved() || !e.isAlive()) continue;
            boolean isCurrent = e.getEntityId() == fightTargetId;
            double reach = isCurrent ? range + FIGHT_LEASH : range;
            double sq = CACHE.getPlayerCache().distanceSqToSelf(e);
            if (sq > reach * reach || fightIgnore.getOrDefault(e.getEntityId(), 0) > ticks) continue;
            if (isCurrent) current = e;
            if (sq < bestSq && sees(e)) { bestSq = sq; best = e; }
        }
        if (best != null) { fightUnseenTicks = 0; return best; }
        return current != null && ++fightUnseenTicks <= FIGHT_OUT_OF_SIGHT_TICKS ? current : null;
    }

    private boolean fightTick() {
        EntityLiving target = CONFIG.client.extra.aquariusMiner.skeletonDefense ? skeletonToFight() : null;
        if (target == null) { endFight(); return false; }
        var bow = MODULE.get(AutoBow.class);
        var aura = MODULE.get(KillAura.class);
        double distance = Math.sqrt(CACHE.getPlayerCache().distanceSqToSelf(target));
        Weapon use = Weapon.pick(weapon, distance, carries(bow::itemPredicate), carries(aura::itemPredicate));
        if (use == Weapon.NONE) {
            if (!saidNoWeapon) warn("A skeleton is {} blocks away, but the bot has no bow with arrows and no sword - mining on.", (int) distance);
            saidNoWeapon = true;
            endFight();
            return false;
        }
        saidNoWeapon = false;
        if (target.getEntityId() != fightTargetId) {
            fightTargetId = target.getEntityId();
            fightTicks = 0;
            info("Skeleton {} blocks away - {}.", (int) distance, use == Weapon.BOW ? "shooting it" : "going at it with the sword");
        }
        if (++fightTicks > FIGHT_TIMEOUT_TICKS) {
            info("Couldn't get rid of the skeleton in {}s - ignoring it for a while.", FIGHT_TIMEOUT_TICKS / 20);
            fightIgnore.values().removeIf(until -> until <= ticks);
            fightIgnore.put(fightTargetId, ticks + FIGHT_IGNORE_TICKS);
            endFight();
            return false;
        }
        if (weapon == Weapon.NONE) stopWorkForFight();
        if (use != weapon) {
            weapon = use;
            chaseTicks = 0;
            armed = false;
            if (BARITONE.isActive()) BARITONE.stop();
            bow.giveBack();
            aura.giveBack();
        }
        if (!armed) {
            if (!takeToHotbar(use == Weapon.BOW ? bow::itemPredicate : aura::itemPredicate, true)) return true;
            armed = true;
            if (use == Weapon.BOW) {
                bow.borrow(e -> SKELETONS.contains(e.getEntityType()), CONFIG.client.extra.aquariusMiner.skeletonRange + FIGHT_LEASH);
            } else {
                aura.borrow(e -> SKELETONS.contains(e.getEntityType()));
            }
        }
        if (weapon == Weapon.MELEE) {
            if (distance <= 2.5) {
                if (BARITONE.isActive()) BARITONE.stop();
                chaseTicks = 0;
            } else if (chaseTicks++ % 10 == 0) {
                BlockPos p = target.blockPos();
                BARITONE.pathTo(new GoalNear(p.x(), p.y(), p.z(), 2));
            }
        }
        return true;
    }

    private void stopWorkForFight() {
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        legitBreakPos = null; legitBreakTicks = 0;
        legitRepathTarget = Long.MIN_VALUE; legitRepathTicks = 0;
        collectTargetId = -1;
        lightSpot = null;
        rememberHotbar();
        // no digging, bridging or long drops on the way to a skeleton
        var pf = CONFIG.client.extra.pathfinder;
        ConfigLoans.take("miner-fight", "client.extra.pathfinder", pf, "allowBreak", "allowPlace", "allowParkourPlace", "maxFallHeightNoWater");
        savedFightBreak = pf.allowBreak;
        savedFightPlace = pf.allowPlace;
        savedFightParkourPlace = pf.allowParkourPlace;
        savedFightFall = pf.maxFallHeightNoWater;
        pf.allowBreak = false;
        pf.allowPlace = false;
        pf.allowParkourPlace = false;
        pf.maxFallHeightNoWater = Math.min(3, savedFightFall);
        fightPathPushed = true;
    }

    private void endFight() {
        boolean gaveUp = fightTicks > FIGHT_TIMEOUT_TICKS;
        fightTargetId = -1;
        fightTicks = 0;
        fightUnseenTicks = 0;
        if (weapon == Weapon.NONE) return;
        weapon = Weapon.NONE;
        MODULE.get(AutoBow.class).giveBack();
        MODULE.get(KillAura.class).giveBack();
        if (BARITONE.isActive()) BARITONE.stop();
        if (fightPathPushed) {
            var pf = CONFIG.client.extra.pathfinder;
            pf.allowBreak = savedFightBreak;
            pf.allowPlace = savedFightPlace;
            pf.allowParkourPlace = savedFightParkourPlace;
            pf.maxFallHeightNoWater = savedFightFall;
            ConfigLoans.giveBack("miner-fight");
            fightPathPushed = false;
        }
        restoreHotbar();
        info(gaveUp ? "Back to mining." : "No skeleton left in sight - back to mining.");
    }

    /** Taking a weapon or a light into the hand can push a tool out of the hotbar, where mining doesn't find it. */
    private void rememberHotbar() {
        if (hotbarBefore != null) return;
        hotbarBefore = new ItemStack[9];
        for (int i = 0; i < 9; i++) hotbarBefore[i] = CACHE.getPlayerCache().getPlayerInventory().get(36 + i);
    }

    /** Grim drops inventory clicks made while a movement key is held (MultiActionsC), and AntiAFK walks whenever the miner stops. */
    private boolean standStill() {
        INPUTS.submit(InputRequest.builder().owner(this).input(Input.builder().build())
            .priority(Math.max(ACTION_PRIORITY, MODULE.get(AntiAFK.class).getPriority() + 2)).build());
        return BOT.keysReleased();
    }

    /** True once the item is in the hotbar, and in the hand if it has to be, and the server had time to object. */
    private boolean takeToHotbar(java.util.function.Predicate<ItemStack> wanted, boolean hold) {
        boolean still = standStill();
        if (INVENTORY.hasActiveRequest()) return false;
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int held = CACHE.getPlayerCache().getHeldItemSlot(), slot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = inv.get(36 + i);
            if (s != Container.EMPTY_STACK && wanted.test(s) && (slot == -1 || i == held)) slot = i;
        }
        if (slot != -1) {
            if (swapWaitTicks > 0 && --swapWaitTicks > 0) return false;
            if (!hold || slot == held) return true;
            INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(new SetHeldItem(slot)).priority(ACTION_PRIORITY).build());
            return false;
        }
        if (!still) return false;
        for (int i = 9; i <= 35; i++) {
            ItemStack s = inv.get(i);
            if (s == Container.EMPTY_STACK || !wanted.test(s)) continue;
            INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(new MoveToHotbarSlot(i, MoveToHotbarAction.from(spareHotbarSlot()))).priority(ACTION_PRIORITY).build());
            swapWaitTicks = SWAP_ANSWER_TICKS;
            return false;
        }
        return true;
    }

    private int spareHotbarSlot() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 0; i < 9; i++) if (inv.get(36 + i) == Container.EMPTY_STACK) return i;
        for (int i = 8; i >= 0; i--) {
            String name = itemName(inv.get(36 + i));
            if (!isWorkingTool(name) && !isBow(name)) return i;
        }
        return 8;
    }

    private void restoreHotbar() {
        if (hotbarBefore == null) { finishHotbarRestore(); return; }
        hotbarRestoring = true;
        hotbarRestoreTicks = 0;
    }

    private void restoreHotbarTick() {
        if (++hotbarRestoreTicks > 60 || hotbarBefore == null) { finishHotbarRestore(); return; }
        if (!standStill() || INVENTORY.hasActiveRequest()) return;
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack before = hotbarBefore[i];
            if (!isWorkingTool(itemName(before)) || before.equals(inv.get(36 + i))) continue;
            for (int j = 9; j <= 35; j++) {
                if (!before.equals(inv.get(j))) continue;
                INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                    .actions(new MoveToHotbarSlot(j, MoveToHotbarAction.from(i))).priority(ACTION_PRIORITY).build());
                return;
            }
        }
        if (sweepHotbarTargets()) return;
        finishHotbarRestore();
    }

    private void finishHotbarRestore() {
        boolean next = nextBoxAfterRestore;
        dropHotbarRestore();
        if (next) nextSubBox();
    }

    private void dropHotbarRestore() {
        hotbarRestoring = false;
        hotbarBefore = null;
        nextBoxAfterRestore = false;
        tidying = false;
    }

    public void requestReanchor() {
        reanchorRequested = true;
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isComplete() {
        return complete;
    }

    public boolean isStoring() {
        return storing;
    }

    public String statusLine() {
        if (!CONFIG.client.extra.aquariusMiner.enabled) return "Off";
        if (complete) return "Complete";
        if (paused) return "Paused";
        if (weapon != Weapon.NONE) return "Fighting a skeleton (" + (weapon == Weapon.BOW ? "bow" : "sword") + ")";
        if (hazardPaused) return "Paused (player nearby)";
        if (lighting) return "Placing lights";
        if (storing) return "Storing (" + storePhase + ")";
        if (echestCycle) return "Buffering (" + echestPhase + ")";
        if (restocking) return "Restocking (" + restockPhase + ")";
        if (supplyRestocking) return "Restocking " + supply.label + " (" + supplyPhase + ")";
        if (depositing) return "Depositing (" + depositPhase + ")";
        String eng = CONFIG.client.extra.aquariusMiner.legitMine ? " (legit)" : "";
        if (areaLimited) return "Mining [" + curCX + ", " + curCZ + "]" + eng + " " + areaChunksDone + "/" + areaChunksTotal;
        return "Mining [" + curCX + ", " + curCZ + "]" + eng;
    }
}
