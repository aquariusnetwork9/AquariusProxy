package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.CloseContainer;
import com.aquarius.feature.inventory.actions.DropItem;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.inventory.actions.ShiftClick;
import com.aquarius.feature.inventory.util.InventoryUtil;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.util.RotationUtils;
import com.aquarius.feature.player.World;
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
import static com.aquarius.Globals.INVENTORY;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.AreaAnchor;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.AreaMode;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.MineMode;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.OreTool;

public class AquariusMiner extends Module {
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
    private int collectTotalTicks = 0;
    private final java.util.Set<Integer> collectSkip = new java.util.HashSet<>();
    private static final int COLLECT_ITEM_TICKS = 20 * 8;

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
    private RestockPhase restockPhase = RestockPhase.PLACE_ECHEST;
    private int restockStepTicks = 0;
    private @Nullable BlockPos restockEchestPos = null;
    private @Nullable BlockPos restockShulkerPos = null;
    private @Nullable ItemData restockEchestItem = null;
    private @Nullable ItemData restockShulkerItem = null;

    private enum FoodPhase {
        PLACE_ECHEST, OPEN_ECHEST, TAKE_SHULKER, CLOSE_ECHEST,
        PLACE_SHULKER, OPEN_SHULKER, TAKE_FOOD, CLOSE_SHULKER, BREAK_SHULKER, PICKUP_SHULKER,
        REOPEN_ECHEST, RETURN_SHULKER, CLOSE_ECHEST2, BREAK_ECHEST, PICKUP_ECHEST, DONE
    }
    private boolean foodRestocking = false;
    private FoodPhase foodPhase = FoodPhase.PLACE_ECHEST;
    private int foodStepTicks = 0;
    private boolean foodRestockExhausted = false;
    private int foodTakeStall = 0;
    private int lastFoodCount = -1;
    private @Nullable BlockPos foodEchestPos = null;
    private @Nullable BlockPos foodShulkerPos = null;
    private @Nullable ItemData foodEchestItem = null;
    private @Nullable ItemData foodShulkerItem = null;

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
    public boolean enabledSetting() {
        return CONFIG.client.extra.aquariusMiner.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, this::onStarting)
        );
    }

    @Override
    public void onEnable() {
        syncOreConfig();
        pushCaveSettings();
        resetToStart();
    }

    @Override
    public void onDisable() {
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
        foodRestocking = false;
        foodRestockExhausted = false;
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
        int px = MathHelper.floorI(CACHE.getPlayerCache().getX());
        int pz = MathHelper.floorI(CACHE.getPlayerCache().getZ());
        BARITONE.getMineProcess().cancel();
        oreEmptyStreak = 0;
        resolveArea(px >> 4, pz >> 4);
        seedSpiral();
        areaActive = false; sawActive = false; clearTicks = 0; subBoxRetries = 0;
        legitActive = false; legitBreakPos = null; legitBreakTicks = 0; legitRepathTicks = 0; legitRepathTarget = Long.MIN_VALUE; legitSkip.clear();
        storing = false; restocking = false; storePos = null; storeItem = null;
        foodRestocking = false; foodRestockExhausted = false; foodEchestPos = null; foodShulkerPos = null;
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
        if (!CACHE.getPlayerCache().isAlive()) {
            if (wasAlive && cfg.mineMode == MineMode.OreSearch && !complete && !paused) {
                warn("Bot died - ending the ore run.");
                if (BARITONE.isActive()) BARITONE.stop();
                cancelOreMine();
                complete = true;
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
        if (reanchorRequested && !storing && !echestCycle && !restocking && !foodRestocking && !depositing) {
            reanchorRequested = false;
            if (BARITONE.isActive()) BARITONE.stop();
            info("Re-anchoring to a new area (command).");
            resetToStart();
            return;
        }
        if (complete || paused) return;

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
        if (foodRestocking) {
            foodTick();
            return;
        }
        if (depositing) {
            depositTripTick();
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
            }
            return;
        }
        if (hazardPaused) {
            hazardPaused = false;
            info("Clear - resuming mining.");
        }

        if (!INVENTORY.hasActiveRequest()) {
            if (!(cfg.dropJunk && dropHotbarJunk())) {
                if (!sweepHotbarTargets()) {
                    if (cfg.dropJunk) dropOneJunk();
                }
            }
        }

        boolean invFull = emptyPlayerSlots() <= STORE_RESERVE_SLOTS
            || (cfg.requireFullStacks
                ? !canHoldMoreKeep()
                : emptyMainSlots() <= cfg.freeSlotsBeforeFull);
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

        if (cfg.restockTools && toolNeedsRestock() && hasRestockSource()) {
            beginRestock();
            return;
        }

        if (cfg.restockFood && !foodRestockExhausted && countGoodFood() < cfg.minFoodOnHand && hasRestockSource()) {
            beginFoodRestock();
            return;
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
                if (++collectTargetTicks > COLLECT_ITEM_TICKS) { collectSkip.add(collectTargetId); collectTargetId = -1; }
                else return;
            } else collectTargetId = -1;
        }

        Entity next = nearestDrop();
        if (next == null) { finishCollect(); return; }
        collectTargetId = next.getEntityId();
        collectTargetTicks = 0;
        BlockPos p = next.blockPos();
        BARITONE.pathTo(new GoalNear(p.x(), p.y(), p.z(), 2));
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
            if (!isKeepDrop(e)) continue;
            double d = CACHE.getPlayerCache().distanceSqToSelf(e);
            if (d < bestD) { bestD = d; best = e; }
        }
        return best;
    }

    private boolean isKeepDrop(Entity e) {
        ItemStack stack = e.getMetadataValue(8, MetadataTypes.ITEM, ItemStack.class);
        return stack != null && isKeep(stack);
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
        info("Quarry complete: cleared the {}-chunk area.", areaChunksTotal);
        inGameAlertActivePlayer("<green>Aquarius Miner complete");
        endRun("area cleared");
    }

    private void oreMineTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        var mine = BARITONE.getMineProcess();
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
        if (CONFIG.client.extra.aquariusMiner.autoDisconnect) {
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
                    if (b.isAir() || World.isFluid(b) || b.destroySpeed() < 0) continue;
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
                    if (b.name().equals("bedrock")) continue;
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
            warn("Storage cycle freed no space (out of containers or all full). Mining paused.");
            inGameAlertActivePlayer("<red>Aquarius Miner paused: storage exhausted");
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
        warn("Storage cycle aborted: {}. Mining paused - toggle /aquariusminer off/on to retry.", reason);
        inGameAlertActivePlayer("<red>Aquarius Miner storage failed: " + reason);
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
                if (floor.isAir() || World.isFluid(floor)) continue;
                if (playerBoxIntersects(cand)) continue;
                if (entityOccupies(cand)) continue;
                return cand;
            }
        }
        return null;
    }

    private boolean entityOccupies(BlockPos p) {
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (e == null) continue;
            if ((int) Math.floor(e.getX()) != p.x() || (int) Math.floor(e.getZ()) != p.z()) continue;
            double feetY = e.getY();
            if (feetY < p.y() + 1 && feetY + 2.0 > p.y()) return true;
        }
        return false;
    }

    private boolean playerBoxIntersects(BlockPos p) {
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        double half = 0.32;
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
            if (floor.isAir() || World.isFluid(floor)) continue;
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

    private void pauseInvFull(String why) {
        paused = true;
        if (BARITONE.isActive()) BARITONE.stop();
        areaActive = false; sawActive = false;
        warn("Inventory full and cannot store ({}). Mining paused. Resolve, then toggle /aquariusminer off/on.", why);
        inGameAlertActivePlayer("<red>Aquarius Miner paused: inventory full (" + why + ")");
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
            if (!relocateForStorage(false)) abortEchest("no spot to place the ender chest");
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
                    abortEchest("no open ground to place the " + (echRelocateForShulker ? "shulker" : "ender chest"));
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
                } else echTimeout("open ender chest");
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
                if (findPlayerWindowSlot(c, this::isEmptyShulker) != -1) { setEchestPhase(EchestPhase.CLOSE_ECHEST); return; }
                if (!containerLoaded(c)) { echTimeout("load ender chest contents"); return; }
                int src = findContainerSlot(c, this::isEmptyShulker);
                if (src != -1) { shiftClick(c, src); return; }
                abortEchest("out of empty shulkers - load empties or stock a supply chest");
            }
            case CLOSE_ECHEST -> {
                if (openId == 0) {
                    int s = InventoryUtil.searchPlayerInventory(this::isEmptyShulker);
                    if (s == -1) { reopenEchestOrAbort("empty shulker lost after pull"); return; }
                    shulkItem = ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(s).getId());
                    shulkPos = selectStorageSpot();
                    if (shulkPos == null) {
                        if (!relocateForStorage(true)) abortEchest("no spot to place the shulker");
                        return;
                    }
                    setEchestPhase(EchestPhase.PLACE_SHULKER);
                } else { resendClose(); echTimeout("close ender chest"); }
            }
            case PLACE_SHULKER -> { if (placed(shulkPos)) { echPlaceRetries = 0; setEchestPhase(EchestPhase.OPEN_SHULKER); } else retryPlaceOrAbort(false); }
            case OPEN_SHULKER -> { if (openId != 0) setEchestPhase(EchestPhase.FILL_SHULKER); else echTimeout("open shulker"); }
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
        int src = c == null ? -1 : findWindowKeepHotbarFirst(c);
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
                info("Ender chest is full of filled shulkers - run complete. (Set deposit chests for an unlimited run.)");
                inGameAlertActivePlayer("<green>Aquarius Miner: ender chest packed full - done");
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
        warn("Storage cycle aborted: {}. Mining paused - toggle /aquariusminer off/on to retry.", reason);
        inGameAlertActivePlayer("<red>Aquarius Miner storage failed: " + reason);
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

    private void beginRestock() {
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        restockKeyword = currentToolKeyword();
        restockShulkerPos = null; restockShulkerItem = null;
        int echestSlot = InventoryUtil.searchPlayerInventory(s -> matchesName(s, CONFIG.client.extra.aquariusMiner.restockSourceItem));
        restockEchestItem = echestSlot == -1 ? null
            : ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(echestSlot).getId());
        restockEchestPos = selectStorageSpot();
        if (restockEchestItem == null || restockEchestPos == null) { warn("Cannot restock: no ender chest or no spot."); return; }
        restocking = true;
        info("Tool spent - starting restock cycle.");
        setRestockPhase(RestockPhase.PLACE_ECHEST);
    }

    private void setRestockPhase(RestockPhase phase) {
        restockPhase = phase;
        restockStepTicks = 0;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        switch (phase) {
            case PLACE_ECHEST -> place(restockEchestPos, restockEchestItem);
            case OPEN_ECHEST, REOPEN_ECHEST -> open(restockEchestPos);
            case PLACE_SHULKER -> place(restockShulkerPos, restockShulkerItem);
            case OPEN_SHULKER -> open(restockShulkerPos);
            case CLOSE_ECHEST, CLOSE_SHULKER, CLOSE_ECHEST2 -> closeContainer();
            case BREAK_SHULKER -> breakAt(restockShulkerPos);
            case BREAK_ECHEST -> breakAt(restockEchestPos);
            case PICKUP_SHULKER, PICKUP_ECHEST -> BARITONE.pickup();
            case TAKE_SHULKER -> {
                int slot = c == null ? -1 : findContainerSlot(c, this::isToolShulker);
                if (slot >= 0) { restockShulkerItem = ItemRegistry.REGISTRY.get(c.getItemStack(slot).getId()); shiftClick(c, slot); }
            }
            case TAKE_TOOL -> {
                int slot = c == null ? -1 : findContainerSlot(c, this::isFreshTool);
                if (slot >= 0) shiftClick(c, slot);
            }
            case RETURN_SHULKER -> {
                int slot = c == null ? -1 : findPlayerWindowSlot(c, this::isToolShulker);
                if (slot >= 0) shiftClick(c, slot);
            }
            default -> { }
        }
    }

    private void restockTick() {
        restockStepTicks++;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        switch (restockPhase) {
            case PLACE_ECHEST -> { if (placed(restockEchestPos)) setRestockPhase(RestockPhase.OPEN_ECHEST); else timeoutRestock("place ender chest"); }
            case OPEN_ECHEST -> { if (openId != 0) setRestockPhase(RestockPhase.TAKE_SHULKER); else timeoutRestock("open ender chest"); }
            case TAKE_SHULKER -> {
                if (InventoryUtil.searchPlayerInventory(this::isToolShulker) != -1) { setRestockPhase(RestockPhase.CLOSE_ECHEST); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                if (c == null) { abortRestock("ender chest closed early"); return; }
                if (findContainerSlot(c, this::isToolShulker) == -1) { abortRestock("no tool-shulker in the ender chest"); return; }
                timeoutRestock("take tool-shulker");
            }
            case CLOSE_ECHEST -> {
                if (openId == 0) {
                    restockShulkerPos = selectStorageSpot();
                    if (restockShulkerPos == null) { abortRestock("no spot to place the tool-shulker"); return; }
                    setRestockPhase(RestockPhase.PLACE_SHULKER);
                } else timeoutRestock("close ender chest");
            }
            case PLACE_SHULKER -> { if (placed(restockShulkerPos)) setRestockPhase(RestockPhase.OPEN_SHULKER); else timeoutRestock("place tool-shulker"); }
            case OPEN_SHULKER -> { if (openId != 0) setRestockPhase(RestockPhase.TAKE_TOOL); else timeoutRestock("open tool-shulker"); }
            case TAKE_TOOL -> {
                if (!toolNeedsRestock()) { setRestockPhase(RestockPhase.CLOSE_SHULKER); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                if (c == null) { abortRestock("tool-shulker closed early"); return; }
                if (findContainerSlot(c, this::isFreshTool) == -1) { abortRestock("no fresh tool in the tool-shulker"); return; }
                timeoutRestock("take tool");
            }
            case CLOSE_SHULKER -> { if (openId == 0) setRestockPhase(RestockPhase.BREAK_SHULKER); else timeoutRestock("close tool-shulker"); }
            case BREAK_SHULKER -> { if (isAir(restockShulkerPos)) setRestockPhase(RestockPhase.PICKUP_SHULKER); else timeoutRestock("break tool-shulker"); }
            case PICKUP_SHULKER -> { if (hasShulkerType(restockShulkerItem) || restockStepTicks > 60) setRestockPhase(RestockPhase.REOPEN_ECHEST); }
            case REOPEN_ECHEST -> { if (openId != 0) setRestockPhase(RestockPhase.RETURN_SHULKER); else timeoutRestock("reopen ender chest"); }
            case RETURN_SHULKER -> {
                if (InventoryUtil.searchPlayerInventory(this::isToolShulker) == -1
                    && !hasShulkerType(restockShulkerItem)) { setRestockPhase(RestockPhase.CLOSE_ECHEST2); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                if (c == null) { abortRestock("ender chest closed early"); return; }
                timeoutRestock("return tool-shulker");
            }
            case CLOSE_ECHEST2 -> { if (openId == 0) setRestockPhase(RestockPhase.BREAK_ECHEST); else timeoutRestock("close ender chest"); }
            case BREAK_ECHEST -> { if (isAir(restockEchestPos)) setRestockPhase(RestockPhase.PICKUP_ECHEST); else timeoutRestock("break ender chest"); }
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
        warn("Restock cycle aborted: {}. Mining paused - toggle /aquariusminer off/on to retry.", reason);
        inGameAlertActivePlayer("<red>Aquarius Miner restock failed: " + reason);
    }

    private void timeoutRestock(String what) {
        if (restockStepTicks > CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks) abortRestock(what + " timed out");
    }

    private void beginFoodRestock() {
        if (BARITONE.isActive()) BARITONE.stop();
        cancelOreMine();
        areaActive = false; sawActive = false;
        foodShulkerPos = null; foodShulkerItem = null;
        int echestSlot = InventoryUtil.searchPlayerInventory(this::isEnderChestItem);
        foodEchestItem = echestSlot == -1 ? null
            : ItemRegistry.REGISTRY.get(CACHE.getPlayerCache().getPlayerInventory().get(echestSlot).getId());
        foodEchestPos = selectStorageSpot();
        if (foodEchestItem == null || foodEchestPos == null) { warn("Cannot restock food: no ender chest or no spot."); return; }
        foodRestocking = true;
        info("Food low - starting food restock cycle.");
        setFoodPhase(FoodPhase.PLACE_ECHEST);
    }

    private void setFoodPhase(FoodPhase phase) {
        foodPhase = phase;
        foodStepTicks = 0;
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        switch (phase) {
            case PLACE_ECHEST -> place(foodEchestPos, foodEchestItem);
            case OPEN_ECHEST, REOPEN_ECHEST -> open(foodEchestPos);
            case PLACE_SHULKER -> place(foodShulkerPos, foodShulkerItem);
            case OPEN_SHULKER -> open(foodShulkerPos);
            case CLOSE_ECHEST, CLOSE_SHULKER, CLOSE_ECHEST2 -> closeContainer();
            case BREAK_SHULKER -> breakAt(foodShulkerPos);
            case BREAK_ECHEST -> breakAt(foodEchestPos);
            case PICKUP_SHULKER, PICKUP_ECHEST -> BARITONE.pickup();
            case TAKE_SHULKER -> {
                int slot = c == null ? -1 : findContainerSlot(c, this::isFoodShulker);
                if (slot >= 0) { foodShulkerItem = ItemRegistry.REGISTRY.get(c.getItemStack(slot).getId()); shiftClick(c, slot); }
            }
            case RETURN_SHULKER -> {
                int slot = c == null ? -1 : findPlayerWindowSlot(c, s -> foodShulkerItem != null && matchesName(s, foodShulkerItem.name()));
                if (slot >= 0) shiftClick(c, slot);
            }
            case TAKE_FOOD -> { foodTakeStall = 0; lastFoodCount = -1; }
            default -> { }
        }
    }

    private void foodTick() {
        foodStepTicks++;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        switch (foodPhase) {
            case PLACE_ECHEST -> { if (placed(foodEchestPos)) setFoodPhase(FoodPhase.OPEN_ECHEST); else timeoutFood("place ender chest"); }
            case OPEN_ECHEST -> { if (openId != 0) setFoodPhase(FoodPhase.TAKE_SHULKER); else timeoutFood("open ender chest"); }
            case TAKE_SHULKER -> {
                if (InventoryUtil.searchPlayerInventory(this::isFoodShulker) != -1) { setFoodPhase(FoodPhase.CLOSE_ECHEST); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                if (c == null) { abortFood("ender chest closed early"); return; }
                if (findContainerSlot(c, this::isFoodShulker) == -1) {
                    foodRestockExhausted = true;
                    warn("No food-shulker in the ender chest - food restock disabled for this run.");
                    inGameAlertActivePlayer("<yellow>Aquarius Miner: no food-shulker to restock");
                    setFoodPhase(FoodPhase.CLOSE_ECHEST2);
                    return;
                }
                timeoutFood("take food-shulker");
            }
            case CLOSE_ECHEST -> {
                if (openId == 0) {
                    foodShulkerPos = selectStorageSpot();
                    if (foodShulkerPos == null) { abortFood("no spot to place the food-shulker"); return; }
                    setFoodPhase(FoodPhase.PLACE_SHULKER);
                } else timeoutFood("close ender chest");
            }
            case PLACE_SHULKER -> { if (placed(foodShulkerPos)) setFoodPhase(FoodPhase.OPEN_SHULKER); else timeoutFood("place food-shulker"); }
            case OPEN_SHULKER -> { if (openId != 0) setFoodPhase(FoodPhase.TAKE_FOOD); else timeoutFood("open food-shulker"); }
            case TAKE_FOOD -> takeFoodTick();
            case CLOSE_SHULKER -> { if (openId == 0) setFoodPhase(FoodPhase.BREAK_SHULKER); else timeoutFood("close food-shulker"); }
            case BREAK_SHULKER -> { if (isAir(foodShulkerPos)) setFoodPhase(FoodPhase.PICKUP_SHULKER); else timeoutFood("break food-shulker"); }
            case PICKUP_SHULKER -> { if (hasShulkerType(foodShulkerItem) || foodStepTicks > 60) setFoodPhase(FoodPhase.REOPEN_ECHEST); }
            case REOPEN_ECHEST -> { if (openId != 0) setFoodPhase(FoodPhase.RETURN_SHULKER); else timeoutFood("reopen ender chest"); }
            case RETURN_SHULKER -> {
                if (!hasShulkerType(foodShulkerItem)) { setFoodPhase(FoodPhase.CLOSE_ECHEST2); return; }
                Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                if (c == null) { abortFood("ender chest closed early"); return; }
                timeoutFood("return food-shulker");
            }
            case CLOSE_ECHEST2 -> { if (openId == 0) setFoodPhase(FoodPhase.BREAK_ECHEST); else timeoutFood("close ender chest"); }
            case BREAK_ECHEST -> { if (isAir(foodEchestPos)) setFoodPhase(FoodPhase.PICKUP_ECHEST); else timeoutFood("break ender chest"); }
            case PICKUP_ECHEST -> { if (foodStepTicks > 60 || !BARITONE.isActive()) setFoodPhase(FoodPhase.DONE); }
            case DONE -> {
                foodRestocking = false;
                areaActive = false; sawActive = false;
                info("Food restock done ({} food on hand); resuming mining.", countGoodFood());
            }
        }
    }

    private void takeFoodTick() {
        var cfg = CONFIG.client.extra.aquariusMiner;
        int openId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
        if (openId == 0) { setFoodPhase(FoodPhase.CLOSE_SHULKER); return; }
        if (countGoodFood() >= cfg.foodRestockCount) { setFoodPhase(FoodPhase.CLOSE_SHULKER); return; }
        Container c = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        int slot = c == null ? -1 : findBestFoodSlot(c);
        if (slot == -1) { setFoodPhase(FoodPhase.CLOSE_SHULKER); return; }
        if (!depositTimer.tick(cfg.depositDelayTicks)) return;
        int cur = countGoodFood();
        if (cur == lastFoodCount) {
            if (++foodTakeStall > 6) { setFoodPhase(FoodPhase.CLOSE_SHULKER); return; }
        } else { foodTakeStall = 0; lastFoodCount = cur; }
        shiftClick(c, slot);
    }

    private void abortFood(String reason) {
        foodRestocking = false;
        paused = true;
        if (CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0) closeContainer();
        if (BARITONE.isActive()) BARITONE.stop();
        warn("Food restock aborted: {}. Mining paused - toggle /aquariusminer off/on to retry.", reason);
        inGameAlertActivePlayer("<red>Aquarius Miner food restock failed: " + reason);
    }

    private void timeoutFood(String what) {
        if (foodStepTicks > CONFIG.client.extra.aquariusMiner.storeStepTimeoutTicks) abortFood(what + " timed out");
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
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int i = 9; i <= 44; i++) { ItemStack s = inv.get(i); if (isGoodFood(s)) n += s.getAmount(); }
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

    private int findWindowKeepHotbarFirst(Container c) {
        int size = c.getSize();
        int playerStart = Math.max(0, size - 36);
        int hotbarStart = Math.max(playerStart, size - 9);
        for (int i = hotbarStart; i < size; i++) if (isKeep(c.getItemStack(i))) return i;
        for (int i = playerStart; i < hotbarStart; i++) if (isKeep(c.getItemStack(i))) return i;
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

    private boolean isFreshTool(@Nullable ItemStack s) { return isFreshToolKw(s, restockKeyword); }

    private boolean isFreshToolKw(@Nullable ItemStack s, String kw) {
        String name = itemName(s);
        if (name == null || !name.endsWith(kw)) return false;
        return remainingDurability(s) >= CONFIG.client.extra.aquariusMiner.restockBelowDurability;
    }

    private boolean hasFreshToolKw(String kw) {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (isFreshToolKw(inv.get(i), kw)) return true;
        return false;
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

    private void dropOneJunk() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int slot = -1;
        for (int i = 9; i <= 44; i++) {
            if (isJunk(inv.get(i))) { slot = i; break; }
        }
        if (slot == -1) return;
        INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this)
            .actions(new DropItem(slot, DropItemAction.DROP_SELECTED_STACK))
            .priority(ACTION_PRIORITY)
            .build());
    }

    private boolean hotbarHasJunk() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 36; i <= 44; i++) if (isJunk(inv.get(i))) return true;
        return false;
    }

    private boolean dropHotbarJunk() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 36; i <= 44; i++) {
            if (isJunk(inv.get(i))) {
                INVENTORY.submit(InventoryActionRequest.builder()
                    .owner(this)
                    .actions(new DropItem(i, DropItemAction.DROP_SELECTED_STACK))
                    .priority(ACTION_PRIORITY)
                    .build());
                return true;
            }
        }
        return false;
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
        return isFilledShulker(s) && !isToolBearingShulker(s) && !isFoodShulker(s);
    }

    private @Nullable String itemName(@Nullable ItemStack stack) {
        if (stack == null || stack == Container.EMPTY_STACK) return null;
        var data = ItemRegistry.REGISTRY.get(stack.getId());
        return data == null ? null : data.name();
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
        if (hazardPaused) return "Paused (player nearby)";
        if (storing) return "Storing (" + storePhase + ")";
        if (echestCycle) return "Buffering (" + echestPhase + ")";
        if (restocking) return "Restocking (" + restockPhase + ")";
        if (foodRestocking) return "Food restock (" + foodPhase + ")";
        if (depositing) return "Depositing (" + depositPhase + ")";
        String eng = CONFIG.client.extra.aquariusMiner.legitMine ? " (legit)" : "";
        if (areaLimited) return "Mining [" + curCX + ", " + curCZ + "]" + eng + " " + areaChunksDone + "/" + areaChunksTotal;
        return "Mining [" + curCX + ", " + curCZ + "]" + eng;
    }
}
