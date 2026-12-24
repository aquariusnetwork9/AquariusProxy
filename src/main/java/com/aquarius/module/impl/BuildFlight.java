package com.aquarius.module.impl;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.util.InventoryActionMacros;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;

/**
 * Short elytra hops for the Litematica builder: instead of pillaring up (or across) with scaffold to a far / high
 * standing spot, put the elytra on, rocket up to just above the spot, come down onto it slowly, and put the
 * chestplate back.
 *
 * <p>The way down is a controlled glide: level-ish pitch keeps the sink rate under 0.5 blocks/tick (no fall damage
 * on landing), and the look direction is used as a small horizontal thrust (turning against the drift brakes it;
 * with nothing to correct it flips 180 degrees each tick, which cancels out). Over a floating build with nothing to
 * land on it airplaces one scaffold block under the spot just before touching down.
 */
final class BuildFlight {
    enum State { EQUIP, LAUNCH, CLIMB, DESCEND, UNEQUIP, DONE, FAILED }

    private static final int CHEST_SLOT = 6;
    private double cruiseAbove = 4.0;    // aim this far above the spot on the way (higher for long hops: terrain)
    private int maxRockets = 8;
    private double cruiseY;             // height to cruise at: above the spot and above everything on the way
    private double clearY;              // below this, over the start, climb mostly straight up (walls on the way)
    private double lastX, lastZ;

    private final Object owner;
    private final int priority;
    private final java.util.function.IntPredicate ensureHeld;
    private final java.util.function.Consumer<InventoryAction[]> submitInv;
    private final java.util.function.Consumer<String> log;
    java.util.function.Consumer<String> trace = m -> { };

    State state = State.DONE;
    int tx, ty, tz;                   // the standing spot (feet block)
    private boolean placeFloor;       // nothing under the spot: airplace a scaffold block there before landing
    private String scaffold = "netherrack";
    private boolean swapBack;
    private int chestFrom = -1;       // where the chestplate went when the elytra went on (-1: we didn't swap)
    private int stTicks, totalTicks, sinceFire = 1000, rockets, airTicks, floorTries;
    private boolean flip;
    String result = "";

    BuildFlight(Object owner, int priority, java.util.function.IntPredicate ensureHeld,
                java.util.function.Consumer<InventoryAction[]> submitInv, java.util.function.Consumer<String> log) {
        this.owner = owner;
        this.priority = priority;
        this.ensureHeld = ensureHeld;
        this.submitInv = submitInv;
        this.log = log;
    }

    boolean active() { return state != State.DONE && state != State.FAILED; }

    /** An elytra (worn or carried) and at least one rocket. */
    static boolean canFly() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        boolean ely = isElytra(inv.get(CHEST_SLOT)), fw = false;
        for (int s = 9; s <= 45 && s < inv.size(); s++) {
            ItemStack st = inv.get(s);
            if (isElytra(st)) ely = true;
            if (isRocket(st)) fw = true;
        }
        return ely && fw;
    }

    void begin(int x, int y, int z, boolean placeFloor, String scaffold, boolean swapBack) {
        tx = x; ty = y; tz = z;
        this.placeFloor = placeFloor;
        this.scaffold = scaffold;
        this.swapBack = swapBack;
        chestFrom = -1;
        double h = Math.hypot(x + 0.5 - CACHE.getPlayerCache().getX(), z + 0.5 - CACHE.getPlayerCache().getZ());
        cruiseAbove = h > 40 ? 12 : 4;
        maxRockets = 8 + (int) (h / 35);           // about one rocket per 40-50 blocks across
        double y0 = CACHE.getPlayerCache().getY();
        int top = obstacleTop(CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getZ(), (int) Math.floor(Math.min(y0, y)) + 1,
            (int) Math.ceil(Math.max(y0, y)) + 80);
        clearY = top > Integer.MIN_VALUE ? top + 3 : Double.NEGATIVE_INFINITY;
        cruiseY = Math.max(y + cruiseAbove, clearY + 1);
        if (cruiseY - y0 > 12) maxRockets += (int) ((cruiseY - y0) / 15);
        lastX = CACHE.getPlayerCache().getX();
        lastZ = CACHE.getPlayerCache().getZ();
        stTicks = totalTicks = rockets = airTicks = floorTries = 0;
        sinceFire = 1000;
        result = "";
        go(State.EQUIP);
    }

    void cancel() { state = State.FAILED; result = "cancelled"; }

    private void go(State s) { state = s; stTicks = 0; }

    void tick() {
        if (!active()) return;
        stTicks++;
        totalTicks++;
        sinceFire++;
        var pc = CACHE.getPlayerCache();
        double x = pc.getX(), y = pc.getY(), z = pc.getZ();
        boolean ground = BOT.isOnGround();
        airTicks = ground ? 0 : airTicks + 1;
        boolean jumped = Math.hypot(x - lastX, z - lastZ) > 8;      // a respawn or a server teleport: this hop is over
        lastX = x;
        lastZ = z;
        if (jumped) { fail("teleported (died, or set back by the server)"); return; }
        if (totalTicks % 5 == 1) {
            var v = BOT.getVelocity();
            trace.accept(String.format("elytra %s t%d pos %.1f,%.1f,%.1f v %.2f,%.2f,%.2f ground=%s flying=%s rockets=%d sinceFire=%d",
                state, stTicks, x, y, z, v.getX(), v.getY(), v.getZ(), ground, BOT.isFallFlying(), rockets, sinceFire));
        }
        if (totalTicks > 1200 + maxRockets * 40 && state != State.UNEQUIP) {
            if (ground || !BOT.isFallFlying()) { fail("took too long"); return; }
            state = State.DESCEND;                     // in the air: keep coming down slowly wherever we are
        }
        switch (state) {
            case EQUIP -> {
                var inv = pc.getPlayerInventory();
                if (isElytra(inv.get(CHEST_SLOT))) { go(State.LAUNCH); return; }
                if (stTicks > 60) { fail("couldn't put the elytra on"); return; }
                if (INVENTORY.hasActiveRequest()) return;
                for (int s = 9; s <= 44; s++) {
                    if (isElytra(inv.get(s))) {
                        boolean wasChest = inv.get(CHEST_SLOT) != Container.EMPTY_STACK;
                        submitInv.accept(InventoryActionMacros.swapSlots(s, CHEST_SLOT).toArray(new InventoryAction[0]));
                        chestFrom = wasChest ? s : -1;
                        return;
                    }
                }
                fail("no elytra");
            }
            case LAUNCH -> {
                if (stTicks > 100) { fail("couldn't take off"); return; }
                if (!ensureHeld.test(ItemRegistry.FIREWORK_ROCKET.id())) { input(false, false, yawTo(x, z), 0); return; }
                if (BOT.isFallFlying()) {
                    fire(x, y, z);
                    go(State.CLIMB);
                    return;
                }
                // jump off the ground, let go, then press jump again in the air: the vanilla way to open the elytra
                // (the client sends the jump input with it; deploying by packet alone trips Grim's ElytraInput)
                boolean press = ground ? stTicks % 2 == 0 : airTicks >= 3 && airTicks % 2 == 1;
                input(press, false, yawTo(x, z), 0);
            }
            case CLIMB -> {
                if (ground && stTicks > 10) { go(State.LAUNCH); return; }   // came down again: relaunch
                boolean redeploy = !BOT.isFallFlying() && !ground && stTicks > 2 && stTicks % 2 == 1;
                double ax = tx + 0.5 - x, az = tz + 0.5 - z, ay = cruiseY - y;
                double h = Math.hypot(ax, az);
                var v = BOT.getVelocity();
                float yaw = yawTo(x, z), pitch;
                if (h < 2.5 || y < clearY) pitch = -75f;                // over the spot, or walls on the way: mostly lift (straight up, -90, makes the glide maths flip sideways)
                else pitch = (float) Math.max(-75, Math.min(30, -Math.toDegrees(Math.atan2(ay, h))));
                boolean need = (ay > 1.5 || h > 3) && sinceFire > 22 && Math.hypot(Math.hypot(v.getX(), v.getZ()), v.getY()) < 0.9;
                if (need && rockets < maxRockets && ensureHeld.test(ItemRegistry.FIREWORK_ROCKET.id())) {
                    fireAt(yaw, pitch);
                    return;
                }
                input(redeploy, false, yaw, pitch);
                if (h < 2.5 && y > ty + 1 && v.getY() < 0.2 && sinceFire > 5) go(State.DESCEND);   // top of the climb: come down
                else if (rockets >= maxRockets && sinceFire > 30) go(State.DESCEND);
            }
            case DESCEND -> descend(x, y, z, ground);
            case UNEQUIP -> {
                var inv = pc.getPlayerInventory();
                if (!swapBack || chestFrom < 0 || !isElytra(inv.get(CHEST_SLOT))) { done(); return; }
                if (stTicks > 60) { done(); return; }
                if (INVENTORY.hasActiveRequest()) return;
                if (stTicks < 3) return;
                if (isElytra(inv.get(chestFrom)) || inv.get(chestFrom) == Container.EMPTY_STACK) { done(); return; }
                submitInv.accept(InventoryActionMacros.swapSlots(chestFrom, CHEST_SLOT).toArray(new InventoryAction[0]));
                chestFrom = -1;
            }
            default -> { }
        }
    }

    private void descend(double x, double y, double z, boolean ground) {
        if (ground) {
            if (BOT.isFallFlying()) BOT.stopFallFlying();
            double off = Math.hypot(tx + 0.5 - x, tz + 0.5 - z);
            result = off < 1.2 && Math.abs(y - ty) < 1.1 ? "landed" : String.format("landed %.1f off the spot", off);
            go(State.UNEQUIP);
            return;
        }
        boolean redeploy = !BOT.isFallFlying() && airTicks > 2 && airTicks % 2 == 1;
        var v = BOT.getVelocity();
        double ex = tx + 0.5 - x, ez = tz + 0.5 - z, d = Math.hypot(ex, ez);
        double s = Math.min(0.25, d * 0.1);
        double dvx = d > 1e-6 ? ex / d * s : 0, dvz = d > 1e-6 ? ez / d * s : 0;
        double evx = dvx - v.getX(), evz = dvz - v.getZ();
        flip = !flip;
        float yaw = Math.hypot(evx, evz) < 0.03 ? (flip ? 0f : 180f) : (float) Math.toDegrees(Math.atan2(-evx, evz));
        double above = y - ty;
        float pitch = above > 3 && v.getY() > -0.42 ? 45f : 0f;

        // nothing to land on: airplace one scaffold block under the spot just before reaching it
        if (placeFloor && above < 3.2 && above > 0.05 && open(tx, ty - 1, tz) && floorTries < 12) {
            ItemData sc = ItemRegistry.REGISTRY.get(scaffold);
            if (sc != null && ensureHeld.test(sc.id()) && stTicks % 3 == 0) {
                floorTries++;
                BOT.getInteractions().emitAirPlace(tx, ty - 1, tz, Direction.UP, 0.5f, 0.5f, 0.5f);
            }
        }
        input(redeploy, false, yaw, pitch);
    }

    private void fire(double x, double y, double z) {
        double ax = tx + 0.5 - x, az = tz + 0.5 - z, ay = cruiseY - y;
        double h = Math.hypot(ax, az);
        float pitch = h < 2.5 || y < clearY ? -75f : (float) Math.max(-75, Math.min(30, -Math.toDegrees(Math.atan2(ay, h))));
        fireAt(yawTo(x, z), pitch);
    }

    private void fireAt(float yaw, float pitch) {
        input(false, true, yaw, pitch);
        sinceFire = 0;
        rockets++;
    }

    private float yawTo(double x, double z) {
        return (float) Math.toDegrees(Math.atan2(-(tx + 0.5 - x), tz + 0.5 - z));
    }

    private void input(boolean jump, boolean click, float yaw, float pitch) {
        INPUTS.submit(InputRequest.builder()
            .owner(owner)
            .input(Input.builder()
                .jumping(jump)
                .rightClick(click)
                .hand(Hand.MAIN_HAND)
                .clickTarget(ClickTarget.None.INSTANCE)
                .clickRequiresRotation(false)
                .build())
            .yaw(yaw)
            .pitch(pitch)
            .priority(priority)
            .build());
    }

    private void done() {
        state = State.DONE;
        log.accept("Flew to " + tx + " " + ty + " " + tz + " (" + result + ", " + rockets + " rocket(s), " + totalTicks / 20.0 + " s).");
    }

    private void fail(String why) {
        state = State.FAILED;
        result = why;
        log.accept("Elytra hop to " + tx + " " + ty + " " + tz + " stopped: " + why + ".");
    }

    /**
     * The highest solid block on the way (a 3-wide strip along the straight line to the spot, from {@code fromY} up to
     * {@code toY}), or {@link Integer#MIN_VALUE} if the way is clear. Gliding through a wall is a crash at speed.
     */
    private int obstacleTop(double x0, double z0, int fromY, int toY) {
        double dx = tx + 0.5 - x0, dz = tz + 0.5 - z0, len = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(len));
        int top = Integer.MIN_VALUE;
        toY = Math.min(toY, 319);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int i = 0; i <= steps; i++) {
            double px = x0 + dx * i / steps, pz = z0 + dz * i / steps;
            for (int ox = -1; ox <= 1; ox++) for (int oz = -1; oz <= 1; oz++) {
                int cx = (int) Math.floor(px) + ox, cz = (int) Math.floor(pz) + oz;
                if (!seen.add(((long) cx << 32) ^ (cz & 0xffffffffL))) continue;
                if (!World.isChunkLoadedBlockPos(cx, cz)) continue;
                for (int yy = toY; yy >= fromY && yy > top; yy--) {
                    if (!open(cx, yy, cz)) { top = yy; break; }
                }
            }
        }
        return top;
    }

    private static boolean open(int x, int y, int z) {
        int id = World.getBlockStateId(x, y, z);
        return id == 0 || World.getBlock(x, y, z).isAir();
    }

    static boolean isElytra(ItemStack s) {
        return s != null && s != Container.EMPTY_STACK && ItemRegistry.REGISTRY.get(s.getId()) == ItemRegistry.ELYTRA;
    }

    static boolean isRocket(ItemStack s) {
        return s != null && s != Container.EMPTY_STACK && ItemRegistry.REGISTRY.get(s.getId()) == ItemRegistry.FIREWORK_ROCKET;
    }
}
