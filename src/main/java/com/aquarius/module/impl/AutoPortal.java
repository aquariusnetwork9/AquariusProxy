package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.Module;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INVENTORY;
import static com.aquarius.cache.data.inventory.Container.EMPTY_STACK;

public class AutoPortal extends Module {

    public enum State { IDLE, PLACING, LIGHTING, DONE, FAILED }

    private record Step(int tx, int ty, int tz, Direction face, boolean floating) {}

    private State state = State.IDLE;
    private final List<Step> steps = new ArrayList<>();
    private int stepIndex;
    private int placeDelay;
    private int ticks;

    private int lightX, lightY, lightZ;

    @Override
    public boolean enabledSetting() {
        return false;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Stopped.class, e -> reset())
        );
    }

    @Override
    public void onDisable() {
        reset();
    }

    public State getState() { return state; }

    public void cancel() {
        info("AutoPortal cancelled.");
        disable();
    }

    public boolean start() {
        var pc = CACHE.getPlayerCache();
        if (pc.getThePlayer() == null || !pc.getThePlayer().isAlive()) {
            info("Can't build: no live player.");
            return false;
        }
        int obsidian = countItem(ItemRegistry.OBSIDIAN.id());
        if (obsidian < 10) {
            info("Can't build: need >=10 obsidian, have {}.", obsidian);
            return false;
        }
        int lighterId = lighterId();
        if (countItem(lighterId) == 0) {
            info("Can't build: no {} to light the portal.", CONFIG.client.extra.autoPortal.useFireCharge ? "fire charge" : "flint & steel");
            return false;
        }
        planSteps(pc.getX(), pc.getY(), pc.getZ(), pc.getYaw());
        stepIndex = 0;
        placeDelay = 0;
        ticks = 0;
        state = State.PLACING;
        enable();
        info("Building cornerless nether portal: {} obsidian frame, then light.", steps.size());
        return true;
    }

    private void planSteps(double px, double py, double pz, float yaw) {
        steps.clear();
        final Direction facing = facingFromYaw(yaw);
        final Direction w = (facing.getAxis() == Direction.Axis.Z) ? Direction.EAST : Direction.SOUTH;

        final int dist = Math.max(1, CONFIG.client.extra.autoPortal.buildDistance);
        final int ox = floor(px) + facing.x() * dist;
        final int oy = floor(py);
        final int oz = floor(pz) + facing.z() * dist;

        for (int col = 1; col <= 2; col++) {
            int[] c = cell(ox, oy, oz, w, col, 0);
            steps.add(new Step(c[0], oy - 1, c[2], Direction.UP, false));
        }
        for (int colSide : new int[]{0, 3}) {
            int[] c1 = cell(ox, oy, oz, w, colSide, 1);
            steps.add(new Step(c1[0], c1[1], c1[2], Direction.DOWN, true));
            int[] c2 = cell(ox, oy, oz, w, colSide, 2);
            steps.add(new Step(c1[0], c1[1], c1[2], Direction.UP, false));
            int[] c3 = cell(ox, oy, oz, w, colSide, 3);
            steps.add(new Step(c2[0], c2[1], c2[2], Direction.UP, false));
        }
        int[] t1 = cell(ox, oy, oz, w, 1, 4);
        steps.add(new Step(t1[0], t1[1], t1[2], Direction.DOWN, true));
        steps.add(new Step(t1[0], t1[1], t1[2], w, false));

        int[] b1 = cell(ox, oy, oz, w, 1, 0);
        lightX = b1[0]; lightY = b1[1]; lightZ = b1[2];
    }

    private static int[] cell(int ox, int oy, int oz, Direction w, int col, int row) {
        return new int[]{ ox + w.x() * col, oy + row, oz + w.z() * col };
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

    private static int floor(double d) { return (int) Math.floor(d); }

    private void onTick(ClientBotTick event) {
        if (state != State.PLACING && state != State.LIGHTING) return;
        if (++ticks > CONFIG.client.extra.autoPortal.timeoutTicks) {
            fail("timed out");
            return;
        }
        switch (state) {
            case PLACING -> tickPlacing();
            case LIGHTING -> tickLighting();
            default -> {}
        }
    }

    private void tickPlacing() {
        if (placeDelay > 0) { placeDelay--; return; }
        if (stepIndex >= steps.size()) { state = State.LIGHTING; return; }
        if (countItem(ItemRegistry.OBSIDIAN.id()) == 0) { fail("ran out of obsidian"); return; }
        if (!ensureHeld(ItemRegistry.OBSIDIAN.id())) return;
        Step st = steps.get(stepIndex);
        boolean placed = BOT.getInteractions().emitAirPlace(st.tx(), st.ty(), st.tz(), st.face());
        if (placed) {
            stepIndex++;
            placeDelay = Math.max(1, CONFIG.client.extra.autoPortal.placeIntervalTicks);
        }
    }

    private void tickLighting() {
        int lighterId = lighterId();
        if (countItem(lighterId) == 0) { fail("no lighter for ignition"); return; }
        if (!ensureHeld(lighterId)) return;
        BOT.getInteractions().ghostUseItemOn(lightX, lightY, lightZ, Direction.UP, Hand.MAIN_HAND);
        info("Portal frame complete + lit.");
        state = State.DONE;
        disable();
    }

    private void fail(String why) {
        warn("AutoPortal failed: {} (placed {}/{}).", why, stepIndex, steps.size());
        state = State.FAILED;
        disable();
    }

    private void reset() {
        if (state == State.PLACING || state == State.LIGHTING) state = State.IDLE;
        steps.clear();
        stepIndex = 0;
        placeDelay = 0;
        ticks = 0;
    }

    private int lighterId() {
        return (CONFIG.client.extra.autoPortal.useFireCharge ? ItemRegistry.FIRE_CHARGE : ItemRegistry.FLINT_AND_STEEL).id();
    }

    private boolean ensureHeld(int itemId) {
        var pc = CACHE.getPlayerCache();
        var inv = pc.getPlayerInventory();
        int heldSlot = 36 + pc.getHeldItemSlot();
        if (is(inv.get(heldSlot), itemId)) return true;
        if (INVENTORY.hasActiveRequest()) return false;
        for (int s = 36; s <= 44; s++) {
            if (is(inv.get(s), itemId)) { submit(new SetHeldItem(s - 36)); return false; }
        }
        for (int s = 9; s <= 35; s++) {
            if (is(inv.get(s), itemId)) {
                int button = emptyHotbarButtonOrHeld();
                submit(new MoveToHotbarSlot(s, MoveToHotbarAction.from(button)), new SetHeldItem(button));
                return false;
            }
        }
        return false;
    }

    private int emptyHotbarButtonOrHeld() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 36; s <= 44; s++) if (isEmpty(inv.get(s))) return s - 36;
        return CACHE.getPlayerCache().getHeldItemSlot();
    }

    private int countItem(int id) {
        int n = 0;
        for (ItemStack s : CACHE.getPlayerCache().getPlayerInventory()) if (is(s, id)) n += s.getAmount();
        return n;
    }

    private void submit(com.aquarius.feature.inventory.actions.InventoryAction... actions) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(actions).priority(3000).build());
    }

    private static boolean isEmpty(ItemStack s) { return s == null || s == EMPTY_STACK; }
    private static boolean is(ItemStack s, int id) { return !isEmpty(s) && s.getId() == id; }
}
