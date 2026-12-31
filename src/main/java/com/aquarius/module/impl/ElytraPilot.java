package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityStandard;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.event.client.ChunkDataEvent;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.event.client.ClientDeathEvent;
import com.aquarius.event.client.PlayerSetbackEvent;
import com.aquarius.event.module.TotemPopEvent;
import com.aquarius.feature.highways.GriefMap;
import com.aquarius.feature.highways.HighwayGraph;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.inventory.util.InventoryActionMacros;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.pathfinder.goals.GoalBlock;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.goals.GoalOpenSky;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.pathfinder.goals.GoalXZ;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.LocalizedCollisionBox;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.dimension.DimensionRegistry;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.Module;
import com.aquarius.util.config.Config.Client.Extra.ElytraPilot.HighwayDir;
import com.aquarius.util.config.Config.Client.Extra.ElytraPilot.BounceKick;
import com.aquarius.util.config.Config.Client.Extra.ElytraPilot.BouncePitchMode;
import com.aquarius.util.config.Config.Client.Extra.ElytraPilot.BounceStyle;
import com.aquarius.feature.elytra.AirLane;
import com.aquarius.feature.elytra.BouncePitchOptimizer;
import com.aquarius.feature.elytra.LandingSpots;
import com.aquarius.feature.elytra.SoftLanding;
import com.aquarius.util.config.ConfigLoans;
import com.aquarius.util.math.MathHelper;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerState;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.cloudburstmc.math.vector.Vector3d;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.Fireworks;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerCommandPacket;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.util.DisconnectMessages.PITSTOP_DISCONNECT;

public class ElytraPilot extends Module implements Job {

    private enum Phase { IDLE, TAKEOFF, CRUISE, BOUNCE, HOVER, HOP, PASS, REROUTE, DETOUR, SWAP, RESUPPLY, DESCEND, LAND, FLYIN, LANDWALK, WALKOUT, FLYOUT, EMERGENCY, PITSTOP_LAND, STOP_ACT, DONE }

    private enum Band { CLEAR, GAP, WALL }

    private enum EmergencyReason {
        NO_ELYTRA("out of usable elytra"),
        BLOCKED("blocked — out of ways past the obstruction");

        private final String label;

        EmergencyReason(String label) {
            this.label = label;
        }
    }

    private static final int CHESTPLATE_SLOT = 6;
    private static final int TAKEOFF_TIMEOUT_TICKS = 200;
    private static final int MAX_SETTLE_TICKS = 20;
    private static final int LAND_TIMEOUT_TICKS = 300;
    private static final double SPOT_NEAR = 40;
    private static final int MAX_SPOT_MISSES = 3;
    private static final int MAX_LANE_MISSES = 3;
    private static final int LANE_MARGIN = 5;
    private static final int FLYOUT_LOOK = 10;
    private static final int SOFT_STEER_RANGE = 160;
    private static final int UNKNOWN_TERRAIN_Y = 170;
    private static final int OBSTACLE_RANGE = 48;
    private static final int SWAP_EQUIP_TIMEOUT_TICKS = 100;
    private static final int SWAP_REDEPLOY_TIMEOUT_TICKS = 100;
    private static final int PROBE_INTERVAL = 10;
    private static final double DETOUR_ASSUMED_BPS = 20.0;
    private static final int OPEN_TARGET_TOLERANCE = 8;
    private static final int LANDWALK_TIMEOUT_TICKS = 1200;
    private static final int HOP_MIN_TICKS = 6;
    private static final int HC_PLAN_INTERVAL = 20;
    private static final int HC_PLAN_NODES = 3000;
    private static final int HC_PLAN_RADIUS_CELLS = 24;
    private static final int EPISODE_DECAY_TICKS = 300;
    private static final int PIN_WARN_TICKS = 100;
    private static final int PIN_ABORT_TICKS = 300;
    private static final int NATIVE_LOS_RANGE = 96;
    private static final int NATIVE_SCAN_WINDOW = 80;
    private static final int NATIVE_REPLAN_TICKS = 40;
    private static final int WALKOUT_LEG_BLOCKS = 48;
    private static final int WALKOUT_OPEN_SKY = 16;
    private static final int WALKOUT_TIMEOUT_TICKS = 1200;
    private static final int SAFE_WALKOUT_TIMEOUT_TICKS = 2400;
    private static final int MAX_WALKOUT_ATTEMPTS = 4;
    private static final float HIGHWAY_FRONTIER_FACTOR = 0.7f;
    private static final int STOP_ACT_TIMEOUT_TICKS = 200;
    private static final int[][] NEIGHBORS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private Phase phase = Phase.IDLE;
    private int flightTicks;
    private int takeoffTicks;
    private int settleTicks;
    private int landTicks;
    private int swapTicks;
    private int ticksSinceFire;
    private boolean jumpToggle;
    private boolean gliding;
    private int cruiseCeilingY;
    private int cruiseFloorY;
    private boolean swapRedeploying;
    private int redeployCooldown;
    private int bounceStallTicks;
    private final java.util.ArrayDeque<Long> bounceSetbacks = new java.util.ArrayDeque<>();
    private double passMinT = Double.NaN;
    private double laneOffset;
    private double laneLook;
    private int laneCheckTick;
    private boolean bounceKillAuraWeEnabledIt;
    private boolean passRecovery;
    private int recoverEpisodes;
    private boolean resupplyStarted;
    private int resupplyTicks;
    private boolean savedRgEquipElytra, savedRgEquipArmor, savedRgOffhandTotem, savedRgSelfKillRelocate;
    private boolean resupplyUsedProfile;
    private int mendState;
    private int mendTicks;
    private int mendStartDurability;
    private int mendBottlesThrown;
    private boolean mendThrowArmed;
    private int mendThrowTries;
    private int mendSpacing;
    private int mendSubStep;
    private boolean mendOffhandBorrowed;
    private int mendOffhandSlot = -1;
    private boolean mendAutoTotemWasEnabled;
    private boolean mendRestoreSubmitted;
    private int mendRestoreTicks;
    private double bouncePrevY = Double.NaN;
    private double bouncePrevX = Double.NaN;
    private int bounceRamp;
    private boolean bounceReadyToJump;
    private boolean bounceHolding;
    private boolean bounceRampStarted;
    private double synthPerTick;
    private int bounceRestoreTicksLeft;
    private boolean bounceJumpToggle;
    private boolean bounceClimbing;

    private Band lastBand = Band.CLEAR;
    private GriefMap griefMap;
    private List<int[]> ringPath;
    private int ringIdx;
    private int ringTicks;
    private Float cruiseAimOverride;
    private boolean passPathing;
    private int passTicks;
    private int passAttempts;
    private int passTX, passTZ;
    private boolean detourActive;
    private int detourStage;
    private int detourTX, detourTZ;
    private int detourTicks;
    private int detourBudget;
    private int detourAttempts;
    private boolean detourSavedHighway, detourSavedHasTarget;
    private int detourSavedTargetX, detourSavedTargetZ;
    private boolean emergencyAlerted;
    private boolean emergencyLogout;
    private EmergencyReason emergencyReason = EmergencyReason.NO_ELYTRA;
    private boolean noSpareWarned;
    private double lastX, lastZ;
    private boolean haveLast;
    private int landX, landZ, landGroundY;
    private boolean landIsTarget;
    private boolean haveLandSpot;
    private float rerouteYaw;
    private boolean haveReroute;
    private boolean baritoneStarted;
    private boolean landWalkSafe;
    private boolean roofChecked;
    private boolean launching;
    private String failure = "";
    private @Nullable GoalSafeWalk safeWalk;
    private int landWalkTicks;
    private boolean landOnly;
    private Integer landTargetY;
    private BlockPos wantedLanding;
    private LandingSpots.Spot spot;
    private CompletableFuture<LandingSpots.Spot> spotSearch;
    private double spotSearchDist;
    private boolean noSpot;
    private int laneMisses;
    private CompletableFuture<LandingSpots.WayOut> wayOutSearch;
    private AirLane wayOut;
    private int wayOutTries;
    private int transitFloor;
    private final Long2ObjectOpenHashMap<Integer> transitTops = new Long2ObjectOpenHashMap<>();
    private int spotMisses;
    private int nextSpotSearch;
    private int airTicks;
    private int hopTicks;
    private List<int[]> netherPath;
    private int pathIdx;
    private boolean netherPathIsNative;
    private List<int[]> hcPath;
    private int hcPathIdx;
    private int hcPlanCooldown;
    private java.util.concurrent.CompletableFuture<NetherRouter.Route> nativeFuture;
    private boolean nativeRouteFinished;
    private int nativeReqCooldown;
    private int routeAgeTicks;
    private int routeLogSquelch;
    private boolean nativeFailLogged;
    private boolean nativeUnsupportedLogged;
    private boolean lastFlightSuccess;
    private int lostFlightTicks;
    private int lostEpisodes;
    private int healthyTicks;
    private boolean lostLogged;
    private float landSpinYaw;
    private int pinTicks;
    private int walkoutTicks;
    private int walkoutAttempts;
    private double loopX, loopZ;
    private int loopCount;
    private boolean walkoutFar;
    private int totemPops;
    private float lastHealth;
    private boolean hpDropped;
    private int dmgWindowTicks;
    private int dmgCount;
    private int hazardClimbTicks;
    private int hazardCooldown;
    private final ExecutorService solverExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ElytraSolver");
        t.setDaemon(true);
        return t;
    });
    private Future<?> solverTask;
    private volatile FlightSolution pendingSolution;
    private volatile int setbackHoldTicks;
    private int boostGuaranteeTicks;
    private int boostMaxTicks;
    private int hoverCorrections;

    private boolean actLogout;
    private boolean actSetSpawn;
    private int actRelogMinutes;
    private boolean actRelogOnSpawnFail;
    private boolean actIsPitstop;
    private int actStep;
    private int spawnStep;
    private int actTicks;
    private int actPlaceDelay;
    private boolean actSpawnFailed;
    private int spawnFootX, spawnFootY, spawnFootZ;
    private int placedBedId = -1;

    @Override
    public String jobName() { return "Flight"; }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.elytraPilot.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, e -> onStarting()),
            of(ClientBotTick.Stopped.class, e -> reset()),
            of(ClientDeathEvent.class, e -> {
                if (phase != Phase.IDLE && phase != Phase.DONE) abort("bot died");
            }),
            of(TotemPopEvent.class, this::onTotemPop),
            of(PlayerSetbackEvent.class, e -> {
                if (phase != Phase.IDLE && phase != Phase.DONE) {
                    setbackHoldTicks = CONFIG.client.extra.elytraPilot.setbackHoldTicks;
                    pendingSolution = null;
                    if (phase == Phase.BOUNCE) bounceSetbacks.addLast(System.currentTimeMillis());
                }
                if (phase == Phase.HOVER) hoverCorrections++;
            }),
            of(ChunkDataEvent.class, e -> {
                var cfg = CONFIG.client.extra.elytraPilot;
                if (cfg.nativeRouting && phase != Phase.IDLE && phase != Phase.DONE && inNether()
                        && NetherRouter.INSTANCE.isSupported()) {
                    NetherRouter.INSTANCE.submitChunk(e.x(), e.z(), cfg.netherSeed);
                }
            })
        );
    }

    @Override
    public void onEnable() {
        reset();
        phase = CONFIG.client.extra.elytraPilot.ebounce ? Phase.BOUNCE : Phase.TAKEOFF;
        BARITONE.stop();
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!isElytra(chestplate()))
            inGameAlertActivePlayer("<yellow>ElytraPilot: no elytra in the chestplate slot — will still try to deploy");
        if (!hasAnyFirework())
            inGameAlertActivePlayer("<yellow>ElytraPilot: no firework rockets (hotbar or inventory) — flight will not sustain");
        if (cfg.swapElytra && !hasSpareElytra())
            inGameAlertActivePlayer("<yellow>ElytraPilot: no spare elytra found — long flights will end when the worn one wears out");
        if (cfg.hasTarget)
            info("Enabled: flying to " + cfg.targetX + ", " + cfg.targetZ
                + " (glide band " + cfg.glideFloorY + "-" + cfg.glideCeilingY + ")");
        else
            info("Enabled: free-flying heading " + cfg.heading
                + " (glide band " + cfg.glideFloorY + "-" + cfg.glideCeilingY + ")");
    }

    @Override
    public void onDisable() {
        if (phase == Phase.WALKOUT || phase == Phase.LANDWALK) BARITONE.stop();
        reset();
        Jobs.partOf(this, null);
    }

    public String lastFailure() {
        return failure;
    }

    public String viewerPhase() {
        return phase == null ? "IDLE" : phase.name();
    }

    public List<int[]> viewerReroute() {
        return ringPath != null ? ringPath : List.of();
    }

    public String viewerBand() {
        return lastBand == null ? "CLEAR" : lastBand.name();
    }

    public int[] viewerTarget() {
        var cfg = CONFIG.client.extra.elytraPilot;
        return cfg.hasTarget ? new int[] {cfg.targetX, cfg.targetZ} : null;
    }

    public List<GriefMap.Hazard> viewerGrief() {
        return griefMap != null ? griefMap.all() : List.of();
    }

    public boolean isBypassingBlockage() {
        return phase == Phase.DETOUR || phase == Phase.REROUTE;
    }

    public boolean isFlightDone() {
        return phase == Phase.DONE || phase == Phase.IDLE;
    }

    public boolean wasFlightSuccessful() {
        return lastFlightSuccess;
    }

    public void beginFlight() {
        Jobs.partOf(this, "a trip");
        Jobs.started(this);
        CONFIG.client.extra.elytraPilot.enabled = true;
        syncEnabledFromConfig();
        reset();
        failure = "";
        phase = CONFIG.client.extra.elytraPilot.ebounce ? Phase.BOUNCE : Phase.TAKEOFF;
    }

    public void endFlight() {
        CONFIG.client.extra.elytraPilot.enabled = false;
        syncEnabledFromConfig();
    }

    /** Flies there, lands softly and leaves the walk in to the caller. */
    public void beginFlightTo(int x, Integer y, int z, BlockPos landing) {
        var cfg = CONFIG.client.extra.elytraPilot;
        cfg.hasTarget = true;
        cfg.highway = false;
        cfg.ebounce = false;
        cfg.hoverFlight = false;
        cfg.targetX = x;
        cfg.targetZ = z;
        beginFlight();
        landOnly = true;
        landTargetY = y;
        wantedLanding = landing;
    }

    private void reset() {
        phase = Phase.IDLE;
        landOnly = false;
        landTargetY = null;
        wantedLanding = null;
        spot = null;
        spotSearch = null;
        spotSearchDist = Double.MAX_VALUE;
        noSpot = false;
        laneMisses = 0;
        wayOutSearch = null;
        wayOut = null;
        wayOutTries = 0;
        spotMisses = 0;
        nextSpotSearch = 0;
        airTicks = 0;
        transitFloor = Integer.MIN_VALUE;
        transitTops.clear();
        flightTicks = 0;
        takeoffTicks = 0;
        landTicks = 0;
        swapTicks = 0;
        ticksSinceFire = Integer.MAX_VALUE / 2;
        jumpToggle = false;
        gliding = false;
        cruiseCeilingY = 0;
        cruiseFloorY = 0;
        swapRedeploying = false;
        redeployCooldown = 0;
        bounceStallTicks = 0;
        bounceSetbacks.clear();
        laneOffset = 0;
        laneLook = 0;
        hoverCorrections = 0;
        passRecovery = false;
        recoverEpisodes = 0;
        lastBand = Band.CLEAR;
        ringPath = null;
        ringIdx = 0;
        ringTicks = 0;
        endDetour();
        detourStage = 0;
        detourTicks = 0;
        detourBudget = 0;
        detourAttempts = 0;
        cruiseAimOverride = null;
        resupplyStarted = false;
        resupplyTicks = 0;
        // An interrupted mend must not leave AutoTotem off.
        if (mendOffhandBorrowed) {
            CONFIG.client.extra.autoTotem.enabled = mendAutoTotemWasEnabled;
            MODULE.get(AutoTotem.class).syncEnabledFromConfig();
        }
        mendState = 0; mendSubStep = 0; mendOffhandBorrowed = false; mendOffhandSlot = -1; mendRestoreSubmitted = false;
        bounceRamp = 0;
        bounceReadyToJump = false;
        bounceHolding = false;
        bounceRampStarted = false;
        bounceRestoreTicksLeft = 0;
        bounceClimbing = false;
        synthPerTick = 0.0;
        if (BOT.isEBounceActive()) BOT.stopEBounce();
        passPathing = false;
        passTicks = 0;
        passAttempts = 0;
        emergencyAlerted = false;
        emergencyLogout = false;
        noSpareWarned = false;
        haveLast = false;
        haveLandSpot = false;
        landIsTarget = false;
        haveReroute = false;
        baritoneStarted = false;
        landWalkTicks = 0;
        hopTicks = 0;
        netherPath = null;
        pathIdx = 0;
        netherPathIsNative = false;
        hcPath = null;
        hcPathIdx = 0;
        hcPlanCooldown = 0;
        nativeFuture = null;
        nativeRouteFinished = false;
        nativeReqCooldown = 0;
        routeAgeTicks = 0;
        routeLogSquelch = 0;
        nativeFailLogged = false;
        lastFlightSuccess = false;
        lostFlightTicks = 0;
        lostEpisodes = 0;
        healthyTicks = 0;
        lostLogged = false;
        pinTicks = 0;
        walkoutTicks = 0;
        walkoutAttempts = 0;
        roofChecked = false;
        launching = false;
        safeWalk = null;
        baritoneStarted = false;
        loopCount = 0;
        walkoutFar = false;
        totemPops = 0;
        lastHealth = -1f;
        hpDropped = false;
        dmgWindowTicks = 0;
        dmgCount = 0;
        hazardClimbTicks = 0;
        hazardCooldown = 0;
        if (solverTask != null) solverTask.cancel(true);
        solverTask = null;
        pendingSolution = null;
        setbackHoldTicks = 0;
        boostGuaranteeTicks = 0;
        boostMaxTicks = 0;
        actLogout = false;
        actSetSpawn = false;
        actRelogMinutes = 0;
        actRelogOnSpawnFail = true;
        actIsPitstop = false;
        actStep = 0;
        spawnStep = 0;
        actTicks = 0;
        actPlaceDelay = 0;
        actSpawnFailed = false;
        placedBedId = -1;
    }

    private void onStarting() {
        reset();
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.enabled && !cfg.tripActive && cfg.hasTarget && cfg.pitstopConsumed) {
            info("Reconnected after a pitstop — resuming flight to " + cfg.targetX + ", " + cfg.targetZ + ".");
            phase = cfg.ebounce ? Phase.BOUNCE : Phase.TAKEOFF;
        }
    }

    private boolean fireSpaced(boolean want) {
        return want
            && ticksSinceFire >= CONFIG.client.extra.elytraPilot.boostMinSpacingTicks
            && setbackHoldTicks <= 0;
    }

    private void noteRocketFired() {
        ticksSinceFire = 0;
        int flight = 1;
        var pc = CACHE.getPlayerCache();
        ItemStack held = pc.getPlayerInventory().get(36 + pc.getHeldItemSlot());
        if (!isEmpty(held)) {
            Fireworks fw = held.getDataComponentsOrEmpty().get(DataComponentTypes.FIREWORKS);
            if (fw != null) flight = Math.max(1, fw.getFlightDuration());
        }
        boostGuaranteeTicks = 10 * (1 + flight);
        boostMaxTicks = boostGuaranteeTicks + 11;
    }

    private void onTick(final ClientBotTick event) {
        try {
            if (phase == Phase.IDLE || phase == Phase.DONE) return;
            var pc = CACHE.getPlayerCache();
            int cx = MathHelper.floorI(pc.getX()) >> 4;
            int cz = MathHelper.floorI(pc.getZ()) >> 4;
            if (!World.isChunkLoadedChunkPos(cx, cz)) return;

            var cfg = CONFIG.client.extra.elytraPilot;
            if (++flightTicks > cfg.maxFlightTicks) { abort("flight time limit reached"); return; }

            double x = pc.getX(), y = pc.getY(), z = pc.getZ();
            double speed = haveLast ? Math.hypot(x - lastX, z - lastZ) : 0.0;

            float hp = pc.getThePlayer().getHealth();
            hpDropped = lastHealth >= 0f && hp < lastHealth - 0.01f;
            lastHealth = hp;
            if (hpDropped && BOT.isFallFlying() && (phase == Phase.CRUISE || phase == Phase.DESCEND)) {
                if (dmgWindowTicks <= 0) dmgCount = 0;
                dmgWindowTicks = 300;
                if (++dmgCount >= 3 && hazardClimbTicks <= 0 && hazardCooldown <= 0) {
                    hazardClimbTicks = 80;
                    hazardCooldown = 500;
                    warn("Repeated damage in flight ({} hits) at {}, {}, {} — hazard climb + jink",
                        dmgCount, (int) x, (int) y, (int) z);
                }
            }
            if (dmgWindowTicks > 0) dmgWindowTicks--;
            if (hazardClimbTicks > 0) hazardClimbTicks--;
            if (hazardCooldown > 0) hazardCooldown--;

            if (BOT.isFallFlying()) {
                lostFlightTicks = 0;
                lostLogged = false;
                if ((lostEpisodes > 0 || walkoutAttempts > 0 || recoverEpisodes > 0) && ++healthyTicks >= EPISODE_DECAY_TICKS) {
                    lostEpisodes = 0;
                    walkoutAttempts = 0;
                    recoverEpisodes = 0;
                    healthyTicks = 0;
                }
            } else {
                healthyTicks = 0;
            }

            checkPitstopGeofence(x, y, z);

            if (softLanding() && (phase == Phase.DESCEND || phase == Phase.LAND || phase == Phase.FLYIN) && touchingDown(x, y, z)) {
                if (!settling()) onTouchdown(x, z);
            } else if ((phase == Phase.CRUISE || phase == Phase.DESCEND || phase == Phase.DETOUR) && !BOT.isFallFlying()) {
                handleLostFlight(x, y, z);
            } else {
                switch (phase) {
                    case TAKEOFF      -> tickTakeoff();
                    case CRUISE       -> tickCruise(x, y, z, speed);
                    case BOUNCE       -> tickBounce(x, y, z, speed);
                    case HOVER        -> tickHover(x, y, z, speed);
                    case HOP          -> tickHop(x, y, z, speed);
                    case PASS         -> tickPass(x, y, z, speed);
                    case REROUTE      -> tickReroute(x, y, z, speed);
                    case DETOUR       -> tickDetour(x, y, z, speed);
                    case SWAP         -> tickSwap(x, y, z);
                    case RESUPPLY     -> tickResupply(x, y, z, speed);
                    case DESCEND      -> { if (softLanding()) tickSoftLanding(x, y, z); else tickDescend(x, y, z, speed); }
                    case LAND         -> { if (softLanding()) tickSoftLanding(x, y, z); else tickLand(x, y, z, speed); }
                    case FLYIN        -> tickFlyIn(x, y, z);
                    case FLYOUT       -> tickFlyOut(x, y, z);
                    case LANDWALK     -> tickLandWalk(x, y, z);
                    case WALKOUT      -> tickWalkout(x, y, z);
                    case EMERGENCY    -> tickEmergency(x, y, z);
                    case PITSTOP_LAND -> tickPitstopLand(x, y, z, speed);
                    case STOP_ACT     -> tickStopAct(x, y, z);
                    default           -> { }
                }
            }
            if (BOT.isEBounceActive() && phase != Phase.BOUNCE) BOT.stopEBounce();
            if (BOT.isHoverFlightActive() && phase != Phase.HOVER) BOT.stopHoverFlight();

            lastX = x;
            lastZ = z;
            haveLast = true;
            ticksSinceFire++;
            if (redeployCooldown > 0) redeployCooldown--;
            if (mendSpacing > 0) mendSpacing--;
            if (setbackHoldTicks > 0) setbackHoldTicks--;
            if (boostGuaranteeTicks > 0) boostGuaranteeTicks--;
            if (boostMaxTicks > 0) boostMaxTicks--;
        } catch (final Exception e) {
            error("Error in flight tick", e);
            abort("internal error");
        }
    }

    private Phase resumePhase() {
        if (detourActive) return Phase.DETOUR;
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.ebounce) return Phase.BOUNCE;
        if (cfg.hoverFlight) return Phase.HOVER;
        return Phase.CRUISE;
    }

    private void tickTakeoff() {
        if (BOT.isFallFlying()) {
            phase = wayOut != null ? Phase.FLYOUT : resumePhase();
            ticksSinceFire = Integer.MAX_VALUE / 2;
            pinTicks = 0;
            info("Airborne — entering " + phase.name().toLowerCase());
            return;
        }
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!isElytra(chestplate()) && ++takeoffTicks > TAKEOFF_TIMEOUT_TICKS) {
            abort("could not take off (no worn elytra)");
            return;
        }
        var pc = CACHE.getPlayerCache();
        boolean onGround = BOT.isOnGround();
        if (!roofChecked && onGround) {
            roofChecked = true;
            if (underRoof(pc.getX(), pc.getY(), pc.getZ())) {
                launching = !cfg.tripActive || MODULE.get(ElytraTrip.class).isDirectLeg();
                baritoneStarted = false;
                phase = Phase.WALKOUT;
                return;
            }
        }
        launching = false;
        boolean inLava = BOT.isTouchingLava();
        if (inLava && headInLava(pc.getX(), pc.getY(), pc.getZ())) {
            submitMove(false, true, false, false, desiredYaw(pc.getX(), pc.getZ()), cfg.relaunchPitchUp);
            takeoffTicks++;
            return;
        }
        if (!inNether()) {
            launch(pc.getX(), pc.getY(), pc.getZ(), onGround);
            takeoffTicks++;
            return;
        }
        if (!onGround && !BOT.isFallFlying() && redeployCooldown <= 0) {
            BOT.deployElytra();
            redeployCooldown = cfg.bounceRedeployTicks;
        }
        boolean fire = BOT.isFallFlying() && heldIsFirework() && ticksSinceFire >= cfg.bounceRedeployTicks && setbackHoldTicks <= 0;
        if (!heldIsFirework()) ensureFireworkHeld();
        if (fire) noteRocketFired();
        jumpToggle = !jumpToggle;
        boolean jump = onGround || jumpToggle;
        boolean clearAbove = clearAboveCount(pc.getX(), pc.getY(), pc.getZ()) >= cfg.relaunchClearUp;
        boolean forward = !clearAbove;
        float pitch = BOT.isFallFlying() ? (clearAbove ? cfg.relaunchPitchUp : cfg.relaunchPitch) : 0f;
        submitMove(forward, jump, forward, fire, desiredYaw(pc.getX(), pc.getZ()), pitch);
        takeoffTicks++;
    }

    /** Jumps, lets go of the key, then presses it again to open the wings: anything else is set back. */
    private void launch(double x, double y, double z, boolean onGround) {
        var cfg = CONFIG.client.extra.elytraPilot;
        boolean ready = heldIsFirework() || !hasAnyFirework();
        if (!ready) ensureFireworkHeld();
        boolean jump;
        if (onGround) {
            airTicks = 0;
            boostMaxTicks = 0;
            ticksSinceFire = Integer.MAX_VALUE / 2;
            jump = ready && setbackHoldTicks <= 0;
        } else {
            jump = ++airTicks >= 5 && airTicks % 2 == 1;
        }
        boolean clearAbove = clearAboveCount(x, y, z) >= cfg.relaunchClearUp;
        if (wayOut != null) {
            submitMove(false, jump, false, false, laneYaw(wayOut), lanePitch(wayOut.slope()));
            return;
        }
        submitMove(!clearAbove, jump, !clearAbove, false, desiredYaw(x, z), clearAbove ? cfg.relaunchPitchUp : cfg.relaunchPitch);
    }

    private static float laneYaw(AirLane lane) {
        return (float) Math.toDegrees(Math.atan2(-lane.ux(), lane.uz()));
    }

    private static float lanePitch(double slope) {
        return (float) -Math.toDegrees(Math.atan(slope));
    }

    private void tickFlyOut(double x, double y, double z) {
        double along = wayOut.along(x, z);
        if (!BOT.isFallFlying()) {
            if (!BOT.isOnGround()) return;
            wayOut = null;
            roofChecked = false;
            if (++wayOutTries >= MAX_LANE_MISSES) abort("could not fly out from under the roof");
            else takeoffAgain();
            return;
        }
        if (along >= wayOut.length() - 2) {
            info("Out in the open");
            wayOut = null;
            phase = resumePhase();
            return;
        }
        double next = along + FLYOUT_LOOK;
        double dx = wayOut.pointX(next) - x, dz = wayOut.pointZ(next) - z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = lanePitch((wayOut.heightAt(next) - y) / FLYOUT_LOOK);
        boolean fire = boostMaxTicks <= 0 && fireSpaced(true) && heldIsFirework();
        if (!heldIsFirework()) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitInput(false, fire, yaw, clampF(pitch, -55f, 10f));
    }

    private void tickFlyIn(double x, double y, double z) {
        var lane = spot.lane();
        double along = lane.along(x, z), below = lane.heightAt(along) - y;
        if (!BOT.isFallFlying()) {
            if (BOT.isOnGround() && Math.abs(y - spot.y()) < 5 && along < lane.length()) { complete("landed"); return; }
            if (!BOT.isOnGround() && Math.abs(y - spot.y()) < 3 && along < lane.length() && ++settleTicks <= MAX_SETTLE_TICKS) {
                submitMove(false, false, false, false, BOT.getYaw(), BOT.getPitch());
                return;
            }
            missedLane();
            handleLostFlight(x, y, z);
            return;
        }
        settleTicks = 0;
        if (LandingSpots.top(MathHelper.floorI(x), MathHelper.floorI(z)) < y && (lane.aside(x, z) > 2.5 || below > 4 || below < -3)) {
            missedLane();
            return;
        }
        var v = BOT.getVelocity();
        var aim = SoftLanding.follow(lane, x, y, z, v.getX(), v.getY(), v.getZ());
        submitInput(false, false, aim.yaw(), aim.pitch());
    }

    private void missedLane() {
        warn("Missed the way in under the roof — going around");
        phase = Phase.DESCEND;
        if (++laneMisses >= MAX_LANE_MISSES) forgetSpot();
    }

    private void forgetSpot() {
        spot = null;
        spotSearchDist = Double.MAX_VALUE;
        wantedLanding = null;
    }

    private void tickCruise(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        float yaw = steerYaw(x, y, z);

        if (manageElytraWear(x, y, z, yaw)) return;

        if (inNether() && !cfg.highway) {
            if (speed * 20.0 < 2.0) {
                pinTicks++;
                if (pinTicks == 1) { nativeReqCooldown = 0; routeAgeTicks = NATIVE_REPLAN_TICKS; }
                if (pinTicks == PIN_WARN_TICKS)
                    warn("No cruise progress at {}, {}, {} — replanning the route through a different gap", (int) x, (int) y, (int) z);
                if (pinTicks > PIN_ABORT_TICKS * 2) {
                    abort("pinned against terrain at " + (int) x + ", " + (int) y + ", " + (int) z);
                    return;
                }
            } else {
                pinTicks = 0;
            }
            tickNetherCruise(x, y, z, speed);
            return;
        }

        int ceilingY = cfg.glideCeilingY;
        if (cfg.cruiseScaleCeiling && cfg.hasTarget) {
            if (cruiseCeilingY == 0) computeCruiseBand(x, z);
            ceilingY = cruiseCeilingY;
        }
        double bps = speed * 20.0;
        if (!gliding) {
            if (y >= ceilingY - cfg.climbStopMargin) gliding = true;
        } else if (cfg.hasTarget && y < ceilingY - cfg.climbStopMargin
                   && horizDist(x, z, cfg.targetX, cfg.targetZ) > (y - cfg.approxGroundY) * cfg.cruiseGlideRatio) {
            gliding = false;
        }
        boolean overCap = bps >= cfg.cruiseSpeedHardMax;
        float pitch;
        boolean wantFire;
        if (gliding) {
            pitch = glidePitchForSpeed(bps);
            wantFire = false;
        } else {
            boolean nearCeiling = y >= ceilingY - cfg.climbStopMargin;
            pitch = nearCeiling ? cfg.glidePitch : -cfg.climbPitch;
            wantFire = !overCap && !nearCeiling && ticksSinceFire >= cfg.cruiseClimbFireIntervalTicks;
        }
        if (terrainBlockedAhead(x, y, z, yaw, cfg.lookAheadBlocks)) {
            pitch = -cfg.climbPitch;
            wantFire = !overCap;
        }
        float over = softLanding() && horizDist(x, z, cfg.targetX, cfg.targetZ) < 100 ? -86f : pitchOverObstacle(x, y, z, yaw);
        if (over < pitch) {
            pitch = over;
            wantFire = boostMaxTicks <= 0;
        }
        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitInput(false, fire, yaw, pitch);

        if (cfg.hasTarget) {
            double gr = cfg.cruiseScaleCeiling ? cfg.cruiseGlideRatio : cfg.glideRatio;
            double lead = Math.max(cfg.descendRadius, (y - cfg.approxGroundY) * gr);
            if (horizDist(x, z, cfg.targetX, cfg.targetZ) <= lead) {
                phase = Phase.DESCEND;
                info("Approaching target — descending");
            }
        }
    }

    private void computeCruiseBand(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double dist = horizDist(x, z, cfg.targetX, cfg.targetZ);
        int climb = (int) (dist / Math.max(1.0, cfg.cruiseGlideRatio));
        cruiseCeilingY = Math.min(cfg.approxGroundY + Math.max(200, climb), cfg.cruiseCeilingMaxY);
        cruiseFloorY = cfg.approxGroundY;
        info("Cruise sized for {}b leg: climb once to y{} then glide (ratio {})",
            (long) dist, cruiseCeilingY, cfg.cruiseGlideRatio);
    }

    private void tickHover(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (hoverCorrections > cfg.hoverMaxCorrections) {
            BOT.stopHoverFlight();
            abort("too many position corrections while hovering (likely rejected by the anti-cheat)");
            return;
        }
        if (setbackHoldTicks > 0) return;
        double destX = cfg.hasTarget ? cfg.targetX + 0.5 : x;
        double destZ = cfg.hasTarget ? cfg.targetZ + 0.5 : z;
        BOT.startHoverFlight(stepToward(x, destX, cfg.hoverHorizontalSpeed), y, stepToward(z, destZ, cfg.hoverHorizontalSpeed));
    }

    private static double stepToward(double from, double to, double maxStep) {
        double delta = to - from;
        return Math.abs(delta) <= maxStep ? to : from + Math.copySign(maxStep, delta);
    }

    private float glidePitchForSpeed(double bps) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (bps >= cfg.cruiseSpeedHardMax) return -cfg.cruiseBrakePitch;
        if (bps > cfg.cruiseSpeedSoftMax)  return cfg.glidePitch - cfg.cruiseGlideTrimDeg;
        if (bps < cfg.cruiseSpeedSoftMin)  return cfg.glidePitch + cfg.cruiseGlideTrimDeg;
        return cfg.glidePitch;
    }

    private void tickNetherCruise(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.nativeRouting && cfg.hasTarget && NetherRouter.INSTANCE.isSupported()) {
            tickNetherNative(x, y, z, speed);
            return;
        }
        if (cfg.nativeRouting && !NetherRouter.INSTANCE.isSupported() && !nativeUnsupportedLogged) {
            nativeUnsupportedLogged = true;
            warn("Native nether routing unsupported on this system — holding heading toward the target");
        }
        tickNetherBridge(x, y, z, speed);
    }

    private void tickNetherNative(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        int roofCap = Math.min(cfg.netherCeilingY, 125);

        maintainNativeRoute(x, y, z, cfg);
        if (!netherPathIsNative || netherPath == null || netherPath.size() < 2) {
            tickNetherBridge(x, y, z, speed);
            return;
        }

        int scanEnd = Math.min(pathIdx + NATIVE_SCAN_WINDOW, netherPath.size());
        double nearestD = Double.MAX_VALUE;
        for (int i = pathIdx; i < scanEnd; i++) {
            int[] p = netherPath.get(i);
            double d = horizDist(x, z, p[0], p[2]);
            if (d < nearestD) { nearestD = d; pathIdx = i; }
        }

        FlightSolution sol = cfg.solver ? takeSolution(x, y, z) : null;
        if (sol != null) {
            flySolution(x, y, z, sol, overCap, roofCap);
            maybeBeginDescent(x, y, z, cfg);
            return;
        }

        int aimIdx = -1;
        final int lastIdx = netherPath.size() - 1;
        for (int i = pathIdx; i <= lastIdx; i++) {
            int[] p = netherPath.get(i);
            if (horizDist(x, z, p[0], p[2]) > NATIVE_LOS_RANGE) break;
            if (flightLineClear(x, y + 0.5, z, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5)) aimIdx = i;
        }
        if (aimIdx < 0) {
            aimIdx = Math.min(pathIdx + 2, lastIdx);
            routeAgeTicks = NATIVE_REPLAN_TICKS;
            nativeReqCooldown = 0;
        }
        int[] w = netherPath.get(aimIdx);
        float yaw = (float) Math.toDegrees(Math.atan2(-(w[0] + 0.5 - x), w[2] + 0.5 - z));
        double dy = (w[1] + 0.5) - y;
        double horiz = Math.max(1.0, horizDist(x, z, w[0], w[2]));
        float pitch = clampF((float) Math.toDegrees(Math.atan2(-dy, horiz)), -30f, 30f);
        boolean wantFire = !overCap && (speed < cfg.minBoostSpeed || ticksSinceFire >= cfg.maxBoostIntervalTicks);

        if (terrainBlockedAhead(x, y, z, yaw, 8)) {
            nativeReqCooldown = 0;
            routeAgeTicks = NATIVE_REPLAN_TICKS;
            nativeRouteFinished = false;
            wantFire = false;
        }
        if (wantFire && aimIdx < lastIdx) {
            int[] w2 = netherPath.get(Math.min(aimIdx + 8, lastIdx));
            double b2 = Math.toDegrees(Math.atan2(-(w2[0] - w[0]), w2[2] - w[2]));
            if (Math.abs(wrapDeg(b2 - yaw)) > 35) wantFire = false;
        }
        if (hazardClimbTicks > 0) yaw += 30f;
        if (y >= roofCap - 1 && pitch < 0f) pitch = 0f;

        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitFlightAndSolve(x, y, z, fire, yaw, pitch, roofCap);

        maybeBeginDescent(x, y, z, cfg);
    }

    private void maybeBeginDescent(double x, double y, double z, com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        double lead = Math.max(cfg.descendRadius, (y - cfg.approxGroundY) * cfg.glideRatio);
        if (horizDist(x, z, cfg.targetX, cfg.targetZ) <= lead) {
            phase = Phase.DESCEND;
            info("Approaching target — descending");
        }
    }

    private void tickNetherBridge(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        int roofCap = Math.min(cfg.netherCeilingY, 122);
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        float yaw = desiredYaw(x, z);
        int below = heightAboveGround(x, y, z);
        float pitch = below < 8 ? -8f : -2f;
        if (y >= roofCap - 1 && pitch < 0f) pitch = 0f;
        boolean wantFire = fireSpaced(!overCap
            && (speed < cfg.minBoostSpeed || ticksSinceFire >= cfg.maxBoostIntervalTicks));
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitInput(false, fire, yaw, pitch);
        maybeBeginDescent(x, y, z, cfg);
    }

    private void maintainNativeRoute(double x, double y, double z, com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        if (nativeReqCooldown > 0) nativeReqCooldown--;
        routeAgeTicks++;

        if (nativeFuture != null && nativeFuture.isDone()) {
            try {
                final NetherRouter.Route r = nativeFuture.join();
                if (r != null && r.points().size() >= 2) {
                    netherPath = r.points();
                    pathIdx = nearestRouteIndex(r.points(), x, z);
                    netherPathIsNative = true;
                    nativeRouteFinished = r.finished();
                    nativeFailLogged = false;
                    routeAgeTicks = 0;
                    if (--routeLogSquelch <= 0) {
                        routeLogSquelch = 5;
                        info("Native route: {} waypoints{} ({} observed chunks fed{})", r.points().size(),
                            r.finished() ? "" : " (partial — will extend)", NetherRouter.INSTANCE.fedChunkCount(),
                            NetherRouter.INSTANCE.feedErrorCount() > 0
                                ? ", " + NetherRouter.INSTANCE.feedErrorCount() + " feed errors" : "");
                    }
                } else {
                    nativeReqCooldown = 100;
                    if (!nativeFailLogged) {
                        nativeFailLogged = true;
                        warn("Native routing returned no route — flying reactive");
                    }
                }
            } catch (final Exception e) {
                nativeReqCooldown = 100;
                if (!nativeFailLogged) {
                    nativeFailLogged = true;
                    warn("Native routing failed ({}) — flying reactive", e.toString());
                }
            }
            nativeFuture = null;
        }

        boolean need;
        if (netherPathIsNative && netherPath != null) {
            final int[] cur = netherPath.get(Math.min(pathIdx, netherPath.size() - 1));
            final boolean deviated = horizDist(x, z, cur[0], cur[2]) > 48;
            final boolean nearEnd = !nativeRouteFinished && pathIdx >= netherPath.size() - 8;
            final boolean stale = routeAgeTicks >= NATIVE_REPLAN_TICKS;
            need = deviated || nearEnd || stale;
        } else {
            need = true;
        }
        if (need && nativeFuture == null && nativeReqCooldown <= 0) {
            nativeReqCooldown = NATIVE_REPLAN_TICKS;
            final int pcx = MathHelper.floorI(x) >> 4, pcz = MathHelper.floorI(z) >> 4;
            for (int dx = -10; dx <= 10; dx++) {
                for (int dz = -10; dz <= 10; dz++) {
                    if (World.isChunkLoadedChunkPos(pcx + dx, pcz + dz)) {
                        NetherRouter.INSTANCE.submitChunk(pcx + dx, pcz + dz, cfg.netherSeed);
                    }
                }
            }
            final int destY = Math.min(Math.max(MathHelper.floorI(y), 48), 100);
            nativeFuture = NetherRouter.INSTANCE.requestRoute(
                MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z),
                cfg.targetX, destY, cfg.targetZ, cfg.netherSeed, cfg.nativeRouteTimeoutMs);
        }
    }

    private int nearestRouteIndex(List<int[]> route, double x, double z) {
        int best = 0;
        double bestD = Double.MAX_VALUE;
        final int limit = Math.min(route.size(), 400);
        for (int i = 0; i < limit; i++) {
            final int[] p = route.get(i);
            final double d = horizDist(x, z, p[0], p[2]);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private record FlightSolution(double startX, double startY, double startZ,
                                  double destX, double destY, double destZ,
                                  float pitch, boolean forceBoost) { }

    private record SolveSnapshot(double x, double y, double z,
                                 double vx, double vy, double vz,
                                 List<int[]> route, int pathIdx, int boostTicks,
                                 int simTicks, int pitchRange, int roofCap) { }

    private static final int SOLVE_PITCH_BUDGET = 40;

    private FlightSolution takeSolution(double x, double y, double z) {
        FlightSolution s = pendingSolution;
        pendingSolution = null;
        if (s == null) return null;
        if (horizDist(x, z, s.startX(), s.startZ()) > 12 || Math.abs(y - s.startY()) > 12) return null;
        return s;
    }

    private void flySolution(double x, double y, double z, FlightSolution sol, boolean overCap, int roofCap) {
        var cfg = CONFIG.client.extra.elytraPilot;
        float yaw = (float) Math.toDegrees(Math.atan2(-(sol.destX() - x), sol.destZ() - z));
        float pitch = sol.pitch();
        if (hazardClimbTicks > 0) yaw += 30f;
        if (y >= roofCap - 1 && pitch < 0f) pitch = 0f;

        var vel = BOT.getVelocity();
        double vy = y < sol.destY() ? Math.max(0, vel.getY()) : vel.getY();
        double speed3d = Math.sqrt(vel.getX() * vel.getX() + vy * vy + vel.getZ() * vel.getZ());
        boolean shortOfAim = y < sol.destY() - 5 || horizDist(x, z, sol.destX(), sol.destZ()) > 5;
        boolean wantFire = sol.forceBoost()
            || (boostMaxTicks <= 0 && shortOfAim && speed3d * 20.0 < cfg.boostBelowSpeed);
        if (overCap && !sol.forceBoost()) wantFire = false;
        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitFlightAndSolve(x, y, z, fire, yaw, pitch, roofCap);
    }

    private void submitFlightAndSolve(double x, double y, double z, boolean fire, float yaw, float pitch, int roofCap) {
        submitInput(false, fire, yaw, pitch);
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.solver || !netherPathIsNative || netherPath == null) return;
        if (solverTask != null && !solverTask.isDone()) return;
        var vel = BOT.getVelocity();
        final SolveSnapshot snap = new SolveSnapshot(
            x, y, z, vel.getX(), vel.getY(), vel.getZ(),
            netherPath, pathIdx, boostGuaranteeTicks,
            Math.max(5, cfg.solverSimTicks), Math.max(5, cfg.solverPitchRange), roofCap);
        solverTask = solverExec.submit(() -> {
            try {
                pendingSolution = solveAngles(snap);
            } catch (final Throwable t) {
                pendingSolution = null;
            }
        });
    }

    private FlightSolution solveAngles(SolveSnapshot s) {
        final List<int[]> route = s.route();
        final int last = route.size() - 1;
        final int near = Math.min(s.pathIdx(), last);
        final int[] budget = { SOLVE_PITCH_BUDGET };

        for (int relaxation = 0; relaxation < 3; relaxation++) {
            final int[] heights = {0};
            final double margin = relaxation == 0 ? 0.4 : relaxation == 1 ? 0.2 : 0.0;
            final int step = relaxation == 0 ? 2 : 1;
            for (int i = Math.min(near + 20, last); i >= near; i -= step) {
                final int[] p = route.get(i);
                for (final int dy : heights) {
                    final double cx = p[0] + 0.5, cy = p[1] + 0.5 + dy, cz = p[2] + 0.5;
                    if (cy > s.roofCap() - 1) continue;
                    if (dy != 0) {
                        final int[] onward = route.get(Math.min(i + 3, last));
                        if (!rayClear(cx, cy, cz, onward[0] + 0.5, onward[1] + 0.5, onward[2] + 0.5)) continue;
                    }
                    if (!hitboxClear(s, cx, cy, cz, margin)) continue;
                    final Float pitch = solvePitch(s, cx, cy, cz, relaxation, budget);
                    if (pitch != null) return new FlightSolution(s.x(), s.y(), s.z(), cx, cy, cz, pitch, false);
                    if (budget[0] <= 0) break;
                }
                if (budget[0] <= 0) break;
            }
            if (budget[0] <= 0) break;
        }

        final int[] p = route.get(Math.min(near + 4, last));
        for (final int delay : new int[]{3, 2, 1}) {
            final Float pitch = sweepPitches(s, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5, true, s.simTicks(), 10, delay);
            if (pitch != null) return new FlightSolution(s.x(), s.y(), s.z(), p[0] + 0.5, p[1] + 0.5, p[2] + 0.5, pitch, true);
        }
        return null;
    }

    private Float solvePitch(SolveSnapshot s, double dx, double dy, double dz, int relaxation, int[] budget) {
        if (budget[0]-- <= 0) return null;
        final boolean desperate = relaxation == 2;
        final int ticks = desperate ? 3
            : s.boostTicks() > 0 ? Math.max(5, s.boostTicks())
            : s.simTicks();
        return sweepPitches(s, dx, dy, dz, desperate, ticks, s.boostTicks() > 0 ? ticks : 0, 0);
    }

    private Float sweepPitches(SolveSnapshot s, double dx, double dy, double dz, boolean desperate,
                               int ticks, int ticksBoosted, int boostDelay) {
        final double gx = dx - s.x(), gy = dy - s.y(), gz = dz - s.z();
        final double goalLen = Math.sqrt(gx * gx + gy * gy + gz * gz);
        if (goalLen < 0.5) return null;
        final double gnx = gx / goalLen, gny = gy / goalLen, gnz = gz / goalLen;
        final float goodPitch = (float) Math.toDegrees(Math.atan2(-gy, Math.hypot(gx, gz)));
        final float minPitch = desperate ? -88 : Math.max(goodPitch - s.pitchRange(), -88);
        final float maxPitch = desperate ? 88 : Math.min(goodPitch + s.pitchRange(), 88);

        Float bestPitch = null;
        double bestDot = -2;
        for (float pitch = goodPitch; pitch <= maxPitch; pitch++) {
            final double d = evalPitch(s, dx, dy, dz, pitch, ticks, ticksBoosted, boostDelay, gnx, gny, gnz, bestDot, desperate);
            if (d > bestDot) { bestDot = d; bestPitch = pitch; }
        }
        for (float pitch = goodPitch - 1; pitch >= minPitch; pitch--) {
            final double d = evalPitch(s, dx, dy, dz, pitch, ticks, ticksBoosted, boostDelay, gnx, gny, gnz, bestDot, desperate);
            if (d > bestDot) { bestDot = d; bestPitch = pitch; }
        }
        return bestPitch;
    }

    private double evalPitch(SolveSnapshot s, double dx, double dy, double dz, float pitch,
                             int ticks, int ticksBoosted, int boostDelay,
                             double gnx, double gny, double gnz, double bestDot, boolean desperate) {
        final double[] path = simulate(s, dx, dy, dz, pitch, ticks, ticksBoosted, boostDelay);
        if (path == null) return -2;
        final int n = path.length / 3 - 1;
        final double ex = path[n * 3] - s.x(), ey = path[n * 3 + 1] - s.y(), ez = path[n * 3 + 2] - s.z();
        final double len = Math.sqrt(ex * ex + ey * ey + ez * ez);
        if (len < 1e-6) return -2;
        final double dot = (ex * gnx + ey * gny + ez * gnz) / len;
        if (dot <= bestDot) return -2;
        if (!simClear(path)) return -2;
        if (!goalVisibleAlong(path, dx, dy, dz, desperate)) return -2;
        return dot;
    }

    private double[] simulate(SolveSnapshot s, double dx, double dy, double dz, float pitch,
                              int ticks, int ticksBoosted, int boostDelay) {
        double px = s.x(), py = s.y(), pz = s.z();
        final double[] m = { s.vx(), s.vy(), s.vz() };
        final double[] out = new double[(ticks + 1) * 3];
        out[0] = px; out[1] = py; out[2] = pz;
        int n = 0;
        int boostLeft = ticksBoosted;
        for (int i = 0; i < ticks; i++) {
            final double ddx = dx - px, ddy = dy - py, ddz = dz - pz;
            if (ddx * ddx + ddy * ddy + ddz * ddz < 1) break;
            final float yaw = (float) Math.toDegrees(Math.atan2(-ddx, ddz));
            final Vector3d look = MathHelper.calculateViewVector(yaw, pitch);
            stepMotion(m, look.getX(), look.getY(), look.getZ(), pitch);
            px += m[0]; py += m[1]; pz += m[2];
            if (py >= 126 || py <= 1) return null;
            n++;
            out[n * 3] = px; out[n * 3 + 1] = py; out[n * 3 + 2] = pz;
            if (i >= boostDelay && boostLeft-- > 0) applyBoost(m, look.getX(), look.getY(), look.getZ());
        }
        if (n == 0) return null;
        return n == ticks ? out : Arrays.copyOf(out, (n + 1) * 3);
    }

    private boolean simClear(double[] path) {
        final int steps = path.length / 3 - 1;
        if (steps <= 0) return true;
        final double r = 0.31;
        final double[] off = {
            -r, -0.01, -r,  -r, -0.01, r,  r, -0.01, -r,  r, -0.01, r,
            -r, 0.61, -r,   -r, 0.61, r,   r, 0.61, -r,   r, 0.61, r,
        };
        final int count = steps * 8;
        final double[] src = new double[count * 3], dst = new double[count * 3];
        int k = 0;
        for (int i = 0; i < steps; i++) {
            for (int c = 0; c < 8; c++) {
                src[k]     = path[i * 3]           + off[c * 3];
                src[k + 1] = path[i * 3 + 1]       + off[c * 3 + 1];
                src[k + 2] = path[i * 3 + 2]       + off[c * 3 + 2];
                dst[k]     = path[(i + 1) * 3]     + off[c * 3];
                dst[k + 1] = path[(i + 1) * 3 + 1] + off[c * 3 + 1];
                dst[k + 2] = path[(i + 1) * 3 + 2] + off[c * 3 + 2];
                if (src[k] == dst[k] && src[k + 1] == dst[k + 1] && src[k + 2] == dst[k + 2]) {
                    dst[k + 1] += 1e-6;
                }
                k += 3;
            }
        }
        return NetherRouter.INSTANCE.allClear(count, src, dst);
    }

    private boolean goalVisibleAlong(double[] path, double dx, double dy, double dz, boolean finalOnly) {
        final int steps = path.length / 3 - 1;
        if (steps <= 0) return true;
        if (finalOnly) return rayClear(path[steps * 3], path[steps * 3 + 1], path[steps * 3 + 2], dx, dy, dz);
        final double[] src = new double[steps * 3], dst = new double[steps * 3];
        for (int i = 1; i <= steps; i++) {
            final int k = (i - 1) * 3;
            src[k] = path[i * 3]; src[k + 1] = path[i * 3 + 1]; src[k + 2] = path[i * 3 + 2];
            dst[k] = dx; dst[k + 1] = dy; dst[k + 2] = dz;
            if (src[k] == dst[k] && src[k + 1] == dst[k + 1] && src[k + 2] == dst[k + 2]) dst[k + 1] += 1e-6;
        }
        return NetherRouter.INSTANCE.allClear(steps, src, dst);
    }

    private boolean hitboxClear(SolveSnapshot s, double dx, double dy, double dz, double margin) {
        final double r = 0.3 + margin;
        final double h0 = -margin, h1 = 0.6 + margin;
        final double[] off = { -r, h0, -r,  -r, h0, r,  r, h0, -r,  r, h0, r,
                               -r, h1, -r,  -r, h1, r,  r, h1, -r,  r, h1, r };
        final double ox = dx - s.x(), oy = dy - s.y(), oz = dz - s.z();
        final double[] src = new double[24], dst = new double[24];
        for (int c = 0; c < 8; c++) {
            src[c * 3]     = s.x() + off[c * 3];
            src[c * 3 + 1] = s.y() + off[c * 3 + 1];
            src[c * 3 + 2] = s.z() + off[c * 3 + 2];
            dst[c * 3]     = src[c * 3] + ox;
            dst[c * 3 + 1] = src[c * 3 + 1] + oy;
            dst[c * 3 + 2] = src[c * 3 + 2] + oz;
        }
        return NetherRouter.INSTANCE.allClear(8, src, dst);
    }

    private boolean rayClear(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (x0 == x1 && y0 == y1 && z0 == z1) return true;
        return NetherRouter.INSTANCE.allClear(1, new double[]{x0, y0, z0}, new double[]{x1, y1, z1});
    }

    private boolean flightLineClear(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (y0 > 1 && y0 < 126 && y1 > 1 && y1 < 126) {
            final Boolean nv = NetherRouter.INSTANCE.tryIsVisible(x0, y0, z0, x1, y1, z1);
            if (nv != null) return nv;
        }
        return losClear(x0, y0, z0, x1, y1, z1);
    }

    private static void stepMotion(double[] m, double lx, double ly, double lz, float pitchDeg) {
        double mx = m[0], my = m[1], mz = m[2];
        final double pitchRad = Math.toRadians(pitchDeg);
        final double flatLook = Math.sqrt(lx * lx + lz * lz);
        final double flatMotion = Math.sqrt(mx * mx + mz * mz);
        double cosPitch = Math.cos(pitchRad);
        cosPitch = cosPitch * cosPitch;
        my += -0.08 + cosPitch * 0.06;
        if (my < 0 && flatLook > 0) {
            final double lift = my * -0.1 * cosPitch;
            my += lift;
            mx += lx * lift / flatLook;
            mz += lz * lift / flatLook;
        }
        if (pitchRad < 0 && flatLook > 0) {
            final double pull = flatMotion * -Math.sin(pitchRad) * 0.04;
            my += pull * 3.2;
            mx -= lx * pull / flatLook;
            mz -= lz * pull / flatLook;
        }
        if (flatLook > 0) {
            mx += (lx / flatLook * flatMotion - mx) * 0.1;
            mz += (lz / flatLook * flatMotion - mz) * 0.1;
        }
        m[0] = mx * 0.99;
        m[1] = my * 0.98;
        m[2] = mz * 0.99;
    }

    private static void applyBoost(double[] m, double lx, double ly, double lz) {
        m[0] += lx * 0.1 + (lx * 1.5 - m[0]) * 0.5;
        m[1] += ly * 0.1 + (ly * 1.5 - m[1]) * 0.5;
        m[2] += lz * 0.1 + (lz * 1.5 - m[2]) * 0.5;
    }

    private int clearAboveCount(double x, double y, double z) {
        int bx = MathHelper.floorI(x), bz = MathHelper.floorI(z), fy = MathHelper.floorI(y);
        if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return Integer.MAX_VALUE;
        for (int dy = 1; dy <= 64; dy++) {
            var b = World.getBlock(bx, fy + dy, bz);
            if (!b.isAir() && !World.isWater(b)) return dy;
        }
        return 64;
    }

    private boolean headInLava(double x, double y, double z) {
        var b = World.getBlock(MathHelper.floorI(x), MathHelper.floorI(y) + 1, MathHelper.floorI(z));
        return World.isFluid(b) && !World.isWater(b);
    }

    private void tickBounce(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        float yaw = desiredYaw(x, z);

        if (cfg.highway && inNether()) {
            boolean probeTick = flightTicks % PROBE_INTERVAL == 0;
            Band band = probeTick ? classifyBand(x, z, yaw) : lastBand;
            lastBand = band;
            if (band == Band.WALL && (nh.rerouteAroundWalls || nh.detourAroundWalls)) {
                if (nh.recordGrief && probeTick) recordGrief(x, z, GriefMap.Type.WALL);
                enterWallBypass(x, z, "highway blocked full-height");
                return;
            }
            if (band == Band.GAP && nh.flyThroughGaps && hasAnyFirework()) {
                if (nh.recordGrief && probeTick) recordGrief(x, z, GriefMap.Type.CRATER);
                tickHighwayCruise(x, y, z, speed);
                return;
            }
        }

        if (y < cfg.roadY - cfg.roadDropAbort) {
            if (nh.flyThroughGaps && inNether() && hasAnyFirework()) {
                if (nh.recordGrief) recordGrief(x, z, GriefMap.Type.CRATER);
                tickHighwayCruise(x, y, z, speed);
                return;
            }
            if (cfg.recoverFromDrop && cfg.passObstacles) enterRecover("dropped to y" + (int) y);
            else abort("dropped below the road (y " + (int) y + " < road " + cfg.roadY + ")");
            return;
        }

        if (manageElytraWear(x, y, z, yaw)) { BOT.stopEBounce(); return; }

        if (cfg.resupplyFromEchest && countSpareElytras() < cfg.resupplySpareThreshold && FlightGear.echestCount() > 0) {
            BOT.stopEBounce();
            enterResupply();
            return;
        }

        // Ground bouncing desyncs from Grim on diagonal highways.
        if (cfg.highwayCruise && hasAnyFirework()) { tickHighwayCruise(x, y, z, speed); return; }

        int slowDist = Math.round(cfg.netherFrontierSlow * HIGHWAY_FRONTIER_FACTOR);
        int holdDist = Math.round(cfg.netherFrontierHold * HIGHWAY_FRONTIER_FACTOR);
        int corridor = loadedDistAhead(x, z, yaw, slowDist);
        boolean frontierCoast = corridor < slowDist;
        boolean frontierHold  = corridor <= holdDist;

        if (BOT.isEBounceActive()) BOT.stopEBounce();
        boolean onGround = BOT.isOnGround();
        boolean flying = BOT.isFallFlying();

        if (onGround && setbackHoldTicks <= 0) {
            double dy = y - cfg.roadY;
            if (Math.abs(dy) >= 0.5 && Math.abs(dy) <= 1.6 && floorAheadAt(x, z, y)) {
                int ny = MathHelper.floorI(y + 1.0E-3);
                if (ny != cfg.roadY) {
                    info("Road level changes here: y" + cfg.roadY + " -> y" + ny);
                    cfg.roadY = ny;
                }
            }
        }

        if (cfg.bounceClearOnGround && onGround && flying) { BOT.stopFallFlying(); flying = false; }

        // Never bounce during a setback: wait for the position to resync.
        if (setbackHoldTicks > 0) {
            if (setbackLoop()) {
                info("Bounce keeps getting set back here (pinned against something) — stopping to path past it");
                enterPass();
                return;
            }
            submitMove(false, false, false, false, yaw, 0f);
            if (cfg.bounceDebug) info(String.format("[bounce] SETBACK-HOLD %d y=%.2f — settling, not bouncing", setbackHoldTicks, y));
            return;
        }

        if (frontierHold) {
            submitMove(false, false, false, false, yaw, 0f);
            if (cfg.bounceDebug) info(String.format("[bounce] FRONTIER-HOLD y=%.2f corridor<=%d — settling", y, holdDist));
            return;
        }

        if (speed * 20.0 < cfg.bounceStallSpeed) {
            EntityLiving hostile = nearestHostile(x, y, z, cfg.bounceHostileScanRadius);
            if (hostile != null) engageBounceKillAura(); else disengageBounceKillAura();
            int limit = hostile != null ? cfg.bounceHostileFightLimit : cfg.bounceStallLimit;
            if (++bounceStallTicks > limit) {
                bounceStallTicks = 0;
                info(hostile != null
                    ? "Bounce stalled fighting through a hostile — routing around it"
                    : "Bounce stalled on a highway obstacle (no forward progress) — routing around it");
                if (cfg.passObstacles) enterPass();
                else if (cfg.bounceHopObstacles) enterHop();
                else { abort("blocked on the road and obstacle-pass is disabled"); }
                return;
            }
        } else {
            bounceStallTicks = 0;
            disengageBounceKillAura();
        }

        if (cfg.bounceLookahead && (++laneCheckTick & 1) == 0 && obstacleAhead(x, z, speed)) return;
        if (laneLook > 0 || laneOffset != 0) yaw = desiredYaw(x, z);

        if (cfg.bounceStyle == BounceStyle.JumpToggle) {
            tickBounceJumpToggle(y, speed, onGround, flying, yaw, frontierCoast);
            return;
        }

        // Every airborne tick, no cooldown: any gap with fall-flying off gets set back by Grim.
        BOT.requestBounceRedeploy(cfg.roadY + cfg.bounceDeployHeight);

        double bps = speed * 20.0;
        boolean wantSprint = bps < cfg.bounceSpeed && !frontierCoast;

        double aboveRoad = y - cfg.roadY;
        float pitch;
        if (cfg.bounceConstantPitchOnDiagonal && isDiagonalHighway()) {
            pitch = cfg.bounceDiagonalPitch;
        } else {
            pitch = aboveRoad <= cfg.bounceDiveHeight
                ? cfg.bouncePitch
                : (float) Math.min(cfg.bounceDivePitch, (aboveRoad - cfg.bounceDiveHeight) * cfg.bounceDiveGain);
        }
        submitMove(true, true, wantSprint, false, yaw, pitch);

        if (cfg.bounceDebug) {
            var v = BOT.getVelocity();
            info(String.format("[bounce] og=%b ff=%b y=%.2f spd=%.1fb/s vx=%.3f vy=%.3f sprint=%b pitch=%.0f setback=%d elytra=%d spares=%d food=%d eating=%b",
                onGround, flying, y, bps, Math.hypot(v.getX(), v.getZ()), v.getY(), wantSprint, pitch, setbackHoldTicks,
                wornElytraDurability(), countSpareElytras(),
                CACHE.getPlayerCache().getThePlayer().getFood(), MODULE.get(AutoEat.class).isEating()));
        }

        if (cfg.hasTarget && horizDist(x, z, cfg.targetX, cfg.targetZ) <= cfg.arriveRadius) {
            phase = Phase.LAND;
            landTicks = 0;
            info("Reached target - landing");
        }
    }

    // Grim's ElytraInput check only accepts a deploy on a fresh jump press, so jump is toggled while airborne.
    private void tickBounceJumpToggle(double y, double speed, boolean onGround, boolean flying, float yaw, boolean frontierCoast) {
        var cfg = CONFIG.client.extra.elytraPilot;
        boolean jump;
        if (onGround) {
            jump = true;
            bounceJumpToggle = true;
        } else if (flying) {
            jump = false;
            bounceJumpToggle = false;
        } else {
            bounceJumpToggle = !bounceJumpToggle;
            jump = bounceJumpToggle;
        }

        float pitch = cfg.bounceFixedPitch;
        if (cfg.bouncePitchMode == BouncePitchMode.Optimal) {
            var policy = BouncePitchOptimizer.get();
            if (policy != null) pitch = policy.pitchFor(y - cfg.roadY, BOT.getVelocity().getY(), onGround);
        }

        double bps = speed * 20.0;
        boolean wantSprint = bps < cfg.bounceSpeed && !frontierCoast;
        submitMove(true, jump, wantSprint, false, yaw, pitch);
        if (!onGround && flying && cfg.bounceEdgeDeploy) BOT.requestBounceEdgeDeploy();

        if (cfg.bounceDebug) {
            var v = BOT.getVelocity();
            info(String.format("[bounce/jt] og=%b ff=%b jump=%b x=%.1f z=%.2f y=%.2f yaw=%.1f lane=%.0f spd=%.1fb/s vx=%.3f vy=%.3f sprint=%b pitch=%.1f setback=%d %s",
                onGround, flying, jump, BOT.getX(), BOT.getZ(), y, yaw, laneOffset, bps, Math.hypot(v.getX(), v.getZ()), v.getY(), wantSprint, pitch, setbackHoldTicks,
                BOT.bounceDebugState()));
        }

        if (cfg.hasTarget && horizDist(BOT.getX(), BOT.getZ(), cfg.targetX, cfg.targetZ) <= cfg.arriveRadius) {
            phase = Phase.LAND;
            landTicks = 0;
            info("Reached target - landing");
        }
    }

    private void tickHighwayCruise(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (BOT.isEBounceActive()) BOT.stopEBounce();
        float yaw = highwayCruiseYaw(x, y, z);

        if (y < cfg.roadY - cfg.roadDropAbort) {
            if (cfg.recoverFromDrop && cfg.passObstacles) enterRecover("dropped to y" + (int) y);
            else abort("dropped below the road (y " + (int) y + " < road " + cfg.roadY + ")");
            return;
        }

        double cruiseAlt = cfg.roadY + cfg.highwayCruiseClearance;
        double ceilY = cfg.roadY + cfg.highwayCruiseCeiling;
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;

        if (!BOT.isFallFlying()) {
            if (BOT.isOnGround()) { submitMove(true, true, true, false, yaw, 0f); return; }
            BOT.deployElytra();
        }

        float pitch;
        boolean wantFire;
        if (y < cruiseAlt - 1.0) {
            pitch = -Math.min(cfg.climbPitch, 18f); wantFire = !overCap;
        } else if (y > cruiseAlt + 1.0) {
            pitch = 8f; wantFire = false;
        } else {
            pitch = cfg.glidePitch;
            wantFire = !overCap && (speed < cfg.minBoostSpeed || ticksSinceFire >= cfg.maxBoostIntervalTicks);
        }
        if (y >= ceilY && pitch < 0f) pitch = cfg.glidePitch;

        if (cruiseAimOverride == null && !cfg.highwayCruisePathfind && cfg.passObstacles
                && terrainBlockedAhead(x, y, z, yaw, Math.min(cfg.lookAheadBlocks, 12))) {
            var nh = cfg.netherHardening;
            if ((nh.rerouteAroundWalls || nh.detourAroundWalls) && cfg.highway && classifyBand(x, z, yaw) == Band.WALL) {
                if (nh.recordGrief) recordGrief(x, z, GriefMap.Type.WALL);
                enterWallBypass(x, z, "highway cruise blocked full-height");
            } else {
                info("Highway cruise blocked ahead — routing around it");
                enterPass();
            }
            return;
        }

        int slowDist = Math.round(cfg.netherFrontierSlow * HIGHWAY_FRONTIER_FACTOR);
        if (loadedDistAhead(x, z, yaw, slowDist) < slowDist) wantFire = false;

        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) ticksSinceFire = 0;
        submitInput(false, fire, yaw, pitch);

        if (cfg.bounceDebug) {
            var v = BOT.getVelocity();
            info(String.format("[hwcruise] y=%.2f (band %.0f) spd=%.1fb/s vx=%.3f vy=%.3f fire=%b pitch=%.0f food=%d",
                y, cruiseAlt, speed * 20.0, Math.hypot(v.getX(), v.getZ()), v.getY(), fire, pitch,
                CACHE.getPlayerCache().getThePlayer().getFood()));
        }

        if (cfg.hasTarget && horizDist(x, z, cfg.targetX, cfg.targetZ) <= cfg.arriveRadius) {
            phase = Phase.LAND;
            landTicks = 0;
            info("Reached target - landing");
        }
    }

    private float highwayCruiseYaw(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cruiseAimOverride != null) return cruiseAimOverride;
        if (!cfg.highwayCruisePathfind) return desiredYaw(x, z);
        double[] d = roadDir();
        int tx = (int) Math.round(x + d[0] * cfg.highwayLookahead);
        int tz = (int) Math.round(z + d[1] * cfg.highwayLookahead);
        int ty = (int) Math.round(cfg.roadY + cfg.highwayCruiseClearance);
        if (hcPath == null || --hcPlanCooldown <= 0) {
            hcPlanCooldown = HC_PLAN_INTERVAL;
            hcPath = ElytraPathfinder.findPath(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z),
                tx, ty, tz, HC_PLAN_NODES, HC_PLAN_RADIUS_CELLS);
            hcPathIdx = 0;
        }
        if (hcPath == null || hcPath.size() < 2) return desiredYaw(x, z);
        while (hcPathIdx < hcPath.size() - 1) {
            int[] wp = hcPath.get(hcPathIdx);
            if (horizDist(x, z, wp[0], wp[2]) < 4) hcPathIdx++; else break;
        }
        int[] w = hcPath.get(Math.min(hcPathIdx + 2, hcPath.size() - 1));
        return (float) Math.toDegrees(Math.atan2(-(w[0] + 0.5 - x), w[2] + 0.5 - z));
    }

    private void enterHop() {
        phase = Phase.HOP;
        hopTicks = 0;
        info("Obstacle on the road — gliding over it");
    }

    private void tickHop(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (y < cfg.roadY - cfg.roadDropAbort) {
            if (cfg.recoverFromDrop && cfg.passObstacles) enterRecover("fell off during a hop, y" + (int) y);
            else abort("fell off the road during a hop");
            return;
        }
        float yaw = desiredYaw(x, z);
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        if (!BOT.isFallFlying() && redeployCooldown <= 0) { sendStartFallFlying(); redeployCooldown = cfg.bounceRedeployTicks; }
        boolean fire = fireSpaced(!overCap) && heldIsFirework();
        if (!fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitMove(true, false, true, fire, yaw, -cfg.hopPitch);
        boolean clearAhead = !terrainBlockedAhead(x, y, z, yaw, Math.min(cfg.lookAheadBlocks, 12));
        if (clearAhead && hopTicks >= HOP_MIN_TICKS) {
            phase = Phase.BOUNCE;
            bounceStallTicks = 0;
            info("Cleared — resuming bounce");
            return;
        }
        if (++hopTicks > cfg.hopTimeoutTicks) {
            if (cfg.passObstacles) enterPass(); else abort("blocked on the road and can't climb over it");
        }
    }

    private boolean inNether() {
        return World.getCurrentDimension() == DimensionRegistry.THE_NETHER.get();
    }

    private Band classifyBand(double x, double z, float yaw) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        int bandLo = cfg.roadY - nh.bandBelow;
        int bandHi = cfg.roadY + nh.bandAbove;
        int bandH = bandHi - bandLo + 1;
        double yawRad = Math.toRadians(yaw);
        double lx = -Math.sin(yawRad), lz = Math.cos(yawRad);
        boolean floorMissing = false;
        for (int i = 1; i <= nh.probeLookAhead; i++) {
            int bx = MathHelper.floorI(x + lx * i);
            int bz = MathHelper.floorI(z + lz * i);
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) continue;
            int solidInBand = 0;
            for (int yy = bandLo; yy <= bandHi; yy++) {
                var b = World.getBlock(bx, yy, bz);
                if (!b.isAir() && !World.isWater(b)) solidInBand++;
            }
            if (solidInBand >= bandH - 1) return Band.WALL;
            boolean floor = false;
            for (int yy = cfg.roadY; yy >= cfg.roadY - 2; yy--) {
                var b = World.getBlock(bx, yy, bz);
                if (!b.isAir() && !World.isWater(b)) { floor = true; break; }
            }
            if (!floor) floorMissing = true;
        }
        return floorMissing ? Band.GAP : Band.CLEAR;
    }

    private void enterWallBypass(double x, double z, String why) {
        var nh = CONFIG.client.extra.elytraPilot.netherHardening;
        if (nh.rerouteAroundWalls) {
            double toNode = HighwayGraph.get().nearestNodeDistance(x, z);
            if (toNode <= nh.ringRerouteMaxNodeDist) { enterRingReroute(x, z); return; }
            if (nh.detourAroundWalls)
                info("Nearest ring crossing is {}b away — too far to reroute via the web, detouring locally", (long) toNode);
        }
        if (nh.detourAroundWalls) enterDetour(x, z, why); else enterPass();
    }

    private void enterDetour(double x, double z, String why) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        boolean onHighwayLeg = detourActive ? detourSavedHighway : cfg.highway;
        if (!nh.detourAroundWalls || !inNether() || !onHighwayLeg) { endDetour(); enterPass(); return; }
        if (!hasAnyFirework()) {
            endDetour();
            info("Blocked full-height but out of fireworks — falling back to the local Baritone bypass");
            enterPass();
            return;
        }
        if (detourAttempts >= nh.maxDetourAttempts) {
            endDetour();
            warn("Detoured {} times and the road is still blocked — giving up on the nether route", detourAttempts);
            if (!tryOverworldReroute("highway blocked past " + detourAttempts + " detours"))
                enterEmergencyLanding(EmergencyReason.BLOCKED);
            return;
        }
        detourAttempts++;
        double ahead = (double) nh.detourAheadBlocks * (1L << (detourAttempts - 1));
        double[] d = travelUnit();
        double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
        double t = (x - ax) * d[0] + (z - az) * d[1];
        detourTX = (int) Math.round(ax + (t + ahead) * d[0]);
        detourTZ = (int) Math.round(az + (t + ahead) * d[1]);
        detourBudget = (int) Math.max(1200, (ahead / DETOUR_ASSUMED_BPS) * 20.0 * 2.0);
        if (!detourActive) {
            detourSavedHighway = cfg.highway;
            detourSavedHasTarget = cfg.hasTarget;
            detourSavedTargetX = cfg.targetX;
            detourSavedTargetZ = cfg.targetZ;
            detourActive = true;
        }
        cfg.highway = false;
        cfg.hasTarget = true;
        cfg.targetX = detourTX;
        cfg.targetZ = detourTZ;
        if (BOT.isEBounceActive()) BOT.stopEBounce();
        detourStage = 0;
        detourTicks = 0;
        phase = Phase.DETOUR;
        info("{} — descending to open nether to detour {}b along the road (attempt {}/{}), rejoining at {}, {}",
            why, (long) ahead, detourAttempts, nh.maxDetourAttempts, detourTX, detourTZ);
        inGameAlertActivePlayer("<yellow>ElytraPilot: highway blocked — detouring below the road");
    }

    private boolean tryOverworldReroute(String why) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (!nh.overworldReroute || !inNether() || !cfg.highway) return false;
        double x = CACHE.getPlayerCache().getX(), z = CACHE.getPlayerCache().getZ();
        double[] d = travelUnit();
        double ahead = (double) nh.detourAheadBlocks * (1L << Math.max(1, nh.maxDetourAttempts));
        double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
        double t = (x - ax) * d[0] + (z - az) * d[1];
        int rejoinX = (int) Math.round(ax + (t + ahead) * d[0]);
        int rejoinZ = (int) Math.round(az + (t + ahead) * d[1]);
        if (!MODULE.get(ElytraTrip.class).requestOverworldReroute(rejoinX, rejoinZ, why)) return false;
        endDetour();
        complete("handing off to an overworld reroute around the blockage", false);
        return true;
    }

    private void endDetour() {
        if (!detourActive) return;
        var cfg = CONFIG.client.extra.elytraPilot;
        cfg.highway = detourSavedHighway;
        cfg.hasTarget = detourSavedHasTarget;
        cfg.targetX = detourSavedTargetX;
        cfg.targetZ = detourSavedTargetZ;
        detourActive = false;
    }

    private void tickDetour(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (!hasAnyFirework()) {
            endDetour();
            warn("Out of fireworks mid-detour — landing");
            enterEmergencyLanding(EmergencyReason.BLOCKED);
            return;
        }
        if (++detourTicks > detourBudget) {
            warn("Detour attempt {} exceeded its {}-tick budget — escalating", detourAttempts, detourBudget);
            enterDetour(x, z, "detour timed out");
            return;
        }
        if (detourStage == 0) {
            if (horizDist(x, z, detourTX, detourTZ) <= Math.max(cfg.arriveRadius, nh.rerouteArriveRadius)) {
                detourStage = 1;
                cfg.highway = true;
                info("Past the blockage — climbing back to the road at {}, {}", detourTX, detourTZ);
                return;
            }
            tickCruise(x, y, z, speed);
            return;
        }
        if (Math.abs(y - cfg.roadY) <= cfg.roadDropAbort) {
            Band band = classifyBand(x, z, desiredYaw(x, z));
            if (band == Band.WALL) {
                if (nh.recordGrief) recordGrief(x, z, GriefMap.Type.WALL);
                warn("Rejoin point is still walled — extending the detour");
                enterDetour(x, z, "still blocked at the rejoin point");
                return;
            }
            endDetour();
            detourAttempts = 0;
            phase = Phase.BOUNCE;
            bounceStallTicks = 0;
            info("Rejoined the highway past the blockage — resuming bounce");
            inGameAlertActivePlayer("<green>ElytraPilot: back on the highway past the blockage");
            return;
        }
        tickHighwayCruise(x, y, z, speed);
    }

    private void enterRingReroute(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (!hasAnyFirework()) { enterPass(); return; }
        double[] d = travelUnit();
        double goalX = cfg.hasTarget ? cfg.targetX : x + d[0] * 4096;
        double goalZ = cfg.hasTarget ? cfg.targetZ : z + d[1] * 4096;
        HighwayGraph.Route r = HighwayGraph.get().route(x, z, goalX, goalZ,
            griefMap().arcFilter(netherDimKey(), nh.rerouteClearance));
        ringPath = r.waypoints();
        ringIdx = 0;
        ringTicks = 0;
        if (BOT.isEBounceActive()) BOT.stopEBounce();
        phase = Phase.REROUTE;
        info("Highway blocked full-height — ring-road reroute (" + ringPath.size() + " waypoints"
            + (r.usedBlocked() ? ", no fully-clean path" : "") + ")");
        inGameAlertActivePlayer("<yellow>ElytraPilot: highway blocked — rerouting via ring road");
    }

    private void tickReroute(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (ringPath == null || ringPath.isEmpty()) { phase = Phase.BOUNCE; bounceStallTicks = 0; return; }
        if (!hasAnyFirework()) { ringPath = null; enterPass(); return; }
        int ringBudget = nh.rerouteTimeoutTicks;
        if (ringIdx < ringPath.size()) {
            int[] wpB = ringPath.get(ringIdx);
            ringBudget = Math.max(ringBudget, (int) ((horizDist(x, z, wpB[0], wpB[1]) / DETOUR_ASSUMED_BPS) * 20.0 * 2.0));
        }
        while (ringIdx < ringPath.size()) {
            int[] wp = ringPath.get(ringIdx);
            if (horizDist(x, z, wp[0], wp[1]) <= nh.rerouteArriveRadius) ringIdx++; else break;
        }
        if (ringIdx >= ringPath.size()) {
            ringPath = null;
            phase = Phase.BOUNCE;
            bounceStallTicks = 0;
            info("Ring reroute complete — resuming bounce");
            return;
        }
        if (++ringTicks > ringBudget) {
            warn("Ring reroute timed out after {} ticks (budget {}) — falling back to a local detour", ringTicks, ringBudget);
            ringPath = null;
            enterDetour(x, z, "ring reroute timed out");
            return;
        }
        int[] wp = ringPath.get(ringIdx);
        cruiseAimOverride = (float) Math.toDegrees(Math.atan2(-(wp[0] + 0.5 - x), wp[1] + 0.5 - z));
        tickHighwayCruise(x, y, z, speed);
        cruiseAimOverride = null;
    }

    private GriefMap griefMap() {
        if (griefMap == null) griefMap = new GriefMap();
        return griefMap;
    }

    private String netherDimKey() {
        return "minecraft:the_nether";
    }

    private void recordGrief(double x, double z, GriefMap.Type type) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        griefMap().record(netherDimKey(), (int) Math.round(x), (int) Math.round(z),
            cfg.roadY - nh.bandBelow, cfg.roadY + nh.bandAbove, type, System.currentTimeMillis());
    }

    private int countGodApples() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int s = 9; s <= 44; s++) {
            ItemStack st = inv.get(s);
            if (!isEmpty(st) && ItemRegistry.REGISTRY.get(st.getId()) == ItemRegistry.ENCHANTED_GOLDEN_APPLE) {
                n += st.getAmount();
            }
        }
        return n;
    }

    private boolean setbackLoop() {
        var cfg = CONFIG.client.extra.elytraPilot;
        long cutoff = System.currentTimeMillis() - cfg.bounceSetbackLoopWindowSec * 1000L;
        while (!bounceSetbacks.isEmpty() && bounceSetbacks.peekFirst() < cutoff) bounceSetbacks.removeFirst();
        return bounceSetbacks.size() >= cfg.bounceSetbackLoopLimit;
    }

    private boolean obstacleAhead(double x, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double bps = speed * 20.0;
        double scan = Math.max(8, Math.min(32, bps * 0.7 + 6));
        double[] d = travelUnit();
        double ox, oz;
        if (cfg.highway) { ox = cfg.roadAnchorX; oz = cfg.roadAnchorZ; } else { ox = x; oz = z; }
        double t = (x - ox) * d[0] + (z - oz) * d[1];
        double lat = cfg.highway ? -(x - ox) * d[1] + (z - oz) * d[0] : 0;
        double target = cfg.highway ? laneOffset : 0;
        double hit = firstBlocked(ox, oz, d, t, lat, target, Math.min(12, scan), scan);
        if (hit < 0) {
            if (cfg.highway && laneOffset != 0 && firstBlocked(ox, oz, d, t, lat, 0, 16, 28) < 0 && floorOk(ox, oz, d, t, 0, 28)) {
                laneOffset = 0;
                laneLook = 16;
            } else if (laneLook > 0 && Math.abs(lat - laneOffset) < 0.25) {
                laneLook = 0;
            }
            return false;
        }
        if (cfg.highway) {
            double change = Math.max(3, Math.min(12, hit - 6));
            double best = Double.NaN;
            double bestCost = Double.MAX_VALUE;
            for (int o = -3; o <= 3; o++) {
                double cost = Math.abs(o - lat) + Math.abs(o) * 0.25;
                if (cost >= bestCost) continue;
                if (firstBlocked(ox, oz, d, t, lat, o, change, hit + 10) >= 0) continue;
                if (!floorOk(ox, oz, d, t, o, hit + 10)) continue;
                best = o;
                bestCost = cost;
            }
            if (!Double.isNaN(best)) {
                if (best != laneOffset || laneLook == 0) {
                    info(String.format("[bounce] blocked %.0f blocks ahead — moving to lane %+.0f", hit, best));
                }
                laneOffset = best;
                laneLook = Math.max(3, change * 0.5);
                return false;
            }
        }
        double brake = bps * 0.55 + 4;
        if (hit <= brake) {
            info(String.format("Road blocked %.0f blocks ahead with no clear lane — stopping to path around it", hit));
            enterPass();
            passMinT = t + hit + 4;
            return true;
        }
        return false;
    }

    private double firstBlocked(double ox, double oz, double[] d, double t, double lat0, double lat1, double change, double len) {
        int level = CONFIG.client.extra.elytraPilot.roadY;
        int roadY = level;
        double downAt = -1;
        for (double s = 0.5; s <= len; s += 0.5) {
            double lat = s < change ? lat0 + (lat1 - lat0) * s / change : lat1;
            double cx = ox + (t + s) * d[0] - lat * d[1];
            double cz = oz + (t + s) * d[1] + lat * d[0];
            if (!World.isChunkLoadedBlockPos(MathHelper.floorI(cx), MathHelper.floorI(cz))) return -1;
            if (Math.abs(level - roadY) < 2 && emptyAt(cx, cz, level - 0.2, level - 0.05) && !emptyAt(cx, cz, level - 1.2, level - 1.05)) {
                level--;
                downAt = s;
            }
            if (!emptyAt(cx, cz, level + 0.1, level + ENVELOPE_TOP)) {
                boolean low = emptyAt(cx, cz, level + 0.6, level + 0.6 + ENVELOPE_TOP);
                if (low) continue;
                boolean holeEdge = level < roadY && s - downAt <= 2.5
                    && emptyAt(cx, cz, level + 1.1, level + 1 + ENVELOPE_TOP);
                if (!holeEdge) return s;
                level++;
            }
        }
        return -1;
    }

    private static final double ENVELOPE_TOP = 2.7;

    private static boolean emptyAt(double cx, double cz, double y0, double y1) {
        return World.isSpaceEmpty(new LocalizedCollisionBox(cx - 0.35, cx + 0.35, y0, y1, cz - 0.35, cz + 0.35, cx, y0, cz));
    }

    private boolean floorAheadAt(double x, double z, double y) {
        double[] d = travelUnit();
        int n = 0;
        for (int s = 1; s <= 3; s++) {
            if (!emptyAt(x + d[0] * s, z + d[1] * s, y - 0.2, y - 0.05)) n++;
        }
        return n >= 2;
    }

    private boolean floorOk(double ox, double oz, double[] d, double t, double lat, double len) {
        int roadY = CONFIG.client.extra.elytraPilot.roadY;
        for (double s = 1; s <= len; s += 1) {
            double cx = ox + (t + s) * d[0] - lat * d[1];
            double cz = oz + (t + s) * d[1] + lat * d[0];
            if (!World.isChunkLoadedBlockPos(MathHelper.floorI(cx), MathHelper.floorI(cz))) return true;
            var box = new LocalizedCollisionBox(cx - 0.3, cx + 0.3, roadY - 0.2, roadY - 0.05, cz - 0.3, cz + 0.3, cx, roadY, cz);
            if (World.isSpaceEmpty(box)) return false;
        }
        return true;
    }

    private void enterPass() {
        passMinT = Double.NaN;
        bounceSetbacks.clear();
        laneOffset = 0;
        laneLook = 0;
        phase = Phase.PASS;
        passPathing = false;
        passRecovery = false;
        passTicks = 0;
        passAttempts = 0;
        bounceStallTicks = 0;
        BARITONE.stop();
        inGameAlertActivePlayer("<yellow>ElytraPilot: obstacle ahead — settling + pathing past it");
    }

    private void enterRecover(String why) {
        if (++recoverEpisodes > CONFIG.client.extra.elytraPilot.maxRecoverEpisodes) {
            warn("Fell off the highway {} times — can't hold the road here, emergency landing", recoverEpisodes);
            enterEmergencyLanding(EmergencyReason.BLOCKED);
            return;
        }
        enterPass();
        passRecovery = true;
        info("Off the highway (" + why + ") — recovering back onto the road [attempt " + recoverEpisodes + "]");
        inGameAlertActivePlayer("<yellow>ElytraPilot: off the road — recovering back onto the highway");
    }

    private void tickPass(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!passPathing) {
            submitMove(false, false, false, false, desiredYaw(x, z), 0f);
            boolean settled = speed * 20.0 < 1.5 && !BOT.isFallFlying();
            if (settled || ++passTicks > cfg.passSettleTicks) startPassPath(x, z);
            return;
        }
        if (horizDist(x, z, passTX, passTZ) <= 3 && Math.abs(y - cfg.roadY) <= 3) {
            BARITONE.stop();
            phase = Phase.BOUNCE;
            bounceStallTicks = 0;
            info(passRecovery ? "Back on the highway — resuming bounce" : "Cleared obstacle — resuming bounce");
            passRecovery = false;
            return;
        }
        if (!BARITONE.isActive() || ++passTicks > cfg.passTimeoutTicks) {
            if (passAttempts >= cfg.maxPassAttempts) {
                warn(passRecovery ? "Could not get back onto the highway — emergency landing"
                                  : "Could not path past the obstacle — emergency landing");
                enterEmergencyLanding(EmergencyReason.BLOCKED);
                return;
            }
            startPassPath(x, z);
        }
    }

    private void startPassPath(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        BARITONE.stop();
        passAttempts++;
        double[] d = travelUnit();
        double ahead = cfg.passAheadBlocks * passAttempts;
        double tx, tz;
        if (cfg.highway) {
            double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
            double t = (x - ax) * d[0] + (z - az) * d[1];
            if (!Double.isNaN(passMinT)) ahead = Math.max(ahead, passMinT - t);
            tx = ax + (t + ahead) * d[0];
            tz = az + (t + ahead) * d[1];
        } else {
            tx = x + d[0] * ahead;
            tz = z + d[1] * ahead;
        }
        passTX = (int) Math.floor(tx);
        passTZ = (int) Math.floor(tz);
        BARITONE.pathTo(new GoalNear(passTX, cfg.roadY, passTZ, 2));
        passPathing = true;
        passTicks = 0;
    }

    private double[] travelUnit() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.highway) return roadDir();
        double r = Math.toRadians(cfg.heading);
        return new double[]{ -Math.sin(r), Math.cos(r) };
    }

    private boolean isDiagonalHighway() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.highway) return false;
        return switch (cfg.highwayDir) {
            case NE, SE, SW, NW -> true;
            default -> false;
        };
    }

    private double[] roadDir() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.roadDirX != 0 || cfg.roadDirZ != 0) {
            double len = Math.hypot(cfg.roadDirX, cfg.roadDirZ);
            return new double[]{ cfg.roadDirX / len, cfg.roadDirZ / len };
        }
        return highwayUnit(cfg.highwayDir);
    }

    public static int sampleGroundY(double x, double y, double z, int fallback) {
        int bx = MathHelper.floorI(x), bz = MathHelper.floorI(z);
        if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return fallback;
        int top = MathHelper.floorI(y) + 2;
        for (int by = top; by >= top - 8; by--) {
            var b = World.getBlock(bx, by, bz);
            if (!b.isAir() && !World.isWater(b)) return by + 1;
        }
        return fallback;
    }

    private EntityLiving nearestHostile(double x, double y, double z, int radius) {
        EntityLiving best = null;
        double bestSq = (double) radius * radius;
        double eyeY = y + 1.62;
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (!(e instanceof EntityStandard mob)) continue;
            if (!mob.isAlive()) continue;
            if (!KillAura.isHostile(mob.getEntityType())) continue;
            double dx = mob.getX() - x, dy = mob.getY() - y, dz = mob.getZ() - z;
            double dsq = dx * dx + dy * dy + dz * dz;
            if (dsq > bestSq) continue;
            var dims = mob.dimensions();
            double mobCenterY = mob.getY() + dims.getY() / 2.0;
            if (RaycastHelper.blockRaycast(x, eyeY, z, mob.getX(), mobCenterY, mob.getZ(), false).hit()) continue;
            bestSq = dsq;
            best = mob;
        }
        return best;
    }

    private void engageBounceKillAura() {
        if (CONFIG.client.extra.killAura.enabled) return;
        CONFIG.client.extra.killAura.targetHostileMobs = true;
        CONFIG.client.extra.killAura.enabled = true;
        MODULE.get(KillAura.class).syncEnabledFromConfig();
        bounceKillAuraWeEnabledIt = true;
    }

    private void disengageBounceKillAura() {
        if (!bounceKillAuraWeEnabledIt) return;
        CONFIG.client.extra.killAura.enabled = false;
        MODULE.get(KillAura.class).syncEnabledFromConfig();
        bounceKillAuraWeEnabledIt = false;
    }

    private void tickSwap(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        float yaw = desiredYaw(x, z);

        if (cfg.ebounce) {
            boolean onGround = BOT.isOnGround();
            double spd = haveLast ? Math.hypot(x - lastX, z - lastZ) * 20.0 : 0.0;
            if (!onGround) {
                submitMove(false, false, false, false, yaw, 12f);
                if (++swapTicks > SWAP_REDEPLOY_TIMEOUT_TICKS * 2) { enterEmergencyLanding(); }
                return;
            }
            submitMove(false, false, false, false, yaw, 0f);
            if (spd > 2.0) return;
            if (equipFreshElytraProgress()) {
                phase = Phase.BOUNCE;
                bounceStallTicks = 0;
                swapTicks = 0;
                info("Elytra swapped on the road — resuming bounce");
            } else if (++swapTicks > SWAP_EQUIP_TIMEOUT_TICKS) {
                if (!hasSpareElytra()) { enterEmergencyLanding(); return; }
                swapTicks = 0;
            }
            return;
        }

        if (!swapRedeploying) {
            boolean done = equipFreshElytraProgress();
            submitInput(false, false, yaw, 0f);
            if (heightAboveGround(x, y, z) < cfg.minSwapClearance / 2) { enterEmergencyLanding(); return; }
            if (done) {
                swapRedeploying = true;
                swapTicks = 0;
            } else if (++swapTicks > SWAP_EQUIP_TIMEOUT_TICKS) {
                if (!hasSpareElytra()) { enterEmergencyLanding(); return; }
                swapTicks = 0;
            }
            return;
        }

        if (BOT.isFallFlying()) {
            boolean fire = heldIsFirework();
            if (!fire) ensureFireworkHeld();
            if (fire) noteRocketFired();
            submitInput(false, fire, yaw, -10f);
            phase = resumePhase();
            info("Elytra swapped — resuming flight");
            return;
        }
        jumpToggle = !jumpToggle;
        submitInput(jumpToggle, false, yaw, 0f);
        if (++swapTicks > SWAP_REDEPLOY_TIMEOUT_TICKS && heightAboveGround(x, y, z) < cfg.minSwapClearance)
            enterEmergencyLanding();
    }

    private boolean softLanding() {
        var cfg = CONFIG.client.extra.elytraPilot;
        return cfg.hasTarget && !cfg.highway && !noSpot && !inNether();
    }

    /** With lag the server ends the glide a few ticks before or after the bot feels the ground. */
    private boolean touchingDown(double x, double y, double z) {
        if (spot == null || Math.abs(y - spot.y()) >= 2 || horizDist(x, z, spot.x() + 0.5, spot.z() + 0.5) >= 3) return false;
        if (BOT.isOnGround()) return true;
        if (BOT.isFallFlying()) settleTicks = 0;
        return !BOT.isFallFlying() && ++settleTicks <= MAX_SETTLE_TICKS;
    }

    /** Keeps still until the glide is over and the bot stands. */
    private boolean settling() {
        if (BOT.isOnGround() && !BOT.isFallFlying()) return false;
        submitMove(false, false, false, false, BOT.getYaw(), BOT.getPitch());
        return true;
    }

    private void onTouchdown(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (landOnly) complete("landed");
        else if (cfg.baritoneLand && horizDist(x, z, cfg.targetX + 0.5, cfg.targetZ + 0.5) > cfg.arriveRadius) enterLandWalk();
        else onArrivedAtGoal("landed");
    }

    private void tickSoftLanding(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!BOT.isFallFlying()) { handleLostFlight(x, y, z); return; }
        searchSpot(x, z);
        if (noSpot) { warn("No open ground to land on near the target"); phase = Phase.DESCEND; return; }
        boolean settled = spot != null && (spot.reachesTarget() || spotSearch == null && spotMisses >= MAX_SPOT_MISSES && spotSearchDist <= SPOT_NEAR);
        var lane = settled ? spot.lane() : null;
        double aimX = lane != null ? lane.pointX(lane.length()) : (settled ? spot.x() : cfg.targetX) + 0.5;
        double aimZ = lane != null ? lane.pointZ(lane.length()) : (settled ? spot.z() : cfg.targetZ) + 0.5;
        double horiz = horizDist(x, z, aimX, aimZ);
        var v = BOT.getVelocity();

        boolean tooLow = lane != null && y < lane.heightAt(lane.length()) - 0.5;
        if (settled && !tooLow && boostMaxTicks <= 0 && horiz < (phase == Phase.LAND ? 3 : SoftLanding.COLUMN_RADIUS)) {
            if (phase != Phase.LAND) {
                if (lane != null ? !lane.isClear() : !LandingSpots.isOpen(spot.x(), spot.y(), spot.z())) { forgetSpot(); return; }
                phase = Phase.LAND;
                info(lane != null ? "Beside the building — going down to fly in under the roof" : "Over the landing spot — going down");
            }
            double bottom = lane != null ? lane.heightAt(lane.length()) : spot.y();
            if (lane != null && y < bottom + 1) { phase = Phase.FLYIN; tickFlyIn(x, y, z); return; }
            var aim = SoftLanding.steer(v.getX(), v.getY(), v.getZ(), aimX - x, aimZ - z, y - bottom, horiz < SoftLanding.COLUMN_RADIUS);
            submitInput(false, false, aim.yaw(), aim.pitch());
            return;
        }
        phase = Phase.DESCEND;

        if (transitFloor == Integer.MIN_VALUE || flightTicks % PROBE_INTERVAL == 0) {
            transitFloor = transitFloor(x, y, z, aimX, aimZ);
            if (lane != null) transitFloor = Math.max(transitFloor, MathHelper.ceilI(lane.heightAt(lane.length())) + LANE_MARGIN);
        }
        float climbYaw = (float) Math.toDegrees(Math.atan2(-(aimX - x), aimZ - z));
        float climbPitch = horiz > 100 && y > transitFloor ? -35f : -86f;
        if (boostMaxTicks > 0) { submitInput(false, false, climbYaw, climbPitch); return; }
        boolean low = y < transitFloor + Math.min(horiz * 0.12, 40);
        if (low && hasAnyFirework() && clearAboveCount(x, y, z) >= cfg.relaunchClearUp) {
            boolean fire = fireSpaced(true) && heldIsFirework();
            if (!heldIsFirework()) ensureFireworkHeld();
            if (fire) noteRocketFired();
            submitInput(false, fire, climbYaw, climbPitch);
            return;
        }
        if (horiz > SOFT_STEER_RANGE) {
            float down = (float) Math.toDegrees(Math.atan2(y - transitFloor - 40, horiz));
            submitInput(false, false, climbYaw, clampF(down, cfg.glidePitch, 30f));
            return;
        }
        double room = y - transitFloor - Math.max(0, horiz - 12) / 5;
        var aim = SoftLanding.steer(v.getX(), v.getY(), v.getZ(), aimX - x, aimZ - z, room, false);
        submitInput(false, false, aim.yaw(), aim.pitch());
    }

    private void searchSpot(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (spotSearch != null) {
            if (!spotSearch.isDone()) return;
            var found = spotSearch.isCompletedExceptionally() ? null : spotSearch.join();
            spotSearch = null;
            if (found != null) {
                spot = found;
                if (!found.reachesTarget() && ++spotMisses < MAX_SPOT_MISSES) {
                    spotSearchDist = Double.MAX_VALUE;
                    nextSpotSearch = flightTicks + 20;
                    return;
                }
                info("Landing spot found" + (found.reachesTarget() ? "" : ", but no open way from there to the target"));
            } else if (spotSearchDist <= SPOT_NEAR && ++spotMisses >= MAX_SPOT_MISSES) {
                noSpot = true;
            } else {
                spotSearchDist = Double.MAX_VALUE;
                nextSpotSearch = flightTicks + 20;
            }
            return;
        }
        if (spot != null && spot.reachesTarget() || flightTicks < nextSpotSearch || !World.isChunkLoadedBlockPos(cfg.targetX, cfg.targetZ)) return;
        double dist = horizDist(x, z, cfg.targetX, cfg.targetZ);
        if (spotSearchDist <= SPOT_NEAR || (dist > SPOT_NEAR && spotSearchDist - dist < SPOT_NEAR)) return;
        var wanted = wantedLanding;
        if (wanted != null && World.isChunkLoadedBlockPos(wanted.x(), wanted.z())) {
            if (LandingSpots.isOpen(wanted.x(), wanted.y(), wanted.z())) {
                spot = new LandingSpots.Spot(wanted.x(), wanted.y(), wanted.z(), true);
                return;
            }
            warn("The saved landing spot is blocked — looking for another one");
            wantedLanding = null;
        }
        spotSearchDist = dist;
        int tx = cfg.targetX, tz = cfg.targetZ;
        Integer ty = landTargetY;
        boolean underRoofs = laneMisses < MAX_LANE_MISSES;
        spotSearch = CompletableFuture.supplyAsync(() -> LandingSpots.find(tx, ty, tz, underRoofs), solverExec);
    }

    /** Height that clears everything between here and the landing spot. */
    private int transitFloor(double x, double y, double z, double aimX, double aimZ) {
        if (flightTicks % 100 == 0) transitTops.clear();
        double dist = Math.max(1, horizDist(x, z, aimX, aimZ));
        double ux = (aimX - x) / dist, uz = (aimZ - z) / dist;
        int floor = -64;
        boolean unknown = false;
        for (int d = 0; d <= Math.min(dist + 3, SOFT_STEER_RANGE); d++) {
            for (int side = -2; side <= 2; side++) {
                int bx = MathHelper.floorI(x + ux * d - uz * side), bz = MathHelper.floorI(z + uz * d + ux * side);
                if (!World.isChunkLoadedBlockPos(bx, bz)) unknown = true;
                else floor = Math.max(floor, transitTop(bx, bz));
            }
        }
        floor += 5;
        return unknown ? Math.max(floor, Math.min(MathHelper.floorI(y), UNKNOWN_TERRAIN_Y)) : floor;
    }

    private int transitTop(int x, int z) {
        long key = BlockPos.asLong(x, 0, z);
        Integer known = transitTops.get(key);
        if (known != null) return known;
        int top = LandingSpots.top(x, z);
        transitTops.put(key, Integer.valueOf(top));
        return top;
    }

    /** Pitch that gets over the first thing in the way, or flat when nothing is. */
    private float pitchOverObstacle(double x, double y, double z, float yaw) {
        if (flightTicks % 100 == 0) transitTops.clear();
        double r = Math.toRadians(yaw), lx = -Math.sin(r), lz = Math.cos(r);
        float steepest = 90f;
        for (int d = 2; d <= OBSTACLE_RANGE; d++) {
            for (int side = -1; side <= 1; side++) {
                int bx = MathHelper.floorI(x + lx * d - lz * side), bz = MathHelper.floorI(z + lz * d + lx * side);
                if (!World.isChunkLoadedBlockPos(bx, bz)) return steepest;
                double rise = transitTop(bx, bz) + 6 - y;
                if (rise > 0) steepest = Math.min(steepest, -clampF((float) Math.toDegrees(Math.atan2(rise, Math.max(0.5, d - 6))) + 5f, 20f, 88f));
            }
        }
        return steepest;
    }

    private void tickDescend(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!haveLandSpot || flightTicks % PROBE_INTERVAL == 0) computeLandSpot();
        float yaw = steerYaw(x, y, z);
        double horiz = horizDist(x, z, landX + 0.5, landZ + 0.5);
        int clearance = heightAboveGround(x, y, z);
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;

        if (horiz <= cfg.arriveRadius) {
            if (clearance <= 16) { phase = Phase.LAND; landTicks = 0; info("Over landing spot — landing"); return; }
            if (y > cfg.landDiveFloorY) {
                landSpinYaw += cfg.landSpinStep;
                if (landSpinYaw > 180f) landSpinYaw -= 360f;
                submitInput(false, false, landSpinYaw, cfg.landDivePitch);
                return;
            }
            submitInput(false, false, yaw, overCap ? 0f : 28f);
            return;
        }

        int bump = glideCorridorBlock(x, y, z);
        boolean wallAhead = clearDistAhead(x, y, z, yaw, Math.min(cfg.lookAheadBlocks, 32)) < 12;
        float pitch;
        boolean wantFire;
        if (bump >= 0 || wallAhead) {
            pitch = -Math.max(10f, cfg.climbPitch * 0.5f);
            wantFire = !overCap;
        } else {
            double drop = Math.max(0, y - landGroundY);
            float aim = (float) Math.toDegrees(Math.atan2(drop, Math.max(horiz, 1.0)));
            pitch = clampF(aim, cfg.glidePitch, 30f);
            if (overCap) pitch = Math.min(pitch, 0f);
            wantFire = false;
        }
        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitInput(false, fire, yaw, pitch);
    }

    private void tickLand(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!BOT.isFallFlying()) {
            double horiz = horizDist(x, z, cfg.targetX + 0.5, cfg.targetZ + 0.5);
            if (cfg.baritoneLand && cfg.hasTarget && horiz > cfg.arriveRadius) { enterLandWalk(); return; }
            onArrivedAtGoal("landed");
            return;
        }
        if (landTicks == 0) landSpinYaw = CACHE.getPlayerCache().getYaw();
        double horizSpot = haveLandSpot ? horizDist(x, z, landX + 0.5, landZ + 0.5) : 0;
        if (horizSpot > cfg.arriveRadius * 3 + 8) { phase = Phase.DESCEND; return; }
        if (heightAboveGround(x, y, z) <= cfg.landCutClearance) BOT.stopFallFlying();
        landSpinYaw += cfg.landSpinStep;
        if (landSpinYaw > 180f) landSpinYaw -= 360f;
        float pitch = speed * 20.0 > cfg.landBrakeSpeed
            ? -55f
            : -3f;
        submitInput(false, false, landSpinYaw, pitch);
        if (++landTicks > LAND_TIMEOUT_TICKS) { BOT.stopFallFlying(); complete("landing timed out"); }
    }

    private void enterLandWalk() {
        phase = Phase.LANDWALK;
        baritoneStarted = false;
        landWalkSafe = true;
        landWalkTicks = 0;
        BARITONE.stop();
        info("Landed near target — walking in with Baritone");
    }

    private void tickLandWalk(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double horiz = horizDist(x, z, cfg.targetX + 0.5, cfg.targetZ + 0.5);
        if (horiz <= cfg.arriveRadius) { BARITONE.stop(); onArrivedAtGoal("walked to target"); return; }
        if (!baritoneStarted) {
            int rsq = Math.max(1, cfg.arriveRadius * cfg.arriveRadius);
            safeWalk = landWalkSafe ? new GoalSafeWalk(new GoalXZ(cfg.targetX, cfg.targetZ), new BlockPos(cfg.targetX, 0, cfg.targetZ)) : null;
            BARITONE.pathTo(safeWalk != null ? safeWalk : new GoalNear(cfg.targetX, cfg.approxGroundY, cfg.targetZ, rsq));
            baritoneStarted = true;
            landWalkTicks = 0;
            return;
        }
        if (safeWalk != null && !BARITONE.isActive()) {
            landWalkSafe = false;
            baritoneStarted = false;
            return;
        }
        if (!BARITONE.isActive() || ++landWalkTicks > LANDWALK_TIMEOUT_TICKS) {
            BARITONE.stop();
            onArrivedAtGoal(horiz <= cfg.arriveRadius + 6 ? "walked near target" : "landed near target; could not walk the last leg");
        }
    }

    private void enterWalkout(String why) {
        var pc = CACHE.getPlayerCache();
        if (horizDist(pc.getX(), pc.getZ(), loopX, loopZ) < 12) {
            loopCount++;
        } else {
            loopCount = 1;
            loopX = pc.getX();
            loopZ = pc.getZ();
        }
        walkoutFar = loopCount >= 3;
        if (walkoutFar) warn("Takeoff keeps failing around {}, {} — walking far before retrying", (int) loopX, (int) loopZ);
        phase = Phase.WALKOUT;
        baritoneStarted = false;
        walkoutTicks = 0;
        BARITONE.stop();
        inGameAlertActivePlayer("<yellow>ElytraPilot: " + why + " — walking toward open ground to retry");
        warn("{} — walking out (attempt {}/{})", why, walkoutAttempts + 1, MAX_WALKOUT_ATTEMPTS);
    }

    private void tickWalkout(double x, double y, double z) {
        if (wayOutSearch != null) {
            if (!wayOutSearch.isDone()) return;
            var way = wayOutSearch.isCompletedExceptionally() ? new LandingSpots.WayOut(null, null) : wayOutSearch.join();
            wayOutSearch = null;
            if (way.sky() != null) { startSafeWalkout(way.sky()); return; }
            wayOut = way.lane();
            if (wayOut == null) {
                if (launching) abort("no way outside without breaking blocks — open a door or move the bot outside first");
                else walkoutAttempts++;
                baritoneStarted = false;
                return;
            }
            info("Flying out through the open side");
            safeWalk = new GoalSafeWalk(new GoalBlock(wayOut.x(), wayOut.y(), wayOut.z()), null);
            BARITONE.pathTo(safeWalk);
            baritoneStarted = true;
            walkoutTicks = 0;
            return;
        }
        if (!baritoneStarted) {
            if (walkoutAttempts == 0 && underRoof(x, y, z)) {
                info("Under a roof — walking outside first, without breaking blocks");
                searchWayOut(x, y, z);
                return;
            }
            double[] u = unitToTarget(x, z);
            double ang = switch (walkoutAttempts % 4) {
                case 1  -> Math.toRadians(50);
                case 2  -> Math.toRadians(-50);
                case 3  -> Math.toRadians(110);
                default -> 0;
            };
            if (ang != 0) {
                double cos = Math.cos(ang), sin = Math.sin(ang);
                u = new double[]{ u[0] * cos - u[1] * sin, u[0] * sin + u[1] * cos };
            }
            int wx = MathHelper.floorI(x + u[0] * WALKOUT_LEG_BLOCKS);
            int wz = MathHelper.floorI(z + u[1] * WALKOUT_LEG_BLOCKS);
            int wy = Math.min(Math.max(MathHelper.floorI(y), 50), 95);
            BARITONE.pathTo(new GoalNear(wx, wy, wz, 12));
            safeWalk = null;
            baritoneStarted = true;
            walkoutTicks = 0;
            return;
        }
        walkoutTicks++;
        if (safeWalk != null) {
            if (walkoutTicks < 5 || (BARITONE.isActive() && walkoutTicks <= SAFE_WALKOUT_TIMEOUT_TICKS)) return;
            BARITONE.stop();
            if (wayOut != null) {
                if (horizDist(x, z, wayOut.pointX(0), wayOut.pointZ(0)) < 1.5) takeoffAgain();
                else abort("could not walk to the open side to take off");
            } else if (!underRoof(x, y, z)) {
                info("Outside — taking off");
                takeoffAgain();
            } else if (++wayOutTries < MAX_LANE_MISSES) {
                searchWayOut(x, y, z);
            } else if (launching) {
                abort("could not get outside without breaking blocks");
            } else {
                baritoneStarted = false;
                walkoutAttempts++;
            }
            return;
        }
        if (walkoutTicks > 20 && !BOT.isFallFlying()
                && clearAboveCount(x, y, z) >= WALKOUT_OPEN_SKY
                && clearDistAhead(x, y + 2, z, desiredYaw(x, z), 8) >= 8
                && (!walkoutFar || horizDist(x, z, loopX, loopZ) > 24)) {
            BARITONE.stop();
            info("Walked clear (open sky above at {}, {}, {}) — taking off again", (int) x, (int) y, (int) z);
            takeoffAgain();
            return;
        }
        if ((walkoutTicks > 60 && !BARITONE.isActive()) || walkoutTicks > WALKOUT_TIMEOUT_TICKS) {
            baritoneStarted = false;
            if (++walkoutAttempts >= MAX_WALKOUT_ATTEMPTS)
                abort("could not walk clear of the terrain (after " + walkoutAttempts + " walk-out legs)");
        }
    }

    private boolean underRoof(double x, double y, double z) {
        return !inNether() && GoalOpenSky.isRoofed(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z));
    }

    private void searchWayOut(double x, double y, double z) {
        int bx = MathHelper.floorI(x), by = MathHelper.floorI(y), bz = MathHelper.floorI(z);
        double[] ahead = unitToTarget(x, z);
        safeWalk = null;
        boolean walkFirst = wayOutTries > 0;
        wayOutSearch = CompletableFuture.supplyAsync(() -> LandingSpots.wayOut(bx, by, bz, ahead[0], ahead[1], walkFirst), solverExec);
    }

    private void startSafeWalkout(GoalOpenSky sky) {
        safeWalk = new GoalSafeWalk(sky, null);
        BARITONE.pathTo(safeWalk);
        baritoneStarted = true;
        walkoutTicks = 0;
    }

    private void takeoffAgain() {
        lostEpisodes = 0;
        lostFlightTicks = 0;
        lostLogged = false;
        healthyTicks = 0;
        pinTicks = 0;
        takeoffTicks = 0;
        jumpToggle = false;
        baritoneStarted = false;
        phase = Phase.TAKEOFF;
    }

    private double[] unitToTarget(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double dx = cfg.targetX - x, dz = cfg.targetZ - z;
        double len = Math.hypot(dx, dz);
        if (len < 1) return new double[]{ 0, 1 };
        return new double[]{ dx / len, dz / len };
    }

    private float steerYaw(double x, double y, double z) {
        float base = desiredYaw(x, z);
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.reroute || cfg.highway) return base;
        if (haveReroute && flightTicks % PROBE_INTERVAL != 0) return rerouteYaw;
        int look = cfg.lookAheadBlocks;
        int baseClear = clearDistAhead(x, y, z, base, look);
        if (baseClear >= look) { rerouteYaw = base; haveReroute = true; return base; }
        float bestYaw = base;
        int bestClear = baseClear;
        int maxDeg = (int) Math.max(0, cfg.maxRerouteDeg);
        for (int deg = 10; deg <= maxDeg; deg += 10) {
            for (int sign = -1; sign <= 1; sign += 2) {
                float cand = base + sign * deg;
                int c = clearDistAhead(x, y, z, cand, look);
                if (c >= look) { rerouteYaw = cand; haveReroute = true; return cand; }
                if (c > bestClear) { bestClear = c; bestYaw = cand; }
            }
        }
        rerouteYaw = bestYaw;
        haveReroute = true;
        return bestYaw;
    }

    private int loadedDistAhead(double x, double z, float yaw, int look) {
        double r = Math.toRadians(yaw);
        double lx = -Math.sin(r), lz = Math.cos(r);
        for (int d = 2; d <= look; d += 2) {
            int bx = MathHelper.floorI(x + lx * d);
            int bz = MathHelper.floorI(z + lz * d);
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return d;
        }
        return look;
    }

    private int clearDistAhead(double x, double y, double z, float yaw, int look) {
        double r = Math.toRadians(yaw);
        double lx = -Math.sin(r), lz = Math.cos(r);
        int fy = MathHelper.floorI(y);
        for (int d = 2; d <= look; d += 2) {
            int bx = MathHelper.floorI(x + lx * d);
            int bz = MathHelper.floorI(z + lz * d);
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return look;
            for (int dy = -1; dy <= 2; dy++) {
                var b = World.getBlock(bx, fy + dy, bz);
                if (!b.isAir() && !World.isWater(b)) return d;
            }
        }
        return look;
    }

    private int glideCorridorBlock(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double dx = landX + 0.5 - x, dz = landZ + 0.5 - z;
        double horiz = Math.hypot(dx, dz);
        if (horiz < 2) return -1;
        double ux = dx / horiz, uz = dz / horiz;
        double slope = (y - landGroundY) / horiz;
        int limit = (int) Math.min(horiz - 2, cfg.lookAheadBlocks);
        for (int d = 4; d <= limit; d += 4) {
            int bx = MathHelper.floorI(x + ux * d);
            int bz = MathHelper.floorI(z + uz * d);
            int top = columnTop(bx, bz);
            if (top == Integer.MIN_VALUE) continue;
            double glideY = y - slope * d;
            if (top + cfg.pathClearance > glideY) return d;
        }
        return -1;
    }

    private void computeLandSpot() {
        var cfg = CONFIG.client.extra.elytraPilot;
        haveLandSpot = true;
        int tx = cfg.targetX, tz = cfg.targetZ;
        int tTop = columnTop(tx, tz);
        if (tTop != Integer.MIN_VALUE && tTop > -64 && isOpenLanding(tx, tz)
                && Math.abs(tTop - cfg.approxGroundY) <= OPEN_TARGET_TOLERANCE) {
            landX = tx; landZ = tz; landGroundY = tTop; landIsTarget = true; return;
        }
        for (int rad = 1; rad <= cfg.landingSearchRadius; rad++) {
            int[] s = scanRing(tx, tz, rad);
            if (s != null) { landX = s[0]; landZ = s[1]; landGroundY = s[2]; landIsTarget = false; return; }
        }
        landX = tx; landZ = tz; landGroundY = cfg.approxGroundY; landIsTarget = false;
    }

    private int[] scanRing(int cx, int cz, int rad) {
        for (int dx = -rad; dx <= rad; dx++) {
            for (int dz = -rad; dz <= rad; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != rad) continue;
                int bx = cx + dx, bz = cz + dz;
                if (isOpenLanding(bx, bz) && isFlat(bx, bz)) return new int[]{ bx, bz, columnTop(bx, bz) };
            }
        }
        return null;
    }

    private boolean isFlat(int bx, int bz) {
        int t = columnTop(bx, bz);
        if (t == Integer.MIN_VALUE || t <= -64) return false;
        for (int[] d : NEIGHBORS) {
            int n = columnTop(bx + d[0], bz + d[1]);
            if (n != Integer.MIN_VALUE && Math.abs(n - t) > 1) return false;
        }
        return true;
    }

    private boolean isOpenLanding(int bx, int bz) {
        int top = columnTop(bx, bz);
        if (top == Integer.MIN_VALUE || top <= -64) return false;
        if (World.isFluid(World.getBlock(bx, top, bz))) return false;
        return World.getBlock(bx, top + 1, bz).isAir() && World.getBlock(bx, top + 2, bz).isAir();
    }

    private int columnTop(int bx, int bz) {
        if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return Integer.MIN_VALUE;
        int startY = Math.min(319, CONFIG.client.extra.elytraPilot.approxGroundY + 100);
        for (int yy = startY; yy >= -64; yy--) {
            var b = World.getBlock(bx, yy, bz);
            if (!b.isAir() && !World.isWater(b)) return yy;
        }
        return -65;
    }

    private void tickEmergency(double x, double y, double z) {
        if (!emergencyAlerted) {
            inGameAlertActivePlayer("<red>ElytraPilot EMERGENCY — " + emergencyReason.label + "; descending, please intervene");
            warn("EMERGENCY — {}", emergencyReason.label);
            emergencyAlerted = true;
        }
        float yaw = CACHE.getPlayerCache().getYaw();
        if (BOT.isFallFlying()) {
            submitInput(false, false, yaw, 25f);
        } else if (wornElytraDurability() > 0) {
            jumpToggle = !jumpToggle;
            submitInput(jumpToggle, false, yaw, 0f);
        } else {
            submitInput(false, false, yaw, 0f);
        }
        if (!BOT.isFallFlying() && heightAboveGround(x, y, z) <= 2) {
            var cfg = CONFIG.client.extra.elytraPilot;
            boolean cancelledTrip = cfg.tripActive;
            if (cancelledTrip) { cfg.tripActive = false; MODULE.get(ElytraTrip.class).syncEnabledFromConfig(); }
            if (emergencyLogout) {
                complete("emergency landing (" + emergencyReason.label + ") — logging out to preserve the bot + kit", false);
                Proxy.getInstance().disconnect("ElytraPilot: " + emergencyReason.label + " — emergency logout");
            } else {
                complete("emergency landing (" + emergencyReason.label + ") — staying online"
                    + (cancelledTrip ? ", trip cancelled" : ""), false);
            }
        }
    }

    private void onTotemPop(TotemPopEvent e) {
        if (e.entityId() != CACHE.getPlayerCache().getEntityId()) return;
        if (phase == Phase.IDLE || phase == Phase.DONE) return;
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.totemPopAbort) return;
        totemPops++;
        if (totemPops <= cfg.totemPopLimit) {
            warn("Totem popped in flight ({}/{} before abort)", totemPops, cfg.totemPopLimit);
            return;
        }
        var nh = cfg.netherHardening;
        if (nh.witherTankGodApples > 0) {
            int gapples = countGodApples();
            if (gapples > nh.witherTankGodApples) {
                warn("Totem popped ({}) but {} god apples in stock — tanking + flying out, not aborting", totemPops, gapples);
                return;
            }
        }
        warn("Popped {} totems — aborting the flight{}", totemPops,
            cfg.totemPopLogout ? " and DISCONNECTING to preserve the bot" : "");
        abort("popped " + totemPops + " totems");
        if (cfg.tripActive) {
            cfg.tripActive = false;
            MODULE.get(ElytraTrip.class).syncEnabledFromConfig();
        }
        if (cfg.totemPopLogout) {
            Proxy.getInstance().disconnect("ElytraPilot: popped " + totemPops + " totems — emergency logout");
        }
    }

    private void handleLostFlight(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (wornElytraDurability() <= 2) {
            if (cfg.swapElytra && hasSpareElytra()) { enterSwap(); return; }
            enterEmergencyLanding();
            return;
        }
        boolean onGround = BOT.isOnGround();
        boolean inLava = BOT.isTouchingLava();
        if (!lostLogged) {
            lostLogged = true;
            warn(inLava ? "In lava at {}, {}, {} — swimming up to the surface first"
                        : "On the ground at {}, {}, {} — deploying + rocketing back into flight",
                (int) x, (int) y, (int) z);
        }

        if (inLava && headInLava(x, y, z)) {
            pinTicks = 0;
            submitMove(false, true, false, false, desiredYaw(x, z), cfg.relaunchPitchUp);
            return;
        }
        if (!inNether() && !inLava) {
            launch(x, y, z, onGround);
            return;
        }

        if (!onGround && !BOT.isFallFlying() && redeployCooldown <= 0) {
            BOT.deployElytra();
            redeployCooldown = cfg.bounceRedeployTicks;
        }
        boolean fire = BOT.isFallFlying() && heldIsFirework() && ticksSinceFire >= cfg.bounceRedeployTicks && setbackHoldTicks <= 0;
        if (!heldIsFirework()) ensureFireworkHeld();
        if (fire) noteRocketFired();
        jumpToggle = !jumpToggle;
        boolean jump = onGround || jumpToggle;
        boolean clearAbove = clearAboveCount(x, y, z) >= cfg.relaunchClearUp;
        float pitch = clearAbove ? cfg.relaunchPitchUp : cfg.relaunchPitch;
        boolean forward = !clearAbove;
        submitMove(forward, jump, forward, fire, desiredYaw(x, z), pitch);
    }

    private boolean manageElytraWear(double x, double y, double z, float yaw) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.swapElytra) return false;
        int wornDur = wornElytraDurability();
        if (wornDur <= 0) return false;
        if (hasSpareElytra()) {
            if (wornDur > cfg.elytraMinDurability) return false;
            if (cfg.ebounce) {
                if (tryZeroTickElytraSwap()) return false;
                enterSwap(); return true;
            }
            if (heightAboveGround(x, y, z) >= cfg.minSwapClearance) { enterSwap(); return true; }
            boolean fire = heldIsFirework();
            if (!fire) ensureFireworkHeld(); else noteRocketFired();
            submitInput(false, fire, yaw, -35f);
            return true;
        }
        if (wornDur <= cfg.lastElytraEmergencyDurability) {
            warn("Last elytra at {} durability, no spare — emergency landing{}.", wornDur, cfg.lastElytraLogout ? " + logout" : "");
            enterEmergencyLanding();
            return true;
        }
        if (!noSpareWarned) {
            inGameAlertActivePlayer("<yellow>ElytraPilot: last elytra (" + wornDur + " dura), no spare — will emergency-land at "
                + cfg.lastElytraEmergencyDurability);
            noSpareWarned = true;
        }
        return false;
    }

    private void enterEmergencyLanding() {
        enterEmergencyLanding(EmergencyReason.NO_ELYTRA);
    }

    private void enterEmergencyLanding(EmergencyReason reason) {
        var cfg = CONFIG.client.extra.elytraPilot;
        emergencyReason = reason;
        emergencyLogout = reason == EmergencyReason.BLOCKED ? cfg.blockedLogout : cfg.lastElytraLogout;
        emergencyAlerted = false;
        phase = Phase.EMERGENCY;
    }

    private void enterSwap() {
        phase = Phase.SWAP;
        swapRedeploying = false;
        swapTicks = 0;
        info("Elytra worn out — swapping in the best spare");
    }

    private void enterResupply() {
        phase = Phase.RESUPPLY;
        resupplyStarted = false;
        resupplyTicks = 0;
        info("Elytra spares low — resupplying from the ender-chest kit");
        inGameAlertActivePlayer("<yellow>ElytraPilot: spares low — restocking elytras from the ender chest");
    }

    private void tickResupply(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var rg = MODULE.get(Regear.class);

        if (mendState != 0) { tickMend(); return; }

        if (!resupplyStarted) {
            submitMove(false, false, false, false, desiredYaw(x, z), 0f);
            boolean settled = speed * 20.0 < 1.5 && BOT.isOnGround() && !BOT.isFallFlying();
            if (!settled && ++resupplyTicks < cfg.passSettleTicks) return;
            ConfigLoans.take("pilot", "client.extra.regear", CONFIG.client.extra.regear, "selfKillRelocate", "equipElytra", "equipArmor", "offhandTotem");
            savedRgSelfKillRelocate = CONFIG.client.extra.regear.selfKillRelocate;
            CONFIG.client.extra.regear.selfKillRelocate = false;
            var ebProfile = CONFIG.client.extra.kitProfile(cfg.ebounceKitProfile);
            if (ebProfile != null) {
                resupplyUsedProfile = true;
                rg.pushProfile(ebProfile);
                rg.setElytraRefill(ebProfile.elytraOnly, ebProfile.elytraTarget);
            } else {
                resupplyUsedProfile = false;
                savedRgEquipElytra = CONFIG.client.extra.regear.equipElytra;
                savedRgEquipArmor = CONFIG.client.extra.regear.equipArmor;
                savedRgOffhandTotem = CONFIG.client.extra.regear.offhandTotem;
                CONFIG.client.extra.regear.equipElytra = false;
                CONFIG.client.extra.regear.equipArmor = false;
                CONFIG.client.extra.regear.offhandTotem = false;
                CONFIG.client.extra.regear.returnShulker = true;
                rg.setElytraRefill(true, cfg.resupplyElytraCount);
            }
            rg.setMendBottleTarget(shouldMend() ? cfg.mendBottleCount : 0);
            CONFIG.client.extra.regear.enabled = true;
            Jobs.partOf(rg, jobName());
            rg.syncEnabledFromConfig();
            resupplyStarted = true;
            resupplyTicks = 0;
            return;
        }
        if (rg.isPaused()) {
            restoreRegearConfig();
            warn("Elytra resupply failed (Regear paused — check the carried ender chest, a kit shulker, and a silk pickaxe).");
            enterEmergencyLanding();
            return;
        }
        if (rg.isComplete()) {
            restoreRegearConfig();
            if (shouldMend() && countItem(ItemRegistry.EXPERIENCE_BOTTLE.id()) > 0) {
                mendState = 1; mendSubStep = 0; mendTicks = 0; mendBottlesThrown = 0; mendThrowArmed = false;
                mendOffhandBorrowed = false; mendOffhandSlot = -1; mendRestoreSubmitted = false;
                mendStartDurability = wornElytraDurability();
                info("Elytra resupply: mending the worn elytra with {} XP bottle(s).", countItem(ItemRegistry.EXPERIENCE_BOTTLE.id()));
                return;
            }
            phase = resumePhase();
            bounceStallTicks = 0;
            info("Elytra resupply complete — resuming flight (spares=" + countSpareElytras() + ")");
            return;
        }
        if (rg.isRelocating()) { resupplyTicks = 0; return; }
        if (++resupplyTicks > 6000) {
            restoreRegearConfig();
            warn("Elytra resupply timed out — falling back to emergency landing.");
            enterEmergencyLanding();
        }
    }

    private void restoreRegearConfig() {
        var rcfg = CONFIG.client.extra.regear;
        var rg = MODULE.get(Regear.class);
        rg.popProfile();
        rcfg.selfKillRelocate = savedRgSelfKillRelocate;
        if (!resupplyUsedProfile) {
            rcfg.equipElytra = savedRgEquipElytra;
            rcfg.equipArmor = savedRgEquipArmor;
            rcfg.offhandTotem = savedRgOffhandTotem;
        }
        ConfigLoans.giveBack("pilot");
        rg.setElytraRefill(false, 0);
        rcfg.enabled = false;
        rg.syncEnabledFromConfig();
        Jobs.partOf(rg, null);
        resupplyStarted = false;
        resupplyUsedProfile = false;
    }

    private boolean equipFreshElytraProgress() {
        if (INVENTORY.hasActiveRequest()) return false;
        int best = findBestSpareElytraSlot();
        if (best < 0)
            return isElytra(chestplate()) && wornElytraDurability() > CONFIG.client.extra.elytraPilot.freshElytraMinDurability;
        int spareDur = remainingDurability(CACHE.getPlayerCache().getPlayerInventory().get(best));
        if (isElytra(chestplate()) && wornElytraDurability() >= spareDur) return true;
        submitInvAction(InventoryActionMacros.swapSlots(best, CHESTPLATE_SLOT).toArray(new InventoryAction[0]));
        return false;
    }

    private boolean tryZeroTickElytraSwap() {
        int h = findFreshElytraHotbar();
        if (CONFIG.client.extra.elytraPilot.bounceDebug)
            info("[swap] 0-tick check: hotbarSpare=" + h + " chestIsElytra=" + isElytra(chestplate()) + " invBusy=" + INVENTORY.hasActiveRequest());
        if (h < 0) return false;
        if (!isElytra(chestplate())) return false;
        if (!INVENTORY.hasActiveRequest()) {
            submitInvAction(new MoveToHotbarSlot(0, CHESTPLATE_SLOT, MoveToHotbarAction.from(h - 36)));
            if (CONFIG.client.extra.elytraPilot.bounceDebug) info("[swap] 0-tick SUBMITTED MoveToHotbarSlot chest<->hotbar" + (h - 36));
        }
        return true;
    }

    private boolean needsElytraSwap() {
        return wornElytraDurability() <= CONFIG.client.extra.elytraPilot.elytraMinDurability;
    }

    private boolean hasSpareElytra() {
        return findBestSpareElytraSlot() >= 0;
    }

    private int countSpareElytras() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int s = 9; s <= 44; s++) if (isFreshElytra(inv.get(s))) n++;
        return n;
    }

    private int findBestSpareElytraSlot() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int best = -1, bestDur = CONFIG.client.extra.elytraPilot.freshElytraMinDurability;
        for (int s = 9; s <= 44; s++) {
            ItemStack it = inv.get(s);
            if (!isElytra(it)) continue;
            int d = remainingDurability(it);
            if (d > bestDur) { bestDur = d; best = s; }
        }
        return best;
    }

    private int findFreshElytraHotbar() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 36; s <= 44; s++) if (isFreshElytra(inv.get(s))) return s;
        return -1;
    }

    private int findFreshElytraMain() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 9; s <= 35; s++) if (isFreshElytra(inv.get(s))) return s;
        return -1;
    }

    private int findEmptyPlayerSlot() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 9; s <= 44; s++) if (isEmpty(inv.get(s))) return s;
        return -1;
    }

    private ItemStack chestplate() {
        return CACHE.getPlayerCache().getPlayerInventory().get(CHESTPLATE_SLOT);
    }

    private int wornElytraDurability() {
        ItemStack c = chestplate();
        return isElytra(c) ? remainingDurability(c) : 0;
    }

    private boolean shouldMend() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.mendWornElytra) return false;
        ItemStack c = chestplate();
        if (!isElytra(c)) return false;
        if (wornElytraDurability() >= cfg.mendDurabilityThreshold) return false;
        return hasMending(c);
    }

    private boolean hasMending(ItemStack s) {
        var ench = s.getDataComponentsOrEmpty().get(DataComponentTypes.ENCHANTMENTS);
        return ench != null && ench.getEnchantments().containsKey(EnchantmentRegistry.MENDING.get().id());
    }

    private int findMendableSpareElytraSlot() {
        var cfg = CONFIG.client.extra.elytraPilot;
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int worst = -1, worstDur = cfg.mendDurabilityThreshold;
        for (int s = 9; s <= 44; s++) {
            ItemStack it = inv.get(s);
            if (!isElytra(it) || !hasMending(it)) continue;
            int d = remainingDurability(it);
            if (d < worstDur) { worstDur = d; worst = s; }
        }
        return worst;
    }

    private void tickMend() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (mendSubStep != 2 && ++mendTicks > cfg.mendTimeoutTicks) { mendSubStep = 2; mendRestoreSubmitted = false; return; }

        switch (mendSubStep) {
            case 0 -> {
                if (!cfg.mendSpareElytraOffhand
                    || CACHE.getPlayerCache().getThePlayer().getHealth() < cfg.mendMinHealthToBorrowOffhand) {
                    mendSubStep = 1; return;
                }
                int spare = findMendableSpareElytraSlot();
                if (spare == -1) { mendSubStep = 1; return; }
                if (INVENTORY.hasActiveRequest()) return;
                mendAutoTotemWasEnabled = CONFIG.client.extra.autoTotem.enabled;
                CONFIG.client.extra.autoTotem.enabled = false;
                MODULE.get(AutoTotem.class).syncEnabledFromConfig();
                submitInvAction(new MoveToHotbarSlot(spare, MoveToHotbarAction.OFF_HAND));
                mendOffhandSlot = spare;
                mendOffhandBorrowed = true;
                mendSubStep = 1;
            }
            case 1 -> {
                if (mendSpacing > 0) return;
                int bottles = countItem(ItemRegistry.EXPERIENCE_BOTTLE.id());
                if (bottles <= 0) { mendSubStep = 2; mendRestoreSubmitted = false; return; }
                if (!ensureHeld(ItemRegistry.EXPERIENCE_BOTTLE.id())) return;
                float yaw = CACHE.getPlayerCache().getYaw();
                if (mendThrowArmed) {
                    if (countItem(ItemRegistry.EXPERIENCE_BOTTLE.id()) < bottles) {
                        submitInput(false, false, yaw, cfg.mendThrowPitch);
                        mendThrowArmed = false;
                        mendBottlesThrown++;
                        mendThrowTries = 0;
                        mendSpacing = cfg.mendThrowSpacingTicks;
                        return;
                    }
                    if (++mendThrowTries >= 10) {
                        submitInput(false, false, yaw, cfg.mendThrowPitch);
                        mendThrowArmed = false;
                        return;
                    }
                    submitInput(false, true, yaw, cfg.mendThrowPitch);
                    return;
                }
                mendThrowTries = 0;
                submitInput(false, true, yaw, cfg.mendThrowPitch);
                mendThrowArmed = true;
            }
            default -> {
                if (mendOffhandBorrowed) {
                    if (!mendRestoreSubmitted) {
                        if (INVENTORY.hasActiveRequest()) return;
                        submitInvAction(new MoveToHotbarSlot(mendOffhandSlot, MoveToHotbarAction.OFF_HAND));
                        mendRestoreSubmitted = true;
                        mendRestoreTicks = cfg.mendRestoreSettleTicks;
                        return;
                    }
                    if (mendRestoreTicks > 0) { mendRestoreTicks--; return; }
                }
                finishMend();
            }
        }
    }

    private void finishMend() {
        if (mendOffhandBorrowed) {
            CONFIG.client.extra.autoTotem.enabled = mendAutoTotemWasEnabled;
            MODULE.get(AutoTotem.class).syncEnabledFromConfig();
            mendOffhandBorrowed = false; mendOffhandSlot = -1;
        }
        mendState = 0; mendSubStep = 0;
        if (mendBottlesThrown > 0) {
            int gained = wornElytraDurability() - mendStartDurability;
            info("Elytra resupply: mended {} durability with {} bottle(s).", gained, mendBottlesThrown);
        }
        phase = Phase.BOUNCE;
        bounceStallTicks = 0;
        info("Elytra resupply complete — resuming bounce (spares=" + countSpareElytras() + ")");
    }

    private boolean isElytra(ItemStack s) {
        if (isEmpty(s)) return false;
        return ItemRegistry.REGISTRY.get(s.getId()) == ItemRegistry.ELYTRA;
    }

    private boolean isFreshElytra(ItemStack s) {
        return isElytra(s) && remainingDurability(s) > CONFIG.client.extra.elytraPilot.freshElytraMinDurability;
    }

    private int remainingDurability(ItemStack s) {
        var data = ItemRegistry.REGISTRY.get(s.getId());
        if (data == null) return 0;
        Integer maxDamage = data.components().get(DataComponentTypes.MAX_DAMAGE);
        if (maxDamage == null) return Integer.MAX_VALUE;
        Integer damage = s.getDataComponentsOrEmpty().get(DataComponentTypes.DAMAGE);
        return maxDamage - (damage == null ? 0 : damage);
    }

    private void submitInput(boolean jump, boolean fire, float yaw, float pitch) {
        submitMove(false, jump, false, fire, yaw, pitch);
    }

    private void submitMove(boolean forward, boolean jump, boolean sprint, boolean fire, float yaw, float pitch) {
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .pressingForward(forward)
                .jumping(jump)
                .sprinting(sprint)
                .rightClick(fire)
                .hand(Hand.MAIN_HAND)
                .clickTarget(ClickTarget.None.INSTANCE)
                .clickRequiresRotation(false)
                .build())
            .yaw(yaw)
            .pitch(pitch)
            .priority(CONFIG.client.extra.elytraPilot.inputPriority)
            .build());
    }

    private void sendStartFallFlying() {
        sendClientPacketAsync(new ServerboundPlayerCommandPacket(
            CACHE.getPlayerCache().getEntityId(), PlayerState.START_ELYTRA_FLYING));
    }

    private void submitInvAction(InventoryAction... actions) {
        INVENTORY.submit(InventoryActionRequest.builder()
            .owner(this)
            .actions(actions)
            .priority(CONFIG.client.extra.elytraPilot.inputPriority)
            .build());
    }

    private float desiredYaw(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.highway) {
            double[] d = roadDir();
            double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
            double t = (x - ax) * d[0] + (z - az) * d[1];
            double look = laneLook > 0 ? laneLook : cfg.highwayLookahead;
            double aimX = ax + (t + look) * d[0] - laneOffset * d[1];
            double aimZ = az + (t + look) * d[1] + laneOffset * d[0];
            return (float) Math.toDegrees(Math.atan2(-(aimX - x), aimZ - z));
        }
        if (!cfg.hasTarget) return cfg.heading;
        double dx = cfg.targetX - x;
        double dz = cfg.targetZ - z;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private double[] highwayUnit(HighwayDir d) {
        final double s = 0.7071067811865476;
        return switch (d) {
            case N  -> new double[]{ 0, -1 };
            case S  -> new double[]{ 0,  1 };
            case E  -> new double[]{ 1,  0 };
            case W  -> new double[]{-1,  0 };
            case NE -> new double[]{ s, -s };
            case SE -> new double[]{ s,  s };
            case SW -> new double[]{-s,  s };
            case NW -> new double[]{-s, -s };
        };
    }

    private boolean terrainBlockedAhead(double x, double y, double z, float yaw, int look) {
        double yawRad = Math.toRadians(yaw);
        double lx = -Math.sin(yawRad);
        double lz = Math.cos(yawRad);
        int fy = MathHelper.floorI(y);
        for (int i = 1; i <= look; i++) {
            int bx = MathHelper.floorI(x + lx * i);
            int bz = MathHelper.floorI(z + lz * i);
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return false;
            for (int dy = 0; dy <= 2; dy++) {
                var b = World.getBlock(bx, fy + dy, bz);
                if (!b.isAir() && !World.isWater(b)) return true;
            }
        }
        return false;
    }

    private int heightAboveGround(double x, double y, double z) {
        int bx = MathHelper.floorI(x);
        int bz = MathHelper.floorI(z);
        if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return Integer.MAX_VALUE;
        int fy = MathHelper.floorI(y);
        for (int dy = 1; dy <= 320; dy++) {
            int yy = fy - dy;
            if (yy < -64) break;
            var b = World.getBlock(bx, yy, bz);
            if (!b.isAir() && !World.isWater(b)) return dy;
        }
        return Integer.MAX_VALUE;
    }

    private boolean losClear(double x0, double y0, double z0, double x1, double y1, double z1) {
        final double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        final int steps = (int) Math.ceil(Math.sqrt(dx * dx + dy * dy + dz * dz));
        if (steps <= 0) return true;
        for (int i = 1; i <= steps; i++) {
            final double t = (double) i / steps;
            final int bx = MathHelper.floorI(x0 + dx * t);
            final int by = MathHelper.floorI(y0 + dy * t);
            final int bz = MathHelper.floorI(z0 + dz * t);
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) continue;
            final var b = World.getBlock(bx, by, bz);
            if (!b.isAir() && !World.isWater(b)) return false;
        }
        return true;
    }

    private boolean heldIsFirework() {
        var pc = CACHE.getPlayerCache();
        return isFirework(pc.getPlayerInventory().get(36 + pc.getHeldItemSlot()));
    }

    private int findHotbarFirework() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 36; s <= 44; s++) if (isFirework(inv.get(s))) return s;
        return -1;
    }

    private void ensureFireworkHeld() {
        int slot = findHotbarFirework();
        if (slot < 0) { refillFireworkToHotbar(); return; }
        int hotbarIdx = slot - 36;
        if (hotbarIdx == CACHE.getPlayerCache().getHeldItemSlot()) return;
        if (INVENTORY.hasActiveRequest()) return;
        submitInvAction(new SetHeldItem(hotbarIdx));
    }

    private void refillFireworkToHotbar() {
        if (INVENTORY.hasActiveRequest()) return;
        int m = findMainInvFirework();
        if (m < 0) return;
        int button = findEmptyHotbarButton();
        if (button < 0) button = CACHE.getPlayerCache().getHeldItemSlot();
        submitInvAction(new MoveToHotbarSlot(m, MoveToHotbarAction.from(button)));
    }

    private int findMainInvFirework() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 9; s <= 35; s++) if (isFirework(inv.get(s))) return s;
        return -1;
    }

    private int findEmptyHotbarButton() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 36; s <= 44; s++) if (isEmpty(inv.get(s))) return s - 36;
        return -1;
    }

    private boolean hasAnyFirework() {
        return findHotbarFirework() >= 0 || findMainInvFirework() >= 0;
    }

    private boolean isFirework(ItemStack s) {
        if (isEmpty(s)) return false;
        return ItemRegistry.REGISTRY.get(s.getId()) == ItemRegistry.FIREWORK_ROCKET;
    }

    private static boolean isEmpty(ItemStack s) {
        return s == null || s == Container.EMPTY_STACK;
    }

    private static double horizDist(double x, double z, double tx, double tz) {
        return Math.hypot(tx - x, tz - z);
    }

    private static float clampF(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static double wrapDeg(double d) {
        while (d > 180) d -= 360;
        while (d < -180) d += 360;
        return d;
    }

    private static final int[] BED_IDS = {
        ItemRegistry.WHITE_BED.id(), ItemRegistry.ORANGE_BED.id(), ItemRegistry.MAGENTA_BED.id(),
        ItemRegistry.LIGHT_BLUE_BED.id(), ItemRegistry.YELLOW_BED.id(), ItemRegistry.LIME_BED.id(),
        ItemRegistry.PINK_BED.id(), ItemRegistry.GRAY_BED.id(), ItemRegistry.LIGHT_GRAY_BED.id(),
        ItemRegistry.CYAN_BED.id(), ItemRegistry.PURPLE_BED.id(), ItemRegistry.BLUE_BED.id(),
        ItemRegistry.BROWN_BED.id(), ItemRegistry.GREEN_BED.id(), ItemRegistry.RED_BED.id(),
        ItemRegistry.BLACK_BED.id()
    };

    private void checkPitstopGeofence(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!(cfg.pitstopLogout || cfg.pitstopSetSpawn) || !cfg.pitstopArmed) return;
        if (phase != Phase.CRUISE && phase != Phase.DESCEND && phase != Phase.BOUNCE
                && phase != Phase.HOP && phase != Phase.PASS && phase != Phase.REROUTE) return;
        if (cfg.pitstopInNether != inNether()) return;
        boolean inside = horizDist(x, z, cfg.pitstopX, cfg.pitstopZ) <= cfg.pitstopRadius;
        if (cfg.pitstopConsumed) {
            if (!inside) cfg.pitstopConsumed = false;
            return;
        }
        if (!inside) return;
        String what = (cfg.pitstopSetSpawn ? "set spawn" : "")
            + (cfg.pitstopSetSpawn && cfg.pitstopLogout ? " + " : "")
            + (cfg.pitstopLogout ? "log out" : "");
        info("Pitstop reached at " + cfg.pitstopX + ", " + cfg.pitstopZ + " — landing to " + what + ".");
        inGameAlertActivePlayer("<aqua>ElytraPilot: pitstop reached — landing to " + what + ".");
        landX = cfg.pitstopX;
        landZ = cfg.pitstopZ;
        landGroundY = cfg.approxGroundY;
        landIsTarget = false;
        haveLandSpot = true;
        landTicks = 0;
        landSpinYaw = CACHE.getPlayerCache().getYaw();
        phase = Phase.PITSTOP_LAND;
        BARITONE.stop();
    }

    private void tickPitstopLand(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!BOT.isFallFlying()) {
            enterStopAct(cfg.pitstopLogout, cfg.pitstopSetSpawn, cfg.pitstopRelogMinutes, cfg.pitstopRelogOnSpawnFail, true);
            return;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-(landX + 0.5 - x), landZ + 0.5 - z));
        double horiz = horizDist(x, z, landX + 0.5, landZ + 0.5);
        int clearance = heightAboveGround(x, y, z);
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        if (horiz > cfg.arriveRadius) {
            float aim = (float) Math.toDegrees(Math.atan2(Math.max(0, clearance), Math.max(horiz, 1.0)));
            float pitch = clampF(aim, cfg.glidePitch, 30f);
            submitInput(false, false, yaw, overCap ? Math.min(pitch, 0f) : pitch);
        } else if (clearance > 16) {
            landSpinYaw += cfg.landSpinStep;
            if (landSpinYaw > 180f) landSpinYaw -= 360f;
            submitInput(false, false, landSpinYaw, cfg.landDivePitch);
        } else {
            if (clearance <= cfg.landCutClearance) BOT.stopFallFlying();
            landSpinYaw += cfg.landSpinStep;
            if (landSpinYaw > 180f) landSpinYaw -= 360f;
            submitInput(false, false, landSpinYaw, speed * 20.0 > cfg.landBrakeSpeed ? -55f : -3f);
        }
        if (++landTicks > LAND_TIMEOUT_TICKS) BOT.stopFallFlying();
    }

    private void onArrivedAtGoal(String why) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.tripActive && (cfg.goalLogout || cfg.goalSetSpawn)) {
            String what = (cfg.goalSetSpawn ? "set spawn" : "")
                + (cfg.goalSetSpawn && cfg.goalLogout ? " + " : "")
                + (cfg.goalLogout ? "log out" : "");
            info("Arrived at the goal — " + what + ".");
            enterStopAct(cfg.goalLogout, cfg.goalSetSpawn, cfg.goalRelogMinutes, cfg.goalRelogOnSpawnFail, false);
        } else {
            complete(why);
        }
    }

    public void runGroundedStop(boolean logout, boolean setSpawn, int relogMinutes, boolean relogOnSpawnFail) {
        CONFIG.client.extra.elytraPilot.enabled = true;
        syncEnabledFromConfig();
        enterStopAct(logout, setSpawn, relogMinutes, relogOnSpawnFail, false);
    }

    private void enterStopAct(boolean logout, boolean setSpawn, int relogMinutes, boolean relogOnSpawnFail, boolean isPitstop) {
        actLogout = logout;
        actSetSpawn = setSpawn;
        actRelogMinutes = relogMinutes;
        actRelogOnSpawnFail = relogOnSpawnFail;
        actIsPitstop = isPitstop;
        actStep = 0;
        spawnStep = 0;
        actTicks = 0;
        actPlaceDelay = 0;
        actSpawnFailed = false;
        placedBedId = -1;
        phase = Phase.STOP_ACT;
        BARITONE.stop();
    }

    private void tickStopAct(double x, double y, double z) {
        if (++actTicks > STOP_ACT_TIMEOUT_TICKS && actStep != 2) {
            if (actStep == 1) { actSpawnFailed = true; warn("Pitstop set-spawn timed out"); }
            actStep = 2;
        }
        switch (actStep) {
            case 0 -> { if (actSetSpawn) { actStep = 1; spawnStep = 0; } else actStep = 2; }
            case 1 -> {
                if (actPlaceDelay > 0) { actPlaceDelay--; return; }
                if (inNether()) tickAnchorSet(); else tickBedSet();
            }
            default -> finishStopAct();
        }
    }

    private void tickAnchorSet() {
        switch (spawnStep) {
            case 0 -> {
                if (countItem(ItemRegistry.RESPAWN_ANCHOR.id()) == 0 || countItem(ItemRegistry.GLOWSTONE.id()) == 0) {
                    failSpawn("no respawn anchor / glowstone"); return;
                }
                int[] cell = findPlacementCell();
                if (cell == null) { failSpawn("no spot to place the respawn anchor"); return; }
                spawnFootX = cell[0]; spawnFootY = cell[1]; spawnFootZ = cell[2];
                if (!ensureHeld(ItemRegistry.RESPAWN_ANCHOR.id())) return;
                if (!BOT.getInteractions().emitAirPlace(spawnFootX, spawnFootY - 1, spawnFootZ, Direction.UP)) return;
                spawnStep = 1; actPlaceDelay = 12;
            }
            case 1 -> {
                if (World.getBlock(spawnFootX, spawnFootY, spawnFootZ).isAir()) { failSpawn("anchor didn't place"); return; }
                if (!ensureHeld(ItemRegistry.GLOWSTONE.id())) return;
                BOT.getInteractions().ghostUseItemOn(spawnFootX, spawnFootY, spawnFootZ, Direction.UP, Hand.MAIN_HAND);
                spawnStep = 2; actPlaceDelay = 8;
            }
            default -> {
                if (!holdInert(ItemRegistry.GLOWSTONE.id())) return;
                BOT.getInteractions().ghostUseItemOn(spawnFootX, spawnFootY, spawnFootZ, Direction.UP, Hand.MAIN_HAND);
                info("Respawn anchor charged + spawn set at " + spawnFootX + ", " + spawnFootY + ", " + spawnFootZ + ".");
                inGameAlertActivePlayer("<green>ElytraPilot: respawn anchor set.");
                actStep = 2;
            }
        }
    }

    private void tickBedSet() {
        switch (spawnStep) {
            case 0 -> {
                int bedId = findBedItemId();
                if (bedId < 0) { failSpawn("no bed in inventory"); return; }
                var pc = CACHE.getPlayerCache();
                Direction f = facingFromYaw(pc.getYaw());
                int fx = MathHelper.floorI(pc.getX()), fy = MathHelper.floorI(pc.getY()), fz = MathHelper.floorI(pc.getZ());
                int footX = fx + f.x(), footZ = fz + f.z();
                int headX = fx + 2 * f.x(), headZ = fz + 2 * f.z();
                if (!isAirCell(footX, fy, footZ) || !isAirCell(headX, fy, headZ) || !isSolid(footX, fy - 1, footZ)) {
                    failSpawn("no clear spot in front to place a bed"); return;
                }
                spawnFootX = footX; spawnFootY = fy; spawnFootZ = footZ; placedBedId = bedId;
                if (!ensureHeld(bedId)) return;
                if (!BOT.getInteractions().emitAirPlace(footX, fy - 1, footZ, Direction.UP)) return;
                spawnStep = 1; actPlaceDelay = 12;
            }
            default -> {
                if (World.getBlock(spawnFootX, spawnFootY, spawnFootZ).isAir()) { failSpawn("bed didn't place"); return; }
                if (!holdInert(placedBedId)) return;
                BOT.getInteractions().ghostUseItemOn(spawnFootX, spawnFootY, spawnFootZ, Direction.UP, Hand.MAIN_HAND);
                info("Bed placed + spawn set at " + spawnFootX + ", " + spawnFootY + ", " + spawnFootZ + ".");
                inGameAlertActivePlayer("<green>ElytraPilot: bed spawn set.");
                actStep = 2;
            }
        }
    }

    private void failSpawn(String why) {
        actSpawnFailed = true;
        warn("Pitstop spawn-set failed: " + why);
        inGameAlertActivePlayer("<yellow>ElytraPilot: spawn-set failed (" + why + ")");
        actStep = 2;
    }

    private void finishStopAct() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (actIsPitstop) cfg.pitstopConsumed = true;
        if (actLogout) {
            boolean skipRelog = actRelogMinutes <= 0 || (actSpawnFailed && !actRelogOnSpawnFail);
            String tag = actIsPitstop ? "pitstop" : "goal";
            Proxy.getInstance().disconnect(PITSTOP_DISCONNECT);
            if (!skipRelog) {
                MODULE.get(AutoReconnect.class).scheduleAutoReconnect(actRelogMinutes * 60);
                complete(tag + " — logged out, back in " + actRelogMinutes + "m", true);
            } else {
                complete(tag + " — logged out, staying out for a manual relogin", true);
            }
        } else if (actIsPitstop) {
            info("Pitstop spawn set — resuming flight to the goal.");
            beginFlight();
        } else {
            complete("goal — spawn set", true);
        }
    }

    private int findBedItemId() {
        for (int id : BED_IDS) if (countItem(id) > 0) return id;
        return -1;
    }

    private int[] findPlacementCell() {
        var pc = CACHE.getPlayerCache();
        int fx = MathHelper.floorI(pc.getX()), fy = MathHelper.floorI(pc.getY()), fz = MathHelper.floorI(pc.getZ());
        for (int[] d : NEIGHBORS) {
            int ax = fx + d[0], az = fz + d[1];
            if (isAirCell(ax, fy, az) && isSolid(ax, fy - 1, az)) return new int[]{ax, fy, az};
        }
        return null;
    }

    private static boolean isAirCell(int x, int y, int z) {
        return World.getBlock(x, y, z).isAir();
    }

    private static boolean isSolid(int x, int y, int z) {
        var b = World.getBlock(x, y, z);
        return !b.isAir() && !World.isFluid(b);
    }

    private static Direction facingFromYaw(float yaw) {
        int i = Math.floorMod(Math.round(yaw / 90f), 4);
        return switch (i) {
            case 0 -> Direction.SOUTH;
            case 1 -> Direction.WEST;
            case 2 -> Direction.NORTH;
            default -> Direction.EAST;
        };
    }

    private int countItem(int id) {
        int n = 0;
        for (ItemStack s : CACHE.getPlayerCache().getPlayerInventory()) if (!isEmpty(s) && s.getId() == id) n += s.getAmount();
        return n;
    }

    private boolean ensureHeld(int itemId) {
        var pc = CACHE.getPlayerCache();
        var inv = pc.getPlayerInventory();
        ItemStack held = inv.get(36 + pc.getHeldItemSlot());
        if (!isEmpty(held) && held.getId() == itemId) return true;
        if (INVENTORY.hasActiveRequest()) return false;
        for (int s = 36; s <= 44; s++) if (!isEmpty(inv.get(s)) && inv.get(s).getId() == itemId) { submitInvAction(new SetHeldItem(s - 36)); return false; }
        for (int s = 9; s <= 35; s++) if (!isEmpty(inv.get(s)) && inv.get(s).getId() == itemId) {
            int button = findEmptyHotbarButton();
            if (button < 0) button = pc.getHeldItemSlot();
            submitInvAction(new MoveToHotbarSlot(s, MoveToHotbarAction.from(button)), new SetHeldItem(button));
            return false;
        }
        return false;
    }

    private boolean holdInert(int avoidId) {
        var pc = CACHE.getPlayerCache();
        var inv = pc.getPlayerInventory();
        ItemStack held = inv.get(36 + pc.getHeldItemSlot());
        if (isEmpty(held) || held.getId() != avoidId) return true;
        if (INVENTORY.hasActiveRequest()) return false;
        for (int s = 36; s <= 44; s++) if (isEmpty(inv.get(s))) { submitInvAction(new SetHeldItem(s - 36)); return false; }
        for (int s = 36; s <= 44; s++) { ItemStack it = inv.get(s); if (!isEmpty(it) && it.getId() != avoidId) { submitInvAction(new SetHeldItem(s - 36)); return false; } }
        return true;
    }

    private void complete(String why) {
        complete(why, true);
    }

    private void complete(String why, boolean success) {
        phase = Phase.DONE;
        lastFlightSuccess = success;
        endDetour();
        BARITONE.stop();
        if (success) Jobs.finished(this, why, "");
        else Jobs.failed(this, why, "");
    }

    private void abort(String why) {
        failure = why;
        phase = Phase.DONE;
        lastFlightSuccess = false;
        endDetour();
        BARITONE.stop();
        Jobs.failed(this, why, "");
    }
}
