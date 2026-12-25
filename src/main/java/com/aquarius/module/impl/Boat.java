package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.entity.Entity;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.player.World;
import com.aquarius.module.api.Module;
import com.aquarius.util.math.MathHelper;
import it.unimi.dsi.fastutil.longs.LongList;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.InteractAction;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundInteractPacket;

import java.util.ArrayDeque;
import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;

public class Boat extends Module {

    public enum Mode { IDLE, MANUAL, GOTO }

    private static final double MOUNT_RANGE_SQ = 8.0 * 8.0;
    private static final double ARRIVE_RADIUS = 3.0;
    private static final double WAYPOINT_RADIUS = 2.5;
    private static final double TURN_DEADBAND = 5.0;
    private static final double THRUST_CONE = 70.0;
    private static final int STUCK_TICKS = 200;
    private static final int STUCK_REPLAN_TICKS = 50;
    private static final double STUCK_EPS_SQ = 0.5 * 0.5;
    private static final int REPLAN_TICKS = 40;

    private Mode mode = Mode.IDLE;
    private boolean mForward, mBack, mLeft, mRight;
    private double targetX, targetZ;
    private double lastX, lastZ;
    private int noProgressTicks;

    private boolean avoid = true;
    private int planRadius = 64;
    private final ArrayDeque<double[]> waypoints = new ArrayDeque<>();
    private int replanCooldown;

    @Override
    public boolean enabledSetting() {
        return false;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Stopped.class, e -> mode = Mode.IDLE)
        );
    }

    @Override
    public void onEnable() {
        BOT.startBoatControl();
    }

    @Override
    public void onDisable() {
        BOT.stopBoatControl();
        mode = Mode.IDLE;
    }

    private void onTick(final ClientBotTick event) {
        var player = CACHE.getPlayerCache().getThePlayer();
        if (player == null || !player.isInVehicle()) {
            BOT.submitBoatInput(false, false, false, false);
            return;
        }
        switch (mode) {
            case MANUAL -> BOT.submitBoatInput(mForward, mBack, mLeft, mRight);
            case GOTO -> tickGoto(player.getVehicleId());
            default -> BOT.submitBoatInput(false, false, false, false);
        }
    }

    private void tickGoto(final int vehicleId) {
        var boat = CACHE.getEntityCache().get(vehicleId);
        if (boat == null) {
            BOT.submitBoatInput(false, false, false, false);
            return;
        }
        double x = boat.getX();
        double z = boat.getZ();
        double dx = targetX - x;
        double dz = targetZ - z;
        if (dx * dx + dz * dz <= ARRIVE_RADIUS * ARRIVE_RADIUS) {
            info("Arrived at " + (int) targetX + ", " + (int) targetZ);
            stopSteering();
            return;
        }

        double moveSq = (x - lastX) * (x - lastX) + (z - lastZ) * (z - lastZ);
        if (moveSq < STUCK_EPS_SQ) {
            noProgressTicks++;
            if (avoid && noProgressTicks == STUCK_REPLAN_TICKS) {
                replanCooldown = 0;
            }
            if (noProgressTicks >= STUCK_TICKS) {
                warn("No progress toward " + (int) targetX + ", " + (int) targetZ + " for "
                    + STUCK_TICKS + " ticks — stopping (beached or no water route).");
                stopSteering();
                return;
            }
        } else {
            noProgressTicks = 0;
        }
        lastX = x;
        lastZ = z;

        if (!avoid) {
            steerToward(boat, targetX, targetZ);
            return;
        }

        int surfaceY = MathHelper.floorI(boat.getY());
        boolean nextStale = !waypoints.isEmpty() && isWaypointBlocked(waypoints.peek(), surfaceY);
        if (--replanCooldown <= 0 || nextStale) {
            replan(x, z, surfaceY);
        }
        double[] wp;
        while ((wp = waypoints.peek()) != null
            && (x - wp[0]) * (x - wp[0]) + (z - wp[1]) * (z - wp[1]) <= WAYPOINT_RADIUS * WAYPOINT_RADIUS) {
            waypoints.poll();
        }
        wp = waypoints.peek();
        if (wp == null) {
            steerToward(boat, targetX, targetZ);
        } else {
            steerToward(boat, wp[0], wp[1]);
        }
    }

    private void replan(double x, double z, int surfaceY) {
        replanCooldown = REPLAN_TICKS;
        waypoints.clear();
        LongList cells = BoatPathfinder.plan(x, z, surfaceY, targetX, targetZ, planRadius);
        if (cells == null) return;
        for (int i = 0; i < cells.size(); i++) {
            long c = cells.getLong(i);
            waypoints.add(new double[] { (int) (c >> 32) + 0.5, (int) c + 0.5 });
        }
    }

    private static boolean isWaypointBlocked(double[] wp, int surfaceY) {
        return !BoatPathfinder.isNavigable(MathHelper.floorI(wp[0]), surfaceY, MathHelper.floorI(wp[1]));
    }

    private void steerToward(final Entity boat, double tx, double tz) {
        double dx = tx - boat.getX();
        double dz = tz - boat.getZ();
        double desiredYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double err = wrapDegrees(desiredYaw - boat.getYaw());
        boolean right = err > TURN_DEADBAND;
        boolean left = err < -TURN_DEADBAND;
        boolean forward = Math.abs(err) < THRUST_CONE;
        BOT.submitBoatInput(forward, false, left, right);
    }

    private static double wrapDegrees(double deg) {
        deg %= 360.0;
        if (deg >= 180.0) deg -= 360.0;
        if (deg < -180.0) deg += 360.0;
        return deg;
    }

    public boolean mountNearestBoat() {
        var pc = CACHE.getPlayerCache().getThePlayer();
        if (pc == null) {
            warn("No player to mount with.");
            return false;
        }
        if (pc.isInVehicle()) {
            info("Already seated in a vehicle.");
            return false;
        }
        double px = pc.getX();
        double py = pc.getY();
        double pz = pc.getZ();
        Entity nearest = null;
        double best = Double.MAX_VALUE;
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (e.isRemoved() || !World.isBoat(e.getEntityType())) continue;
            if (!e.getPassengerIds().isEmpty()) continue;
            double dx = e.getX() - px, dy = e.getY() - py, dz = e.getZ() - pz;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < best) {
                best = d;
                nearest = e;
            }
        }
        if (nearest == null || best > MOUNT_RANGE_SQ) {
            warn("No empty boat within " + (int) Math.sqrt(MOUNT_RANGE_SQ) + " blocks to mount.");
            return false;
        }
        sendClientPacketAsync(new ServerboundInteractPacket(
            nearest.getEntityId(), InteractAction.INTERACT_AT, 0f, 0f, 0f, Hand.MAIN_HAND, false));
        sendClientPacketAsync(new ServerboundInteractPacket(
            nearest.getEntityId(), InteractAction.INTERACT, Hand.MAIN_HAND, false));
        enable();
        info("Mounting boat " + nearest.getEntityId() + " (~" + (int) Math.sqrt(best) + " blocks away).");
        return true;
    }

    public void setManual(boolean forward, boolean back, boolean left, boolean right) {
        mode = Mode.MANUAL;
        mForward = forward;
        mBack = back;
        mLeft = left;
        mRight = right;
    }

    public void stopSteering() {
        mode = Mode.IDLE;
        mForward = mBack = mLeft = mRight = false;
        waypoints.clear();
        noProgressTicks = 0;
        BOT.submitBoatInput(false, false, false, false);
    }

    public void goTo(double x, double z) {
        mode = Mode.GOTO;
        targetX = x;
        targetZ = z;
        lastX = Double.NaN;
        lastZ = Double.NaN;
        noProgressTicks = 0;
        waypoints.clear();
        replanCooldown = 0;
    }

    public void setAvoid(boolean avoid) {
        this.avoid = avoid;
        replanCooldown = 0;
        waypoints.clear();
    }

    public boolean isAvoid() {
        return avoid;
    }

    public void setPlanRadius(int radius) {
        this.planRadius = Math.max(8, Math.min(256, radius));
        replanCooldown = 0;
    }

    public int getPlanRadius() {
        return planRadius;
    }

    public Mode getMode() {
        return mode;
    }
}
