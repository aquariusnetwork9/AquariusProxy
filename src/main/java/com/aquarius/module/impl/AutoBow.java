package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquarius.cache.data.entity.EntityStandard;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.combat.BowBallistics;
import com.aquarius.feature.combat.BowBallistics.Solution;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.InputRequestFuture;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.util.RequestFuture;
import com.aquarius.util.math.MathHelper;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerAction;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerActionPacket;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;

public class AutoBow extends AbstractInventoryModule {

    /** While the server lags, a draw it has not started yet counts as this much charge at most. */
    private static final int UNCONFIRMED_CHARGE_TICKS = 10;
    private static final int SERVER_WAIT_TICKS = 60;
    private static final int LOST_DRAW_PAUSE_TICKS = 10;
    private static final double LAGGING_TPS = 18;
    private static final double LAGGING_DRAW_MARGIN = 1.2;

    private int cooldown = 0;
    private boolean drawing = false;
    private int chargeTicks = 0;
    private int serverWaitTicks = 0;
    private boolean crossbowReady = false;
    private final WeakReference<EntityLiving> nullRef = new WeakReference<>(null);
    private WeakReference<EntityLiving> target = nullRef;
    private RequestFuture swapFuture = RequestFuture.rejected;

    private int velEntityId = -1;
    private double lastTx, lastTy, lastTz, velX, velY, velZ;

    private final Map<Integer, double[]> arrowTrack = new HashMap<>();
    private int kiteDir = 1;
    private int kiteFlipCtr = 0;
    private int currentStrafe = 0;
    private @Nullable Predicate<EntityLiving> borrowedTargets = null;
    private double borrowedRange = 0;

    public AutoBow() {
        super(HandRestriction.MAIN_HAND, 0);
    }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.autoBow.enabled || borrowedTargets != null;
    }

    /** Shoots these from now on, at any distance up to the range, also while the module is switched off in the settings. */
    public void borrow(Predicate<EntityLiving> targets, double range) {
        borrowedTargets = targets;
        borrowedRange = range;
        if (!isEnabled()) syncEnabledFromConfig();
    }

    public void giveBack() {
        if (borrowedTargets == null) return;
        borrowedTargets = null;
        if (!enabledSetting() && drawing) cancelDraw();
        syncEnabledFromConfig();
    }

    @Override
    public int getPriority() {
        return Objects.requireNonNullElse(CONFIG.client.extra.autoBow.priority, 7500);
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::handleClientTick),
            of(ClientBotTick.Starting.class, e -> reset()),
            of(ClientBotTick.Stopped.class, e -> reset())
        );
    }

    @Override
    public void onEnable() { reset(); }

    @Override
    public void onDisable() { reset(); }

    private void reset() {
        cooldown = 0;
        drawing = false;
        chargeTicks = 0;
        serverWaitTicks = 0;
        crossbowReady = false;
        target = nullRef;
        swapFuture = RequestFuture.rejected;
        velEntityId = -1;
        arrowTrack.clear();
        currentStrafe = 0;
        kiteFlipCtr = 0;
    }

    private void handleClientTick(final ClientBotTick e) {
        var cfg = CONFIG.client.extra.autoBow;
        if (!CACHE.getPlayerCache().getThePlayer().isAlive()
            || CACHE.getPlayerCache().getGameMode() == GameMode.CREATIVE
            || CACHE.getPlayerCache().getGameMode() == GameMode.SPECTATOR) {
            if (drawing) cancelDraw();
            return;
        }
        if (MODULE.get(AutoEat.class).isEating()) {
            // the food took the bow out of the hand, and releasing the bow now would stop the eating
            drawing = false;
            chargeTicks = 0;
            return;
        }
        updateArrowTracking();
        currentStrafe = 0;
        if (cooldown > 0) {
            cooldown--;
            // otherwise AntiAFK walks and turns the bot between the shots
            if (borrowedTargets != null) INPUTS.submit(InputRequest.noInput(this, getPriority()));
            return;
        }
        if (!swapFuture.isDone()) { INPUTS.submit(InputRequest.noInput(this, getPriority())); return; }

        EntityLiving tgt = findTarget(cfg);
        if (tgt == null) {
            if (drawing) cancelDraw();
            crossbowReady = false;
            target = nullRef;
            return;
        }
        if (!target.refersTo(tgt)) target = new WeakReference<>(tgt);

        var inv = doInventoryActionsV2();
        switch (inv.state()) {
            case NO_ITEM -> { if (drawing) cancelDraw(); return; }
            case SWAPPING -> { swapFuture = inv.inventoryActionFuture(); INPUTS.submit(InputRequest.noInput(this, getPriority())); return; }
            case ITEM_IN_HAND -> { }
        }

        boolean crossbow = isHeldCrossbow();
        double v0 = crossbow ? BowBallistics.CROSSBOW_SPEED : BowBallistics.BOW_SPEED;
        Solution sol = aimSolution(tgt, v0, cfg);
        if (sol == null) {
            if (drawing) holdDraw(sol);
            else INPUTS.submit(InputRequest.noInput(this, getPriority()));
            return;
        }

        int charge = requiredCharge(crossbow, cfg);
        boolean los = hasLineOfSight(tgt, cfg);
        // an arrow takes over the sideways speed of the shooter, and then misses from far away
        currentStrafe = cfg.mobileWhileEngaging && borrowedTargets == null ? computeStrafe(tgt, cfg) : 0;

        // an anticheat drops the shot when the next use arrives before the server has handled the release
        if (!drawing && serverSaysDrawing() && ++serverWaitTicks <= SERVER_WAIT_TICKS) {
            aim(sol);
            return;
        }

        if (crossbowReady) {
            aim(sol);
            if (los && onTarget(sol)) {
                sendUse();
                shotTaken(cfg);
            }
            return;
        }

        if (drawing && !BOT.isUsingItem()) {
            // the bow left the hand or the server ended the draw; drawing again at once can make it end that one too
            drawing = false;
            chargeTicks = 0;
            serverWaitTicks = 0;
            cooldown = LOST_DRAW_PAUSE_TICKS;
            aim(sol);
            return;
        }
        if (!drawing) {
            if (los) startDraw(sol);
            else aim(sol);
            return;
        }

        if (chargeTicks >= UNCONFIRMED_CHARGE_TICKS && !serverSaysDrawing() && ++serverWaitTicks <= SERVER_WAIT_TICKS) {
            holdDraw(sol);
            return;
        }
        if (++chargeTicks < charge) { holdDraw(sol); return; }

        if (crossbow) {
            sendRelease(sol);
            drawing = false;
            serverWaitTicks = 0;
            crossbowReady = true;
            return;
        }
        if (los && (onTarget(sol) || chargeTicks >= charge + 10)) {
            sendRelease(sol);
            shotTaken(cfg);
        } else {
            holdDraw(sol);
        }
    }

    private @Nullable EntityLiving findTarget(com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        double minSq = (double) cfg.minRange * cfg.minRange;
        double maxSq = (double) cfg.maxRange * cfg.maxRange;
        EntityLiving bestLos = null, bestAny = null;
        double bestLosSq = Double.MAX_VALUE, bestAnySq = Double.MAX_VALUE;
        for (var en : CACHE.getEntityCache().getEntities().values()) {
            if (!(en instanceof EntityLiving e) || e == CACHE.getPlayerCache().getThePlayer() || !e.isAlive()) continue;
            double dsq = CACHE.getPlayerCache().distanceSqToSelf(e);
            boolean borrowed = borrowedTargets != null && dsq <= borrowedRange * borrowedRange && borrowedTargets.test(e);
            if (!borrowed && (!cfg.enabled || dsq < minSq || dsq > maxSq || !validTarget(e, cfg))) continue;
            if (dsq < bestAnySq) { bestAnySq = dsq; bestAny = e; }
            if (dsq < bestLosSq && hasLineOfSight(e, cfg)) { bestLosSq = dsq; bestLos = e; }
        }
        return bestLos != null ? bestLos : bestAny;
    }

    private boolean validTarget(EntityLiving e, com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        if (e instanceof EntityPlayer p) {
            if (!cfg.targetPlayers || p.isSelfPlayer()) return false;
            return !PLAYER_LISTS.getFriendsList().contains(p.getUuid())
                && !PLAYER_LISTS.getWhitelist().contains(p.getUuid())
                && !PLAYER_LISTS.getSpectatorWhitelist().contains(p.getUuid());
        }
        if (e instanceof EntityStandard s) {
            return cfg.targetHostileMobs && KillAura.isHostile(s.getEntityType());
        }
        return false;
    }

    private @Nullable Solution aimSolution(EntityLiving tgt, double v0,
                                                         com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        updateVelocity(tgt);
        double ex = BOT.getX(), ey = BOT.getEyeY(), ez = BOT.getZ();
        double aimY = tgt.getY() + tgt.dimensions().getY() * cfg.aimHeightFraction;
        Solution sol = BowBallistics.solve(ex, ey, ez, tgt.getX(), aimY, tgt.getZ(), v0, 200);
        if (cfg.leadTargets && sol != null) {
            for (int i = 0; i < 2; i++) {
                double t = sol.flightTicks();
                double px = tgt.getX() + velX * t;
                double pz = tgt.getZ() + velZ * t;
                double py = aimY + velY * t;
                Solution led = BowBallistics.solve(ex, ey, ez, px, py, pz, v0, 200);
                if (led == null) break;
                sol = led;
            }
        }
        return sol;
    }

    private void updateVelocity(EntityLiving tgt) {
        if (tgt.getEntityId() != velEntityId) {
            velEntityId = tgt.getEntityId();
            velX = velY = velZ = 0;
        } else {
            double a = 0.5;
            velX = velX * (1 - a) + (tgt.getX() - lastTx) * a;
            velY = velY * (1 - a) + (tgt.getY() - lastTy) * a;
            velZ = velZ * (1 - a) + (tgt.getZ() - lastTz) * a;
        }
        lastTx = tgt.getX(); lastTy = tgt.getY(); lastTz = tgt.getZ();
    }

    private boolean onTarget(Solution sol) {
        float dy = Math.abs(MathHelper.wrapDegrees(BOT.getYaw() - sol.yaw()));
        float dp = Math.abs(BOT.getPitch() - sol.pitch());
        return dy <= 3.0f && dp <= 3.0f;
    }

    private boolean hasLineOfSight(EntityLiving tgt, com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        if (!cfg.requireLineOfSight) return true;
        double ex = BOT.getX(), ey = BOT.getEyeY(), ez = BOT.getZ();
        double aimY = tgt.getY() + tgt.dimensions().getY() * cfg.aimHeightFraction;
        double dx = tgt.getX() - ex, dy = aimY - ey, dz = tgt.getZ() - ez;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        var ray = RaycastHelper.blockRaycastFromPos(ex, ey, ez, yaw, pitch, Math.max(0, dist - 0.5), false);
        return !ray.hit();
    }

    private int computeStrafe(EntityLiving tgt, com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        double bx = CACHE.getPlayerCache().getX(), bz = CACHE.getPlayerCache().getZ();
        float yawRad = (float) Math.toRadians(BOT.getYaw());
        double fx = -Math.sin(yawRad), fz = Math.cos(yawRad);
        double rx = -fz, rz = fx;

        int want = 0;
        if (cfg.dodgeArrows) {
            double[] arrow = nearestIncomingArrow(bx, bz);
            if (arrow != null) {
                double avx = arrow[3], avz = arrow[5];
                double perpX = -avz, perpZ = avx;
                double relX = bx - arrow[0], relZ = bz - arrow[2];
                if (perpX * relX + perpZ * relZ < 0) { perpX = -perpX; perpZ = -perpZ; }
                want = (perpX * rx + perpZ * rz) >= 0 ? 1 : -1;
            }
        }
        if (want == 0) {
            if (--kiteFlipCtr <= 0) { kiteDir = -kiteDir; kiteFlipCtr = 20; }
            want = kiteDir;
        }
        if (safeToStrafe(want > 0 ? rx : -rx, want > 0 ? rz : -rz)) return want;
        if (safeToStrafe(want > 0 ? -rx : rx, want > 0 ? -rz : rz)) return -want;
        return 0;
    }

    private boolean safeToStrafe(double dirX, double dirZ) {
        int footY = (int) Math.floor(CACHE.getPlayerCache().getY());
        int dx = (int) Math.floor(CACHE.getPlayerCache().getX() + dirX);
        int dz = (int) Math.floor(CACHE.getPlayerCache().getZ() + dirZ);
        return MovementHelper.canWalkThrough(dx, footY, dz)
            && MovementHelper.canWalkThrough(dx, footY + 1, dz)
            && !MovementHelper.canWalkThrough(dx, footY - 1, dz);
    }

    private void updateArrowTracking() {
        var entities = CACHE.getEntityCache().getEntities();
        for (var en : entities.values()) {
            var type = en.getEntityType();
            if (type != EntityType.ARROW && type != EntityType.SPECTRAL_ARROW) continue;
            int id = en.getEntityId();
            double[] prev = arrowTrack.get(id);
            double vx = 0, vy = 0, vz = 0;
            if (prev != null) { vx = en.getX() - prev[0]; vy = en.getY() - prev[1]; vz = en.getZ() - prev[2]; }
            arrowTrack.put(id, new double[]{ en.getX(), en.getY(), en.getZ(), vx, vy, vz });
        }
        for (Iterator<Integer> it = arrowTrack.keySet().iterator(); it.hasNext(); ) {
            if (!entities.containsKey(it.next())) it.remove();
        }
    }

    private double @Nullable [] nearestIncomingArrow(double bx, double bz) {
        double by = CACHE.getPlayerCache().getY();
        double[] best = null;
        double bestT = Double.MAX_VALUE;
        for (double[] a : arrowTrack.values()) {
            double vx = a[3], vy = a[4], vz = a[5];
            double speedSq = vx * vx + vy * vy + vz * vz;
            if (speedSq < 0.09) continue;
            double rx = bx - a[0], ry = by - a[1] + 1.0, rz = bz - a[2];
            double t = (rx * vx + ry * vy + rz * vz) / speedSq;
            if (t <= 0 || t > 25) continue;
            double cx = rx - vx * t, cy = ry - vy * t, cz = rz - vz * t;
            double missSq = cx * cx + cy * cy + cz * cz;
            if (missSq > 1.7 && t < bestT) continue;
            if (missSq <= 1.7 && t < bestT) { bestT = t; best = a; }
        }
        return best;
    }

    /** Whether the bot has an item in use as far as the server has told. */
    private boolean serverSaysDrawing() {
        Byte flags = CACHE.getPlayerCache().getThePlayer().getMetadataValue(8, MetadataTypes.BYTE);
        return flags != null && (flags & 1) != 0;
    }

    private void startDraw(Solution sol) {
        sendUse(sol).addInputExecutedListener(f -> { drawing = true; chargeTicks = 0; serverWaitTicks = 0; });
    }

    private void holdDraw(@Nullable Solution sol) {
        // the bot lets go of an item in use on the first tick without the right click
        if (sol != null) {
            sendUse(sol);
            return;
        }
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .rightClick(true)
                .hand(getHand() == null ? Hand.MAIN_HAND : getHand())
                .clickTarget(ClickTarget.None.INSTANCE)
                .clickRequiresRotation(false)
                .build())
            .priority(getPriority())
            .build());
    }

    private void aim(Solution sol) {
        var b = InputRequest.builder().owner(this).yaw(sol.yaw()).pitch(sol.pitch()).priority(getPriority());
        if (currentStrafe != 0) {
            b.input(Input.builder()
                .pressingLeft(currentStrafe < 0)
                .pressingRight(currentStrafe > 0)
                .clickTarget(ClickTarget.None.INSTANCE)
                .clickRequiresRotation(false)
                .build());
        }
        INPUTS.submit(b.build());
    }

    private com.aquarius.feature.player.InputRequestFuture sendUse() {
        var hand = getHand() == null ? Hand.MAIN_HAND : getHand();
        return INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .rightClick(true)
                .hand(hand)
                .clickTarget(ClickTarget.None.INSTANCE)
                .clickRequiresRotation(false)
                .build())
            .priority(getPriority())
            .build());
    }

    private com.aquarius.feature.player.InputRequestFuture sendUse(Solution sol) {
        var hand = getHand() == null ? Hand.MAIN_HAND : getHand();
        return INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .rightClick(true)
                .hand(hand)
                .pressingLeft(currentStrafe < 0)
                .pressingRight(currentStrafe > 0)
                .clickTarget(ClickTarget.None.INSTANCE)
                .clickRequiresRotation(false)
                .build())
            .yaw(sol.yaw())
            .pitch(sol.pitch())
            .priority(getPriority())
            .build());
    }

    private void sendRelease(Solution sol) {
        aim(sol);
        releaseUnlessBotDoes();
    }

    private void releaseUnlessBotDoes() {
        if (CONFIG.debug.botUseItemRequiresRightClickHold) return;
        sendClientPacketAsync(new ServerboundPlayerActionPacket(
            PlayerAction.RELEASE_USE_ITEM, 0, 0, 0, Direction.DOWN.mcpl(), 0));
    }

    private void cancelDraw() {
        releaseUnlessBotDoes();
        drawing = false;
        chargeTicks = 0;
    }

    private void shotTaken(com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        drawing = false;
        crossbowReady = false;
        chargeTicks = 0;
        serverWaitTicks = 0;
        cooldown = Math.max(1, cfg.postShotCooldownTicks);
    }

    private int requiredCharge(boolean crossbow, com.aquarius.util.config.Config.Client.Extra.AutoBow cfg) {
        int base = crossbow ? cfg.crossbowChargeTicks : cfg.drawTicks;
        if (!cfg.tpsSync) return base;
        double tps = MathHelper.clamp(TPS.getTPSValue(), 1.0, 20.0);
        // ticks of a lagging server are uneven, and an arrow from a bow drawn too briefly lands short
        return MathHelper.ceilI(base * (20.0 / tps) * (tps < LAGGING_TPS ? LAGGING_DRAW_MARGIN : 1));
    }

    private boolean isHeldCrossbow() {
        var stack = CACHE.getPlayerCache().getEquipment(
            getHand() == Hand.OFF_HAND
                ? org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot.OFF_HAND
                : org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot.MAIN_HAND);
        return stack != null && ItemRegistry.REGISTRY.get(stack.getId()) == ItemRegistry.CROSSBOW;
    }

    private boolean hasArrows() {
        for (ItemStack s : CACHE.getPlayerCache().getPlayerInventory()) {
            if (s == null) continue;
            var d = ItemRegistry.REGISTRY.get(s.getId());
            if (d == ItemRegistry.ARROW || d == ItemRegistry.TIPPED_ARROW || d == ItemRegistry.SPECTRAL_ARROW) return true;
        }
        return false;
    }

    @Override
    public boolean itemPredicate(final ItemStack itemStack) {
        var d = ItemRegistry.REGISTRY.get(itemStack.getId());
        if (d == null) return false;
        boolean isBow = d == ItemRegistry.BOW;
        boolean isCrossbow = d == ItemRegistry.CROSSBOW;
        if (!isBow && !isCrossbow) return false;
        if (!hasArrows()) return false;
        if (CONFIG.client.extra.autoBow.preferCrossbow) return isCrossbow || isBow;
        return isBow || isCrossbow;
    }
}
