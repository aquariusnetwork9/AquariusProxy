package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.event.client.ClientDeathEvent;
import com.aquarius.feature.elytra.Route;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.dimension.DimensionRegistry;
import com.aquarius.module.api.Module;
import com.aquarius.util.config.Config.Client.Extra.ElytraPilot.HighwayDir;
import com.aquarius.util.config.ConfigLoans;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;

public class ElytraTrip extends Module implements Job {

    private enum Phase {
        IDLE,
        GEAR_UP,
        OW_DIRECT,
        ENTER_NETHER,
        NETHER_HW_FLYIN,
        NETHER_HW_ACQUIRE,
        NETHER_HIGHWAY,
        NETHER_OPEN,
        NETHER_DEST,
        NETHER_SEEK_EXIT,
        OWR_EXIT,
        OWR_TRAVEL,
        OWR_ENTER,
        FINAL_APPROACH,
        DONE,
        FAILED
    }

    private static final double NETHER_SCALE = 8.0;
    private static final int THROTTLE_TICKS = 20;
    private static final int PORTAL_GUARD_TICKS = 3600;
    private static final int HIGHWAY_GUARD_TICKS = 24000;
    private static final int GEAR_GUARD_TICKS = 3600;
    private static final int ACQUIRE_GUARD_TICKS = 6000;
    private static final double HW_S = 0.7071067811865476;
    private static final int HW_CENTER_TOL = 3;
    private static final int HW_ACQUIRE_RANGE_SQ = 4;

    private Phase phase = Phase.IDLE;
    private int tickCtr;
    private int guardTicks;
    private int graceTicks;
    private boolean legStarted;
    private boolean gearStarted;
    private boolean savedEquipElytra;
    private boolean gearUsedProfile;
    private HighwayDir chosenDir;

    private int owrNetherX, owrNetherZ;
    private Phase owrResumePhase = Phase.IDLE;
    private boolean portalBuildTried;

    private Route activeRoute;
    private int legIndex;
    private double objX, objZ;
    private double lineAx, lineAz;
    private double lineDx, lineDz;

    @Override
    public String jobName() { return "Trip"; }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.elytraPilot.tripActive;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, e -> {
                if (CONFIG.client.extra.elytraPilot.tripActive && CONFIG.client.extra.elytraPilot.tripStartOnConnect) {
                    info("Bot entered the world with an armed trip — starting it.");
                    armTrip();
                } else { phase = Phase.IDLE; legStarted = false; }
            }),
            of(ClientBotTick.Stopped.class, e -> { phase = Phase.IDLE; legStarted = false; }),
            of(ClientDeathEvent.class, e -> {
                if (phase == Phase.GEAR_UP && CONFIG.client.extra.regear.selfKillRelocate) return;
                if (phase != Phase.IDLE && phase != Phase.DONE && phase != Phase.FAILED)
                    abort("bot died — trip cancelled (it respawned at its bed/spawn; gear is at the death point)");
            })
        );
    }

    @Override
    public void onEnable() {
        armTrip();
    }

    private void armTrip() {
        var cfg = CONFIG.client.extra.elytraPilot;
        guardTicks = 0;
        graceTicks = 0;
        legStarted = false;
        gearStarted = false;
        if (!cfg.tripActiveRoute.isBlank()) {
            Route r = cfg.tripRoutes.get(cfg.tripActiveRoute);
            if (r != null) { armRoute(r); return; }
            warn("Armed route '{}' not found — falling back to a coord trip.", cfg.tripActiveRoute);
            cfg.tripActiveRoute = "";
        }
        activeRoute = null;
        resetCustomLine();
        if (cfg.tripGearUp && !FlightGear.ready()) {
            phase = Phase.GEAR_UP;
            info("Trip: pre-flight check not satisfied — gearing up first.\n{}", FlightGear.report());
            return;
        }
        decideStartPhase();
    }

    private void armRoute(Route r) {
        var cfg = CONFIG.client.extra.elytraPilot;
        activeRoute = r;
        legIndex = 0;
        guardTicks = 0; graceTicks = 0; legStarted = false; gearStarted = false; chosenDir = null;
        resetCustomLine();
        cfg.tripTargetX = r.destX(); cfg.tripTargetY = r.destY(); cfg.tripTargetZ = r.destZ();
        cfg.tripTargetIsNether = false;
        if (r.legs().isEmpty()) { abort("route '" + r.id() + "' has no legs — add some with `fly trip route leg`"); return; }
        info("Route '{}': {} leg(s), ending {}.", r.id(), r.legs().size(),
            r.endInNether() ? "in the nether" : "overworld via a portal");
        if (cfg.tripGearUp && !FlightGear.ready()) {
            phase = Phase.GEAR_UP;
            info("Route: pre-flight check not satisfied — gearing up first.\n{}", FlightGear.report());
            return;
        }
        decideRouteStart();
    }

    private void decideStartPhase() {
        if (activeRoute != null) { decideRouteStart(); return; }
        var cfg = CONFIG.client.extra.elytraPilot;
        guardTicks = 0;
        graceTicks = 0;
        legStarted = false;
        chosenDir = null;
        if (cfg.tripTargetIsNether) {
            phase = inNether() ? Phase.NETHER_DEST : Phase.ENTER_NETHER;
            info("Trip: nether destination {}, {} — {}.", cfg.tripTargetX, cfg.tripTargetZ,
                inNether() ? "flying there" : "entering the nearest portal first");
            return;
        }
        double dist = FlightGear.directLegDistance();
        if (inOverworld() && dist <= cfg.spawnRegionRadius) {
            phase = Phase.OW_DIRECT;
            info("Trip: {}, {} is {}b from the bot (within the {}b direct radius) — flying overworld-direct.",
                cfg.tripTargetX, cfg.tripTargetZ, (long) dist, cfg.spawnRegionRadius);
        } else {
            phase = Phase.ENTER_NETHER;
            info("Trip: {}, {} — routing via the nether (nether target {}, {}).",
                cfg.tripTargetX, cfg.tripTargetZ,
                Math.round(cfg.tripTargetX / NETHER_SCALE), Math.round(cfg.tripTargetZ / NETHER_SCALE));
        }
    }

    private void decideRouteStart() {
        guardTicks = 0; graceTicks = 0; legStarted = false;
        if (inNether()) {
            beginLeg(0);
        } else {
            phase = Phase.ENTER_NETHER;
            info("Route '{}': entering the nether first.", activeRoute.id());
        }
    }

    @Override
    public void onDisable() {
        phase = Phase.IDLE;
        legStarted = false;
        if (gearStarted) {
            gearStarted = false;
            restoreRegearConfig();
            CONFIG.client.extra.regear.enabled = false;
            MODULE.get(Regear.class).syncEnabledFromConfig();
        }
        elytra().endFlight();
        BARITONE.stop();
        clearRouteState();
    }

    private void onTick(final ClientBotTick event) {
        if (phase == Phase.IDLE || phase == Phase.DONE || phase == Phase.FAILED) return;
        if (++tickCtr % THROTTLE_TICKS != 0) return;
        try {
            var cfg = CONFIG.client.extra.elytraPilot;
            switch (phase) {
                case GEAR_UP          -> tickGearUp();
                case OW_DIRECT        -> tickOwDirect(cfg.tripTargetX, cfg.tripTargetZ);
                case ENTER_NETHER     -> tickEnterNether();
                case NETHER_HW_FLYIN  -> tickNetherHwFlyin(cfg);
                case NETHER_HW_ACQUIRE -> tickNetherHwAcquire(cfg);
                case NETHER_HIGHWAY   -> tickNetherHighway(cfg);
                case NETHER_OPEN      -> tickNetherOpen(cfg);
                case NETHER_DEST      -> tickNetherDest(cfg);
                case NETHER_SEEK_EXIT -> tickNetherSeekExit();
                case OWR_EXIT         -> tickOwrExit();
                case OWR_TRAVEL       -> tickOwrTravel();
                case OWR_ENTER        -> tickOwrEnter();
                case FINAL_APPROACH   -> tickFinalApproach(cfg.tripTargetX, cfg.tripTargetZ);
                default               -> { }
            }
        } catch (final Exception e) {
            error("Trip planner error", e);
            abort("internal error");
        }
    }

    private void tickGearUp() {
        var rg = MODULE.get(Regear.class);
        if (FlightGear.ready()) {
            if (gearStarted) { restoreRegearConfig(); gearStarted = false; }
            info("Pre-flight check passed — starting the trip.");
            decideStartPhase();
            return;
        }
        if (!gearStarted) {
            var flProfile = CONFIG.client.extra.kitProfile(CONFIG.client.extra.elytraPilot.flightKitProfile);
            if (flProfile != null) {
                gearUsedProfile = true;
                rg.pushProfile(flProfile);
            } else {
                gearUsedProfile = false;
                ConfigLoans.take("trip", "client.extra.regear", CONFIG.client.extra.regear, "equipElytra");
                savedEquipElytra = CONFIG.client.extra.regear.equipElytra;
                CONFIG.client.extra.regear.equipElytra = true;
            }
            CONFIG.client.extra.regear.enabled = true;
            Jobs.partOf(rg, jobName());
            rg.setFlightRefill(true);
            rg.syncEnabledFromConfig();
            gearStarted = true;
            guardTicks = 0;
            info("Pre-flight: gear missing — running Regear to top up from the ender chest.\n{}", FlightGear.report());
            return;
        }
        if (rg.isPaused()) {
            restoreRegearConfig(); gearStarted = false;
            var gear = Jobs.last(rg);
            abort("gear-up failed: " + (gear == null || gear.reason().isEmpty() ? "Regear could not kit up" : gear.reason())
                + " (check the ender chest + a kit shulker named per `regear name`).\n" + FlightGear.report());
            return;
        }
        if (rg.isComplete()) {
            restoreRegearConfig(); gearStarted = false;
            if (FlightGear.ready()) decideStartPhase();
            else abort("gear-up finished but the kit was short. Still missing:\n" + FlightGear.report());
            return;
        }
        if (rg.isRelocating()) { guardTicks = 0; return; }
        if ((guardTicks += THROTTLE_TICKS) > GEAR_GUARD_TICKS) {
            restoreRegearConfig(); gearStarted = false;
            abort("gear-up timed out");
        }
    }

    private void restoreRegearConfig() {
        var rg = MODULE.get(Regear.class);
        rg.popProfile();
        if (!gearUsedProfile) CONFIG.client.extra.regear.equipElytra = savedEquipElytra;
        ConfigLoans.giveBack("trip");
        Jobs.partOf(rg, null);
        rg.setFlightRefill(false);
        gearUsedProfile = false;
    }

    boolean isDirectLeg() {
        return phase == Phase.OW_DIRECT;
    }

    private void tickOwDirect(int tx, int tz) {
        if (!legStarted) { startFlightTo(tx, tz); return; }
        if (elytra().isFlightDone()) {
            if (elytra().wasFlightSuccessful()) finish("arrived (overworld-direct)");
            else abort("the flight leg failed before reaching the destination" + (elytra().lastFailure().isEmpty() ? "" : ": " + elytra().lastFailure()));
        }
    }

    private void tickEnterNether() {
        if (inNether()) {
            var cfg = CONFIG.client.extra.elytraPilot;
            if (activeRoute != null) {
                info("In the nether — starting route '{}'.", activeRoute.id());
                beginLeg(legIndex);
                return;
            }
            if (cfg.tripTargetIsNether) {
                info("In the nether — preparing the flight to the destination.");
                phase = Phase.NETHER_DEST;
            } else if (cfg.tripUseHighways) {
                objX = cfg.tripTargetX / NETHER_SCALE;
                objZ = cfg.tripTargetZ / NETHER_SCALE;
                chosenDir = chooseHighway(objX, objZ);
                double[] u = unit(chosenDir);
                setLine(0, 0, u[0], u[1]);
                cfg.roadY = 120;
                info("In the nether — riding the {} highway toward the target.", chosenDir);
                phase = Phase.NETHER_HW_FLYIN;
            } else {
                objX = cfg.tripTargetX / NETHER_SCALE;
                objZ = cfg.tripTargetZ / NETHER_SCALE;
                info("In the nether — cruising open-nether toward the target.");
                phase = Phase.NETHER_OPEN;
            }
            legStarted = false;
            guardTicks = 0;
            graceTicks = 0;
            return;
        }
        elytra().endFlight();
        if (!BARITONE.isActive()) BARITONE.getTo(BlockRegistry.NETHER_PORTAL);
        if ((guardTicks += THROTTLE_TICKS) > PORTAL_GUARD_TICKS)
            abort("no reachable nether portal — move the bot near a portal (or build one) and retry");
    }

    private void tickNetherHwFlyin(com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        if (!inNether()) { elytra().endFlight(); phase = Phase.FINAL_APPROACH; legStarted = false; return; }
        if (!legStarted && (graceTicks += THROTTLE_TICKS) < cfg.tripNetherEntryGraceTicks) return;

        double cx = CACHE.getPlayerCache().getX(), cz = CACHE.getPlayerCache().getZ();
        double perp = perpDist(cx, cz);
        if (perp <= cfg.highwayAcquireRadius) {
            elytra().endFlight();
            info("Within {}b of the road — walking onto it.", (long) perp);
            phase = Phase.NETHER_HW_ACQUIRE; legStarted = false; guardTicks = 0;
            return;
        }
        if (!legStarted) {
            double t = Math.max(0, footT(cx, cz));
            cfg.highway = false; cfg.ebounce = false; cfg.hasTarget = true;
            cfg.targetX = (int) Math.round(lineAx + t * lineDx);
            cfg.targetZ = (int) Math.round(lineAz + t * lineDz);
            info("Flying open-nether to the road centerline at {}, {} ({}b away).", cfg.targetX, cfg.targetZ, (long) perp);
            elytra().beginFlight();
            legStarted = true;
        }
        if (elytra().isFlightDone()) {
            elytra().endFlight();
            phase = Phase.NETHER_HW_ACQUIRE; legStarted = false; guardTicks = 0;
            return;
        }
        if ((guardTicks += THROTTLE_TICKS) > HIGHWAY_GUARD_TICKS)
            abort("nether fly-in to the road timed out");
    }

    private void tickNetherHwAcquire(com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        if (!inNether()) { elytra().endFlight(); phase = Phase.FINAL_APPROACH; legStarted = false; return; }
        double cx = CACHE.getPlayerCache().getX(), cy = CACHE.getPlayerCache().getY(), cz = CACHE.getPlayerCache().getZ();
        double perp = perpDist(cx, cz);
        if (perp <= HW_CENTER_TOL && Math.abs(cy - cfg.roadY) <= HW_CENTER_TOL) {
            BARITONE.stop();
            info("On the road centerline at y{} — bouncing toward the target.", cfg.roadY);
            phase = Phase.NETHER_HIGHWAY; legStarted = false; guardTicks = 0; graceTicks = 0;
            return;
        }
        elytra().endFlight();
        if (!BARITONE.isActive()) {
            double t = Math.max(0, footT(cx, cz));
            BARITONE.pathTo(new GoalNear((int) Math.round(lineAx + t * lineDx), cfg.roadY,
                (int) Math.round(lineAz + t * lineDz), HW_ACQUIRE_RANGE_SQ));
        }
        if ((guardTicks += THROTTLE_TICKS) > ACQUIRE_GUARD_TICKS)
            abort("couldn't path onto the road (walled in / lava / no route) — move the bot near the road and retry");
    }

    private void tickNetherHighway(com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        if (!inNether()) { elytra().endFlight(); phase = Phase.FINAL_APPROACH; legStarted = false; return; }
        double x = CACHE.getPlayerCache().getX(), z = CACHE.getPlayerCache().getZ();
        if (Math.hypot(objX - x, objZ - z) <= cfg.netherExitRadius) {
            elytra().endFlight();
            onLegArrived();
            return;
        }
        if (!legStarted) {
            cfg.highway = true;
            cfg.ebounce = true;
            cfg.hasTarget = false;
            cfg.roadAnchorX = (int) Math.round(lineAx);
            cfg.roadAnchorZ = (int) Math.round(lineAz);
            cfg.roadDirX = lineDx;
            cfg.roadDirZ = lineDz;
            if (chosenDir != null) cfg.highwayDir = chosenDir;
            info("E-bounce along the road toward {}, {}.", (long) objX, (long) objZ);
            elytra().beginFlight();
            legStarted = true;
        }
        if (elytra().isBypassingBlockage()) return;
        double perp = perpDist(x, z);
        if (perp > cfg.highwayAcquireRadius) {
            elytra().endFlight();
            warn("Drifted {}b off the road — re-acquiring the centerline.", (long) perp);
            phase = Phase.NETHER_HW_ACQUIRE; legStarted = false; guardTicks = 0;
            return;
        }
        if ((guardTicks += THROTTLE_TICKS) > HIGHWAY_GUARD_TICKS)
            abort("nether road leg timed out before reaching the target");
    }

    private void tickNetherOpen(com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        if (!inNether()) { elytra().endFlight(); phase = Phase.FINAL_APPROACH; legStarted = false; return; }
        double x = CACHE.getPlayerCache().getX(), z = CACHE.getPlayerCache().getZ();
        if (Math.hypot(objX - x, objZ - z) <= cfg.netherExitRadius) {
            elytra().endFlight();
            onLegArrived();
            return;
        }
        if (!legStarted) {
            if ((graceTicks += THROTTLE_TICKS) < cfg.tripNetherEntryGraceTicks) return;
            cfg.highway = false;
            cfg.ebounce = false;
            cfg.hasTarget = true;
            cfg.targetX = (int) Math.round(objX);
            cfg.targetZ = (int) Math.round(objZ);
            info("Open-nether cruise to {}, {} (roof-level, obstacle/lava-aware).", (long) objX, (long) objZ);
            elytra().beginFlight();
            legStarted = true;
        }
        if (elytra().isFlightDone()) {
            if (!elytra().wasFlightSuccessful()) { abort("the nether flight leg failed"); return; }
            elytra().endFlight();
            onLegArrived();
            return;
        }
        if ((guardTicks += THROTTLE_TICKS) > HIGHWAY_GUARD_TICKS)
            abort("nether travel leg timed out before reaching the target");
    }

    private void onLegArrived() {
        if (activeRoute != null) { advanceLeg(); return; }
        info("Near the nether target ({}, {}) — looking for an exit portal.", (long) objX, (long) objZ);
        phase = Phase.NETHER_SEEK_EXIT; legStarted = false; guardTicks = 0;
    }

    private void beginLeg(int i) {
        var cfg = CONFIG.client.extra.elytraPilot;
        legIndex = i;
        Route.Leg leg = activeRoute.legs().get(i);
        int prevX = (i == 0) ? 0 : activeRoute.legs().get(i - 1).x();
        int prevZ = (i == 0) ? 0 : activeRoute.legs().get(i - 1).z();
        objX = leg.x();
        objZ = leg.z();
        chosenDir = null;
        legStarted = false; guardTicks = 0; graceTicks = 0;
        if (leg.ride()) {
            setLine(prevX, prevZ, leg.x() - prevX, leg.z() - prevZ);
            cfg.roadY = leg.roadY();
            info("Route leg {}/{}: RIDE to {}, {} (road y{}).", i + 1, activeRoute.legs().size(), leg.x(), leg.z(), leg.roadY());
            phase = Phase.NETHER_HW_FLYIN;
        } else {
            info("Route leg {}/{}: FLY to {}, {}.", i + 1, activeRoute.legs().size(), leg.x(), leg.z());
            phase = Phase.NETHER_OPEN;
        }
    }

    private void advanceLeg() {
        int n = activeRoute.legs().size();
        if (legIndex + 1 < n) {
            info("Reached leg {} — moving to the next.", legIndex + 1);
            beginLeg(legIndex + 1);
            return;
        }
        if (activeRoute.endInNether()) {
            finish("arrived at the nether destination (route '" + activeRoute.id() + "')");
            return;
        }
        info("Reached the final route waypoint — looking for an exit portal.");
        phase = Phase.NETHER_SEEK_EXIT; legStarted = false; guardTicks = 0;
    }

    private void tickNetherDest(com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg) {
        if (!inNether()) { abort("left the nether unexpectedly"); return; }
        if (!legStarted) {
            if ((graceTicks += THROTTLE_TICKS) < cfg.tripNetherEntryGraceTicks) return;
            cfg.highway = false;
            cfg.ebounce = false;
            cfg.hasTarget = true;
            cfg.targetX = cfg.tripTargetX;
            cfg.targetZ = cfg.tripTargetZ;
            info("Flying to the nether destination {}, {}.", cfg.tripTargetX, cfg.tripTargetZ);
            elytra().beginFlight();
            legStarted = true;
            return;
        }
        if (elytra().isFlightDone()) {
            if (elytra().wasFlightSuccessful()) finish("arrived at the nether destination");
            else abort("the nether flight leg failed");
            return;
        }
        if ((guardTicks += THROTTLE_TICKS) > HIGHWAY_GUARD_TICKS)
            abort("nether travel leg timed out before reaching the destination");
    }

    public boolean requestOverworldReroute(int netherX, int netherZ, String why) {
        if (phase == Phase.IDLE || phase == Phase.DONE || phase == Phase.FAILED) return false;
        if (!CONFIG.client.extra.elytraPilot.tripActive) return false;
        owrNetherX = netherX;
        owrNetherZ = netherZ;
        owrResumePhase = phase;
        phase = Phase.OWR_EXIT;
        legStarted = false;
        guardTicks = 0;
        portalBuildTried = false;
        elytra().endFlight();
        warn("{} — rerouting around it through the overworld (rejoining the nether at {}, {}).", why, netherX, netherZ);
        inGameAlertActivePlayer("<yellow>Trip: nether route blocked — going around through the overworld");
        return true;
    }

    private void tickOwrExit() {
        if (inOverworld()) {
            info("In the overworld — flying around the blockage to {}, {}.",
                Math.round(owrNetherX * NETHER_SCALE), Math.round(owrNetherZ * NETHER_SCALE));
            phase = Phase.OWR_TRAVEL;
            legStarted = false;
            guardTicks = 0;
            return;
        }
        if (seekOrBuildPortal()) return;
        if ((guardTicks += THROTTLE_TICKS) > PORTAL_GUARD_TICKS)
            abort("blocked in the nether and no portal out (carry >=10 obsidian + flint & steel for the overworld reroute)");
    }

    private void tickOwrTravel() {
        if (!inOverworld()) { abort("left the overworld during the reroute"); return; }
        var cfg = CONFIG.client.extra.elytraPilot;
        int tx = (int) Math.round(owrNetherX * NETHER_SCALE);
        int tz = (int) Math.round(owrNetherZ * NETHER_SCALE);
        if (!legStarted) {
            cfg.highway = false;
            cfg.ebounce = false;
            cfg.hasTarget = true;
            cfg.targetX = tx;
            cfg.targetZ = tz;
            elytra().beginFlight();
            legStarted = true;
            return;
        }
        if (elytra().isFlightDone()) {
            if (!elytra().wasFlightSuccessful()) { abort("the overworld reroute leg failed"); return; }
            elytra().endFlight();
            info("Overworld leg done — portalling back into the nether past the blockage.");
            phase = Phase.OWR_ENTER;
            legStarted = false;
            guardTicks = 0;
            portalBuildTried = false;
            return;
        }
        if ((guardTicks += THROTTLE_TICKS) > HIGHWAY_GUARD_TICKS)
            abort("the overworld reroute leg timed out");
    }

    private void tickOwrEnter() {
        if (inNether()) {
            info("Back in the nether past the blockage — re-acquiring the road.");
            phase = owrResumePhase == Phase.NETHER_HIGHWAY ? Phase.NETHER_HW_FLYIN : owrResumePhase;
            legStarted = false;
            guardTicks = 0;
            graceTicks = 0;
            return;
        }
        if (seekOrBuildPortal()) return;
        if ((guardTicks += THROTTLE_TICKS) > PORTAL_GUARD_TICKS)
            abort("couldn't get back into the nether (carry >=10 obsidian + flint & steel for the overworld reroute)");
    }

    private boolean seekOrBuildPortal() {
        elytra().endFlight();
        var ap = MODULE.get(AutoPortal.class);
        if (ap.getState() == AutoPortal.State.PLACING || ap.getState() == AutoPortal.State.LIGHTING) return true;
        if (BARITONE.isActive()) return true;
        if (!portalBuildTried) {
            BARITONE.getTo(BlockRegistry.NETHER_PORTAL);
            if (BARITONE.isActive()) return true;
            portalBuildTried = true;
            if (ap.start()) { info("No reachable portal — building one."); return true; }
            warn("No reachable portal and can't build one (needs >=10 obsidian + a lighter).");
        }
        return false;
    }

    private void tickNetherSeekExit() {
        if (inOverworld()) {
            info("Back in the overworld — final approach.");
            phase = Phase.FINAL_APPROACH;
            legStarted = false;
            guardTicks = 0;
            return;
        }
        elytra().endFlight();
        if (!BARITONE.isActive()) BARITONE.getTo(BlockRegistry.NETHER_PORTAL);
        if ((guardTicks += THROTTLE_TICKS) > PORTAL_GUARD_TICKS)
            abort("no exit portal near the target's nether coords — build a portal there and retry");
    }

    private void tickFinalApproach(int tx, int tz) {
        if (!legStarted) { startFlightTo(tx, tz); return; }
        if (elytra().isFlightDone()) {
            if (elytra().wasFlightSuccessful()) finish("arrived at the destination");
            else abort("the final flight leg failed");
        }
    }

    private ElytraPilot elytra() {
        return MODULE.get(ElytraPilot.class);
    }

    private boolean inNether() {
        return World.getCurrentDimension() == DimensionRegistry.THE_NETHER.get();
    }

    private boolean inOverworld() {
        return World.getCurrentDimension() == DimensionRegistry.OVERWORLD.get();
    }

    private void startFlightTo(int tx, int tz) {
        var cfg = CONFIG.client.extra.elytraPilot;
        cfg.hasTarget = true;
        cfg.highway = false;
        cfg.ebounce = false;
        cfg.targetX = tx;
        cfg.targetZ = tz;
        elytra().beginFlight();
        legStarted = true;
    }

    private HighwayDir chooseHighway(double nx, double nz) {
        double len = Math.hypot(nx, nz);
        if (len < 1e-6) return HighwayDir.N;
        double ux = nx / len, uz = nz / len;
        HighwayDir best = null;
        double bestPerp = Double.MAX_VALUE, bestDot = -2, fbDot = -2;
        HighwayDir fallback = HighwayDir.N;
        for (HighwayDir d : HighwayDir.values()) {
            double[] u = unit(d);
            double dot = ux * u[0] + uz * u[1];
            if (dot > fbDot) { fbDot = dot; fallback = d; }
            if (dot <= 0) continue;
            double perp = perpDistToLine(nx, nz, d);
            if (perp < bestPerp || (perp == bestPerp && dot > bestDot)) { bestPerp = perp; bestDot = dot; best = d; }
        }
        return best != null ? best : fallback;
    }

    private double perpDistToLine(double cx, double cz, HighwayDir dir) {
        return switch (dir) {
            case N, S   -> Math.abs(cx);
            case E, W   -> Math.abs(cz);
            case NE, SW -> Math.abs(cx + cz) * HW_S;
            case SE, NW -> Math.abs(cx - cz) * HW_S;
        };
    }

    private double[] unit(HighwayDir d) {
        return switch (d) {
            case N  -> new double[]{ 0, -1 };
            case S  -> new double[]{ 0,  1 };
            case E  -> new double[]{ 1,  0 };
            case W  -> new double[]{-1,  0 };
            case NE -> new double[]{ HW_S, -HW_S };
            case SE -> new double[]{ HW_S,  HW_S };
            case SW -> new double[]{-HW_S,  HW_S };
            case NW -> new double[]{-HW_S, -HW_S };
        };
    }

    private void setLine(double ax, double az, double dx, double dz) {
        double len = Math.hypot(dx, dz);
        if (len < 1e-9) { dx = 1; dz = 0; len = 1; }
        lineAx = ax; lineAz = az; lineDx = dx / len; lineDz = dz / len;
    }

    private double perpDist(double px, double pz) {
        return Math.abs((px - lineAx) * lineDz - (pz - lineAz) * lineDx);
    }

    private double footT(double px, double pz) {
        return (px - lineAx) * lineDx + (pz - lineAz) * lineDz;
    }

    private void resetCustomLine() {
        var cfg = CONFIG.client.extra.elytraPilot;
        cfg.roadAnchorX = 0; cfg.roadAnchorZ = 0; cfg.roadDirX = 0; cfg.roadDirZ = 0;
    }

    private void clearRouteState() {
        activeRoute = null;
        legIndex = 0;
        resetCustomLine();
        CONFIG.client.extra.elytraPilot.tripActiveRoute = "";
    }

    private void finish(String why) {
        var cfg = CONFIG.client.extra.elytraPilot;
        phase = Phase.DONE;
        BARITONE.stop();
        cfg.tripActive = false;
        clearRouteState();
        Jobs.finished(this, why, "");
        if (cfg.goalLogout || cfg.goalSetSpawn) {
            elytra().runGroundedStop(cfg.goalLogout, cfg.goalSetSpawn, cfg.goalRelogMinutes, cfg.goalRelogOnSpawnFail);
            return;
        }
        elytra().endFlight();
        syncEnabledFromConfig();
    }

    private void abort(String why) {
        phase = Phase.FAILED;
        elytra().endFlight();
        BARITONE.stop();
        CONFIG.client.extra.elytraPilot.tripActive = false;
        clearRouteState();
        Jobs.failed(this, why, "");
        syncEnabledFromConfig();
    }
}
