package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityStandard;
import com.aquarius.cache.data.inventory.Container;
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
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.World;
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
import com.aquarius.feature.elytra.BouncePitchOptimizer;
import com.aquarius.util.math.MathHelper;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerState;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.cloudburstmc.math.vector.Vector3d;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.Fireworks;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerCommandPacket;

import java.util.Arrays;
import java.util.List;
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

/**
 * ElytraPilot — autopilot elytra flight.
 *
 * <p>The executor ({@link com.aquarius.feature.player.Bot}) already simulates the full elytra physics: glide
 * aerodynamics in {@code travelFallFlying}, firework propulsion in {@code tickEntities} (the vanilla
 * {@code lookVec * 1.5} boost applied while a firework rocket is attached and the bot is fall-flying), and
 * auto-deploy when the jump input is set while airborne. This module is purely the GUIDANCE loop on top of
 * that: it takes off, steers by submitting a per-tick yaw/pitch to {@code INPUTS}, fires fireworks to sustain
 * speed, does crude terrain look-ahead, swaps in a fresh elytra when the worn one wears out, recovers from
 * any loss of flight, and lands near a target.
 *
 * <p>It does NOT touch the pathfinder (Baritone has no flight movement type), so flight is hand-flown toward
 * a coordinate or a fixed heading. Requires an elytra worn in the chestplate slot and firework rockets in the
 * hotbar; for long hauls, keep spare (high-durability) elytras in the hotbar/inventory. All settings live
 * under {@code CONFIG.client.extra.elytraPilot}.
 */
public class ElytraPilot extends Module {

    private enum Phase { IDLE, TAKEOFF, CRUISE, BOUNCE, HOVER, HOP, PASS, REROUTE, DETOUR, SWAP, RESUPPLY, DESCEND, LAND, LANDWALK, WALKOUT, EMERGENCY, PITSTOP_LAND, STOP_ACT, DONE }

    /** Nether-hardening band-probe verdict: clear road / open gap to power-fly across / full-height wall to reroute. */
    private enum Band { CLEAR, GAP, WALL }

    /**
     * Why the graceful emergency landing was entered. These want OPPOSITE handling and used to share one config flag
     * named after only the first of them: {@link #NO_ELYTRA} genuinely can't fly on, so parking + logging out
     * preserves the kit; {@link #BLOCKED} is a healthy bot that simply ran out of ways past an obstruction, where
     * logging out strands it far from anywhere for no reason.
     */
    private enum EmergencyReason {
        NO_ELYTRA("out of usable elytra"),
        BLOCKED("blocked — out of ways past the obstruction");

        private final String label;

        EmergencyReason(String label) {
            this.label = label;
        }
    }

    private static final int CHESTPLATE_SLOT = 6;          // container 0: 5=helm,6=chest,7=legs,8=boots
    private static final int TAKEOFF_TIMEOUT_TICKS = 200;  // ~10s to get airborne + deployed
    private static final int LAND_TIMEOUT_TICKS = 300;  // brake zoom-climb + ~3 b/s flutter descent needs longer than the old dive
    private static final int SWAP_EQUIP_TIMEOUT_TICKS = 100;
    private static final int SWAP_REDEPLOY_TIMEOUT_TICKS = 100;
    private static final int PROBE_INTERVAL = 10;           // recompute terrain scans every N ticks
    private static final double DETOUR_ASSUMED_BPS = 20.0;  // pessimistic detour cruise speed, for the distance-scaled budget
    private static final int OPEN_TARGET_TOLERANCE = 8;     // land at the target if its open surface is within this of approxGroundY
    private static final int LANDWALK_TIMEOUT_TICKS = 1200; // ~60s for Baritone to reach the target on the ground
    private static final int HOP_MIN_TICKS = 6;             // commit to a hop for at least this long so we clear the block
    private static final int HC_PLAN_INTERVAL = 20;         // highway-cruise look-ahead: re-plan the coarse route every N ticks
    private static final int HC_PLAN_NODES = 3000;          // highway-cruise look-ahead: A* node-expansion budget
    private static final int HC_PLAN_RADIUS_CELLS = 24;     // highway-cruise look-ahead: search-box half-extent (cells of 4 blocks)
    private static final int EPISODE_DECAY_TICKS = 300;     // ~15s of healthy flight resets the lost-flight episode count
    private static final int PIN_WARN_TICKS = 100;           // ~5s of no cruise progress -> warn (likely pinned on terrain)
    private static final int PIN_ABORT_TICKS = 300;          // 2x this (~30s) frozen against terrain -> abort cleanly
    private static final int NATIVE_LOS_RANGE = 96;          // how far along the route to raytrace for the farthest VISIBLE aim point
    private static final int NATIVE_SCAN_WINDOW = 80;        // route points scanned forward per tick for the nearest-point tracker
    private static final int NATIVE_REPLAN_TICKS = 40;       // continuous replanning: a route older than this (~2s) is stale
    private static final int WALKOUT_LEG_BLOCKS = 48;        // Baritone walk distance per walk-out leg, toward the target
    private static final int WALKOUT_OPEN_SKY = 16;          // blocks of clear air overhead = enough room to fly again
    private static final int WALKOUT_TIMEOUT_TICKS = 1200;   // ~60s per walk-out leg
    private static final int MAX_WALKOUT_ATTEMPTS = 4;
    private static final float HIGHWAY_FRONTIER_FACTOR = 0.7f; // highways sit in previously-loaded, oft-reloaded chunks -> loading ~30% less of a problem; gentler governor than open nether
    private static final int STOP_ACT_TIMEOUT_TICKS = 200;  // ~10s cap on the grounded set-spawn routine before giving up
    private static final int[][] NEIGHBORS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private Phase phase = Phase.IDLE;
    private int flightTicks;
    private int takeoffTicks;
    private int landTicks;
    private int swapTicks;
    private int ticksSinceFire;
    private boolean jumpToggle;
    private boolean gliding;
    private int cruiseCeilingY;        // distance-scaled overworld/End cruise band, sized once per flight (0 = unset)
    private int cruiseFloorY;
    private boolean swapRedeploying;
    private int redeployCooldown;
    private int bounceStallTicks;
    private final java.util.ArrayDeque<Long> bounceSetbacks = new java.util.ArrayDeque<>();   // setback times while bouncing
    private double passMinT = Double.NaN;   // obstacle pass: walk at least to this distance along the road
    private double laneOffset;      // highway lane being flown: blocks right of the centerline (0 = centre)
    private double laneLook;        // pure-pursuit lookahead while changing lane (0 = the normal highwayLookahead)
    private int laneCheckTick;
    private boolean bounceKillAuraWeEnabledIt;   // so we only turn KillAura back off if WE were the ones who armed it
    private boolean passRecovery;               // PASS was entered to recover a fall off the road (vs route past an obstacle)
    private int recoverEpisodes;                // consecutive fall-recoveries; decays after sustained healthy flight
    private boolean resupplyStarted;            // RESUPPLY: have we handed off to Regear yet (settle first)
    private int resupplyTicks;                  // RESUPPLY: settle / overall guard counter
    private boolean savedRgEquipElytra, savedRgEquipArmor, savedRgOffhandTotem, savedRgSelfKillRelocate; // restored after
    private boolean resupplyUsedProfile;        // resupply drove Regear from a kit profile (pushProfile) vs the legacy overrides
    private int mendState;                      // 0 = idle; 1 = throwing/waiting - tickMend() owns the tick while set
    private int mendTicks;                      // ticks spent in the current mend attempt (mendTimeoutTicks safety cap)
    private int mendStartDurability;             // worn elytra durability when the mend attempt began, for the log line
    private int mendBottlesThrown;
    private boolean mendThrowArmed;              // right-click currently held down, waiting for the bottle count to drop
    private int mendThrowTries;                  // ticks spent waiting for the current throw to register
    private int mendSpacing;                     // ticks left before the next throw (mendThrowSpacingTicks pacing)
    private int mendSubStep;                     // 0 = borrow offhand (once), 1 = throw loop, 2 = restore offhand + finish
    private boolean mendOffhandBorrowed;         // true once a spare's been swapped into the offhand - must be swapped back
    private int mendOffhandSlot = -1;            // the main-inv slot the spare came from (same slot swaps it back)
    private boolean mendAutoTotemWasEnabled;     // AutoTotem's enabled state before we borrowed the offhand, for restore
    private boolean mendRestoreSubmitted;        // the swap-back action has been submitted - now just settling
    private int mendRestoreTicks;                // ticks left to settle after the swap-back before trusting it landed
    private double bouncePrevY = Double.NaN;   // last-tick Y, for the bounce telemetry readout
    private double bouncePrevX = Double.NaN;   // last-tick X, for the bounce telemetry's horizontal-delta readout
    private int bounceRamp;                     // e-bounce Sprint-start: ticks since the ground RUN ended, drives the injected-speed ramp goal; reset on any disturbance
    private boolean bounceReadyToJump;          // e-bounce: true once we've emitted an onGround=true landing frame, so the next tick's jump is server-legal
    private boolean bounceHolding;              // e-bounce: false = KICKSTART (real fireworks build speed legitimately), true = HOLD (no fireworks; maintenance-inject only the tiny per-tick drag top-up). HOLD is entered ONLY after reaching target via fireworks, so the cold-start velocity injection that 2b2t/Grim rejects is never used. See EBOUNCE_LOG.md.
    private boolean bounceRampStarted;         // e-bounce Sprint-start: true once we've finished the ground RUN and begun deploying+ramping the injected speed from the moving state (so we don't drop back to running mid-ramp)
    private double synthPerTick;                // e-bounce Synth: current synthesized horizontal speed (b/tick), ramped 0 -> target so the packet stream has no cold-start jump
    private int bounceRestoreTicksLeft;         // e-bounce HOLD bleed-and-restore: ticks of restore injection remaining this cycle (re-armed to bounceRestoreTicks on each ground touch)
    private boolean bounceJumpToggle;           // jump-toggle e-bounce: this tick's jump input while airborne without fall-flying
    private boolean bounceClimbing;             // airborne-glide e-bounce: vertical porpoise phase (true = climbing toward the band ceiling, false = sinking)

    // --- nether grief-hardening (per-capability flags under cfg.netherHardening; gap/wall handling default ON) ---
    private Band lastBand = Band.CLEAR;         // cached band-probe verdict (recomputed every PROBE_INTERVAL)
    private GriefMap griefMap;                   // this bot's LOCAL hazard record; accumulates across flights, never reset
    private List<int[]> ringPath;                // active ring-road reroute waypoints (nether XZ), or null
    private int ringIdx;                         // index of the next reroute waypoint
    private int ringTicks;                       // ticks in the current reroute (timeout watchdog)
    private Float cruiseAimOverride;             // when set, highwayCruiseYaw aims here (used to steer the reroute) — set/cleared around each cruise call
    private boolean passPathing;
    private int passTicks;
    private int passAttempts;
    private int passTX, passTZ;
    // --- local descend-detour (works far from any ring road, unlike the ring reroute) ---
    private boolean detourActive;      // config below is clobbered and MUST be restored before leaving DETOUR
    private int detourStage;           // 0 = below-road transit to the rejoin point, 1 = climbing back into the band
    private int detourTX, detourTZ;    // rejoin point on the road centerline, past the blockage
    private int detourTicks;
    private int detourBudget;          // distance-scaled tick budget for this attempt (NOT a fixed timeout)
    private int detourAttempts;
    private boolean detourSavedHighway, detourSavedHasTarget;
    private int detourSavedTargetX, detourSavedTargetZ;
    private boolean emergencyAlerted;
    private boolean emergencyLogout;   // log out on landing (which config flag decides this depends on emergencyReason)
    private EmergencyReason emergencyReason = EmergencyReason.NO_ELYTRA;
    private boolean noSpareWarned;
    private double lastX, lastZ;
    private boolean haveLast;
    // terrain-aware approach / re-route / landing-spot search
    private int landX, landZ, landGroundY;
    private boolean landIsTarget;
    private boolean haveLandSpot;
    private float rerouteYaw;
    private boolean haveReroute;
    private boolean baritoneStarted;
    private int landWalkTicks;
    private int hopTicks;
    private List<int[]> netherPath;   // current native full-route waypoints (block centers) in open nether
    private int pathIdx;
    private boolean netherPathIsNative;                              // netherPath came from the native router
    private List<int[]> hcPath;       // highway-cruise coarse look-ahead route (ElytraPathfinder), separate from netherPath
    private int hcPathIdx;
    private int hcPlanCooldown;        // ticks until the highway-cruise look-ahead route is re-planned
    private java.util.concurrent.CompletableFuture<NetherRouter.Route> nativeFuture;
    private boolean nativeRouteFinished;
    private int nativeReqCooldown;
    private int routeAgeTicks;         // ticks since the active route was computed (staleness -> replan)
    private int routeLogSquelch;       // continuous replans: only log every Nth route
    private boolean nativeFailLogged;
    private boolean nativeUnsupportedLogged;
    private boolean lastFlightSuccess; // DONE via arrival/landing (true) vs abort/emergency (false)
    private int lostFlightTicks;       // continuous ticks of unexpected non-flight (watchdog)
    private int lostEpisodes;
    private int healthyTicks;          // continuous fall-flying ticks; sustained flight forgives past episodes
    private boolean lostLogged;
    private float landSpinYaw;         // helicopter-landing yaw spin
    private int pinTicks;              // consecutive cruise ticks at near-zero speed (wall-pin watchdog)
    private int walkoutTicks;          // ticks in the current walk-out leg
    private int walkoutAttempts;
    private double loopX, loopZ;       // centre of a repeated takeoff-fail loop (chimney trap)
    private int loopCount;
    private boolean walkoutFar;        // suppress retakeoff until well away from the loop centre
    private int totemPops;             // totem pops during this flight (lethal-hit counter)
    private float lastHealth;          // -1 until first read; health drops drive the hazard responses
    private boolean hpDropped;         // health fell since the previous tick
    private int dmgWindowTicks;        // rolling window for counting in-flight damage events
    private int dmgCount;
    private int hazardClimbTicks;      // >0: climb + jink (repeated hits in flight — get out of the line of fire)
    private int hazardCooldown;        // re-arm delay: continuous damage (burning) must not hold the jink forever
    // --- simulation flight solver (the Baritone ElytraBehavior model) ---
    private final ExecutorService solverExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ElytraSolver");
        t.setDaemon(true);
        return t;
    });
    private Future<?> solverTask;                  // in-flight async solve (result lands in pendingSolution)
    private volatile FlightSolution pendingSolution;
    private volatile int setbackHoldTicks;         // no rockets while >0 (server just reset our position)
    private int boostGuaranteeTicks;               // ticks the live rocket is GUARANTEED to keep boosting
    private int boostMaxTicks;                     // ticks it might keep boosting (lifetime has random spread)
    private int hoverCorrections;                  // HOVER: position corrections this flight (rejection-storm detector)

    // --- pitstop / goal stop action (set spawn + log out, at an intermediate pitstop or the ultimate goal) ---
    private boolean actLogout;                     // STOP_ACT: log out when the action finishes
    private boolean actSetSpawn;                   // STOP_ACT: place + set a bed/anchor spawn point first
    private int actRelogMinutes;                   // STOP_ACT: minutes to stay logged out (<= 0 = stay out)
    private boolean actRelogOnSpawnFail;           // STOP_ACT: relogin even when the spawn-set failed
    private boolean actIsPitstop;                  // STOP_ACT: true = intermediate pitstop (keep trip active to resume), false = goal
    private int actStep;                           // STOP_ACT: 0=init, 1=set-spawn, 2=finish
    private int spawnStep;                         // STOP_ACT set-spawn sub-step
    private int actTicks;                          // STOP_ACT: overall timeout guard
    private int actPlaceDelay;                     // STOP_ACT: ticks to let a placement/selection settle
    private boolean actSpawnFailed;                // STOP_ACT: the spawn-set could not be completed
    private int spawnFootX, spawnFootY, spawnFootZ;// placed bed-foot / anchor cell (set-spawn click + verify)
    private int placedBedId = -1;                  // the bed item id placed (so the set-spawn click avoids re-placing it)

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
                // Server reset our position (teleport/rubberband): never thrust against the correction —
                // hold all rockets briefly (Baritone's elytraFireworkSetbackUseDelay), and drop any queued
                // solution (it was computed from a position we are no longer at).
                if (phase != Phase.IDLE && phase != Phase.DONE) {
                    setbackHoldTicks = CONFIG.client.extra.elytraPilot.setbackHoldTicks;
                    pendingSolution = null;
                    if (phase == Phase.BOUNCE) bounceSetbacks.addLast(System.currentTimeMillis());
                }
                // HOVER has no momentum to fight (each tick asserts a fresh position anyway), but a real
                // anti-cheat rejection of the technique would show up as a flood of these — count them.
                if (phase == Phase.HOVER) hoverCorrections++;
            }),
            of(ChunkDataEvent.class, e -> {     // feed observed chunks to the native router while flying the nether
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
        reset();
    }

    // --- public hooks for the trip planner to drive individual flight legs ---

    /** Current flight phase name (for the diagnostic viewer feed); {@code IDLE} when not flying. */
    public String viewerPhase() {
        return phase == null ? "IDLE" : phase.name();
    }

    /** Active ring-road reroute waypoints (nether XZ), or empty when not rerouting — for the viewer overlay. */
    public List<int[]> viewerReroute() {
        return ringPath != null ? ringPath : List.of();
    }

    /** Last band-probe verdict (CLEAR / GAP / WALL) — for the viewer. */
    public String viewerBand() {
        return lastBand == null ? "CLEAR" : lastBand.name();
    }

    /** Current coordinate target {x, z}, or {@code null} on a free-heading flight — for the viewer. */
    public int[] viewerTarget() {
        var cfg = CONFIG.client.extra.elytraPilot;
        return cfg.hasTarget ? new int[] {cfg.targetX, cfg.targetZ} : null;
    }

    /** Locally-recorded grief hazards (may be empty) — for the viewer overlay. */
    public List<GriefMap.Hazard> viewerGrief() {
        return griefMap != null ? griefMap.all() : List.of();
    }

    /**
     * True while the pilot is bypassing a blockage on its own (local detour or ring reroute). The trip planner must
     * leave the leg alone during this: the bypass deliberately leaves the road — below it, or around it via the web —
     * which would otherwise read as "drifted off the road" and get yanked into a re-acquire, and it can outlast a
     * leg's guard timer without the leg being stalled.
     */
    public boolean isBypassingBlockage() {
        return phase == Phase.DETOUR || phase == Phase.REROUTE;
    }

    /** True once the current flight leg has finished (landed/aborted). */
    public boolean isFlightDone() {
        return phase == Phase.DONE || phase == Phase.IDLE;
    }

    /** True if the finished leg actually arrived/landed; false for aborts, deaths, and emergency landings. */
    public boolean wasFlightSuccessful() {
        return lastFlightSuccess;
    }

    /** (Re)start a flight leg with whatever target/mode is currently configured — re-arms even if already enabled. */
    public void beginFlight() {
        CONFIG.client.extra.elytraPilot.enabled = true;
        syncEnabledFromConfig();   // register the tick handler (runs onEnable if it was disabled)
        reset();                   // re-arm cleanly even if a previous leg left us in DONE
        phase = CONFIG.client.extra.elytraPilot.ebounce ? Phase.BOUNCE : Phase.TAKEOFF;
    }

    /** Stop the current flight leg (disable the module). */
    public void endFlight() {
        CONFIG.client.extra.elytraPilot.enabled = false;
        syncEnabledFromConfig();
    }

    private void reset() {
        phase = Phase.IDLE;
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
        endDetour();                     // restore any clobbered cruise target BEFORE clearing the detour state
        detourStage = 0;
        detourTicks = 0;
        detourBudget = 0;
        detourAttempts = 0;
        cruiseAimOverride = null;        // griefMap is intentionally NOT reset — accumulated knowledge persists across flights
        resupplyStarted = false;
        resupplyTicks = 0;
        // A mend cycle interrupted mid-borrow (e.g. a reconnect re-running onEnable) must not leave AutoTotem
        // disabled forever - restore it here rather than only in finishMend().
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
        nativeFuture = null;          // abandoned futures complete harmlessly on the router thread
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
        // pitstop/goal stop-action transients (NOT cfg.pitstopConsumed — that persists across the relogin)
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

    /**
     * World-enter (login/reconnect): reset, then resume a STANDALONE flight that logged out at a pitstop. A trip
     * resumes via {@link ElytraTrip}'s own {@code tripStartOnConnect}; a goal logout (consumed flag never set)
     * stays parked. Gated on the module still being enabled with a target and a consumed pitstop.
     */
    private void onStarting() {
        reset();
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.enabled && !cfg.tripActive && cfg.hasTarget && cfg.pitstopConsumed) {
            info("Reconnected after a pitstop — resuming flight to " + cfg.targetX + ", " + cfg.targetZ + ".");
            phase = cfg.ebounce ? Phase.BOUNCE : Phase.TAKEOFF;
        }
    }

    /**
     * Gate every rocket decision: the spacing cap (a rocket thrusts ~20 ticks, re-firing sooner is pure
     * waste) AND the post-setback hold (the server just reset our position — boosting against the
     * correction is an unwinnable fight; wait it out, then resume).
     */
    private boolean fireSpaced(boolean want) {
        return want
            && ticksSinceFire >= CONFIG.client.extra.elytraPilot.boostMinSpacingTicks
            && setbackHoldTicks <= 0;
    }

    /**
     * Record that a rocket was just fired so future decisions (and the solver's physics sims) know how long
     * the boost lasts: vanilla lifetime is {@code 10*(flight+1)} ticks guaranteed, plus up to 11 random more.
     */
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
            if (!World.isChunkLoadedChunkPos(cx, cz)) return; // wait for the world to load

            var cfg = CONFIG.client.extra.elytraPilot;
            if (++flightTicks > cfg.maxFlightTicks) { abort("flight time limit reached"); return; }

            double x = pc.getX(), y = pc.getY(), z = pc.getZ();
            double speed = haveLast ? Math.hypot(x - lastX, z - lastZ) : 0.0;

            // Health bookkeeping: drops drive the grounded-damage flee and the in-flight hazard climb.
            float hp = pc.getThePlayer().getHealth();
            hpDropped = lastHealth >= 0f && hp < lastHealth - 0.01f;
            lastHealth = hp;
            if (hpDropped && BOT.isFallFlying() && (phase == Phase.CRUISE || phase == Phase.DESCEND)) {
                if (dmgWindowTicks <= 0) dmgCount = 0;
                dmgWindowTicks = 300;                     // 15s rolling window
                // One evasive burst, then a long cooldown: continuous damage (burning, lava splash) travels WITH
                // the bot — endlessly re-arming the jink just flew it in arcs through terrain. After the burst,
                // straight-and-fast is the best response to damage evasion can't shake.
                if (++dmgCount >= 3 && hazardClimbTicks <= 0 && hazardCooldown <= 0) {
                    hazardClimbTicks = 80;
                    hazardCooldown = 500;                 // ~25s before another evasive burst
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
                // Sustained healthy flight forgives past flight-loss episodes AND walk-out attempts: the caps
                // should catch being stuck NOW, not tax every rough patch crossed over a long route (a successful
                // walkout early in a leg used to leave no budget for trouble an hour of terrain later).
                if ((lostEpisodes > 0 || walkoutAttempts > 0 || recoverEpisodes > 0) && ++healthyTicks >= EPISODE_DECAY_TICKS) {
                    lostEpisodes = 0;
                    walkoutAttempts = 0;
                    recoverEpisodes = 0;
                    healthyTicks = 0;
                }
            } else {
                healthyTicks = 0;
            }

            // Pitstop geofence: while airborne in a flying phase, divert to land at the armed pitstop coordinate.
            checkPitstopGeofence(x, y, z);

            // Self-heal: if we should be gliding but aren't (elytra broke, desync, knockback), recover.
            // DETOUR is a powered cruise like CRUISE, so it needs the same self-heal — losing flight fifty blocks below
            // the road (broken elytra, desync, knockback) otherwise just falls into the terrain the detour is threading.
            if ((phase == Phase.CRUISE || phase == Phase.DESCEND || phase == Phase.DETOUR) && !BOT.isFallFlying()) {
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
                    case DESCEND      -> tickDescend(x, y, z, speed);
                    case LAND         -> tickLand(x, y, z, speed);
                    case LANDWALK     -> tickLandWalk(x, y, z);
                    case WALKOUT      -> tickWalkout(x, y, z);
                    case EMERGENCY    -> tickEmergency(x, y, z);
                    case PITSTOP_LAND -> tickPitstopLand(x, y, z, speed);
                    case STOP_ACT     -> tickStopAct(x, y, z);
                    default           -> { }
                }
            }
            // Safety: the synthesized e-bounce stream must only run in BOUNCE. Any other phase (swap/land/abort/
            // lost-flight) hands movement back to the physics engine.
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

    // --- phases ---

    /**
     * Where to return after an interruption (takeoff, elytra swap, resupply). Normally the bounce or the cruise, but a
     * DETOUR must resume ITS flight: mid-detour the bot is fifty blocks below the road with the cruise target pointed
     * at the rejoin point, so dropping it back into BOUNCE would have it trying to bounce on open nether air.
     */
    private Phase resumePhase() {
        if (detourActive) return Phase.DETOUR;
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.ebounce) return Phase.BOUNCE;
        if (cfg.hoverFlight) return Phase.HOVER;
        return Phase.CRUISE;
    }

    private void tickTakeoff() {
        if (BOT.isFallFlying()) {
            phase = resumePhase();
            ticksSinceFire = Integer.MAX_VALUE / 2; // fire immediately on the first cruise tick
            pinTicks = 0;
            info("Airborne — entering " + phase.name().toLowerCase());
            return;
        }
        var cfg = CONFIG.client.extra.elytraPilot;
        // No elytra worn — no amount of jumping/rocketing can take off; give up (don't loop until maxFlight).
        if (!isElytra(chestplate()) && ++takeoffTicks > TAKEOFF_TIMEOUT_TICKS) {
            abort("could not take off (no worn elytra)");
            return;
        }
        var pc = CACHE.getPlayerCache();
        boolean onGround = BOT.isOnGround();
        boolean inLava = BOT.isTouchingLava();
        // Submerged in lava (head under the surface): swim straight UP first — don't deploy/fire while submerged
        // (deploying sinks the bot, a rocket just detonates). Once the head clears, deploy + boost.
        if (inLava && headInLava(pc.getX(), pc.getY(), pc.getZ())) {
            submitMove(false, true, false, false, desiredYaw(pc.getX(), pc.getZ()), cfg.relaunchPitchUp);
            takeoffTicks++;
            return;
        }
        // Deploy + rocket, persistently, until we are flying — the same launch the lost-flight recovery uses.
        // Deploy OPTIMISTICALLY: flip fall-flying TRUE locally this very tick (not just send the packet) so the
        // rocket below fires INSIDE the brief airborne arc, instead of waiting on the server metadata round-trip.
        // Under 2b2t latency that round-trip lands after the bot is already back on the ground, so the old
        // sendStartFallFlying() (no local flip) made flat-ground takeoff miss the window and just re-hop.
        if (!onGround && !BOT.isFallFlying() && redeployCooldown <= 0) {
            BOT.deployElytra();
            redeployCooldown = cfg.bounceRedeployTicks;
        }
        boolean fire = BOT.isFallFlying() && heldIsFirework() && ticksSinceFire >= cfg.bounceRedeployTicks && setbackHoldTicks <= 0;
        if (!heldIsFirework()) ensureFireworkHeld();
        if (fire) noteRocketFired();
        jumpToggle = !jumpToggle;
        boolean jump = onGround || jumpToggle;   // hop off the ground until airborne
        // Open sky above -> punch UP, no forward (lava ocean / open ground); ceiling -> slide forward out.
        boolean clearAbove = clearAboveCount(pc.getX(), pc.getY(), pc.getZ()) >= cfg.relaunchClearUp;
        boolean forward = !clearAbove;
        float pitch = BOT.isFallFlying() ? (clearAbove ? cfg.relaunchPitchUp : cfg.relaunchPitch) : 0f;
        submitMove(forward, jump, forward, fire, desiredYaw(pc.getX(), pc.getZ()), pitch);
        takeoffTicks++;
    }

    private void tickCruise(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        float yaw = steerYaw(x, y, z);

        // Elytra wear management: swap to the best spare at low durability, or emergency-land the last elytra.
        if (manageElytraWear(x, y, z, yaw)) return;

        // Open nether (off-highway): follow the native route through the terrain. The route threads the holes,
        // so the bot does NOT cruise at an altitude, climb over obstacles, or fly up looking for open air —
        // there is none. The only watchdog is a genuine wall-pin: frozen against terrain while still fall-flying.
        if (inNether() && !cfg.highway) {
            if (speed * 20.0 < 2.0) {
                pinTicks++;
                // Pin = the route assumed a way through that the real terrain blocks. Replan immediately (fresh
                // chunks bend the route through a different opening); do NOT walk out or climb to escape.
                if (pinTicks == 1) { nativeReqCooldown = 0; routeAgeTicks = NATIVE_REPLAN_TICKS; }
                if (pinTicks == PIN_WARN_TICKS)
                    warn("No cruise progress at {}, {}, {} — replanning the route through a different gap", (int) x, (int) y, (int) z);
                if (pinTicks > PIN_ABORT_TICKS * 2) {   // ~30s genuinely stuck — stop cleanly, never thrash
                    abort("pinned against terrain at " + (int) x + ", " + (int) y + ", " + (int) z);
                    return;
                }
            } else {
                pinTicks = 0;
            }
            tickNetherCruise(x, y, z, speed);
            return;
        }

        // Overworld / End long-haul profile: ONE firework-climb (nose up) to the optimal cruise height for the leg,
        // then a single continuous best-glide to the target — no sawtooth. The ceiling is distance-scaled (climb
        // only as high as the leg needs, capped) when flying to a target; otherwise the fixed glideCeilingY band.
        // NETHER never reaches here (handled above).
        int ceilingY = cfg.glideCeilingY;
        if (cfg.cruiseScaleCeiling && cfg.hasTarget) {
            if (cruiseCeilingY == 0) computeCruiseBand(x, z); // size once per flight from the leg distance
            ceilingY = cruiseCeilingY;
        }
        double bps = speed * 20.0;
        // Climb until we reach the coast band just under the ceiling, then glide and STAY gliding. The only thing
        // that flips back to climbing is the undershoot backstop: mid-glide, the target is no longer reachable at
        // the assumed glide ratio (a leg longer than the cap allows, or a worse-than-assumed glide) — top up the
        // altitude. Normal flights never hit this; it just stops a misjudged leg from gliding into the ground.
        if (!gliding) {
            if (y >= ceilingY - cfg.climbStopMargin) gliding = true;           // reached the coast band -> commit to glide
        } else if (cfg.hasTarget && y < ceilingY - cfg.climbStopMargin
                   && horizDist(x, z, cfg.targetX, cfg.targetZ) > (y - cfg.approxGroundY) * cfg.cruiseGlideRatio) {
            gliding = false;                                                   // would fall short -> climb to top up
        }
        boolean overCap = bps >= cfg.cruiseSpeedHardMax; // hard speed cap — never thrust (or overspeed-glide) past it
        float pitch;
        boolean wantFire;
        if (gliding) {
            pitch = glidePitchForSpeed(bps);   // best-glide angle, trimmed to hold the soft speed band; no fireworks
            wantFire = false;
        } else {
            // Firework climb — but coast (no boost) the last stretch into the ceiling instead of powering past it
            // and wasting rockets; ease the nose toward glide as we approach. Conserves fireworks on long hauls.
            boolean nearCeiling = y >= ceilingY - cfg.climbStopMargin;
            pitch = nearCeiling ? cfg.glidePitch : -cfg.climbPitch; // nose-up ascent = max height per firework
            // Patient zoom-climb cadence: one rocket, then coast up on momentum until the interval elapses. (The old
            // `speed < minBoostSpeed` top-up fired almost every tick on the decelerating climb and burned the kit.)
            wantFire = !overCap && !nearCeiling && ticksSinceFire >= cfg.cruiseClimbFireIntervalTicks;
        }
        if (terrainBlockedAhead(x, y, z, yaw, cfg.lookAheadBlocks)) { // pull up + boost over obstacles
            pitch = -cfg.climbPitch;
            wantFire = !overCap;
        }
        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitInput(false, fire, yaw, pitch);

        // Begin the final descent early enough to glide down to the target (lead scales with altitude). Use the
        // measured cruiseGlideRatio when scaling the ceiling so a high climb still starts the glide-in on time.
        if (cfg.hasTarget) {
            double gr = cfg.cruiseScaleCeiling ? cfg.cruiseGlideRatio : cfg.glideRatio;
            double lead = Math.max(cfg.descendRadius, (y - cfg.approxGroundY) * gr);
            if (horizDist(x, z, cfg.targetX, cfg.targetZ) <= lead) {
                phase = Phase.DESCEND;
                info("Approaching target — descending");
            }
        }
    }

    /** Size the single distance-scaled overworld/End climb-to-ceiling once per flight from the leg distance. */
    private void computeCruiseBand(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double dist = horizDist(x, z, cfg.targetX, cfg.targetZ);
        int climb = (int) (dist / Math.max(1.0, cfg.cruiseGlideRatio));
        cruiseCeilingY = Math.min(cfg.approxGroundY + Math.max(200, climb), cfg.cruiseCeilingMaxY);
        cruiseFloorY = cfg.approxGroundY;   // no sawtooth floor in the single-glide profile
        info("Cruise sized for {}b leg: climb once to y{} then glide (ratio {})",
            (long) dist, cruiseCeilingY, cfg.cruiseGlideRatio);
    }

    /**
     * HOVER: 6b6t-native packet flight. Real takeoff already happened (this phase is only entered from TAKEOFF,
     * same as CRUISE); from here it's just target-position bookkeeping — {@link com.aquarius.feature.player.Bot}
     * owns the actual glide-flag redeploy and position synth (see {@code Bot.tickHoverFlight}). Holds whatever
     * altitude the real takeoff left it at (no vertical control yet — see class notes) and steps horizontally
     * toward the configured target at {@code hoverHorizontalSpeed} blocks/tick, including a dead stop once there
     * (a true hover). Does not auto-land on arrival yet: {@code fly toggle off} / {@code fly restart} control it.
     */
    private void tickHover(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (hoverCorrections > cfg.hoverMaxCorrections) {
            BOT.stopHoverFlight();
            abort("too many position corrections while hovering (likely rejected by the anti-cheat)");
            return;
        }
        if (setbackHoldTicks > 0) return; // let a correction settle before computing a fresh step from it
        double destX = cfg.hasTarget ? cfg.targetX + 0.5 : x;
        double destZ = cfg.hasTarget ? cfg.targetZ + 0.5 : z;
        BOT.startHoverFlight(stepToward(x, destX, cfg.hoverHorizontalSpeed), y, stepToward(z, destZ, cfg.hoverHorizontalSpeed));
    }

    private static double stepToward(double from, double to, double maxStep) {
        double delta = to - from;
        return Math.abs(delta) <= maxStep ? to : from + Math.copySign(maxStep, delta);
    }

    /**
     * Glide pitch for the overworld/End cruise, trimmed to hold the managed speed band: nose down to regain speed
     * below the soft floor, raise the nose to bleed above the soft ceiling, brake hard above the hard cap, else the
     * best-glide pitch. (Minecraft pitch: positive = nose down.)
     */
    private float glidePitchForSpeed(double bps) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (bps >= cfg.cruiseSpeedHardMax) return -cfg.cruiseBrakePitch;                    // over hard cap -> brake
        if (bps > cfg.cruiseSpeedSoftMax)  return cfg.glidePitch - cfg.cruiseGlideTrimDeg;  // too fast -> bleed
        if (bps < cfg.cruiseSpeedSoftMin)  return cfg.glidePitch + cfg.cruiseGlideTrimDeg;  // too slow -> gain
        return cfg.glidePitch;                                                              // in band -> best glide
    }

    /**
     * Open-nether flight. The babbaj/nether-pathfinder route IS the flight plan — full-leg waypoints threaded
     * THROUGH the terrain (including unloaded chunks generated from the seed in C++); the bot simply follows
     * them. There is no cruise altitude and no climbing over obstacles — the route already goes through the
     * openings. While a route is still computing (~0.3-3s), or on the rare system without native support, it
     * falls back to {@link #tickNetherBridge} — a brief level hold heading at the target, never a climb.
     */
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
        tickNetherBridge(x, y, z, speed);                       // `native off`, no target, or unsupported
    }

    /**
     * Fly the native route THROUGH the terrain. The route leads and the bot follows it — via the physics solver
     * when it has a collision-free solution, else by geometric pure-pursuit of the route. It follows the route's
     * own altitude (up and down through the openings) and NEVER climbs toward open air or flies over obstacles;
     * when the way is blocked it replans through a different gap. Only the bedrock-roof cap and a sideways
     * ghast-fire jink override the route.
     */
    private void tickNetherNative(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        int roofCap = Math.min(cfg.netherCeilingY, 125);

        maintainNativeRoute(x, y, z, cfg);
        if (!netherPathIsNative || netherPath == null || netherPath.size() < 2) {
            tickNetherBridge(x, y, z, speed);                   // brief level hold while the route computes (~0.3-3s)
            return;
        }

        // PURE PURSUIT (the Baritone way). Track progress by the horizontally-nearest route point in a forward
        // window — NO vertical gate. The old per-waypoint advance required |y - wp.y| < 6, but the route's y is
        // advisory (it hugs y~45 over lava seas while the descent guard holds the bot higher), so the index froze
        // and the bot orbited a waypoint it could never "touch" (live capture: endless 2-block circle at y60).
        int scanEnd = Math.min(pathIdx + NATIVE_SCAN_WINDOW, netherPath.size());
        double nearestD = Double.MAX_VALUE;
        for (int i = pathIdx; i < scanEnd; i++) {
            int[] p = netherPath.get(i);
            double d = horizDist(x, z, p[0], p[2]);
            if (d < nearestD) { nearestD = d; pathIdx = i; }
        }

        // SIMULATION SOLVER (the Baritone ElytraBehavior model): if the async solver produced a solution for
        // this tick — an aim point + pitch whose simulated future was verified collision-free against the
        // native terrain cache — fly it and skip the heuristics entirely. The heuristics below remain the
        // bridge while the solver is busy, boxed in (no collision-free future), or turned off.
        FlightSolution sol = cfg.solver ? takeSolution(x, y, z) : null;
        if (sol != null) {
            flySolution(x, y, z, sol, overCap, roofCap);
            maybeBeginDescent(x, y, z, cfg);
            return;
        }

        // NO SOLVER SOLUTION THIS TICK (solver still computing, or genuinely no collision-free trajectory):
        // pure-pursue the route by GEOMETRY. This is THE difference from every prior iteration — the fallback
        // aims AT the route, which the C++ pathfinder already threaded THROUGH the openings, and follows the
        // route's OWN altitude. It never climbs toward "open air" (there is none in the nether) and never tries
        // to fly over terrain (the route goes through it). When the way ahead is blocked, we replan and coast —
        // the fresh chunks bend the route through a different gap — we do not go up.
        int aimIdx = -1;
        final int lastIdx = netherPath.size() - 1;
        for (int i = pathIdx; i <= lastIdx; i++) {
            int[] p = netherPath.get(i);
            if (horizDist(x, z, p[0], p[2]) > NATIVE_LOS_RANGE) break;
            if (flightLineClear(x, y + 0.5, z, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5)) aimIdx = i;  // farthest visible
        }
        if (aimIdx < 0) {                                       // can't see any route point — aim just ahead, replan now
            aimIdx = Math.min(pathIdx + 2, lastIdx);
            routeAgeTicks = NATIVE_REPLAN_TICKS;
            nativeReqCooldown = 0;
        }
        int[] w = netherPath.get(aimIdx);
        float yaw = (float) Math.toDegrees(Math.atan2(-(w[0] + 0.5 - x), w[2] + 0.5 - z));
        double dy = (w[1] + 0.5) - y;
        double horiz = Math.max(1.0, horizDist(x, z, w[0], w[2]));
        // Aim straight at the route point — follow its altitude up OR down through the openings. Clamp only for
        // physical sanity; this is pursuit, not a climb bias.
        float pitch = clampF((float) Math.toDegrees(Math.atan2(-dy, horiz)), -30f, 30f);
        boolean wantFire = !overCap && (speed < cfg.minBoostSpeed || ticksSinceFire >= cfg.maxBoostIntervalTicks);

        // Observed terrain blocks the heading the route assumed (regenerated chunks / builds): replan immediately
        // so the route bends through a different opening, and coast while it recomputes. We do NOT climb over it.
        if (terrainBlockedAhead(x, y, z, yaw, 8)) {
            nativeReqCooldown = 0;
            routeAgeTicks = NATIVE_REPLAN_TICKS;
            nativeRouteFinished = false;
            wantFire = false;
        }
        // Corner discipline: coast into sharp route bends instead of boosting through them.
        if (wantFire && aimIdx < lastIdx) {
            int[] w2 = netherPath.get(Math.min(aimIdx + 8, lastIdx));
            double b2 = Math.toDegrees(Math.atan2(-(w2[0] - w[0]), w2[2] - w[2]));
            if (Math.abs(wrapDeg(b2 - yaw)) > 35) wantFire = false;
        }
        // Hazard: jink sideways out of a ghast's line of fire — a YAW change only, never a climb.
        if (hazardClimbTicks > 0) yaw += 30f;
        // Safety only: never deliberately fly up into the inaccessible bedrock roof.
        if (y >= roofCap - 1 && pitch < 0f) pitch = 0f;

        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitFlightAndSolve(x, y, z, fire, yaw, pitch, roofCap);

        maybeBeginDescent(x, y, z, cfg);
    }

    /** Begin the final descent once close enough to glide down to the target (lead scales with altitude). */
    private void maybeBeginDescent(double x, double y, double z, com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        double lead = Math.max(cfg.descendRadius, (y - cfg.approxGroundY) * cfg.glideRatio);
        if (horizDist(x, z, cfg.targetX, cfg.targetZ) <= lead) {
            phase = Phase.DESCEND;
            info("Approaching target — descending");
        }
    }

    /**
     * Reactive open-nether flight — the bridge used while the native route computes (~0.3-3s) and the fallback on
     * the rare system without native support. Always makes forward progress toward the target (never circles in
     * place): on 2b2t the bedrock roof is inaccessible and modern nether terrain fills the upper
     * layers, so the bot flies at a clear mid-altitude ({@code netherCruiseY}) rather than the ceiling and reacts to
     * obstacles in 3D: reroute horizontally (steerYaw), else climb over or dive under — whichever side has more room
     * (never into the bedrock roof or into lava). Sustains level flight with periodic fireworks (no free roof glide).
     */
    private void tickNetherBridge(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        int roofCap = Math.min(cfg.netherCeilingY, 122);
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        float yaw = desiredYaw(x, z);                           // straight at the target; the route takes over shortly
        // Near-level: a touch of lift ONLY if scraping the floor, otherwise hold level. No climb, no obstacle
        // dodging — threading terrain is the native route's job, and it is milliseconds away. This is just a
        // momentary hold so the bot doesn't sink while the first route computes.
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

    /**
     * Keep the native route CONTINUOUSLY recomputed from wherever the bot actually is — not just on big
     * deviation. Long straight pursuit lines don't survive the nether; the plan must stay fresh against the
     * ever-growing observed-chunk picture (this is what makes Baritone's flight feel alive). While a request
     * computes, the bot keeps flying the previous route — it never waits in place.
     */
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
                    if (--routeLogSquelch <= 0) {                // continuous replans: log ~every 10s, not every 2s
                        routeLogSquelch = 5;
                        info("Native route: {} waypoints{} ({} observed chunks fed{})", r.points().size(),
                            r.finished() ? "" : " (partial — will extend)", NetherRouter.INSTANCE.fedChunkCount(),
                            NetherRouter.INSTANCE.feedErrorCount() > 0
                                ? ", " + NetherRouter.INSTANCE.feedErrorCount() + " feed errors" : "");
                    }
                } else {
                    nativeReqCooldown = 100;                     // failing searches: back off to ~5s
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
            // Keep flying the current route while the replacement computes — never drop to a hold mid-flight.
            need = deviated || nearEnd || stale;
        } else {
            need = true;
        }
        if (need && nativeFuture == null && nativeReqCooldown <= 0) {
            nativeReqCooldown = NATIVE_REPLAN_TICKS;             // continuous replanning cadence (~2s)
            // Feed the loaded neighbourhood first so observation overrides generation where we actually are.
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

    /** Index of the route point nearest to (x,z) — where to resume following after a (re)plan. */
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

    // ============================== simulation flight solver ==============================
    // The Baritone ElytraBehavior model, ported for the proxy. Each tick the flight input is chosen by
    // SIMULATION, not geometry: walk route points from far to near, build candidate aim positions (boosted
    // candidates also try extra altitude so a burning rocket buys height, with progressively relaxed safety
    // margins when boxed in), screen each candidate with an 8-corner hitbox raytrace through the native
    // terrain cache, then for every pitch around the direct line fly the REAL vanilla elytra physics
    // (incl. rocket thrust) forward tick by tick — any future that clips terrain is rejected outright, and
    // the survivor whose net displacement points best along the goal direction wins. The solve runs on its
    // own thread against a predicted next-tick state and is consumed the following tick, which is how
    // Baritone affords thousands of simulations per tick without stalling the game loop.

    /** An aim point + pitch whose simulated flight was verified collision-free. */
    private record FlightSolution(double startX, double startY, double startZ,
                                  double destX, double destY, double destZ,
                                  float pitch, boolean forceBoost) { }

    /** Immutable state snapshot the solver works from (built on the tick thread, read on the solver thread). */
    private record SolveSnapshot(double x, double y, double z,
                                 double vx, double vy, double vz,
                                 List<int[]> route, int pathIdx, int boostTicks,
                                 int simTicks, int pitchRange, int roofCap) { }

    /** Per-solve budget of pitch sweeps, so a fully boxed-in solve cannot run away (each sweep = ~50 sims). */
    private static final int SOLVE_PITCH_BUDGET = 40;

    /** Hand over the queued async solution unless the bot has jumped far from where it was solved. */
    private FlightSolution takeSolution(double x, double y, double z) {
        FlightSolution s = pendingSolution;
        pendingSolution = null;                    // single use
        if (s == null) return null;
        // The solve ran from the bot's real state LAST tick, so a normal tick of travel (~2 blocks) is
        // expected and fine — flySolution recomputes yaw live and only borrows the simulated pitch. Discard
        // only on a big jump (a teleport/rubberband the setback handler did not already clear the solution for).
        if (horizDist(x, z, s.startX(), s.startZ()) > 12 || Math.abs(y - s.startY()) > 12) return null;
        return s;
    }

    /**
     * Fly the solver's answer. Yaw is recomputed toward its aim point from where the bot is NOW (cheap and
     * exact); the simulated pitch is the hard-won part. Firework policy is Baritone's: a rocket only when not
     * already boosted, meaningfully short of the aim point, and actually slow — no fixed re-fire timer; plus
     * any desperate boost the simulation itself proved necessary. The few overrides the simulation cannot see
     * stay on top: mob fire (jink), the 2b2t speed cap, and the bedrock roof.
     */
    private void flySolution(double x, double y, double z, FlightSolution sol, boolean overCap, int roofCap) {
        var cfg = CONFIG.client.extra.elytraPilot;
        float yaw = (float) Math.toDegrees(Math.atan2(-(sol.destX() - x), sol.destZ() - z));
        float pitch = sol.pitch();
        if (hazardClimbTicks > 0) yaw += 30f;                   // line-of-fire jink — the sim can't see ghasts
        if (y >= roofCap - 1 && pitch < 0f) pitch = 0f;         // never climb into the inaccessible roof

        var vel = BOT.getVelocity();
        double vy = y < sol.destY() ? Math.max(0, vel.getY()) : vel.getY();  // climbing toward the aim: sink is fine
        double speed3d = Math.sqrt(vel.getX() * vel.getX() + vy * vy + vel.getZ() * vel.getZ());
        boolean shortOfAim = y < sol.destY() - 5 || horizDist(x, z, sol.destX(), sol.destZ()) > 5;
        boolean wantFire = sol.forceBoost()
            || (boostMaxTicks <= 0 && shortOfAim && speed3d * 20.0 < cfg.boostBelowSpeed);
        if (overCap && !sol.forceBoost()) wantFire = false;     // never thrust past the 2b2t speed cap
        wantFire = fireSpaced(wantFire);                        // spacing + post-setback rocket hold
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitFlightAndSolve(x, y, z, fire, yaw, pitch, roofCap);
    }

    /**
     * Submit this tick's flight input, then queue the NEXT tick's solve from the predicted post-physics
     * state: one vanilla physics step with exactly the input just chosen. (Baritone solves from the real
     * post-tick state in an end-of-tick hook; the proxy's tick order means we predict it instead, and
     * {@link #takeSolution} discards the result if reality diverged.)
     */
    private void submitFlightAndSolve(double x, double y, double z, boolean fire, float yaw, float pitch, int roofCap) {
        submitInput(false, fire, yaw, pitch);
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.solver || !netherPathIsNative || netherPath == null) return;
        if (solverTask != null && !solverTask.isDone()) return; // still busy — fallback pursuit carries this tick
        // Solve from the bot's CURRENT real state. The result is consumed next tick, ~1 tick (a couple blocks)
        // stale — acceptable, since flySolution recomputes the yaw live and only borrows the simulated pitch.
        // (Baritone predicts the post-tick state in an end-of-tick hook; the proxy has no such hook, and a real
        // physics prediction proved too fragile in chaotic terrain — every solution got discarded.)
        var vel = BOT.getVelocity();
        final SolveSnapshot snap = new SolveSnapshot(
            x, y, z, vel.getX(), vel.getY(), vel.getZ(),
            netherPath, pathIdx, boostGuaranteeTicks,
            Math.max(5, cfg.solverSimTicks), Math.max(5, cfg.solverPitchRange), roofCap);
        solverTask = solverExec.submit(() -> {
            try {
                pendingSolution = solveAngles(snap);
            } catch (final Throwable t) {
                pendingSolution = null;             // the solver must never take the flight down
            }
        });
    }

    /** The solver core: pick the farthest reachable aim point that has a collision-free simulated future. */
    private FlightSolution solveAngles(SolveSnapshot s) {
        final List<int[]> route = s.route();
        final int last = route.size() - 1;
        final int near = Math.min(s.pathIdx(), last);
        final int[] budget = { SOLVE_PITCH_BUDGET };

        for (int relaxation = 0; relaxation < 3; relaxation++) {
            // Fly the route's OWN altitude. The C++ pathfinder already threaded the route through the openings,
            // so the aim point's Y is the correct Y — we do NOT add upward candidates. There is no open layer
            // to climb to in the nether; biasing up is exactly the bug that failed every prior iteration.
            final int[] heights = {0};
            final double margin = relaxation == 0 ? 0.4 : relaxation == 1 ? 0.2 : 0.0;
            final int step = relaxation == 0 ? 2 : 1;           // strict pass skips every other point (cheap)
            for (int i = Math.min(near + 20, last); i >= near; i -= step) {
                final int[] p = route.get(i);
                for (final int dy : heights) {
                    final double cx = p[0] + 0.5, cy = p[1] + 0.5 + dy, cz = p[2] + 0.5;
                    if (cy > s.roofCap() - 1) continue;
                    if (dy != 0) {
                        // a climbing candidate must keep the onward route visible — never climb into a lip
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

        // Desperate: nothing escapes unpowered. Would a rocket save us? Only force one the sim says works
        // (Baritone's forced-firework test) — blind panic boosts into terrain are how totems get eaten.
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

    /**
     * Try every candidate pitch around the direct line, simulate each, and return the collision-free pitch
     * whose net displacement direction best matches the goal direction — verifying the goal stays visible
     * along the winning future (a great-scoring path that loses sight of the goal is flying behind a wall).
     */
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

    /** Score one pitch candidate: -2 (rejected) unless its simulated future is collision-free, beats the
     *  best so far, and keeps the goal visible. */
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
        if (dot <= bestDot) return -2;                          // not an improvement — skip the expensive rays
        if (!simClear(path)) return -2;
        if (!goalVisibleAlong(path, dx, dy, dz, desperate)) return -2;
        return dot;
    }

    /**
     * Fly the exact vanilla elytra physics forward from the snapshot state: each tick the yaw re-aims at
     * what remains of the way to the aim point while the candidate pitch is held, mirroring how the real
     * control loop flies. Returns absolute positions (x,y,z per tick, index 0 = start), ending early once
     * within a block of the aim point; {@code null} when the future leaves the native cache's vertical range.
     */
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
            if (py >= 126 || py <= 1) return null;              // above the roof / into the floor — reject
            n++;
            out[n * 3] = px; out[n * 3 + 1] = py; out[n * 3 + 2] = pz;
            if (i >= boostDelay && boostLeft-- > 0) applyBoost(m, look.getX(), look.getY(), look.getZ());
        }
        if (n == 0) return null;
        return n == ticks ? out : Arrays.copyOf(out, (n + 1) * 3);
    }

    /** Sweep the gliding hitbox (0.6 wide, 0.6 tall) along every simulated tick — one batched native raytrace. */
    private boolean simClear(double[] path) {
        final int steps = path.length / 3 - 1;
        if (steps <= 0) return true;
        final double r = 0.31;                                  // half-width + a hair of padding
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
                    dst[k + 1] += 1e-6;                         // zero-length rays crash the cpp tracer
                }
                k += 3;
            }
        }
        return NetherRouter.INSTANCE.allClear(count, src, dst);
    }

    /** The aim point must stay visible from (each step of / the end of) the simulated future. */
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

    /** Screen a candidate aim point: all 8 hitbox corners (inflated by {@code margin}) must reach it clear. */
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

    /** Single native raytrace (solver thread; blocks on the cache lock). True = clear. */
    private boolean rayClear(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (x0 == x1 && y0 == y1 && z0 == z1) return true;
        return NetherRouter.INSTANCE.allClear(1, new double[]{x0, y0, z0}, new double[]{x1, y1, z1});
    }

    /**
     * Tick-thread LOS for aim selection: the native cache when it's free (sees seed-generated terrain beyond
     * what the server has sent; unknown chunks = blocked), else the loaded-chunk scan (unloaded = clear).
     */
    private boolean flightLineClear(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (y0 > 1 && y0 < 126 && y1 > 1 && y1 < 126) {
            final Boolean nv = NetherRouter.INSTANCE.tryIsVisible(x0, y0, z0, x1, y1, z1);
            if (nv != null) return nv;
        }
        return losClear(x0, y0, z0, x1, y1, z1);
    }

    /**
     * One tick of vanilla elytra glide physics ({@code travelFallFlying}), the Baritone port: mutates the
     * motion vector in place given the unit look direction and pitch. The only term dropped is
     * {@code min(1, |look|/0.4)}, which is always 1 for a unit look vector.
     */
    private static void stepMotion(double[] m, double lx, double ly, double lz, float pitchDeg) {
        double mx = m[0], my = m[1], mz = m[2];
        final double pitchRad = Math.toRadians(pitchDeg);
        final double flatLook = Math.sqrt(lx * lx + lz * lz);
        final double flatMotion = Math.sqrt(mx * mx + mz * mz);
        double cosPitch = Math.cos(pitchRad);
        cosPitch = cosPitch * cosPitch;
        my += -0.08 + cosPitch * 0.06;
        if (my < 0 && flatLook > 0) {                           // falling: the wings convert sink into lift
            final double lift = my * -0.1 * cosPitch;
            my += lift;
            mx += lx * lift / flatLook;
            mz += lz * lift / flatLook;
        }
        if (pitchRad < 0 && flatLook > 0) {                     // nose up: trade speed for height
            final double pull = flatMotion * -Math.sin(pitchRad) * 0.04;
            my += pull * 3.2;
            mx -= lx * pull / flatLook;
            mz -= lz * pull / flatLook;
        }
        if (flatLook > 0) {                                     // align flat motion with the look direction
            mx += (lx / flatLook * flatMotion - mx) * 0.1;
            mz += (lz / flatLook * flatMotion - mz) * 0.1;
        }
        m[0] = mx * 0.99;
        m[1] = my * 0.98;
        m[2] = mz * 0.99;
    }

    /** One tick of firework rocket thrust on the motion vector (vanilla FireworkRocketEntity). */
    private static void applyBoost(double[] m, double lx, double ly, double lz) {
        m[0] += lx * 0.1 + (lx * 1.5 - m[0]) * 0.5;
        m[1] += ly * 0.1 + (ly * 1.5 - m[1]) * 0.5;
        m[2] += lz * 0.1 + (lz * 1.5 - m[2]) * 0.5;
    }

    // ========================== end simulation flight solver ==========================

    /** Blocks of clear (air/water, non-lava) space directly above the bot before the first solid/lava (capped). */
    private int clearAboveCount(double x, double y, double z) {
        int bx = MathHelper.floorI(x), bz = MathHelper.floorI(z), fy = MathHelper.floorI(y);
        if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return Integer.MAX_VALUE;
        for (int dy = 1; dy <= 64; dy++) {
            var b = World.getBlock(bx, fy + dy, bz);
            if (!b.isAir() && !World.isWater(b)) return dy;
        }
        return 64;
    }

    /**
     * True if lava fills the bot's HEAD block — i.e. it's submerged, not yet high enough to deploy. Once the
     * head clears the lava surface (this returns false) the bot can redeploy + fire, even with its feet still in.
     */
    private boolean headInLava(double x, double y, double z) {
        var b = World.getBlock(MathHelper.floorI(x), MathHelper.floorI(y) + 1, MathHelper.floorI(z));
        return World.isFluid(b) && !World.isWater(b);
    }

    /**
     * E-bounce: fast no-firework highway travel (~33 b/s), replicating Rusherhack's ElytraFly -- DECODED byte-for-byte
     * from a real client PacketLogger capture (tools/rusher_ebounce_capture_decoded.txt + EBOUNCE_LOG.md attempt #13).
     *
     * <p><b>The real technique is NOT a ground bounce</b> (despite the name): {@code onGround} is false the entire time.
     * It is a CONTINUOUS AIRBORNE fall-flying glide at LEVEL pitch, flown just above the road (y≈roadY+1), with a gentle
     * vertical porpoise (±~0.17 b) and a steady ~33 b/s horizontal speed held by injection. It NEVER touches the ground
     * after the initial liftoff and NEVER toggles fall-flying.
     *
     * <p><b>Why this passes Grim where the old ground-bounce did not:</b> cold-start horizontal injection IS accepted --
     * as long as it happens AIRBORNE with unbroken fall-flying. Every earlier version wrapped the injection in a repeated
     * ground bounce (onGround toggling + a dwell-then-jump), and that implausible motion is what got rubberbanded. Here:
     * jump ONCE to leave the road, deploy, then inject horizontally with the captured boost-smoothing
     * {@code v += (target-v)*bounceBoostFactor} (ramps 0->target over ~8 ticks then holds), and hold altitude in a band
     * above the road via a small climb/sink porpoise. A setback or the chunk frontier eases the injection off. Flat road.
     */
    private void tickBounce(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        // CENTERLINE-following yaw (pure-pursuit, gentle at the 64-block lookahead): keeps the bounce ON the road
        // centerline instead of drifting into the edge GUARDRAIL blocks. Was locked to the raw road axis, which never
        // corrected lateral drift, so any off-center nudge (knockback/obstacle/lag) sent the bot straight into the
        // guardrail and stalled it. When already centered desiredYaw ≈ the axis (no disturbance to the tuned bounce);
        // off-center it gently steers back. The yaw-change packets are normal player rotation — Grim accepts them.
        float yaw = desiredYaw(x, z);

        // NETHER GRIEF-HARDENING (opt-in, default off): classify the corridor ahead and handle destroyed sections
        // without the slow Baritone recover/abort. WALL (full-height blockage) -> reroute via the ring-road graph;
        // GAP (road surface gone but band open: hole/crater/withers) -> power-fly across with the level firework
        // cruise; CLEAR -> fall through to the proven ground bounce. The probe is cached on the PROBE_INTERVAL cadence.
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
                if (nh.recordGrief && probeTick) recordGrief(x, z, GriefMap.Type.CRATER);   // GriefMap merges near-dupes
                tickHighwayCruise(x, y, z, speed);   // power-fly across the open gap; bounce resumes when road returns
                return;
            }
        }

        // Road sanity: bounce only works on a flat road. If we've sunk well below it, we hit a gap / fell off — recover
        // back onto the highway (Baritone climbs us back up to roadY on the centerline) instead of aborting the flight.
        if (y < cfg.roadY - cfg.roadDropAbort) {
            // Hardening: a dropped bot over an open band power-flies across instead of recovering/aborting.
            if (nh.flyThroughGaps && inNether() && hasAnyFirework()) {
                if (nh.recordGrief) recordGrief(x, z, GriefMap.Type.CRATER);
                tickHighwayCruise(x, y, z, speed);
                return;
            }
            if (cfg.recoverFromDrop && cfg.passObstacles) enterRecover("dropped to y" + (int) y);
            else abort("dropped below the road (y " + (int) y + " < road " + cfg.roadY + ")");
            return;
        }

        // Elytra wear is the same in bounce mode (fall-flying still drains durability); SWAP returns to BOUNCE.
        if (manageElytraWear(x, y, z, yaw)) { BOT.stopEBounce(); return; }

        // Restock fresh elytra spares from the carried ender-chest kit BEFORE they run out — pre-empts the
        // emergency landing. Triggers on low fresh-spare count (the 0-tick swap keeps consuming them). Requires a
        // carried ender chest; the kit + a silk pickaxe are verified by Regear (it pauses -> emergency if missing).
        if (cfg.resupplyFromEchest && countSpareElytras() < cfg.resupplySpareThreshold && FlightGear.echestCount() > 0) {
            BOT.stopEBounce();
            enterResupply();
            return;
        }

        // HIGHWAY CRUISE: on DIAGONAL highways the ground bounce desyncs from Grim (onGround/ff-clear timing jitter as
        // the bot crosses block boundaries in both x and z) and gets rubberbanded at the apex → ~4 b/s "bounce in
        // place" (EBOUNCE_LOG.md #17). Fly a level firework-sustained glide instead — no ground touch, no jump, no
        // clear-race. Requires fireworks; with none, fall through to the free ground bounce below.
        if (cfg.highwayCruise && hasAnyFirework()) { tickHighwayCruise(x, y, z, speed); return; }

        // Don't outrun chunk loading: at the frontier, hold heading and wait for chunks to stream in.
        int slowDist = Math.round(cfg.netherFrontierSlow * HIGHWAY_FRONTIER_FACTOR);
        int holdDist = Math.round(cfg.netherFrontierHold * HIGHWAY_FRONTIER_FACTOR);
        int corridor = loadedDistAhead(x, z, yaw, slowDist);
        boolean frontierCoast = corridor < slowDist;
        boolean frontierHold  = corridor <= holdDist;

        if (BOT.isEBounceActive()) BOT.stopEBounce();   // never the direct-position synth; the server rejects un-inputted moves
        boolean onGround = BOT.isOnGround();
        boolean flying = BOT.isFallFlying();

        // FOLLOW THE ROAD LEVEL: landed a block above/below the configured road, and the road continues at that height
        // (a highway built in sections at different heights) — adopt it, so the pitch policy, the lookahead and the
        // drop check all work from the road the bot is actually on. A one-block hole doesn't count (no road ahead there).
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

        // CLEAR fall-flying locally on the onGround tick so OUR ff-state matches GRIM's: Grim clears fall-flying the tick
        // it sees onGround=true in our move packet, but our Bot otherwise leaves ff=true until the server's metadata echo
        // (~2 ticks late), so for those ticks we glide while Grim predicts a ballistic fall -> the divergence sets us back
        // (the ~24 b/s wall). Mirroring the clear keeps both sides in lockstep; re-deploy re-engages at bounceDeployHeight.
        if (cfg.bounceClearOnGround && onGround && flying) { BOT.stopFallFlying(); flying = false; }

        // PURE-INPUT GROUND BOUNCE — the real Rusherhack technique, decoded byte-for-byte from a PacketLogger capture
        // (tools/, latest.log @18:03:51+). The real client does just THREE things and then lets vanilla physics run:
        //   1. holds ONE input forever: {forward=true, jump=true}  (it never changes for the whole flight)
        //   2. sprints (START_SPRINTING once)
        //   3. re-sends START_FALL_FLYING each airborne phase
        // Holding jump auto-bounces off the road every ~10-11 ticks (each ground touch is exactly 1 tick, og=true at
        // y=roadY; peak ~roadY+0.9). jump()'s sprint kick adds +0.2/cycle and the re-deployed fall-flying glide keeps
        // ~0.99/tick of the horizontal, so speed RAMPS organically (capture: 5->22 b/s and still climbing toward ~40)
        // with ZERO velocity injection and ZERO fireworks. Grim accepts it because every emitted position is the
        // simulated consequence of those real inputs — exactly what its prediction expects. (Every prior model —
        // velocity injection, position synth, single-deploy continuous glide — diverged from Grim's prediction and
        // got rubberbanded; see EBOUNCE_LOG.md #1-#14.)

        // NEVER BOUNCE AGAINST A RUBBERBAND: if the server just set us back, go fully neutral and let the position
        // resync, THEN resume. Jumping into an active setback is what cascaded into the stuck-on-the-ground deadlock
        // (jump -> rejected -> setback -> jump again -> ... pinned at spd=0). Settling lets setbackHoldTicks decay and
        // the bot re-sync to the server position before it tries to bounce again. (Standing order: never fight a setback.)
        if (setbackHoldTicks > 0) {
            // SETBACK LOOP: set back again and again at the same spot = pinned against something (a wall the bounce
            // drifted into, a block in the road). Settling alone never escapes it (each settle ends in another bounce
            // into it, and the stall counter below never runs during a hold) — stop and path past it instead.
            if (setbackLoop()) {
                info("Bounce keeps getting set back here (pinned against something) — stopping to path past it");
                enterPass();
                return;
            }
            submitMove(false, false, false, false, yaw, 0f);
            if (cfg.bounceDebug) info(String.format("[bounce] SETBACK-HOLD %d y=%.2f — settling, not bouncing", setbackHoldTicks, y));
            return;
        }

        // FRONTIER: right at the edge of loaded chunks — stop bouncing, settle on the road, wait for chunks to stream in.
        if (frontierHold) {
            submitMove(false, false, false, false, yaw, 0f);
            if (cfg.bounceDebug) info(String.format("[bounce] FRONTIER-HOLD y=%.2f corridor<=%d — settling", y, holdDist));
            return;
        }

        // OBSTACLE STALL: a griefed/blocked highway section pins the bounce in place (speed ~0, bouncing against a wall).
        // Count ticks of no forward progress; once stuck too long, hand off to the obstacle pass (Baritone routes around
        // it, then resumes bouncing) instead of bouncing into the wall forever. (My pure-input rewrite had dropped this.)
        // Setback/frontier settles return above, so they never count here; the startup ramp clears 8 b/s well under the
        // limit. Once moving, the counter resets.
        if (speed * 20.0 < cfg.bounceStallSpeed) {
            // HOSTILE IN THE ROADWAY (unpaved highways especially — piglins/magma cubes wander onto a dug tunnel's
            // floor): this stalls forward progress the same way a wall does, but it isn't terrain, so Baritone's
            // obstacle-pass doesn't know to fight it and would try to route around it like grief. Detect it
            // specifically and let KillAura clear it — give it a much longer leash than a genuine obstruction before
            // giving up and escalating to the reroute (covers the case where a mob happens to be near an actual wall).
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

        // RE-DEPLOY: re-engage the elytra EVERY airborne tick it isn't registered (the capture re-sends START_FALL_FLYING
        // freely). deployElytra() flips fall-flying TRUE locally this tick (optimistic, like the vanilla client) so our
        // physics glide immediately. Crucially NO cooldown gate here: the server clears fall-flying on each 1-tick ground
        // touch, and a multi-tick redeploy cooldown left a window where the bot was moving fast airborne with ff=false —
        // Grim then predicts a non-gliding fall, sees fast motion, and rubberbands. Re-sending every tick closes that gap
        // (deployElytra is a no-op once flying, so it self-limits). Height guard avoids claiming fall-flying at the floor.
        // RE-DEPLOY via Bot's in-tick hook (NOT deployElytra() here): requesting it makes Bot re-engage fall-flying
        // INSIDE its own tick, after it reads the server metadata but before physics, so the server's ground-clear echo
        // can't race in and drop the physics to air-drag for a frame (that 1-tick divergence from Grim was the ~24 b/s
        // setback wall). minY keeps the deploy above the ground (deploying too low gets server-rejected).
        // LOOKAHEAD: change lane around a block in the road, or stop in time and path around it, instead of flying
        // into it. Checked every other tick (cheap box tests along the next 8-32 blocks).
        if (cfg.bounceLookahead && (++laneCheckTick & 1) == 0 && obstacleAhead(x, z, speed)) return;
        if (laneLook > 0 || laneOffset != 0) yaw = desiredYaw(x, z);

        if (cfg.bounceStyle == BounceStyle.JumpToggle) {
            tickBounceJumpToggle(y, speed, onGround, flying, yaw, frontierCoast);
            return;
        }

        BOT.requestBounceRedeploy(cfg.roadY + cfg.bounceDeployHeight);

        // Speed governor without input-fighting: hold forward+jump always; drop SPRINT once at/over the cap so the
        // per-cycle +0.2 kick stops and drag bleeds the glide back toward bounceSpeed. Coast (no sprint) at the frontier
        // shoulder. NO velocity touched anywhere.
        double bps = speed * 20.0;
        boolean wantSprint = bps < cfg.bounceSpeed && !frontierCoast;

        // PITCH. DIAGONAL highways: hold a CONSTANT steep pitch (the musheor recipe). On a diagonal the bot crosses
        // block boundaries in both x AND z every tick, so the onGround/fall-flying-clear timing jitters and the
        // proportional dive's shallow start (reduced fall-flying gravity → over-climb to apex ~1.9) gets Grim-setback;
        // a constant steep pitch keeps the rise near-ballistic → low apex ~1.1 → Grim-accepted, ~35 b/s (EBOUNCE_LOG #17).
        // CARDINAL highways keep the proven PROPORTIONAL dive: caps the apex below the nether ceiling without abrupt
        // pitch jumps (a binary toggle spikes velocity and gets set back; a smooth ramp doesn't).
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

    /**
     * Jump-toggle bounce (the Hyperglide BounceFly / musheor KekBounce input pattern). Jump is held on the ground so
     * every touchdown is a sprint-jump, released while gliding, and toggled while airborne without fall-flying so the
     * Bot's vanilla deploy path fires START_FALL_FLYING on a fresh press: the previous tick's input had jump=false and
     * this tick's input packet (sent after the deploy) has jump=true. That is what Grim's ElytraInput check wants, and
     * a press every other tick at most keeps ElytraFrequency quiet. Nothing else is forced: fall-flying ends when the
     * server says so, and the pitch decides the hop shape.
     */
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

    /**
     * HIGHWAY CRUISE — fly the highway as a level, firework-sustained glide instead of the ground bounce. The bounce
     * is free and fast on the cardinal (N/S/E/W) highways, but on DIAGONAL highways the onGround / fall-flying-clear
     * timing jitters (the bot crosses block boundaries in both x and z every tick), desyncing the proxy from Grim's
     * prediction so it gets rubberbanded at the apex and crawls (~4 b/s; EBOUNCE_LOG.md #17). A continuous level glide
     * never touches the road and never jumps, so there is no clear-race to desync — it is an ordinary elytra+firework
     * flight Grim accepts. Costs fireworks; the caller falls back to the ground bounce when out of them.
     */
    private void tickHighwayCruise(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (BOT.isEBounceActive()) BOT.stopEBounce();          // cruise is physics-driven flight, never the synth stream
        float yaw = highwayCruiseYaw(x, y, z);                 // centerline pure-pursuit, optionally pathfinder-steered

        // Road sanity: only valid over a flat road. If we've sunk well below it we hit a gap / fell off — recover.
        if (y < cfg.roadY - cfg.roadDropAbort) {
            if (cfg.recoverFromDrop && cfg.passObstacles) enterRecover("dropped to y" + (int) y);
            else abort("dropped below the road (y " + (int) y + " < road " + cfg.roadY + ")");
            return;
        }

        double cruiseAlt = cfg.roadY + cfg.highwayCruiseClearance;
        double ceilY = cfg.roadY + cfg.highwayCruiseCeiling;
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;

        // KEEP GLIDING: re-engage fall-flying if it dropped (knockback/desync). On the ground -> one launch jump to
        // get airborne (Bot deploys the elytra on the jump input), then the firework cruise takes over next tick.
        if (!BOT.isFallFlying()) {
            if (BOT.isOnGround()) { submitMove(true, true, true, false, yaw, 0f); return; }
            BOT.deployElytra();
        }

        // ALTITUDE-HOLD: climb to the band, coast down when above it, hold inside it with periodic firework boosts.
        // Never nose up past the ceiling cap (the nether bedrock roof sits just above a y120 highway).
        float pitch;
        boolean wantFire;
        if (y < cruiseAlt - 1.0) {
            pitch = -Math.min(cfg.climbPitch, 18f); wantFire = !overCap;       // below band -> climb
        } else if (y > cruiseAlt + 1.0) {
            pitch = 8f; wantFire = false;                                       // above band -> coast down (free)
        } else {
            pitch = cfg.glidePitch;                                            // in band -> shallow best-glide
            wantFire = !overCap && (speed < cfg.minBoostSpeed || ticksSinceFire >= cfg.maxBoostIntervalTicks);
        }
        if (y >= ceilY && pitch < 0f) pitch = cfg.glidePitch;                  // never climb into the roof

        // OBSTACLE: a griefed/walled road section. A full-height WALL reroutes via the ring-road graph; a smaller
        // obstacle hands to the Baritone pass (the bounce's handler too). With pathfinding on, highwayCruiseYaw already
        // steered the aim around it. Skipped while a reroute is itself steering this cruise (no re-plan mid-reroute).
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

        // FRONTIER: don't outrun chunk loading. Coast (no boost, drag bleeds speed) when loaded road ahead is short.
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

    /**
     * Highway-cruise steering yaw. Default = the road-centerline pure-pursuit ({@link #desiredYaw}, which already
     * handles diagonals). With {@code highwayCruisePathfind} on, runs the coarse {@link ElytraPathfinder} 3D A* toward
     * a point down the road and aims at the route so it threads around griefed/blocked sections instead of needing the
     * Baritone obstacle pass; falls back to the plain centerline when no route is found.
     */
    private float highwayCruiseYaw(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cruiseAimOverride != null) return cruiseAimOverride;   // ring-road reroute steers toward its waypoint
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
        while (hcPathIdx < hcPath.size() - 1) {                 // drop waypoints we've reached
            int[] wp = hcPath.get(hcPathIdx);
            if (horizDist(x, z, wp[0], wp[2]) < 4) hcPathIdx++; else break;
        }
        int[] w = hcPath.get(Math.min(hcPathIdx + 2, hcPath.size() - 1)); // aim a couple cells ahead
        return (float) Math.toDegrees(Math.atan2(-(w[0] + 0.5 - x), w[2] + 0.5 - z));
    }

    private void enterHop() {
        phase = Phase.HOP;
        hopTicks = 0;
        info("Obstacle on the road — gliding over it");
    }

    /** Glide up and over a block/lava patch on the road, then drop back into the bounce. Falls back to PASS if it can't clear. */
    private void tickHop(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (y < cfg.roadY - cfg.roadDropAbort) {
            if (cfg.recoverFromDrop && cfg.passObstacles) enterRecover("fell off during a hop, y" + (int) y);
            else abort("fell off the road during a hop");
            return;
        }
        float yaw = desiredYaw(x, z);                 // stay on the highway centerline; climb straight over
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;
        if (!BOT.isFallFlying() && redeployCooldown <= 0) { sendStartFallFlying(); redeployCooldown = cfg.bounceRedeployTicks; }
        boolean fire = fireSpaced(!overCap) && heldIsFirework();
        if (!fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitMove(true, false, true, fire, yaw, -cfg.hopPitch); // forward+sprint, nose up, NO jump (don't bounce into it)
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

    // --- nether grief-hardening (per-capability flags under cfg.netherHardening; there is no single master gate) ---

    /**
     * Band corridor probe: classify the highway ahead as CLEAR (road intact), GAP (road surface gone but the band is
     * open — hole/crater/withers, so power-fly across) or WALL (band sealed to the ceiling — reroute around). The band
     * is [roadY - bandBelow, roadY + bandAbove] (defaults = 2b2t's y118-124). Unloaded cells ahead never classify.
     */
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
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) continue;   // unseen ahead — don't classify on it
            int solidInBand = 0;
            for (int yy = bandLo; yy <= bandHi; yy++) {
                var b = World.getBlock(bx, yy, bz);
                if (!b.isAir() && !World.isWater(b)) solidInBand++;
            }
            if (solidInBand >= bandH - 1) return Band.WALL;                 // band sealed full-height -> wall (top priority)
            boolean floor = false;                                          // road surface present near roadY?
            for (int yy = cfg.roadY; yy >= cfg.roadY - 2; yy--) {
                var b = World.getBlock(bx, yy, bz);
                if (!b.isAir() && !World.isWater(b)) { floor = true; break; }
            }
            if (!floor) floorMissing = true;
        }
        return floorMissing ? Band.GAP : Band.CLEAR;
    }

    /**
     * Full-height blockage: plan a detour on the ring-road graph (penalising arcs near recorded grief) toward the
     * target (or, on a free-heading flight, a point well past the wall on the travel axis), then fly it as a powered
     * cruise. Falls back to the Baritone bypass when out of fireworks.
     */
    /**
     * Pick how to get past a full-height blockage. Near spawn the ring web is dense and a graph reroute uses real
     * roads; far out its crossings are hundreds of thousands of blocks apart, so the graph would route the bot most
     * of the way back to spawn — there, the local descend-detour is the only sane option.
     */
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

    /**
     * LOCAL descend-detour around a full-height blockage — the far-out answer the ring reroute can't give.
     *
     * <p>The ring graph only has nodes where the 8 radials cross a ring road, and past ~100k those rings are hundreds
     * of thousands of blocks apart, so {@code route()} snapping both endpoints to the "nearest" crossing produces a
     * detour longer than the whole remaining trip. Out there the only thing that works is to leave the road
     * vertically: 2b2t highways sit in a thin band around y120, and a full-height wall means full-height <em>in that
     * band</em> — the open nether fifty blocks below is almost always passable, and it is exactly the terrain the
     * native seed router models correctly (player-built grief clusters at road level, which is what the router can't
     * see). So we drop to {@code netherCruiseY}, run the road axis past the blockage, and climb back into the band.
     *
     * <p>Distances escalate per attempt because the bot cannot see how wide the blockage is — chunks that far ahead
     * aren't loaded. Each rejoin doubles as the probe: fly out, climb back into the band, look. Still walled? Go
     * further. That is cheap in a way the ground walk-past never was.
     */
    private void enterDetour(double x, double z, String why) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        // "Are we on a highway leg?" must read the SAVED value while a detour is active — stage 0 deliberately sets
        // cfg.highway=false to route the open-nether cruise, so reading it live would make every escalation bail out.
        boolean onHighwayLeg = detourActive ? detourSavedHighway : cfg.highway;
        // Both bail-outs hand off to PASS, which walks Baritone to a point on the road at roadY — so the clobbered
        // cruise target MUST be restored first, or a bail-out mid-detour leaves the bot bypassing at the wrong
        // altitude against a stale target.
        if (!nh.detourAroundWalls || !inNether() || !onHighwayLeg) { endDetour(); enterPass(); return; }
        if (!hasAnyFirework()) {                      // the detour is a powered cruise; without rockets it can't fly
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
        // Escalate: base, 2x, 4x, 8x … A wall is usually tens of blocks; a serious grief project is thousands.
        double ahead = (double) nh.detourAheadBlocks * (1L << (detourAttempts - 1));
        double[] d = travelUnit();
        double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
        double t = (x - ax) * d[0] + (z - az) * d[1];      // our position along the road axis
        detourTX = (int) Math.round(ax + (t + ahead) * d[0]);
        detourTZ = (int) Math.round(az + (t + ahead) * d[1]);
        // Budget the attempt by DISTANCE, not a flat timer. (The ring reroute's fixed 60s is why it never completes a
        // real detour.) Assume a pessimistic average speed, then double it for terrain threading and re-planning.
        detourBudget = (int) Math.max(1200, (ahead / DETOUR_ASSUMED_BPS) * 20.0 * 2.0);
        if (!detourActive) {                                // save once; nested re-entry must not save the clobbered values
            detourSavedHighway = cfg.highway;
            detourSavedHasTarget = cfg.hasTarget;
            detourSavedTargetX = cfg.targetX;
            detourSavedTargetZ = cfg.targetZ;
            detourActive = true;
        }
        // Hand the open-nether cruise the rejoin point: highway=false routes it through tickNetherCruise, which holds
        // netherCruiseY and threads terrain in 3D via the native router.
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

    /**
     * Last resort: hand the blockage to the trip planner to go AROUND it through the overworld — portal out, fly the
     * overworld to a point past the blockage, portal back in. Costs 8x the distance (nether coords are 1:8) plus the
     * fireworks and elytra wear to fly it, which is why it sits below the local detour rather than replacing it. It
     * only applies to an armed trip; a standalone {@code .fly highway} has no planner to reroute.
     *
     * @return true if the trip took ownership of the reroute (this flight is now over, cleanly)
     */
    private boolean tryOverworldReroute(String why) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (!nh.overworldReroute || !inNether() || !cfg.highway) return false;
        double x = CACHE.getPlayerCache().getX(), z = CACHE.getPlayerCache().getZ();
        double[] d = travelUnit();
        // Aim past everything the local detours already failed to clear, plus one more doubling of margin.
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

    /** Restore the flight config the detour clobbered. Safe to call when no detour is active. */
    private void endDetour() {
        if (!detourActive) return;
        var cfg = CONFIG.client.extra.elytraPilot;
        cfg.highway = detourSavedHighway;
        cfg.hasTarget = detourSavedHasTarget;
        cfg.targetX = detourSavedTargetX;
        cfg.targetZ = detourSavedTargetZ;
        detourActive = false;
    }

    /**
     * Fly the local detour. Stage 0 runs below the road to the rejoin point (open-nether cruise); stage 1 climbs back
     * into the highway band and probes it — CLEAR resumes the bounce, WALL escalates to a longer detour.
     */
    private void tickDetour(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (!hasAnyFirework()) {                        // ran dry mid-detour — get down under control rather than fall
            endDetour();
            warn("Out of fireworks mid-detour — landing");
            enterEmergencyLanding(EmergencyReason.BLOCKED);
            return;
        }
        if (++detourTicks > detourBudget) {
            warn("Detour attempt {} exceeded its {}-tick budget — escalating", detourAttempts, detourBudget);
            enterDetour(x, z, "detour timed out");      // next attempt reaches further; endDetour NOT called (config stays clobbered)
            return;
        }
        if (detourStage == 0) {
            // Below-road transit. tickCruise routes open nether (highway=false) at netherCruiseY toward the rejoin point.
            if (horizDist(x, z, detourTX, detourTZ) <= Math.max(cfg.arriveRadius, nh.rerouteArriveRadius)) {
                detourStage = 1;
                cfg.highway = true;                      // climb back into the band via the powered highway cruise
                info("Past the blockage — climbing back to the road at {}, {}", detourTX, detourTZ);
                return;
            }
            tickCruise(x, y, z, speed);
            return;
        }
        // Stage 1: back at the rejoin XZ, climb into the band and check whether the road is actually clear here.
        if (Math.abs(y - cfg.roadY) <= cfg.roadDropAbort) {
            Band band = classifyBand(x, z, desiredYaw(x, z));
            if (band == Band.WALL) {
                if (nh.recordGrief) recordGrief(x, z, GriefMap.Type.WALL);
                warn("Rejoin point is still walled — extending the detour");
                enterDetour(x, z, "still blocked at the rejoin point");
                return;
            }
            endDetour();
            detourAttempts = 0;                          // cleared this blockage; the next one starts fresh
            phase = Phase.BOUNCE;
            bounceStallTicks = 0;
            info("Rejoined the highway past the blockage — resuming bounce");
            inGameAlertActivePlayer("<green>ElytraPilot: back on the highway past the blockage");
            return;
        }
        tickHighwayCruise(x, y, z, speed);               // powered climb back up into the road band
    }

    private void enterRingReroute(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (!hasAnyFirework()) { enterPass(); return; }                     // can't power-fly a reroute — local bypass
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

    /**
     * Fly the active ring reroute: a powered level cruise steered toward each waypoint in turn, then resume the bounce
     * once past the blockage. Times out (or runs dry of fireworks) to a Baritone bypass.
     */
    private void tickReroute(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var nh = cfg.netherHardening;
        if (ringPath == null || ringPath.isEmpty()) { phase = Phase.BOUNCE; bounceStallTicks = 0; return; }
        if (!hasAnyFirework()) { ringPath = null; enterPass(); return; }
        // Budget the reroute by the distance it actually has to cover. The old flat rerouteTimeoutTicks (60s ≈ 2.4k
        // blocks) was shorter than almost every real ring detour, so the reroute ALWAYS timed out into the local
        // bypass and, when that failed too, an emergency landing — the graph never got to finish a single detour.
        int ringBudget = nh.rerouteTimeoutTicks;
        if (ringIdx < ringPath.size()) {
            int[] wpB = ringPath.get(ringIdx);
            ringBudget = Math.max(ringBudget, (int) ((horizDist(x, z, wpB[0], wpB[1]) / DETOUR_ASSUMED_BPS) * 20.0 * 2.0));
        }
        while (ringIdx < ringPath.size()) {                                 // drop waypoints we've reached
            int[] wp = ringPath.get(ringIdx);
            if (horizDist(x, z, wp[0], wp[1]) <= nh.rerouteArriveRadius) ringIdx++; else break;
        }
        if (ringIdx >= ringPath.size()) {                                   // rejoined past the blockage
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
        // Steer the level firework cruise toward the waypoint (scoped override: set, cruise, clear).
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

    /** Total enchanted golden apples ("god apples") carried, summed across stacks. */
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

    /** True when the bounce has been set back {@code bounceSetbackLoopLimit} times within the loop window. */
    private boolean setbackLoop() {
        var cfg = CONFIG.client.extra.elytraPilot;
        long cutoff = System.currentTimeMillis() - cfg.bounceSetbackLoopWindowSec * 1000L;
        while (!bounceSetbacks.isEmpty() && bounceSetbacks.peekFirst() < cutoff) bounceSetbacks.removeFirst();
        return bounceSetbacks.size() >= cfg.bounceSetbackLoopLimit;
    }

    /**
     * Bounce lookahead. Sweeps the bot's flight envelope (0.7 wide, road+0.1 to road+1.9) along the path it is about
     * to fly. If something is in the way: in highway mode, move to the nearest lane that is clear past it and has road
     * under it; otherwise, once it is within stopping distance, stop and path around it (obstacle pass). Unloaded
     * chunks count as clear (the frontier hold handles those). Returns true if it handed off to the pass.
     */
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
                laneOffset = 0;                // passed it: drift back to the centre
                laneLook = 16;
            } else if (laneLook > 0 && Math.abs(lat - laneOffset) < 0.25) {
                laneLook = 0;                  // in the lane: back to the gentle centerline steering
            }
            return false;
        }
        if (cfg.highway) {
            double change = Math.max(3, Math.min(12, hit - 6));   // be in the lane well before it
            double best = Double.NaN;
            double bestCost = Double.MAX_VALUE;
            for (int o = -3; o <= 3; o++) {
                double cost = Math.abs(o - lat) + Math.abs(o) * 0.25;   // nearest lane, centre preferred on ties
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
        double brake = bps * 0.55 + 4;            // a released bounce lands and stops in ~15-20 blocks from 38 b/s
        if (hit <= brake) {
            info(String.format("Road blocked %.0f blocks ahead with no clear lane — stopping to path around it", hit));
            enterPass();
            passMinT = t + hit + 4;               // walk to a point past it, not just the usual few blocks ahead
            return true;
        }
        return false;
    }

    /** Distance along the road to the first block in the flight envelope on a path that moves from lateral offset
     *  {@code lat0} to {@code lat1} over {@code change} blocks; -1 if clear for {@code len} blocks. */
    private double firstBlocked(double ox, double oz, double[] d, double t, double lat0, double lat1, double change, double len) {
        // the road level the envelope is checked against follows a one-block step DOWN (a highway built in sections
        // at different heights; the bounce just lands lower) and short holes; anything else in it is an obstacle
        int level = CONFIG.client.extra.elytraPilot.roadY;
        int roadY = level;
        double downAt = -1;
        for (double s = 0.5; s <= len; s += 0.5) {
            double lat = s < change ? lat0 + (lat1 - lat0) * s / change : lat1;
            double cx = ox + (t + s) * d[0] - lat * d[1];
            double cz = oz + (t + s) * d[1] + lat * d[0];
            if (!World.isChunkLoadedBlockPos(MathHelper.floorI(cx), MathHelper.floorI(cz))) return -1;
            if (Math.abs(level - roadY) < 2 && emptyAt(cx, cz, level - 0.2, level - 0.05) && !emptyAt(cx, cz, level - 1.2, level - 1.05)) {
                level--;                                                        // road steps down a block
                downAt = s;
            }
            if (!emptyAt(cx, cz, level + 0.1, level + ENVELOPE_TOP)) {
                // a low bump (slab-height, <= 0.6) with room above it is stepped over on a ground tick, like walking;
                // anything taller — including a full-block step up in the road — is an obstacle (the bounce apex is
                // under a block, so it walks it: the pass, and the road level follows on the first landing up there)
                boolean low = emptyAt(cx, cz, level + 0.6, level + 0.6 + ENVELOPE_TOP);
                if (low) continue;
                // the far edge of a short hole (1-2 blocks): the road comes back to its level, the bounce flies over it
                boolean holeEdge = level < roadY && s - downAt <= 2.5
                    && emptyAt(cx, cz, level + 1.1, level + 1 + ENVELOPE_TOP);
                if (!holeEdge) return s;
                level++;
            }
        }
        return -1;
    }

    /** Flight envelope height above the road: bounce apex (~0.9) + a standing-pose hitbox (1.8) on the jump tick. */
    private static final double ENVELOPE_TOP = 2.7;

    private static boolean emptyAt(double cx, double cz, double y0, double y1) {
        return World.isSpaceEmpty(new LocalizedCollisionBox(cx - 0.35, cx + 0.35, y0, y1, cz - 0.35, cz + 0.35, cx, y0, cz));
    }

    /** True when there is road at height {@code y} under most of the next 3 blocks of the travel path. */
    private boolean floorAheadAt(double x, double z, double y) {
        double[] d = travelUnit();
        int n = 0;
        for (int s = 1; s <= 3; s++) {
            if (!emptyAt(x + d[0] * s, z + d[1] * s, y - 0.2, y - 0.05)) n++;
        }
        return n >= 2;
    }

    /** True if there is road (anything solid at the road surface) under lane {@code lat} for the next {@code len}. */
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

    /**
     * Fell off / below the highway — recover back ONTO it instead of aborting. Reuses the obstacle-pass machinery
     * (settle, then Baritone to the road centerline at {@link Config...#roadY}, which both re-centers and climbs the
     * bot back up from a low lane), then resumes bouncing. Bounded by {@code maxRecoverEpisodes} consecutive drops
     * (decays after sustained healthy flight) — if it keeps falling off the same spot, it emergency-lands rather than
     * looping forever.
     */
    private void enterRecover(String why) {
        if (++recoverEpisodes > CONFIG.client.extra.elytraPilot.maxRecoverEpisodes) {
            warn("Fell off the highway {} times — can't hold the road here, emergency landing", recoverEpisodes);
            enterEmergencyLanding(EmergencyReason.BLOCKED);
            return;
        }
        enterPass();                 // reuse settle + Baritone-to-centerline@roadY (re-centers AND climbs back up)
        passRecovery = true;         // set AFTER enterPass (which clears it) so failure/arrival log as recovery
        info("Off the highway (" + why + ") — recovering back onto the road [attempt " + recoverEpisodes + "]");
        inGameAlertActivePlayer("<yellow>ElytraPilot: off the road — recovering back onto the highway");
    }

    /**
     * Obstacle pass: stop the bounce and settle on the road, then let Baritone walk to a clear spot further along
     * the travel axis (re-centered on the highway line), and resume bouncing. Bounded retries, then aborts.
     */
    private void tickPass(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!passPathing) {
            // settle: kill the bounce inputs so the bot stops and lands, then hand off to Baritone
            submitMove(false, false, false, false, desiredYaw(x, z), 0f);
            boolean settled = speed * 20.0 < 1.5 && !BOT.isFallFlying();
            if (settled || ++passTicks > cfg.passSettleTicks) startPassPath(x, z);
            return;
        }
        // Baritone is driving now — do NOT submit inputs; just watch for arrival / path failure.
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
                // Out of bypass attempts. Don't kill the flight — fall back to the graceful emergency landing.
                warn(passRecovery ? "Could not get back onto the highway — emergency landing"
                                  : "Could not path past the obstacle — emergency landing");
                enterEmergencyLanding(EmergencyReason.BLOCKED);
                return;
            }
            startPassPath(x, z); // re-path further along the axis
        }
    }

    private void startPassPath(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        BARITONE.stop();
        passAttempts++;
        double[] d = travelUnit();
        double ahead = cfg.passAheadBlocks * passAttempts;
        double tx, tz;
        if (cfg.highway) {                 // re-center on the road line (through its anchor), past the obstacle
            double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
            double t = (x - ax) * d[0] + (z - az) * d[1];
            if (!Double.isNaN(passMinT)) ahead = Math.max(ahead, passMinT - t);
            tx = ax + (t + ahead) * d[0];
            tz = az + (t + ahead) * d[1];
        } else {                           // plain heading bounce: straight ahead from here
            tx = x + d[0] * ahead;
            tz = z + d[1] * ahead;
        }
        passTX = (int) Math.floor(tx);
        passTZ = (int) Math.floor(tz);
        // Tight goal radius so Baritone actually walks ONTO the centerline point (the old radius-9 let it stop up to 9
        // blocks off — often right back on the guardrail). Getting the bot fully back to center is the whole point.
        BARITONE.pathTo(new GoalNear(passTX, cfg.roadY, passTZ, 2));
        passPathing = true;
        passTicks = 0;
    }

    /** Unit travel direction: the road axis if in highway mode, else derived from the configured heading. */
    private double[] travelUnit() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.highway) return roadDir();
        double r = Math.toRadians(cfg.heading);
        return new double[]{ -Math.sin(r), Math.cos(r) };
    }

    /** True when following a DIAGONAL spawn highway (NE/SE/SW/NW) — the bounce holds a constant steep pitch there
     *  (low apex, Grim-accepted on the two-axis path) instead of the cardinal proportional dive. See EBOUNCE_LOG #17. */
    private boolean isDiagonalHighway() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.highway) return false;
        return switch (cfg.highwayDir) {
            case NE, SE, SW, NW -> true;
            default -> false;
        };
    }

    /** Unit direction of the current road: an explicit custom direction (roadDirX/Z) if set — for off-spawn roads —
     *  else the spawn-highway direction from {@code highwayDir}. */
    private double[] roadDir() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (cfg.roadDirX != 0 || cfg.roadDirZ != 0) {
            double len = Math.hypot(cfg.roadDirX, cfg.roadDirZ);
            return new double[]{ cfg.roadDirX / len, cfg.roadDirZ / len };
        }
        return highwayUnit(cfg.highwayDir);
    }

    /** Scans a small window around (x,y,z) for the actual local floor and returns the Y of its walkable surface, or
     *  {@code fallback} if nothing solid is found nearby (unloaded chunk, deep pit). A highway map entry without a
     *  surveyed {@code yLevel} (dug tunnels, mostly) only has the network's generic default to go on, which can be
     *  off by a block or two from the real floor — sampling where the bot is actually standing is exact instead. */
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

    /** Nearest alive hostile mob within {@code radius} blocks of (x,y,z), or null. Mirrors WhisperControl's
     *  protect-mode scan (KillAura's hostile table + a line-of-sight raycast so a mob in a side pocket/behind a
     *  wall of the tunnel doesn't falsely count as "in the way"). */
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

    /** Turns KillAura on to clear a hostile blocking the bounce — a no-op if it's already on (ours from a prior
     *  call, or the user's own setting; either way we don't touch/restore something we didn't enable). */
    private void engageBounceKillAura() {
        if (CONFIG.client.extra.killAura.enabled) return;
        CONFIG.client.extra.killAura.targetHostileMobs = true;
        CONFIG.client.extra.killAura.enabled = true;
        MODULE.get(KillAura.class).syncEnabledFromConfig();
        bounceKillAuraWeEnabledIt = true;
    }

    /** Restores KillAura to off, but only if {@link #engageBounceKillAura} was the one that turned it on. */
    private void disengageBounceKillAura() {
        if (!bounceKillAuraWeEnabledIt) return;
        CONFIG.client.extra.killAura.enabled = false;
        MODULE.get(KillAura.class).syncEnabledFromConfig();
        bounceKillAuraWeEnabledIt = false;
    }

    /** Equip a fresh elytra mid-air, then re-deploy + re-boost. The bot free-falls while the chestplate is swapped. */
    private void tickSwap(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        float yaw = desiredYaw(x, z);

        // GROUND SWAP (e-bounce): no altitude needed — land on the road, swap the fresh elytra in, resume bouncing.
        // 1) descend to the road (neutral input, gentle nose-down, NO jump so we don't re-launch); fall-flying clears
        //    on the ground touch. 2) once grounded + nearly stopped, swap the best spare into the chestplate slot
        //    (works from the hotbar OR main inventory). 3) back to BOUNCE — held-jump + in-tick redeploy relaunch the
        //    FRESH elytra. swapSlots is atomic (worn<->fresh) so the chestplate is never empty mid-swap.
        if (cfg.ebounce) {
            boolean onGround = BOT.isOnGround();
            double spd = haveLast ? Math.hypot(x - lastX, z - lastZ) * 20.0 : 0.0;
            if (!onGround) {                                  // glide down to the road first
                submitMove(false, false, false, false, yaw, 12f);
                if (++swapTicks > SWAP_REDEPLOY_TIMEOUT_TICKS * 2) { enterEmergencyLanding(); }
                return;
            }
            submitMove(false, false, false, false, yaw, 0f); // grounded: hold still while swapping
            if (spd > 2.0) return;                            // wait until settled so the inventory action is Grim-safe
            if (equipFreshElytraProgress()) {
                phase = Phase.BOUNCE;
                bounceStallTicks = 0;
                swapTicks = 0;
                info("Elytra swapped on the road — resuming bounce");
            } else if (++swapTicks > SWAP_EQUIP_TIMEOUT_TICKS) {
                if (!hasSpareElytra()) { enterEmergencyLanding(); return; }
                swapTicks = 0;                                // keep retrying
            }
            return;
        }

        if (!swapRedeploying) {
            boolean done = equipFreshElytraProgress();
            submitInput(false, false, yaw, 0f); // no elytra / not gliding — just hold heading while we fall
            if (heightAboveGround(x, y, z) < cfg.minSwapClearance / 2) { enterEmergencyLanding(); return; }
            if (done) {
                swapRedeploying = true;
                swapTicks = 0;
            } else if (++swapTicks > SWAP_EQUIP_TIMEOUT_TICKS) {
                if (!hasSpareElytra()) { enterEmergencyLanding(); return; }
                swapTicks = 0; // keep retrying (bounded overall by maxFlightTicks)
            }
            return;
        }

        // Re-deploy the freshly equipped elytra, then boost back up to speed.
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

    /**
     * Terrain-aware approach: steer toward a chosen landing spot (the target if it's open, otherwise the nearest
     * open flat ground near it), re-routing around terrain at flight level, and refusing to dive onto anything
     * between us and the spot (hold/climb over it instead — this is what stops it planting itself on a hill short
     * of the target). Only commits to landing once actually over the spot; Baritone finishes the last leg.
     */
    private void tickDescend(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!haveLandSpot || flightTicks % PROBE_INTERVAL == 0) computeLandSpot();
        float yaw = steerYaw(x, y, z);
        double horiz = horizDist(x, z, landX + 0.5, landZ + 0.5);
        int clearance = heightAboveGround(x, y, z);
        boolean overCap = speed * 20.0 >= cfg.maxSpeed;

        // Over the landing spot: drop straight in.
        if (horiz <= cfg.arriveRadius) {
            if (clearance <= 16) { phase = Phase.LAND; landTicks = 0; info("Over landing spot — landing"); return; }
            // Carrying excess altitude (the conservative glide ratio starts the descent early): above the soft floor
            // there is no terrain to hit (max y320), so dive HARD with a yaw spin — ignore the speed cap and shed
            // altitude fast while the spin keeps us over the spot. Below it, the speed-capped glide takes over.
            if (y > cfg.landDiveFloorY) {
                landSpinYaw += cfg.landSpinStep;
                if (landSpinYaw > 180f) landSpinYaw -= 360f;
                submitInput(false, false, landSpinYaw, cfg.landDivePitch);   // aggressive spiral dive, no speed cap
                return;
            }
            submitInput(false, false, yaw, overCap ? 0f : 28f);   // near terrain: glide down (steep but speed-capped)
            return;
        }

        // Still approaching: don't dive onto terrain in the way — hold/climb over it; re-route handles walls.
        int bump = glideCorridorBlock(x, y, z);
        boolean wallAhead = clearDistAhead(x, y, z, yaw, Math.min(cfg.lookAheadBlocks, 32)) < 12;
        float pitch;
        boolean wantFire;
        if (bump >= 0 || wallAhead) {
            pitch = -Math.max(10f, cfg.climbPitch * 0.5f);        // gentle climb to clear it
            wantFire = !overCap;
        } else {
            double drop = Math.max(0, y - landGroundY);
            float aim = (float) Math.toDegrees(Math.atan2(drop, Math.max(horiz, 1.0)));
            pitch = clampF(aim, cfg.glidePitch, 30f);             // controlled glide down toward the spot
            if (overCap) pitch = Math.min(pitch, 0f);
            wantFire = false;
        }
        wantFire = fireSpaced(wantFire);
        boolean fire = wantFire && heldIsFirework();
        if (wantFire && !fire) ensureFireworkHeld();
        if (fire) noteRocketFired();
        submitInput(false, fire, yaw, pitch);
    }

    /**
     * Helicopter landing, decoded from a Baritone elytra packet capture: brake horizontal speed to near zero
     * (nose up), then flutter near-level with a continuous yaw spin — the deployed elytra sinks ~3 b/s almost
     * vertically onto the spot, and the spin cancels any residual drift. Replaces the old 45° dive-in, which
     * built speed and overshot. The elytra stays deployed the whole way down (the capture sent zero re-deploys).
     */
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
        if (horizSpot > cfg.arriveRadius * 3 + 8) { phase = Phase.DESCEND; return; }  // drifted off — re-approach
        if (heightAboveGround(x, y, z) <= cfg.landCutClearance) BOT.stopFallFlying(); // low over the spot — drop in
        landSpinYaw += cfg.landSpinStep;
        if (landSpinYaw > 180f) landSpinYaw -= 360f;
        float pitch = speed * 20.0 > cfg.landBrakeSpeed
            ? -55f   // still moving — nose up to bleed speed (trades the last momentum for a little height)
            : -3f;   // near-stationary — flutter slightly nose-up; the elytra sinks straight down
        submitInput(false, false, landSpinYaw, pitch);
        if (++landTicks > LAND_TIMEOUT_TICKS) { BOT.stopFallFlying(); complete("landing timed out"); }
    }

    // --- terrain-aware approach, re-route, landing-spot search, and Baritone walk-in ---

    private void enterLandWalk() {
        phase = Phase.LANDWALK;
        baritoneStarted = false;
        landWalkTicks = 0;
        BARITONE.stop();
        info("Landed near target — walking in with Baritone");
    }

    /** Ground-path the final leg to the exact target. Handles targets that are covered, indoors, or underground. */
    private void tickLandWalk(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double horiz = horizDist(x, z, cfg.targetX + 0.5, cfg.targetZ + 0.5);
        if (horiz <= cfg.arriveRadius) { BARITONE.stop(); onArrivedAtGoal("walked to target"); return; }
        if (!baritoneStarted) {
            int rsq = Math.max(1, cfg.arriveRadius * cfg.arriveRadius);
            BARITONE.pathTo(new GoalNear(cfg.targetX, cfg.approxGroundY, cfg.targetZ, rsq));
            baritoneStarted = true;
            landWalkTicks = 0;
            return;
        }
        if (!BARITONE.isActive() || ++landWalkTicks > LANDWALK_TIMEOUT_TICKS) {
            BARITONE.stop();
            onArrivedAtGoal(horiz <= cfg.arriveRadius + 6 ? "walked near target" : "landed near target; could not walk the last leg");
        }
    }

    /**
     * Walk-out recovery: flying is not working HERE (terrain pocket, overhang, pin), so do what a human does —
     * settle, let Baritone ground-path toward the target, and take off again once there's open sky overhead.
     * Bounded legs and attempts; aborts when walking out repeatedly fails too.
     */
    private void enterWalkout(String why) {
        var pc = CACHE.getPlayerCache();
        // Chimney-trap breaker: repeated walkouts from ~the same spot mean the "cleared" spot isn't actually
        // flyable (vertical clearance, walls all around). Force the next leg to get DISTANCE before retakeoff.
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
        if (!baritoneStarted) {
            double[] u = unitToTarget(x, z);
            // Rotate the flee direction each failed leg — re-walking the same blocked line burned all 4
            // attempts in seconds when lava surrounded the first heading.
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
            // Aim the leg into the walkable mid-band: from a roof perch the way out is DOWN, from the
            // lava-sea level it is UP — walking 48 blocks at the bot's own Y is hopeless in both.
            int wy = Math.min(Math.max(MathHelper.floorI(y), 50), 95);
            BARITONE.pathTo(new GoalNear(wx, wy, wz, 12));
            baritoneStarted = true;
            walkoutTicks = 0;
            return;
        }
        walkoutTicks++;
        // Baritone is driving — no flight inputs. Once the spot is genuinely flyable, hand back to a fresh
        // takeoff: open sky ABOVE plus lateral room toward the target (a chimney passes a column-only check),
        // and — after repeated same-spot failures — real distance from the trap.
        if (walkoutTicks > 20 && !BOT.isFallFlying()
                && clearAboveCount(x, y, z) >= WALKOUT_OPEN_SKY
                && clearDistAhead(x, y + 2, z, desiredYaw(x, z), 8) >= 8
                && (!walkoutFar || horizDist(x, z, loopX, loopZ) > 24)) {
            BARITONE.stop();
            info("Walked clear (open sky above at {}, {}, {}) — taking off again", (int) x, (int) y, (int) z);
            lostEpisodes = 0;
            lostFlightTicks = 0;
            lostLogged = false;
            healthyTicks = 0;
            pinTicks = 0;
            takeoffTicks = 0;
            jumpToggle = false;
            baritoneStarted = false;
            phase = Phase.TAKEOFF;
            return;
        }
        // Give Baritone time to compute + start before judging the leg failed (instant `!isActive` on a
        // blocked heading used to burn every attempt within seconds).
        if ((walkoutTicks > 60 && !BARITONE.isActive()) || walkoutTicks > WALKOUT_TIMEOUT_TICKS) {
            baritoneStarted = false;  // leg ended without open sky — try a different direction
            if (++walkoutAttempts >= MAX_WALKOUT_ATTEMPTS)
                abort("could not walk clear of the terrain (after " + walkoutAttempts + " walk-out legs)");
        }
    }

    /** Unit XZ direction from here toward the configured target. */
    private double[] unitToTarget(double x, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double dx = cfg.targetX - x, dz = cfg.targetZ - z;
        double len = Math.hypot(dx, dz);
        if (len < 1) return new double[]{ 0, 1 };
        return new double[]{ dx / len, dz / len };
    }

    /**
     * Steering yaw toward the target/heading, re-routed around terrain at flight level. When the direct line is
     * blocked, fan candidate headings out to ±maxRerouteDeg and take the smallest deviation that's clear (or the
     * clearest if none is fully open). Throttled to every PROBE_INTERVAL ticks for a smooth, cheap turn.
     */
    private float steerYaw(double x, double y, double z) {
        float base = desiredYaw(x, z);
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.reroute || cfg.highway) return base; // highway has its own centerline tracking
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
                if (c >= look) { rerouteYaw = cand; haveReroute = true; return cand; } // clear, smallest deviation
                if (c > bestClear) { bestClear = c; bestYaw = cand; }
            }
        }
        rerouteYaw = bestYaw;
        haveReroute = true;
        return bestYaw;
    }

    /** Distance to the first solid terrain occupying the bot's flight level along {@code yaw}; {@code look} if clear/unknown. */
    /**
     * Blocks forward (along {@code yaw}) before the first UNLOADED chunk — the bot's effective "headlight" range. On
     * 2b2t only ~12 chunks load and they stream in slowly, so when flying fast this corridor is the real limit on how
     * far the bot can safely commit. Returns {@code look} if everything out to that distance is loaded.
     */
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
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return look; // can't see — treat as clear
            for (int dy = -1; dy <= 2; dy++) {
                var b = World.getBlock(bx, fy + dy, bz);
                if (!b.isAir() && !World.isWater(b)) return d;
            }
        }
        return look;
    }

    /**
     * Distance to the first terrain that pokes up through the straight glide line from the bot down to the landing
     * spot — the "scan ahead below the bot" needed so it doesn't plant itself on a hill short of the target. -1 = clear.
     */
    private int glideCorridorBlock(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        double dx = landX + 0.5 - x, dz = landZ + 0.5 - z;
        double horiz = Math.hypot(dx, dz);
        if (horiz < 2) return -1;
        double ux = dx / horiz, uz = dz / horiz;
        double slope = (y - landGroundY) / horiz; // blocks of descent per block forward to reach the spot
        int limit = (int) Math.min(horiz - 2, cfg.lookAheadBlocks);
        for (int d = 4; d <= limit; d += 4) {
            int bx = MathHelper.floorI(x + ux * d);
            int bz = MathHelper.floorI(z + uz * d);
            int top = columnTop(bx, bz);
            if (top == Integer.MIN_VALUE) continue; // unloaded — skip
            double glideY = y - slope * d;
            if (top + cfg.pathClearance > glideY) return d;
        }
        return -1;
    }

    /** Pick where to set down: the target if it's open clear ground, else the nearest open, flat, safe spot near it. */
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
        landX = tx; landZ = tz; landGroundY = cfg.approxGroundY; landIsTarget = false; // best effort; Baritone finishes
    }

    /** First open, flat landing column on the square ring at radius {@code rad} around (cx,cz); null if none. */
    private int[] scanRing(int cx, int cz, int rad) {
        for (int dx = -rad; dx <= rad; dx++) {
            for (int dz = -rad; dz <= rad; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != rad) continue; // ring perimeter only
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

    /** A column the bot can glide down onto: solid non-fluid top with 2 blocks of air above it. */
    private boolean isOpenLanding(int bx, int bz) {
        int top = columnTop(bx, bz);
        if (top == Integer.MIN_VALUE || top <= -64) return false;
        if (World.isFluid(World.getBlock(bx, top, bz))) return false; // no lava/water touchdown
        return World.getBlock(bx, top + 1, bz).isAir() && World.getBlock(bx, top + 2, bz).isAir();
    }

    /** Highest solid (non-air, non-fluid) block Y in a column. Integer.MIN_VALUE if the chunk isn't loaded. */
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
            // Report the ACTUAL reason: this used to hardcode "out of usable elytra", so a road-blocked bot with a
            // full-durability elytra reported an elytra failure and sent anyone reading the log down the wrong path.
            inGameAlertActivePlayer("<red>ElytraPilot EMERGENCY — " + emergencyReason.label + "; descending, please intervene");
            warn("EMERGENCY — {}", emergencyReason.label);
            emergencyAlerted = true;
        }
        float yaw = CACHE.getPlayerCache().getYaw();
        if (BOT.isFallFlying()) {
            submitInput(false, false, yaw, 25f);                  // glide down as gently as possible
        } else if (wornElytraDurability() > 0) {
            jumpToggle = !jumpToggle;                              // any elytra left? deploy it to slow the fall
            submitInput(jumpToggle, false, yaw, 0f);
        } else {
            submitInput(false, false, yaw, 0f);                   // nothing left — falling
        }
        if (!BOT.isFallFlying() && heightAboveGround(x, y, z) <= 2) {
            // Cancel the trip EITHER WAY: there is no usable elytra left, so any remaining leg would only re-arm
            // into another emergency. Worse, the road legs don't gate on leg success — NETHER_HW_FLYIN advances to
            // ACQUIRE on any finished flight and NETHER_HIGHWAY never checks at all, so a still-armed trip walks the
            // bot back onto the road and then stalls out its guard timer. The logout flag decides only whether we
            // ALSO disconnect.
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

    /**
     * Every totem pop is a LETHAL hit the bot just barely survived. More than the configured limit during one
     * flight means the situation is beyond what the pilot can fly out of (a lava pin killed the bot through 6
     * totems in 6 seconds) — abort, and optionally LOG OUT to preserve the bot and its kit where it stands.
     */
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
        // GOD-APPLE WITHER TANK: with a deep enchanted-golden-apple stock to heal back, a popped totem mid-escape is
        // not abort-worthy — leaving the area is the cure, and AutoEat keeps HP up. Keep flying while gapples remain
        // above the threshold; only once the stock runs low do the normal totem-pop limits bite.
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
        if (cfg.tripActive) {                       // kill the trip too, so nothing re-arms on reconnect
            cfg.tripActive = false;
            MODULE.get(ElytraTrip.class).syncEnabledFromConfig();
        }
        if (cfg.totemPopLogout) {
            Proxy.getInstance().disconnect("ElytraPilot: popped " + totemPops + " totems — emergency logout");
        }
    }

    /**
     * Called from CRUISE/DESCEND when the bot has fallen out of flight — onto land or into lava. This is the ONLY
     * takeover: the route-follower flies normally otherwise. Response is dead simple and what the user asked for —
     * deploy the elytra and fire rockets nearly straight UP, persistently, until the bot is flying again. No
     * Baritone pathing, no walkout: just punch up out of the lava/off the ground. The totem-pop abort+logout (on
     * repeated lethal hits) and the overall maxFlightTicks cap remain the only backstops.
     */
    private void handleLostFlight(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (wornElytraDurability() <= 2) {                       // a worn-out elytra can't relaunch
            if (cfg.swapElytra && hasSpareElytra()) { enterSwap(); return; }
            enterEmergencyLanding();                             // truly out of usable elytra — land + log out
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

        // SUBMERGED IN LAVA (head still under the surface): swim straight UP first — do NOT deploy and do NOT
        // fire here. Deploying the elytra while submerged makes the bot SINK, and a rocket fired while
        // submerged just detonates in place (it never propels a player who isn't validly gliding). Hold jump
        // only (swim up, +0.04/tick), no forward (forward skims the bot sideways through the lava). Once the
        // head clears the lava (high enough), the block below deploys THEN fires — in that order.
        if (inLava && headInLava(x, y, z)) {
            pinTicks = 0;                                        // swimming up IS progress — don't let the watchdog abort it
            submitMove(false, true, false, false, desiredYaw(x, z), cfg.relaunchPitchUp);
            return;
        }

        // OUT OF THE LAVA (on land, or airborne above the surface): now deploy the instant we're airborne and
        // fire rockets to climb/slide clear before we fall back in. Optimistic local deploy (same as takeoff) so the
        // rocket fires this tick rather than after the server metadata round-trip — otherwise we sink back in first.
        if (!onGround && !BOT.isFallFlying() && redeployCooldown <= 0) {
            BOT.deployElytra();
            redeployCooldown = cfg.bounceRedeployTicks;
        }
        boolean fire = BOT.isFallFlying() && heldIsFirework() && ticksSinceFire >= cfg.bounceRedeployTicks && setbackHoldTicks <= 0;
        if (!heldIsFirework()) ensureFireworkHeld();
        if (fire) noteRocketFired();
        jumpToggle = !jumpToggle;
        boolean jump = onGround || jumpToggle;                   // hop off the ground until airborne
        // OPEN SKY above (lava ocean / open ground): punch straight UP, no forward. CEILING (covered pocket):
        // slide FORWARD out from under the overhang instead of jamming up into the rock.
        boolean clearAbove = clearAboveCount(x, y, z) >= cfg.relaunchClearUp;
        float pitch = clearAbove ? cfg.relaunchPitchUp : cfg.relaunchPitch;
        boolean forward = !clearAbove;
        submitMove(forward, jump, forward, fire, desiredYaw(x, z), pitch);
    }

    /**
     * Elytra-wear management, shared by cruise + bounce. Returns true if it took over this tick. With a usable
     * spare: swap to the BEST (highest-durability) one once the worn drops to {@code elytraMinDurability} (climb
     * first if too low to safely drop flight). With NO usable spare: this is the last elytra — at
     * {@code lastElytraEmergencyDurability} dive to a safe landing + log out rather than fly it to breaking and fall.
     */
    private boolean manageElytraWear(double x, double y, double z, float yaw) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!cfg.swapElytra) return false;
        int wornDur = wornElytraDurability();
        if (wornDur <= 0) return false;                       // no elytra worn — lost-flight handles it
        if (hasSpareElytra()) {
            if (wornDur > cfg.elytraMinDurability) return false;  // still good; a spare is ready for when it isn't
            // BOUNCE: prefer the SEAMLESS 0-tick swap — if a fresh spare is in the hotbar, atomically swap it into the
            // chestplate (chestplate never empty -> fall-flying never breaks -> keep bouncing, no landing). Only if the
            // spare is in the main inventory (no atomic path) do we land-and-swap. This was the MISSING path: the bounce
            // sits ~1 block up, far below minSwapClearance, so the cruise swap below never fired and the bot kept
            // bouncing a dying elytra until it broke (canGlide fails -> setback trap).
            if (cfg.ebounce) {
                if (tryZeroTickElytraSwap()) return false;   // seamless hotbar swap — keep bouncing this tick
                enterSwap(); return true;                    // spare only in main inventory — land, swap, resume
            }
            // CRUISE: need altitude to drop flight and re-glide.
            if (heightAboveGround(x, y, z) >= cfg.minSwapClearance) { enterSwap(); return true; }
            boolean fire = heldIsFirework();                  // too low to drop flight for a swap: climb first
            if (!fire) ensureFireworkHeld(); else noteRocketFired();
            submitInput(false, fire, yaw, -35f);
            return true;
        }
        // No usable spare: the last elytra. Come down to a safe landing while it can still glide, then log out.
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

    /** Last-elytra / no-elytra failsafe: glide down to a landing and (per config) log out to preserve the bot. */
    private void enterEmergencyLanding() {
        enterEmergencyLanding(EmergencyReason.NO_ELYTRA);
    }

    /**
     * Graceful failsafe: glide down to a landing and (per config) log out. The logout is keyed to the REASON — a bot
     * that's out of elytra can't fly on and is better parked+logged out, while one that's merely blocked is still
     * airworthy and logging it out just strands it.
     */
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

    /**
     * RESUPPLY: settle on the road, then hand off to {@link Regear} in elytra-only refill mode (pull fresh elytras
     * from the kit shulker to the target count, dump spent ones back, NEVER touch the worn armor elytra), and resume
     * bouncing when Regear completes. Mirrors {@link ElytraTrip}'s GEAR_UP handoff. Regear drives movement while it
     * runs (place echest -> pull kit -> swap elytras -> break+return kit -> recover echest), so we submit NO input.
     */
    private void tickResupply(double x, double y, double z, double speed) {
        var cfg = CONFIG.client.extra.elytraPilot;
        var rg = MODULE.get(Regear.class);

        if (mendState != 0) { tickMend(); return; }   // Regear's done; throwing the bottles it pulled - see tickMend

        if (!resupplyStarted) {
            // Settle on the road first so Regear starts from a stable grounded state (it places an echest beside us).
            submitMove(false, false, false, false, desiredYaw(x, z), 0f);
            boolean settled = speed * 20.0 < 1.5 && BOT.isOnGround() && !BOT.isFallFlying();
            if (!settled && ++resupplyTicks < cfg.passSettleTicks) return;
            // Drive Regear for an ELYTRA-ONLY refill. Self-kill relocate is always forced off here (stay on the
            // highway) — it's not a kit attribute. The kit identity + equip flags come from the assigned ebounce
            // profile (pushProfile) when one is set, else the legacy hard-coded elytra-only overrides.
            savedRgSelfKillRelocate = CONFIG.client.extra.regear.selfKillRelocate;
            CONFIG.client.extra.regear.selfKillRelocate = false;
            var ebProfile = CONFIG.client.extra.kitProfile(cfg.ebounceKitProfile);
            if (ebProfile != null) {
                resupplyUsedProfile = true;
                rg.pushProfile(ebProfile);                    // shulker match + equipArmor/Elytra/offhandTotem/returnShulker
                rg.setElytraRefill(ebProfile.elytraOnly, ebProfile.elytraTarget);
            } else {
                resupplyUsedProfile = false;                  // legacy: never touch the worn elytra, return the emptied kit
                savedRgEquipElytra = CONFIG.client.extra.regear.equipElytra;
                savedRgEquipArmor = CONFIG.client.extra.regear.equipArmor;
                savedRgOffhandTotem = CONFIG.client.extra.regear.offhandTotem;
                CONFIG.client.extra.regear.equipElytra = false;
                CONFIG.client.extra.regear.equipArmor = false;
                CONFIG.client.extra.regear.offhandTotem = false;
                CONFIG.client.extra.regear.returnShulker = true;
                rg.setElytraRefill(true, cfg.resupplyElytraCount);
            }
            // While we're already sourcing from the echest, also pull XP bottles for a post-cycle Mending repair
            // IF the worn elytra actually has Mending and needs it — checked once here so a non-Mending elytra
            // never wastes a single bottle pull.
            rg.setMendBottleTarget(shouldMend() ? cfg.mendBottleCount : 0);
            CONFIG.client.extra.regear.enabled = true;
            rg.syncEnabledFromConfig();
            resupplyStarted = true;
            resupplyTicks = 0;
            return;
        }
        if (rg.isPaused()) {                 // no echest spot / no kit shulker / no silk pick
            restoreRegearConfig();
            warn("Elytra resupply failed (Regear paused — check the carried ender chest, a kit shulker, and a silk pickaxe).");
            enterEmergencyLanding();
            return;
        }
        if (rg.isComplete()) {
            restoreRegearConfig();
            // Regear never touches the worn elytra, so its durability/enchantments can't have changed since we
            // decided this at resupply start - recomputing here (rather than caching) is just simpler and just as
            // correct. Still grounded (Regear only just closed out), so this is the one guaranteed-stationary
            // window to throw bottles in.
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
        if (rg.isRelocating()) { resupplyTicks = 0; return; }   // (disabled here, but never time out a relocation)
        if (++resupplyTicks > 6000) {        // ~5 min hard guard against a hung cycle
            restoreRegearConfig();
            warn("Elytra resupply timed out — falling back to emergency landing.");
            enterEmergencyLanding();
        }
    }

    /** Restore the Regear config the resupply temporarily overrode, clear the elytra-refill mode, and disable Regear. */
    private void restoreRegearConfig() {
        var rcfg = CONFIG.client.extra.regear;
        var rg = MODULE.get(Regear.class);
        rg.popProfile();                              // profile path: restores identity + equip flags (idempotent no-op otherwise)
        rcfg.selfKillRelocate = savedRgSelfKillRelocate;
        if (!resupplyUsedProfile) {                   // legacy path: restore the equip flags it saved/overrode
            rcfg.equipElytra = savedRgEquipElytra;
            rcfg.equipArmor = savedRgEquipArmor;
            rcfg.offhandTotem = savedRgOffhandTotem;
        }
        rg.setElytraRefill(false, 0);
        rcfg.enabled = false;
        rg.syncEnabledFromConfig();
        resupplyStarted = false;
        resupplyUsedProfile = false;
    }

    // --- elytra swap mechanics ---

    /**
     * Issues at most one inventory action per call (and only when no inventory request is in flight) to move a
     * fresh elytra into the chestplate slot, re-reading the cache each time so every packet's slot prediction
     * is correct (Grim-safe). Returns true once the chestplate holds a fresh elytra and the cursor is empty.
     */
    private boolean equipFreshElytraProgress() {
        if (INVENTORY.hasActiveRequest()) return false; // let the previous action settle
        int best = findBestSpareElytraSlot();
        if (best < 0)                                   // no usable spare left — done iff a usable elytra is worn
            return isElytra(chestplate()) && wornElytraDurability() > CONFIG.client.extra.elytraPilot.freshElytraMinDurability;
        int spareDur = remainingDurability(CACHE.getPlayerCache().getPlayerInventory().get(best));
        if (isElytra(chestplate()) && wornElytraDurability() >= spareDur) return true; // already wearing the best
        // ONE reliable swap: best spare <-> the chestplate armour slot — the exact path Regear uses to equip the
        // flight elytra (swapSlots(invSlot, 6)). Replaces the old pick-up / click-armour-slot / stash cursor dance,
        // which failed to seat the elytra into the armour slot mid-air (the worn one stayed; the bot fell).
        submitInvAction(InventoryActionMacros.swapSlots(best, CHESTPLATE_SLOT).toArray(new InventoryAction[0]));
        return false;
    }

    /**
     * TRUE 0-tick elytra swap for the bounce: if a fresh spare is in the HOTBAR, atomically swap it into the chestplate
     * with a single MOVE_TO_HOTBAR_SLOT packet (the hotbar-number-key swap). The chestplate is never empty for even one
     * tick, so fall-flying never breaks and the bounce continues seamlessly — no landing. Only a HOTBAR swap is atomic;
     * a main-inventory swap is 3 left-clicks that leave the chestplate empty mid-swap (drops the bot), so spares that
     * are only in the main inventory take the land-and-swap path instead. Returns true if a fresh hotbar spare exists
     * (caller keeps bouncing); the swap self-guards on an in-flight request and a non-empty cursor.
     */
    private boolean tryZeroTickElytraSwap() {
        int h = findFreshElytraHotbar();             // 36-44 holding durability > freshElytraMinDurability
        if (CONFIG.client.extra.elytraPilot.bounceDebug)
            info("[swap] 0-tick check: hotbarSpare=" + h + " chestIsElytra=" + isElytra(chestplate()) + " invBusy=" + INVENTORY.hasActiveRequest());
        if (h < 0) return false;
        if (!isElytra(chestplate())) return false;   // need the worn elytra present to swap OUT (atomic exchange)
        if (!INVENTORY.hasActiveRequest()) {
            submitInvAction(new MoveToHotbarSlot(0, CHESTPLATE_SLOT, MoveToHotbarAction.from(h - 36)));
            if (CONFIG.client.extra.elytraPilot.bounceDebug) info("[swap] 0-tick SUBMITTED MoveToHotbarSlot chest<->hotbar" + (h - 36));
        }
        return true;                                 // fresh hotbar spare available -> stay airborne, swap is seamless
    }

    private boolean needsElytraSwap() {
        return wornElytraDurability() <= CONFIG.client.extra.elytraPilot.elytraMinDurability;
    }

    private boolean hasSpareElytra() {
        return findBestSpareElytraSlot() >= 0;
    }

    /** Count of usable spare elytras (slots 9-44, durability > freshElytraMinDurability) — for swap diagnostics. */
    private int countSpareElytras() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int s = 9; s <= 44; s++) if (isFreshElytra(inv.get(s))) n++;
        return n;
    }

    /** Inventory slot (9-44) of the HIGHEST-durability usable spare elytra (durability > freshElytraMinDurability),
     *  or -1 if none — so the swap always equips the best spare first and works down to the slightly-used ones. */
    private int findBestSpareElytraSlot() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int best = -1, bestDur = CONFIG.client.extra.elytraPilot.freshElytraMinDurability; // exclusive floor (hard cap)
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

    /** Worth a mend attempt: the worn elytra IS an elytra, has Mending, and is below the repair floor. Gates a
     *  single bottle from ever being pulled/thrown at a non-Mending elytra, since vanilla Mending would just
     *  ignore it. */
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

    /** Inventory slot (9-44) of the most-damaged carried SPARE elytra that's Mending-enchanted and below the
     *  repair floor, or -1 if none qualifies. Picks the WORST (not best) durability — the opposite of
     *  {@link #findBestSpareElytraSlot}, since this drives repair rather than equip-selection; a fresh spare
     *  naturally never qualifies (it's above the floor), so there's no overlap with the emergency-swap pool. */
    private int findMendableSpareElytraSlot() {
        var cfg = CONFIG.client.extra.elytraPilot;
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int worst = -1, worstDur = cfg.mendDurabilityThreshold;   // exclusive ceiling - must be BELOW this to bother
        for (int s = 9; s <= 44; s++) {
            ItemStack it = inv.get(s);
            if (!isElytra(it) || !hasMending(it)) continue;
            int d = remainingDurability(it);
            if (d < worstDur) { worstDur = d; worst = s; }
        }
        return worst;
    }

    /**
     * Runs the post-resupply Mending burst in three sub-steps: (0) once, optionally borrow the offhand for a
     * damaged spare elytra (see {@link #mendSpareElytraOffhand} in the doc), (1) throw the XP bottles Regear
     * pulled, one at a time, at the bot's own feet — Mending repairs whatever's worn/held/offhand automatically
     * (server-side) as the orbs are collected — (2) if the offhand was borrowed, swap the spare back out and
     * restore AutoTotem before actually resuming the bounce. Runs only from the guaranteed-stationary window
     * right after Regear completes (see the {@code rg.isComplete()} branch in {@link #tickResupply});
     * {@code mendState != 0} routes every subsequent tick here until {@link #finishMend} is reached. Never fails
     * the resupply — out of bottles, a throw that won't register, or the timeout just cut the attempt short and
     * resume bouncing (after restoring the offhand, if borrowed) with whatever durability was reached.
     */
    private void tickMend() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (mendSubStep != 2 && ++mendTicks > cfg.mendTimeoutTicks) { mendSubStep = 2; mendRestoreSubmitted = false; return; }

        switch (mendSubStep) {
            case 0 -> {   // one-time setup: borrow the offhand for a damaged Mending spare, if configured + safe
                if (!cfg.mendSpareElytraOffhand
                    || CACHE.getPlayerCache().getThePlayer().getHealth() < cfg.mendMinHealthToBorrowOffhand) {
                    mendSubStep = 1; return;                            // not attempting this cycle
                }
                int spare = findMendableSpareElytraSlot();
                if (spare == -1) { mendSubStep = 1; return; }           // no damaged Mending spare to bother with
                if (INVENTORY.hasActiveRequest()) return;               // wait for room, retry next tick
                mendAutoTotemWasEnabled = CONFIG.client.extra.autoTotem.enabled;
                CONFIG.client.extra.autoTotem.enabled = false;
                MODULE.get(AutoTotem.class).syncEnabledFromConfig();
                submitInvAction(new MoveToHotbarSlot(spare, MoveToHotbarAction.OFF_HAND));
                mendOffhandSlot = spare;
                mendOffhandBorrowed = true;
                mendSubStep = 1;
            }
            case 1 -> {   // throw loop
                if (mendSpacing > 0) return;         // pacing between throws (decremented once per tick above)
                int bottles = countItem(ItemRegistry.EXPERIENCE_BOTTLE.id());
                if (bottles <= 0) { mendSubStep = 2; mendRestoreSubmitted = false; return; }
                if (!ensureHeld(ItemRegistry.EXPERIENCE_BOTTLE.id())) return;   // still selecting the bottle - wait
                float yaw = CACHE.getPlayerCache().getYaw();
                if (mendThrowArmed) {
                    if (countItem(ItemRegistry.EXPERIENCE_BOTTLE.id()) < bottles) {   // count dropped -> it landed
                        submitInput(false, false, yaw, cfg.mendThrowPitch);           // release
                        mendThrowArmed = false;
                        mendBottlesThrown++;
                        mendThrowTries = 0;
                        mendSpacing = cfg.mendThrowSpacingTicks;                      // let the orb + level packet land
                        return;
                    }
                    if (++mendThrowTries >= 10) {                                    // didn't register - re-arm next tick
                        submitInput(false, false, yaw, cfg.mendThrowPitch);
                        mendThrowArmed = false;
                        return;
                    }
                    submitInput(false, true, yaw, cfg.mendThrowPitch);               // keep pressing until it throws
                    return;
                }
                mendThrowTries = 0;
                submitInput(false, true, yaw, cfg.mendThrowPitch);
                mendThrowArmed = true;
            }
            default -> {   // restoring the offhand (if borrowed), then finish
                if (mendOffhandBorrowed) {
                    if (!mendRestoreSubmitted) {
                        if (INVENTORY.hasActiveRequest()) return;      // wait for room, retry next tick
                        submitInvAction(new MoveToHotbarSlot(mendOffhandSlot, MoveToHotbarAction.OFF_HAND));  // same call - swaps back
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

    /** Remaining durability of a stack (MAX_DAMAGE - DAMAGE). Non-damageable items count as unlimited. */
    private int remainingDurability(ItemStack s) {
        var data = ItemRegistry.REGISTRY.get(s.getId());
        if (data == null) return 0;
        Integer maxDamage = data.components().get(DataComponentTypes.MAX_DAMAGE);
        if (maxDamage == null) return Integer.MAX_VALUE;
        Integer damage = s.getDataComponentsOrEmpty().get(DataComponentTypes.DAMAGE);
        return maxDamage - (damage == null ? 0 : damage);
    }

    // --- control + sensing helpers ---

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

    /** Re-engage the elytra (the bounce re-deploy). Same packet Bot.java sends on auto-deploy. */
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
            // Pure-pursuit along a road centerline through its anchor (0,0 for spawn highways): project the bot onto
            // the road, then aim at a point further along it. Heads down the road AND corrects drift back to center.
            double[] d = roadDir();
            double ax = cfg.roadAnchorX, az = cfg.roadAnchorZ;
            double t = (x - ax) * d[0] + (z - az) * d[1];    // how far along the road we are
            double look = laneLook > 0 ? laneLook : cfg.highwayLookahead;
            // lane: offset to the right of travel (perpendicular -d.z, d.x); 0 = the centerline
            double aimX = ax + (t + look) * d[0] - laneOffset * d[1];
            double aimZ = az + (t + look) * d[1] + laneOffset * d[0];
            return (float) Math.toDegrees(Math.atan2(-(aimX - x), aimZ - z));
        }
        if (!cfg.hasTarget) return cfg.heading;
        double dx = cfg.targetX - x;
        double dz = cfg.targetZ - z;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    /** Unit direction vector (dx, dz) of a nether highway. MC: +X=east, +Z=south. Diagonals normalised. */
    private double[] highwayUnit(HighwayDir d) {
        final double s = 0.7071067811865476; // 1/sqrt(2)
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
            if (!World.isChunkLoadedChunkPos(bx >> 4, bz >> 4)) return false; // unknown ahead — fly straight
            for (int dy = 0; dy <= 2; dy++) {
                var b = World.getBlock(bx, fy + dy, bz);
                if (!b.isAir() && !World.isWater(b)) return true;
            }
        }
        return false;
    }

    /** Blocks of clear air directly below the bot before the first solid/ground (capped scan). */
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

    /**
     * Straight-line clearance check through LOADED chunks only — unloaded chunks count as clear, because the
     * bot can only ever collide with loaded terrain (the native route handles the unloaded world). Steps the
     * segment at ~1-block intervals; lava counts as blocked (never aim a flight line through it).
     */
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
        if (slot < 0) { refillFireworkToHotbar(); return; } // none in the hotbar — pull a stack down from the inventory
        int hotbarIdx = slot - 36;
        if (hotbarIdx == CACHE.getPlayerCache().getHeldItemSlot()) return;
        if (INVENTORY.hasActiveRequest()) return;
        submitInvAction(new SetHeldItem(hotbarIdx));
    }

    /** Move a firework stack from the main inventory into a hotbar slot. Supports multiple stacks (grabs the next one). */
    private void refillFireworkToHotbar() {
        if (INVENTORY.hasActiveRequest()) return;
        int m = findMainInvFirework();
        if (m < 0) return; // genuinely out of fireworks everywhere
        int button = findEmptyHotbarButton();
        if (button < 0) button = CACHE.getPlayerCache().getHeldItemSlot(); // no empty hotbar slot — swap into the held one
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

    /** Fireworks present anywhere the bot can use them (hotbar now, or inventory it can refill from). */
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

    // ============================== pitstop / goal stop action ==============================
    // A shared grounded routine — optionally anchor a respawn point (bed in the overworld, glowstone-charged
    // respawn anchor in the nether), then optionally log out with an OPTIONAL relogin timer — driven from two
    // trigger points: the intermediate PITSTOP geofence (below) and the flight's ultimate GOAL arrival
    // (onArrivedAtGoal for a standalone flight; ElytraTrip.finish() -> runGroundedStop for a trip).

    /** Convenient bed item ids (any colour counts as a placeable bed). */
    private static final int[] BED_IDS = {
        ItemRegistry.WHITE_BED.id(), ItemRegistry.ORANGE_BED.id(), ItemRegistry.MAGENTA_BED.id(),
        ItemRegistry.LIGHT_BLUE_BED.id(), ItemRegistry.YELLOW_BED.id(), ItemRegistry.LIME_BED.id(),
        ItemRegistry.PINK_BED.id(), ItemRegistry.GRAY_BED.id(), ItemRegistry.LIGHT_GRAY_BED.id(),
        ItemRegistry.CYAN_BED.id(), ItemRegistry.PURPLE_BED.id(), ItemRegistry.BLUE_BED.id(),
        ItemRegistry.BROWN_BED.id(), ItemRegistry.GREEN_BED.id(), ItemRegistry.RED_BED.id(),
        ItemRegistry.BLACK_BED.id()
    };

    /**
     * Pitstop geofence: while airborne in a flying phase, if the bot comes within {@code pitstopRadius} of the
     * armed pitstop coordinate (in the matching dimension) and it hasn't fired yet, divert to land there and run
     * the stop action. The consumed flag (persisted in config) keeps it from re-firing the instant the bot
     * relogs in inside the geofence; it clears once the bot is back out of range.
     */
    private void checkPitstopGeofence(double x, double y, double z) {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (!(cfg.pitstopLogout || cfg.pitstopSetSpawn) || !cfg.pitstopArmed) return;
        if (phase != Phase.CRUISE && phase != Phase.DESCEND && phase != Phase.BOUNCE
                && phase != Phase.HOP && phase != Phase.PASS && phase != Phase.REROUTE) return;
        if (cfg.pitstopInNether != inNether()) return;                       // wrong dimension for this pitstop
        boolean inside = horizDist(x, z, cfg.pitstopX, cfg.pitstopZ) <= cfg.pitstopRadius;
        if (cfg.pitstopConsumed) {
            if (!inside) cfg.pitstopConsumed = false;                        // left the geofence — re-arm for a later pass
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

    /**
     * Bring the bot down at the pitstop coordinate (NOT {@code cfg.target}, so a concurrent trip's per-leg target
     * updates are untouched): glide in horizontally, spiral-dive off excess altitude over the spot, then flutter
     * down. On a settled landing, run the stop action with the pitstop options.
     */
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
        if (horiz > cfg.arriveRadius) {                                   // approach: glide toward the spot, descending
            float aim = (float) Math.toDegrees(Math.atan2(Math.max(0, clearance), Math.max(horiz, 1.0)));
            float pitch = clampF(aim, cfg.glidePitch, 30f);
            submitInput(false, false, yaw, overCap ? Math.min(pitch, 0f) : pitch);
        } else if (clearance > 16) {                                     // over the spot but high — spiral dive
            landSpinYaw += cfg.landSpinStep;
            if (landSpinYaw > 180f) landSpinYaw -= 360f;
            submitInput(false, false, landSpinYaw, cfg.landDivePitch);
        } else {                                                          // low over the spot — helicopter down
            if (clearance <= cfg.landCutClearance) BOT.stopFallFlying();
            landSpinYaw += cfg.landSpinStep;
            if (landSpinYaw > 180f) landSpinYaw -= 360f;
            submitInput(false, false, landSpinYaw, speed * 20.0 > cfg.landBrakeSpeed ? -55f : -3f);
        }
        if (++landTicks > LAND_TIMEOUT_TICKS) BOT.stopFallFlying();        // timed out — drop the elytra, settle next tick
    }

    /** Goal arrival for a STANDALONE flight (a trip drives the goal stop via {@link #runGroundedStop} from finish()). */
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

    /** Public entry for {@link ElytraTrip#finish}: run the grounded stop action at the trip's ultimate destination. */
    public void runGroundedStop(boolean logout, boolean setSpawn, int relogMinutes, boolean relogOnSpawnFail) {
        CONFIG.client.extra.elytraPilot.enabled = true;
        syncEnabledFromConfig();                                           // ensure the tick handler is registered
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

    /** Grounded step machine: optionally set spawn, then finish (log out / continue). */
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

    /** Nether: place a respawn anchor, charge it with glowstone (>=1), then click it to set spawn. */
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
                spawnStep = 1; actPlaceDelay = 12;   // let the placement confirm in the block cache before verifying
            }
            case 1 -> {
                if (World.getBlock(spawnFootX, spawnFootY, spawnFootZ).isAir()) { failSpawn("anchor didn't place"); return; }
                if (!ensureHeld(ItemRegistry.GLOWSTONE.id())) return;
                BOT.getInteractions().ghostUseItemOn(spawnFootX, spawnFootY, spawnFootZ, Direction.UP, Hand.MAIN_HAND); // charge
                spawnStep = 2; actPlaceDelay = 8;    // let the charge register before the set-spawn click
            }
            default -> {
                if (!holdInert(ItemRegistry.GLOWSTONE.id())) return;       // non-glowstone in hand -> the click SETS spawn
                BOT.getInteractions().ghostUseItemOn(spawnFootX, spawnFootY, spawnFootZ, Direction.UP, Hand.MAIN_HAND);
                info("Respawn anchor charged + spawn set at " + spawnFootX + ", " + spawnFootY + ", " + spawnFootZ + ".");
                inGameAlertActivePlayer("<green>ElytraPilot: respawn anchor set.");
                actStep = 2;
            }
        }
    }

    /** Overworld: place a bed in front of the bot, then click it to set spawn (a bed click sets spawn even by day). */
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
                spawnStep = 1; actPlaceDelay = 12;   // let the placement confirm in the block cache before verifying
            }
            default -> {
                if (World.getBlock(spawnFootX, spawnFootY, spawnFootZ).isAir()) { failSpawn("bed didn't place"); return; }
                if (!holdInert(placedBedId)) return;                       // non-bed in hand -> the click SETS spawn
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
        actStep = 2;                                                       // best-effort — proceed to the logout/finish decision
    }

    /** Log out (+ optional relogin) or, for a spawn-set-only pitstop, resume the flight toward the goal. */
    private void finishStopAct() {
        var cfg = CONFIG.client.extra.elytraPilot;
        if (actIsPitstop) cfg.pitstopConsumed = true;
        if (actLogout) {
            // <= 0 timer = stay logged out; a failed spawn-set with relogOnSpawnFail off also stays out.
            boolean skipRelog = actRelogMinutes <= 0 || (actSpawnFailed && !actRelogOnSpawnFail);
            String tag = actIsPitstop ? "pitstop" : "goal";
            Proxy.getInstance().disconnect(PITSTOP_DISCONNECT);            // non-reconnectable: we schedule our own relogin
            if (!skipRelog) {
                MODULE.get(AutoReconnect.class).scheduleAutoReconnect(actRelogMinutes * 60);
                complete(tag + " — logged out, back in " + actRelogMinutes + "m", true);
            } else {
                complete(tag + " — logged out, staying out for a manual relogin", true);
            }
        } else if (actIsPitstop) {
            info("Pitstop spawn set — resuming flight to the goal.");
            beginFlight();                                                 // re-arm + climb back out toward the goal
        } else {
            complete("goal — spawn set", true);
        }
    }

    /** First inventory bed item id (any colour), or -1 if none. */
    private int findBedItemId() {
        for (int id : BED_IDS) if (countItem(id) > 0) return id;
        return -1;
    }

    /** An adjacent air cell with solid ground beneath, for a single-block (anchor) placement; null if none. */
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

    /** Minecraft horizontal facing from yaw: 0=+Z(S), 90=-X(W), 180=-Z(N), 270=+X(E). */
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

    /** True once {@code itemId} is in the main hand; otherwise kicks off a select/move and returns false. */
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

    /** Hold any item that is NOT {@code avoidId} (prefer an empty hand) so a block click triggers the block's use
     *  (set spawn) rather than placing/charging. Returns true once held; false while selecting. */
    private boolean holdInert(int avoidId) {
        var pc = CACHE.getPlayerCache();
        var inv = pc.getPlayerInventory();
        ItemStack held = inv.get(36 + pc.getHeldItemSlot());
        if (isEmpty(held) || held.getId() != avoidId) return true;
        if (INVENTORY.hasActiveRequest()) return false;
        for (int s = 36; s <= 44; s++) if (isEmpty(inv.get(s))) { submitInvAction(new SetHeldItem(s - 36)); return false; }
        for (int s = 36; s <= 44; s++) { ItemStack it = inv.get(s); if (!isEmpty(it) && it.getId() != avoidId) { submitInvAction(new SetHeldItem(s - 36)); return false; } }
        return true; // whole hotbar is the avoid item — proceed anyway
    }

    private void complete(String why) {
        complete(why, true);
    }

    private void complete(String why, boolean success) {
        phase = Phase.DONE;
        lastFlightSuccess = success;
        endDetour();                 // a flight can end mid-detour (emergency landing) — never leave the target clobbered
        BARITONE.stop();
        inGameAlertActivePlayer("<green>ElytraPilot: " + why);
        info("Flight complete: " + why);
    }

    private void abort(String why) {
        phase = Phase.DONE;
        lastFlightSuccess = false;
        endDetour();
        BARITONE.stop();
        inGameAlertActivePlayer("<red>ElytraPilot aborted: " + why);
        warn("Aborted: " + why);
    }
}
