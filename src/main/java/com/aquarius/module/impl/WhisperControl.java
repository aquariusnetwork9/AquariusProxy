package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquarius.cache.data.entity.EntityStandard;
import com.aquarius.event.chat.WhisperChatEvent;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.location.PlayerLocations;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.permissions.Subject;
import com.aquarius.feature.player.World;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.mc.dimension.DimensionRegistry;
import com.aquarius.module.api.Module;
import com.aquarius.util.ChatUtil;
import com.aquarius.util.config.Config.Client.Extra.AquariusMiner.AreaMode;
import com.aquarius.util.config.ConfigLoans;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.Globals.PERMISSIONS;

public class WhisperControl extends Module {

    private static final String BASE_PERM = "module.whispercontrol";

    private int tickCtr = 0;
    private UUID protectUuid = null;
    private int lastFollowId = -1;
    private int[] lastRemoteTarget = null;
    private boolean swapAttempted = false;
    private boolean elytraTradedOut = false;
    private int[] wanderTarget = null;
    private int wanderHold = 0;
    private int savedPathfinderRadius = -1;
    private final java.util.Random rng = new java.util.Random();

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(WhisperChatEvent.class, this::handleWhisper),
            of(ClientBotTick.class, this::onTick)
        );
    }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.whisperControl.enabled;
    }

    private void handleWhisper(WhisperChatEvent event) {
        if (event.outgoing()) return;
        if (event.sender() == null || event.sender().getProfileId() == null) return;
        final UUID uuid = event.sender().getProfileId();
        final String name = event.sender().getName();
        if (name != null && name.equalsIgnoreCase(CONFIG.authentication.username)) return;
        final String msg = event.message() == null ? "" : event.message().trim();
        if (msg.isEmpty()) return;
        dispatchFrom(uuid, name, msg);
    }

    public void dispatchFrom(final UUID uuid, final String name, final String msg) {
        final String[] tok = msg.split("\\s+");
        final String verb = tok[0].toLowerCase(Locale.ROOT);
        switch (verb) {
            case "protect" -> { if (authz(uuid, name, "module.killaura")) doProtect(uuid, name); else deny(name); }
            case "come"    -> { if (authz(uuid, name, "module.pathfinder")) doCome(uuid, name, tok); else deny(name); }
            case "goto"    -> { if (authz(uuid, name, "module.pathfinder")) doGoto(name, tok); else deny(name); }
            case "patrol"  -> { if (authz(uuid, name, "module.spawnpatrol")) doPatrol(name); else deny(name); }
            case "mine"    -> { if (authz(uuid, name, "module.aquariusminer")) doMine(name); else deny(name); }
            case "stop"    -> { if (authz(uuid, name, BASE_PERM)) doStop(name); else deny(name); }
            case "help"    -> { if (authz(uuid, name, BASE_PERM)) reply(name, "verbs: protect, come [x z], goto <x y z>, patrol, mine, stop"); else deny(name); }
            default        -> { }
        }
    }

    private boolean authz(UUID uuid, String name, String verbPerm) {
        if (PERMISSIONS.isEnabled()) {
            Subject s = PERMISSIONS.resolve(uuid, name);
            return PERMISSIONS.allows(s, BASE_PERM) && PERMISSIONS.allows(s, verbPerm);
        }
        return PERMISSIONS.isOwner(uuid);
    }

    private void deny(String name) {
        reply(name, "you are not authorized to command me");
    }

    private void doProtect(UUID uuid, String name) {
        var wc = CONFIG.client.extra.whisperControl;
        boolean loaded = CACHE.getEntityCache().get(uuid) instanceof EntityPlayer;
        if (!loaded && reportedPos(uuid, name) == null) return;
        ConfigLoans.take("follow", "client.extra.pathfinder", CONFIG.client.extra.pathfinder, "followRadius");
        if (savedPathfinderRadius < 0) savedPathfinderRadius = CONFIG.client.extra.pathfinder.followRadius;
        CONFIG.client.extra.pathfinder.followRadius = wc.followRadius;
        if (wc.followEnablesKillAura) {
            CONFIG.client.extra.killAura.targetHostileMobs = true;
            CONFIG.client.extra.killAura.enabled = true;
            MODULE.get(KillAura.class).syncEnabledFromConfig();
        }
        if (wc.protectUseBow) {
            CONFIG.client.extra.autoBow.targetHostileMobs = true;
            CONFIG.client.extra.autoBow.enabled = true;
            MODULE.get(AutoBow.class).syncEnabledFromConfig();
        }
        protectUuid = uuid;
        lastFollowId = -1;
        lastRemoteTarget = null;
        swapAttempted = false;
        elytraTradedOut = false;
        wanderTarget = null;
        wanderHold = 0;
        String aura = wc.followEnablesKillAura ? ", killaura on" : "";
        String bow = wc.protectUseBow ? ", bow" : "";
        String roam = wc.protectWander ? ", roaming" : "";
        reply(name, (loaded ? "protecting you" : "coming to protect you") + " (radius " + wc.followRadius + aura + bow + roam + ")");
    }

    private void doCome(UUID uuid, String name, String[] tok) {
        var wc = CONFIG.client.extra.whisperControl;
        Integer tx = null, ty = null, tz = null;
        try {
            if (tok.length >= 4) { tx = Integer.parseInt(tok[1]); ty = Integer.parseInt(tok[2]); tz = Integer.parseInt(tok[3]); }
            else if (tok.length == 3) { tx = Integer.parseInt(tok[1]); tz = Integer.parseInt(tok[2]); }
        } catch (NumberFormatException nf) {
            reply(name, "usage: come  |  come <x> <z>  |  come <x> <y> <z>"); return;
        }
        if (tx == null) {
            if (CACHE.getEntityCache().get(uuid) instanceof EntityPlayer target) {
                tx = (int) Math.round(target.getX());
                ty = (int) Math.round(target.getY());
                tz = (int) Math.round(target.getZ());
            } else {
                int[] rp = reportedPos(uuid, name);
                if (rp == null) return;
                tx = rp[0]; ty = rp[1]; tz = rp[2];
            }
        }
        if (ty == null) ty = (int) Math.round(CACHE.getPlayerCache().getY());

        double dist = Math.hypot(tx - CACHE.getPlayerCache().getX(), tz - CACHE.getPlayerCache().getZ());
        if (dist > wc.comeFlyThreshold) {
            flyTo(tx, ty, tz);
            reply(name, "flying to you (" + (long) dist + "b)");
        } else {
            BARITONE.pathTo(tx, ty, tz);
            reply(name, "walking to you (" + (long) dist + "b)");
        }
    }

    private void doGoto(String name, String[] tok) {
        Integer x = null, y = null, z = null;
        try {
            if (tok.length >= 4) { x = Integer.parseInt(tok[1]); y = Integer.parseInt(tok[2]); z = Integer.parseInt(tok[3]); }
        } catch (NumberFormatException nf) { x = null; }
        if (x == null) { reply(name, "usage: goto <x> <y> <z>"); return; }
        reply(name, goTo(x, y, z));
    }

    public String goTo(int x, int y, int z) {
        double dist = Math.hypot(x - CACHE.getPlayerCache().getX(), z - CACHE.getPlayerCache().getZ());
        if (dist > CONFIG.client.extra.whisperControl.comeFlyThreshold) {
            flyTo(x, y, z);
            return "flying to target (" + (long) dist + "b)";
        }
        BARITONE.pathTo(x, y, z);
        return "walking to target (" + (long) dist + "b)";
    }

    private void flyTo(int x, int y, int z) {
        var ep = CONFIG.client.extra.elytraPilot;
        ep.tripTargetX = x; ep.tripTargetY = y; ep.tripTargetZ = z;
        ep.tripTargetIsNether = false;
        ep.tripActiveRoute = "";
        ep.tripActive = true;
        MODULE.get(ElytraTrip.class).syncEnabledFromConfig();
    }

    private void doPatrol(String name) {
        var wc = CONFIG.client.extra.whisperControl;
        if (!wc.patrolConfigured) { reply(name, "no patrol area set — set one with the panel (wc panel) or `wc patrol <x> <y> <z> <range>`"); return; }
        var sp = CONFIG.client.extra.spawnPatrol;
        sp.goalX = wc.patrolCenterX; sp.goalY = wc.patrolCenterY; sp.goalZ = wc.patrolCenterZ;
        sp.maxPatrolRange = wc.patrolRange;
        sp.enabled = true;
        MODULE.get(SpawnPatrol.class).syncEnabledFromConfig();
        reply(name, "patrolling " + wc.patrolCenterX + ", " + wc.patrolCenterZ + " (range " + wc.patrolRange + ")");
    }

    private void doMine(String name) {
        var wc = CONFIG.client.extra.whisperControl;
        if (!wc.mineConfigured) { reply(name, "no mine area set — set one with the panel (wc panel) or `wc mine <x1> <z1> <x2> <z2> <minY> <maxY>`"); return; }
        var am = CONFIG.client.extra.aquariusMiner;
        am.areaMode = AreaMode.Corners;
        am.corner1X = wc.mineCorner1X; am.corner1Z = wc.mineCorner1Z;
        am.corner2X = wc.mineCorner2X; am.corner2Z = wc.mineCorner2Z;
        am.minY = wc.mineMinY; am.maxY = wc.mineMaxY;
        am.enabled = true;
        MODULE.get(AquariusMiner.class).syncEnabledFromConfig();
        reply(name, "mining box " + wc.mineCorner1X + "," + wc.mineCorner1Z + " -> " + wc.mineCorner2X + "," + wc.mineCorner2Z
            + " (y " + wc.mineMinY + ".." + wc.mineMaxY + ")");
    }

    private void doStop(String name) {
        protectUuid = null;
        lastFollowId = -1;
        lastRemoteTarget = null;
        swapAttempted = false;
        wanderTarget = null;
        wanderHold = 0;
        if (savedPathfinderRadius >= 0) {
            CONFIG.client.extra.pathfinder.followRadius = savedPathfinderRadius;
            savedPathfinderRadius = -1;
            ConfigLoans.giveBack("follow");
        }
        if (elytraTradedOut) {
            MODULE.get(AutoArmor.class).equipElytraFromInventory();
            elytraTradedOut = false;
        }
        BARITONE.stop();
        CONFIG.client.extra.elytraPilot.tripActive = false;
        MODULE.get(ElytraTrip.class).syncEnabledFromConfig();
        CONFIG.client.extra.spawnPatrol.enabled = false;
        MODULE.get(SpawnPatrol.class).syncEnabledFromConfig();
        CONFIG.client.extra.aquariusMiner.enabled = false;
        MODULE.get(AquariusMiner.class).syncEnabledFromConfig();
        if (CONFIG.client.extra.whisperControl.followEnablesKillAura) {
            CONFIG.client.extra.killAura.enabled = false;
            MODULE.get(KillAura.class).syncEnabledFromConfig();
        }
        if (CONFIG.client.extra.whisperControl.protectUseBow) {
            CONFIG.client.extra.autoBow.enabled = false;
            MODULE.get(AutoBow.class).syncEnabledFromConfig();
        }
        reply(name, "stopped");
    }

    private void onTick(ClientBotTick event) {
        if (protectUuid == null) return;
        if (++tickCtr % 10 != 0) return;
        var wc = CONFIG.client.extra.whisperControl;

        if (CACHE.getEntityCache().get(protectUuid) instanceof EntityPlayer target) {
            if (wc.protectSwapToChestplate && !swapAttempted) {
                swapAttempted = true;
                elytraTradedOut = MODULE.get(AutoArmor.class).equipChestplateOverElytra();
            }
            double px = target.getX(), py = target.getY(), pz = target.getZ();
            EntityLiving hostile = nearestHostile(px, py, pz, wc.followRadius);

            if (hostile != null) {
                boolean bowActive = wc.protectUseBow && MODULE.get(AutoBow.class).isEnabled();
                double minR = CONFIG.client.extra.autoBow.minRange;
                boolean rangedThreat = bowActive && CACHE.getPlayerCache().distanceSqToSelf(hostile) > minR * minR;
                if (rangedThreat) {
                    CONFIG.client.extra.pathfinder.followRadius = wc.followRadius;
                    if (wc.protectWander) wanderNear(px, py, pz, wc.protectWanderRadius);
                    else followEntity(target.getEntityId(), target);
                    return;
                }
                CONFIG.client.extra.pathfinder.followRadius = Math.max(1, wc.protectEngageRadius);
                followEntity(hostile.getEntityId(), hostile);
                wanderTarget = null;
                return;
            }

            double distToPlayerSq = CACHE.getPlayerCache().distanceSqToSelf(target);
            if (wc.protectWander && distToPlayerSq <= (double) wc.followRadius * wc.followRadius) {
                wanderNear(px, py, pz, wc.protectWanderRadius);
            } else {
                CONFIG.client.extra.pathfinder.followRadius = wc.followRadius;
                wanderTarget = null;
                followEntity(target.getEntityId(), target);
            }
            return;
        }

        lastFollowId = -1;
        wanderTarget = null;
        if (!wc.useReportedPositions) return;
        var rp = PlayerLocations.get(protectUuid, wc.reportedPosMaxAgeSeconds * 1000L);
        if (rp.isEmpty()) return;
        var p = rp.get();
        if (!p.dimension().isEmpty() && !p.dimension().equals(botDimension())) return;
        int x = (int) Math.round(p.x()), y = (int) Math.round(p.y()), z = (int) Math.round(p.z());
        int moveThresh = Math.max(4, wc.followRadius / 2);
        if (lastRemoteTarget != null
            && Math.abs(lastRemoteTarget[0] - x) + Math.abs(lastRemoteTarget[2] - z) < moveThresh) return;
        lastRemoteTarget = new int[]{x, y, z};
        BARITONE.pathTo(new GoalNear(x, y, z, Math.max(1, wc.followRadius * wc.followRadius)));
    }

    private void followEntity(int entityId, EntityLiving entity) {
        if (entityId != lastFollowId || !BARITONE.getFollowProcess().isActive()) {
            BARITONE.getCustomGoalProcess().onLostControl();
            BARITONE.follow(entity);
            lastFollowId = entityId;
        }
    }

    private void wanderNear(double px, double py, double pz, int radius) {
        if (lastFollowId != -1) { BARITONE.getFollowProcess().cancel(); lastFollowId = -1; }
        int r = Math.max(2, radius);
        boolean reached = false;
        if (wanderTarget != null) {
            double bdx = CACHE.getPlayerCache().getX() - (wanderTarget[0] + 0.5);
            double bdz = CACHE.getPlayerCache().getZ() - (wanderTarget[2] + 0.5);
            reached = bdx * bdx + bdz * bdz <= 9.0;
        }
        if (wanderTarget == null || reached || --wanderHold <= 0) {
            double ang = rng.nextDouble() * Math.PI * 2.0;
            double dist = r * (0.5 + 0.5 * rng.nextDouble());
            int wx = (int) Math.round(px + Math.cos(ang) * dist);
            int wz = (int) Math.round(pz + Math.sin(ang) * dist);
            wanderTarget = new int[]{wx, (int) Math.round(py), wz};
            wanderHold = 12;
            BARITONE.pathTo(new GoalNear(wx, (int) Math.round(py), wz, 4));
        }
    }

    private EntityLiving nearestHostile(double x, double y, double z, int radius) {
        EntityLiving best = null;
        double bestSq = (double) radius * radius;
        double playerEyeY = y + 1.62;
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (!(e instanceof EntityStandard mob)) continue;
            if (!mob.isAlive()) continue;
            if (!KillAura.isHostile(mob.getEntityType())) continue;
            double dx = mob.getX() - x, dy = mob.getY() - y, dz = mob.getZ() - z;
            double dsq = dx * dx + dy * dy + dz * dz;
            if (dsq > bestSq) continue;
            var dims = mob.dimensions();
            double mobCenterY = mob.getY() + dims.getY() / 2.0;
            if (RaycastHelper.blockRaycast(x, playerEyeY, z, mob.getX(), mobCenterY, mob.getZ(), false).hit()) continue;
            bestSq = dsq;
            best = mob;
        }
        return best;
    }

    private int[] reportedPos(UUID uuid, String name) {
        var wc = CONFIG.client.extra.whisperControl;
        if (!wc.useReportedPositions) { reply(name, "I can't see you — send coords: come <x> <z>"); return null; }
        var rp = PlayerLocations.get(uuid, wc.reportedPosMaxAgeSeconds * 1000L);
        if (rp.isEmpty()) { reply(name, "I can't see you and have no recent position from you — send coords, or have your client report position"); return null; }
        var p = rp.get();
        if (!p.dimension().isEmpty() && !p.dimension().equals(botDimension())) {
            reply(name, "you're in " + p.dimension() + ", I'm in " + botDimension() + " — can't cross dimensions"); return null;
        }
        return new int[]{ (int) Math.round(p.x()), (int) Math.round(p.y()), (int) Math.round(p.z()) };
    }

    private static String botDimension() {
        var d = World.getCurrentDimension();
        if (d == DimensionRegistry.THE_NETHER.get()) return "the_nether";
        if (d == DimensionRegistry.THE_END.get()) return "the_end";
        return "overworld";
    }

    private void reply(String name, String message) {
        if (name == null || name.isBlank()) return;
        sendClientPacketAsync(ChatUtil.getWhisperChatPacket(name, "[bot] " + message));
    }
}
