package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.event.client.ClientDeathEvent;
import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.pathfinder.SafeWalk;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.dimension.DimensionRegistry;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.Module;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;

/** Gets the bot to a place on foot, by elytra or both, without breaking a block. */
public class Travel extends Module {
    public enum State { IDLE, WALKING, FLYING, WALKING_IN, ARRIVED, FAILED, STOPPED }

    public record Trip(int x, @Nullable Integer y, int z, @Nullable String place, @Nullable BlockPos landing) {}

    private static final int EQUIP_TIMEOUT_TICKS = 60;

    private volatile State state = State.IDLE;
    private volatile String reason = "";
    private volatile @Nullable Trip trip;
    private volatile @Nullable BlockPos closest;
    private @Nullable Consumer<Travel> onEnd;
    private boolean flown;
    private boolean took;
    private int equipTicks;
    private int walkId;

    @Override
    public boolean enabledSetting() {
        return true;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Stopped.class, e -> { if (isActive()) end(State.FAILED, "the bot stopped (disconnected, or a player took over)"); }),
            of(ClientDeathEvent.class, e -> { if (isActive()) end(State.FAILED, "the bot died on the way"); })
        );
    }

    public boolean isActive() {
        return state == State.WALKING || state == State.FLYING || state == State.WALKING_IN;
    }

    public State state() {
        return state;
    }

    public String reason() {
        return reason;
    }

    public synchronized void go(Trip to, @Nullable Consumer<Travel> whenDone) {
        if (isActive()) stop("a new trip was started");
        var pilot = CONFIG.client.extra.elytraPilot;
        if (pilot.tripActive) {
            pilot.tripActive = false;
            MODULE.get(ElytraTrip.class).syncEnabledFromConfig();
        }
        trip = to;
        onEnd = whenDone;
        reason = "";
        closest = null;
        flown = false;
        if (!BlockStateInterface.isLoaded(to.x(), to.z()) && whyNoFlight() == null) startFlight();
        else walk(State.WALKING);
    }

    public synchronized void stop(String why) {
        if (isActive()) end(State.STOPPED, why);
    }

    private void walk(State as) {
        var to = trip;
        state = as;
        int id = ++walkId;
        if (to.y() != null) SafeWalk.to(to.x(), to.y(), to.z(), (goal, arrived) -> walked(id, goal, arrived));
        else SafeWalk.to(to.x(), to.z(), (goal, arrived) -> walked(id, goal, arrived));
    }

    private synchronized void walked(int id, GoalSafeWalk goal, boolean arrived) {
        if (id != walkId || !isActive()) return;
        if (arrived) { end(State.ARRIVED, ""); return; }
        closest = goal.closest();
        if (!goal.isNoWay() && !goal.isStuck() && goal.isFullSearch()) { end(State.STOPPED, "the walk was stopped"); return; }
        if (flown) {
            end(State.FAILED, goal.isStuck() ? "landed close by, but got stuck walking in"
                : "landed close by, but there is no open way in without breaking blocks");
            return;
        }
        String no = whyNoFlight();
        if (no != null) {
            end(State.FAILED, "can't walk there without breaking blocks, and can't fly: " + no);
            return;
        }
        info("No open way on foot — flying");
        startFlight();
    }

    private void startFlight() {
        state = State.FLYING;
        took = false;
        equipTicks = 0;
        flown = true;
        MODULE.get(AutoArmor.class).equipElytraFromInventory();
    }

    private @Nullable String whyNoFlight() {
        if (World.getCurrentDimension() == DimensionRegistry.THE_NETHER.get()) return "only walking works in the nether for now";
        if (!wearsElytra() && !carries(ItemRegistry.ELYTRA.id())) return "no elytra";
        if (!carries(ItemRegistry.FIREWORK_ROCKET.id())) return "no rockets";
        return null;
    }

    private synchronized void onTick(ClientBotTick event) {
        if (state != State.FLYING) return;
        var pilot = MODULE.get(ElytraPilot.class);
        if (!took) {
            if (wearsElytra()) {
                var to = trip;
                pilot.beginFlightTo(to.x(), to.y(), to.z(), to.landing());
                took = true;
            } else if (++equipTicks > EQUIP_TIMEOUT_TICKS) {
                end(State.FAILED, "could not put on the elytra");
            } else if (equipTicks % 20 == 0) {
                MODULE.get(AutoArmor.class).equipElytraFromInventory();
            }
            return;
        }
        if (!pilot.isFlightDone()) return;
        if (!pilot.wasFlightSuccessful()) {
            end(State.FAILED, pilot.lastFailure().isEmpty() ? "the flight was stopped" : pilot.lastFailure());
            return;
        }
        pilot.endFlight();
        walk(State.WALKING_IN);
    }

    private void end(State result, String why) {
        boolean flying = state == State.FLYING;
        state = result;
        reason = why;
        walkId++;
        if (flying) MODULE.get(ElytraPilot.class).endFlight();
        if (result != State.ARRIVED) BARITONE.stop();
        info(result == State.ARRIVED ? "Arrived" : "Trip ended: " + why);
        var done = onEnd;
        onEnd = null;
        if (done != null) done.accept(this);
    }

    private static boolean wearsElytra() {
        ItemStack worn = CACHE.getPlayerCache().getEquipment(EquipmentSlot.CHESTPLATE);
        return worn != null && worn.getId() == ItemRegistry.ELYTRA.id();
    }

    private static boolean carries(int item) {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i < Math.min(inv.size(), 46); i++) {
            if (inv.get(i) != null && inv.get(i).getId() == item) return true;
        }
        return false;
    }

    public Map<String, Object> viewerState() {
        var m = new LinkedHashMap<String, Object>();
        m.put("state", state.name().toLowerCase());
        var to = trip;
        if (to != null) {
            m.put("target", to.y() != null ? new int[]{to.x(), to.y(), to.z()} : new int[]{to.x(), to.z()});
            if (to.place() != null) m.put("place", to.place());
        }
        if (!reason.isEmpty()) m.put("reason", reason);
        var near = closest;
        if (near != null && state == State.FAILED) m.put("closest", new int[]{near.x(), near.y(), near.z()});
        return m;
    }
}
