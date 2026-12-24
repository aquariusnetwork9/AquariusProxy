package com.aquarius.feature.player;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.event.client.ClientTickEvent;
import com.aquarius.feature.spectator.SpectatorSync;
import com.aquarius.mc.block.*;
import com.aquarius.mc.block.properties.api.BlockStateProperties;
import com.aquarius.mc.dimension.DimensionRegistry;
import com.aquarius.mc.entity.EntityData;
import com.aquarius.mc.entity.EntityDimensions;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.ModuleUtils;
import com.aquarius.util.math.MathHelper;
import com.aquarius.util.math.MutableVec3d;
import it.unimi.dsi.fastutil.doubles.DoubleArraySet;
import it.unimi.dsi.fastutil.doubles.DoubleArrays;
import it.unimi.dsi.fastutil.doubles.DoubleSet;
import lombok.Getter;
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntry;
import org.geysermc.mcprotocollib.protocol.data.game.entity.Effect;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EntityEvent;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.Attribute;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.AttributeModifier;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.AttributeType;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.ModifierOperation;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.EntityMetadata;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.Pose;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.type.ByteEntityMetadata;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerState;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PositionElement;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.scoreboard.CollisionRule;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundExplodePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundClientTickEndPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundAcceptTeleportationPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundMoveVehiclePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundPaddleBoatPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundPlayerInputPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.*;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;

public final class Bot extends ModuleUtils {
    public static final int TICK_PRIORITY = -20000;
    public static final int POST_TICK_PRIORITY = -30000;
    @Getter private double x;
    @Getter private double y;
    @Getter private double z;
    private double lastX;
    private double lastY;
    private double lastZ;
    @Getter private float yaw;
    @Getter private float pitch;
    private float requestedYaw;
    private float requestedPitch;
    @Getter private float lastYaw;      // last rotation actually sent to the server
    @Getter private float lastPitch;
    @Getter private boolean onGround;
    private boolean lastOnGround;
    @Getter private Pose pose = Pose.STANDING;
    public final ImmutableMap<Pose, EntityDimensions> poseDimensions = ImmutableMap.of(
        Pose.STANDING, new EntityDimensions(0.6f, 1.8f, 1.62f),
        Pose.SLEEPING, new EntityDimensions(0.2f, 0.2f, 0.2f),
        Pose.FALL_FLYING, new EntityDimensions(0.6F, 0.6F, 0.4F),
        Pose.SWIMMING, new EntityDimensions(0.6f, 0.6f, 0.4f),
        Pose.SPIN_ATTACK, new EntityDimensions(0.6f, 0.6f, 0.4f),
        Pose.SNEAKING, new EntityDimensions(0.6f, 1.5f, 1.27f),
        Pose.DYING, new EntityDimensions(0.2f, 0.2f, 1.62f)
    );
    @Getter private boolean isSneaking;
    private boolean wasSneaking;
    private boolean isSlowMovement;
    @Getter private boolean isSprinting;
    private boolean lastSprinting;
    private boolean isFlying;
    @Getter private boolean isFallFlying;
    @Getter private boolean isSwimming;
    private double fallDistance;
    @Getter private boolean isTouchingWater;
    @Getter private boolean isTouchingLava;
    private boolean wasJumpPressed = false;
    private int jumpTriggerTime;
    private int noJumpDelay;
    private boolean wasSneakPressed = false;
    private double waterHeight;
    private double lavaHeight;
    private int ticksSinceLastPositionPacketSent;
    private final MutableVec3d stuckSpeedMultiplier = new MutableVec3d(0, 0, 0);
    @Getter private final MutableVec3d velocity = new MutableVec3d(0, 0, 0);
    private final Input movementInput = new Input();
    private InputRequestFuture inputRequestFuture = InputRequestFuture.rejected;
    private Input lastSentMovementInput = new Input(movementInput);
    @Getter private LocalizedCollisionBox playerCollisionBox = new LocalizedCollisionBox(getCollisionBox(Pose.STANDING), 0, 0, 0);
    private double gravity = 0.08;
    private float stepHeight = 0.6f;
    private float waterMovementEfficiency = 0.0f;
    private float movementEfficiency = 0.0f;
    private float speed = 0.10000000149011612f;
    private float sneakSpeed = 0.3f;
    private float jumpStrength = 0.42f;
    private float flyingSpeed = 0.05f;
    private boolean onGroundNoBlocks = false;
    // e-bounce SYNTH: drive a byte-for-byte MovePlayerPos stream (vanilla jump parabola + smooth horizontal +
    // continuously-held fall-flying), BYPASSING the physics engine, to match a real ElytraFly client's accepted
    // packet pattern (the bot's own physics introduced onGround/velocity inconsistencies that Grim rubberbanded).
    // E-bounce continuous re-deploy hook. ElytraPilot requests this each bounce tick; Bot.tick consumes it AFTER
    // updateFallFlying() reads the server metadata but BEFORE physics, so the server's ground-clear echo (0x08) can't
    // race in and leave the physics on air-drag for a tick — that 1-tick drag divergence from Grim's prediction was
    // what set the bounce back at ~24 b/s. (Re-deploying from the module's earlier onTick lost that race.)
    private boolean bounceEdgeDeploy;
    private boolean bounceRedeploy;
    private double bounceRedeployMinY;

    private boolean eBounceActive;
    private float eBounceYaw;
    private float eBouncePitch;
    private double eBounceRoadY;
    private double eBouncePerTick;   // target horizontal blocks/tick (the airborne-glide cruise speed)
    private double eBounceVx;        // synthesized horizontal speed; smooth-ramps 0 -> target then holds (v += (target-v)*0.5)
    private double eBounceVy;        // synthesized vertical velocity (jump arc, then gentle porpoise)
    private int eBounceTick;         // ticks since the synth engaged (drives liftoff jump + deploy timing)

    // --- Hover flight: 6b6t-native alternative to e-bounce. Once a real elytra takeoff is confirmed (isFallFlying,
    // read from the server's own entity metadata, not assumed), every tick asserts an absolute target position
    // directly -- no physics sim, onGround always honestly false -- instead of e-bounce's road-relative jump-arc
    // math. The caller (ElytraPilot.tickHover) owns the travel/route planning and updates the target every tick.
    private static final int HOVER_REDEPLOY_GAP_TICKS = 10;        // ticks between redeploy attempts while gliding is down
    private static final int HOVER_SLOW_REDEPLOY_GAP_TICKS = 40;   // back off to this gap after repeated refusals
    private static final int HOVER_MAX_FAILED_REDEPLOYS = 6;
    private boolean hoverFlightActive;
    private double hoverTargetX, hoverTargetY, hoverTargetZ;
    private int hoverTicksSinceRedeployAttempt;
    private int hoverFailedRedeploys;

    // --- Boat control: self-driven boat physics (a server-side port of Minecraft's AbstractBoat tick). When active
    // and the bot is seated in a boat, Bot.tick simulates the boat from the per-tick input the Boat module submits
    // and REPORTS the result via ServerboundMoveVehiclePacket (boats are client-authoritative — the controlling
    // passenger's client moves the boat and the server trusts it). The Boat module is the guidance layer on top
    // (manual steering / go-to-coordinate), exactly like ElytraPilot drives the e-bounce synth above.
    private enum BoatStatus { IN_WATER, UNDER_WATER, UNDER_FLOWING_WATER, ON_LAND, IN_AIR }
    private static final double BOAT_WIDTH = 1.375;
    private static final double BOAT_HEIGHT = 0.5625;
    private static final double BOAT_HALF_W = BOAT_WIDTH / 2.0; // 0.6875
    private boolean boatControlActive;        // module-driven: simulate + steer the ridden boat vs. ride it passively
    private int boatVehicleId = -1;           // entity id the sim is currently seeded for; re-seed when it changes
    private double boatX, boatY, boatZ;       // boat authoritative position (bottom-centre of the hull AABB)
    private float boatYaw;                     // boat heading (independent of the player's look yaw)
    private final MutableVec3d boatVel = new MutableVec3d(0, 0, 0);
    private float boatDeltaRotation;           // accumulated turn rate, decayed by invFriction each tick
    private double boatWaterLevel = -Double.MAX_VALUE;
    private double boatLastYd;
    private float boatLandFriction;
    private float boatInvFriction;
    private BoatStatus boatStatus = BoatStatus.IN_AIR;
    private BoatStatus boatOldStatus = BoatStatus.IN_AIR;
    private boolean boatOnGround;
    private boolean boatLeftPaddleTurning, boatRightPaddleTurning;
    private boolean boatInForward, boatInBack, boatInLeft, boatInRight; // this tick's input (set by submitBoatInput)
    private boolean lastBoatInputForward, lastBoatInputBack, lastBoatInputLeft, lastBoatInputRight;

    @Getter Optional<BlockPos> supportingBlockPos = Optional.empty();
    @Getter private boolean horizontalCollision = false;
    private boolean horizontalCollisionMinor = false;
    @Getter private boolean verticalCollision = false;
    @Getter private final PlayerInteractionManager interactions = new PlayerInteractionManager();
    // todo: local attribute cache
    private static final Attribute DEFAULT_SPEED_ATTRIBUTE = new Attribute(AttributeType.Builtin.MOVEMENT_SPEED, 0.10000000149011612f);
    private Attribute speedAttribute = DEFAULT_SPEED_ATTRIBUTE;
    private boolean tickSkipped = false;
    private final double[] pistonDeltas = new double[]{0.0, 0.0, 0.0};
    private int pistonDeltasGameTime;
    private ItemStack useItem = Container.EMPTY_STACK;
    private Hand usingItemHand = Hand.MAIN_HAND;
    private boolean startedUsingItem = false;
    private int groundedGlideTicks = 0;

    public Bot() {
        EVENT_BUS.subscribe(
            this,
            // we want this to be one of the last thing that happens in the tick
            // to allow other modules to update the player's input
            // other modules can also do actions after this tick by setting an even lower priority
            of(ClientBotTick.class, TICK_PRIORITY, this::tick),
            of(ClientBotTick.class, POST_TICK_PRIORITY, this::postTick),
            of(ClientBotTick.Starting.class, this::handleClientTickStarting),
            of(ClientBotTick.Stopped.class, this::handleClientTickStopped),
            of(ClientTickEvent.class, this::tickWhilePlayerControlling)
        );
    }

    private void tickWhilePlayerControlling(ClientTickEvent event) {
        if (!Proxy.getInstance().hasActivePlayer()) return;
        syncFromCache(false);
        var currentPose = pose;
        updatePlayerPose();
        if (currentPose != pose) {
            SpectatorSync.sendPlayerPose();
        }
        for (var entity : CACHE.getEntityCache().getEntities().values()) {
            if (!entity.isRemoved()) {
                entity.setTickCount(entity.getTickCount() + 1);
            }
        }
    }

    private void handleClientTickStarting(final ClientBotTick.Starting event) {
        syncFromCache(false);
    }

    private void handleClientTickStopped(final ClientBotTick.Stopped event) {
        if (isSneaking) {
            sendClientPacketAsync(new ServerboundPlayerCommandPacket(CACHE.getPlayerCache().getEntityId(), PlayerState.STOP_SNEAKING));
        }
        if (isSprinting) {
            sendClientPacketAsync(new ServerboundPlayerCommandPacket(CACHE.getPlayerCache().getEntityId(), PlayerState.STOP_SPRINTING));
        }
    }

    void requestMovement(final InputRequest request, final InputRequestFuture inputRequestFuture) {
        var reqInput = request.input();
        if (reqInput != null) {
            movementInput.apply(reqInput);
        }
        var reqYaw = request.yaw();
        var reqPitch = request.pitch();
        if (reqYaw != null) {
            float difference = reqYaw - this.yaw;
            if (difference > 180) difference -= 360;
            else if (difference < -180) difference += 360;
            this.requestedYaw = this.yaw + difference;
        } else {
            this.requestedYaw = this.yaw;
        }
        if (reqPitch != null) {
            this.requestedPitch = MathHelper.clamp(reqPitch, -90f, 90f);
            if (CONFIG.debug.botPitchPrecisionClamping) {
                float difference = Math.abs(reqPitch - this.pitch);
                if (difference < 0.01f) { // avoid flagging for very small adjustments
                    this.requestedPitch = this.pitch;
                }
            }
        } else {
            this.requestedPitch = this.pitch;
        }
        this.inputRequestFuture = inputRequestFuture;
    }

    private void interactionTick() {
        try {
            if (isUsingItem()) {
                if (CONFIG.debug.botUseItemRequiresRightClickHold) {
                    if (!movementInput.isRightClick()) {
                        interactions.releaseUsingItem();
                        releaseUsingItem();
                    }
                } else {
                    // let server decide to release it for us
                    // breaks ability for inputs API to release used item
                    // but may be needed for older plugin compat
                }
            }
            if (movementInput.clickRequiresRotation) {
                if (!MathHelper.isYawInRange(requestedYaw, yaw, 0.1f) || !MathHelper.isPitchInRange(requestedPitch, pitch, 0.1f)) {
                    interactions.stopDestroyBlock();
                    return;
                }
            }
            if (movementInput.isLeftClick()) {
                var raycast = movementInput.clickTarget.apply(getBlockReachDistance(), getEntityInteractDistance());
                if (raycast.hit() && raycast.isBlock()) {
                    int blockX = raycast.block().x();
                    int blockY = raycast.block().y();
                    int blockZ = raycast.block().z();
                    if (!interactions.isDestroying(blockX, blockY, blockZ)) {
                        if (interactions.startDestroyBlock(
                            MathHelper.floorI(blockX),
                            MathHelper.floorI(blockY),
                            MathHelper.floorI(blockZ),
                            raycast.block().direction())
                        ) {
                            inputRequestFuture.setClickResult(ClickResult.LeftClickResult.startDestroyBlock(blockX, blockY, blockZ, raycast.block().block()));
                        } else {
                            interactions.stopDestroyBlock();
                        }
                    } else {
                        if (interactions.continueDestroyBlock(
                            MathHelper.floorI(blockX),
                            MathHelper.floorI(blockY),
                            MathHelper.floorI(blockZ),
                            raycast.block().direction())
                        ) {
                            inputRequestFuture.setClickResult(ClickResult.LeftClickResult.continueDestroyBlock(blockX, blockY, blockZ, raycast.block().block()));
                        } else {
                            interactions.stopDestroyBlock();
                        }
                    }
                    sendClientPacketAsync(new ServerboundSwingPacket(Hand.MAIN_HAND));
                    return;
                } else if (raycast.hit() && raycast.isEntity() && raycast.entity().entityData().attackable()) {
                    debug("Click attacking entity: {} [{}, {}, {}]", raycast.entity().entity().getEntityType(), raycast.entity().entity().getX(), raycast.entity().entity().getY(), raycast.entity().entity().getZ());
                    interactions.attackEntity(raycast.entity());
                    sendClientPacketAsync(new ServerboundSwingPacket(Hand.MAIN_HAND));
                    inputRequestFuture.setClickResult(ClickResult.LeftClickResult.attackEntity(raycast.entity().entity()));
                } else {
                    debug("Left click swing");
                    sendClientPacketAsync(new ServerboundSwingPacket(Hand.MAIN_HAND));
                    inputRequestFuture.setClickResult(ClickResult.LeftClickResult.swing());
                }
            } else if (movementInput.isRightClick()) {
                var raycast = movementInput.clickTarget.apply(getBlockReachDistance(), getEntityInteractDistance());
                Hand hand = movementInput.hand;
                if (raycast.hit() && raycast.isBlock()) {
                    debug("Right click {} block at: [{}, {}, {}]", hand, raycast.block().x(), raycast.block().y(), raycast.block().z());
                    interactions.useItemOn(hand, raycast.block());
                    sendClientPacketAsync(new ServerboundSwingPacket(hand));
                    inputRequestFuture.setClickResult(ClickResult.RightClickResult.useItemOnBlock(raycast.block().x(), raycast.block().y(), raycast.block().z(), raycast.block().block()));
                } else if (raycast.hit() && raycast.isEntity()) {
                    debug("Right click {} entity: {} [{}, {}, {}]", hand, raycast.entity().entity().getEntityType(), raycast.entity().entity().getX(), raycast.entity().entity().getY(), raycast.entity().entity().getZ());
                    interactions.interactAt(hand, raycast.entity());
                    interactions.interact(hand, raycast.entity());
                    sendClientPacketAsync(new ServerboundSwingPacket(hand));
                    inputRequestFuture.setClickResult(ClickResult.RightClickResult.useItemOnEntity(raycast.entity().entity()));
                } else if (CACHE.getPlayerCache().getEquipment(hand) != Container.EMPTY_STACK) {
                    if (isUsingItem()) {
                        debug("Right click {} continue use item", hand);
                        // todo: new right click result type?
                        inputRequestFuture.setClickResult(ClickResult.RightClickResult.useItem());
                    } else {
                        debug("Right click {} use item", hand);
                        var res = interactions.useItem(hand);
                        sendClientPacketAsync(new ServerboundSwingPacket(hand));
                        inputRequestFuture.setClickResult(ClickResult.RightClickResult.useItem());
                        if (res == InteractionResult.CONSUME) {
                            startUsingItem(hand);
                        }
                    }
                }
            }
            interactions.stopDestroyBlock();
        } catch (final Exception e) {
            CLIENT_LOG.error("Error during interaction tick", e);
        }
    }

    void onInteractionTickSkipped() {
        interactions.stopDestroyBlock();
        tickSkipped = true;
    }

    private void tick(final ClientBotTick event) {
        tickSkipped = false;
        if (!CACHE.getChunkCache().isChunkLoaded((int) x >> 4, (int) z >> 4)) {
            onInteractionTickSkipped();
            return;
        }

        if (resyncTeleport()) {
            onInteractionTickSkipped();
            return;
        }

        if (CACHE.getPlayerCache().getThePlayer().isSleeping() && CONFIG.debug.botAutoExitBed) {
            debug("Player sleeping, sending leave bed packet");
            sendClientPacketAwait(new ServerboundPlayerCommandPacket(CACHE.getPlayerCache().getEntityId(), PlayerState.LEAVE_BED));
            onInteractionTickSkipped();
            return;
        }

        if (CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
            // vehicle passengers ticked in EntityCache
            // so player can move outside the bot tick logic in this class
            syncRiddenPosition();
        }

        // stop movement and interaction inputs while a container is open
        if (handleOpenContainer()) {
            movementInput.reset();
            this.inputRequestFuture.complete(false);
        } else {
            if (!CONFIG.debug.botRotateBeforeInteract) {
                interactionTick();
            }
            this.yaw = this.requestedYaw;
            this.pitch = this.requestedPitch;
            if (CONFIG.debug.botRotateBeforeInteract) {
                interactionTick();
            }
            updatingUsingItem();
        }

        // if these aren't equal something has gone wrong
        wasSneaking = CACHE.getPlayerCache().isSneaking();
        lastSprinting = CACHE.getPlayerCache().isSprinting();

        updateInWaterStateAndDoFluidPushing();

        if (Math.abs(velocity.getX()) < 0.003) velocity.setX(0);
        if (Math.abs(velocity.getY()) < 0.003) velocity.setY(0);
        if (Math.abs(velocity.getZ()) < 0.003) velocity.setZ(0);

        if (CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
            velocity.set(0, 0, 0);
        }

        updateFallFlying();
        // A glide the server never accepted (a locally opened elytra it rejected) is never cleared by it: its flag
        // didn't change, so no metadata comes. Standing on the ground the server always stops gliding, so after a
        // few grounded ticks drop the stale local flag -- otherwise elytra physics on the ground leave the bot crawling.
        groundedGlideTicks = isFallFlying && onGround ? groundedGlideTicks + 1 : 0;
        if (groundedGlideTicks >= 10) {
            groundedGlideTicks = 0;
            debug("Clearing a stale fall-flying flag (on the ground for 10 ticks)");
            stopFallFlying();
        }

        // Jump-toggle e-bounce: when the server's fall-flying clear lands mid-tick and jump was released last tick,
        // press jump now so the vanilla edge-deploy below re-engages the glide this tick instead of next.
        if (bounceEdgeDeploy) {
            bounceEdgeDeploy = false;
            if (!isFallFlying && !onGround && !wasJumpPressed && !movementInput.jumping) movementInput.jumping = true;
        }

        isSlowMovement = !isFlying
            && !isSwimming
            && !CACHE.getPlayerCache().getThePlayer().isInVehicle()
            && canPlayerFitWithinBlocksAndEntitiesWhen(getCollisionBox(Pose.SNEAKING))
            && (wasSneaking || !CACHE.getPlayerCache().getThePlayer().isSleeping() && !canPlayerFitWithinBlocksAndEntitiesWhen(getCollisionBox(Pose.STANDING)))
            || ((pose == Pose.SWIMMING || (!isFallFlying && pose == Pose.FALL_FLYING)) && !isTouchingWater);
        if (CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
            isSlowMovement = false;
        }
        isSneaking = movementInput.sneaking;
        isSprinting = movementInput.sprinting
            && (lastSprinting || isOnGround())
            && (lastSprinting || !CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().containsKey(Effect.BLINDNESS))
            && !isTouchingWater
            && CACHE.getPlayerCache().getThePlayer().getFood() > 6
            && !(horizontalCollision && !horizontalCollisionMinor);
        if (isSprinting != lastSprinting) applySprintingSpeedAttributeModifier();

        var selfDimensions = getEntityDimensions(pose);
        var bbWidth = selfDimensions.getWidth();
        moveTowardsClosestSpace(getX() - bbWidth * 0.35, getZ() + bbWidth * 0.35);
        moveTowardsClosestSpace(getX() - bbWidth * 0.35, getZ() - bbWidth * 0.35);
        moveTowardsClosestSpace(getX() + bbWidth * 0.35, getZ() - bbWidth * 0.35);
        moveTowardsClosestSpace(getX() + bbWidth * 0.35, getZ() + bbWidth * 0.35);

        updateSwimming();
        boolean didUpdateFlyState = false;
        if (CACHE.getPlayerCache().isCanFly()) { // creative flight
            if (CACHE.getPlayerCache().getGameMode() == GameMode.SPECTATOR) {
                if (!CACHE.getPlayerCache().isFlying()) {
                    CACHE.getPlayerCache().setFlying(true);
                    didUpdateFlyState = true;
                    onUpdateAbilities();
                }
            } else if (!wasJumpPressed && movementInput.isJumping()) { // && !isAutoJump
                if (jumpTriggerTime == 0) {
                    jumpTriggerTime = 7;
                } else if (!isSwimming()) {
                    CACHE.getPlayerCache().setFlying(!CACHE.getPlayerCache().isFlying());
                    if (CACHE.getPlayerCache().isFlying() && isOnGround()) {
                        jump();
                    }
                    didUpdateFlyState = true;
                    onUpdateAbilities();
                    jumpTriggerTime = 0;
                }
            }
        }
        if (movementInput.jumping && !didUpdateFlyState && !wasJumpPressed && !onClimbable() && tryToStartFallFlying()) {
            sendClientPacketAsync(new ServerboundPlayerCommandPacket(CACHE.getPlayerCache().getEntityId(), PlayerState.START_ELYTRA_FLYING));
        }
        // E-bounce continuous re-deploy: re-engage fall-flying here (after updateFallFlying read the metadata, before
        // physics) so the inbound server ground-clear can't overwrite our optimistic deploy mid-tick and drop the
        // physics to air-drag for a frame (the desync that capped the bounce at ~24). Consume-once: the module
        // (ElytraPilot.tickBounce) re-requests it every airborne tick via requestBounceRedeploy().
        if (bounceRedeploy) {
            bounceRedeploy = false;
            // Only re-deploy at/near the apex (vy below the threshold) so the RISE stays ballistic (full gravity -> low
            // apex, never into the nether ceiling) and fall-flying glides only the descent — the real capture's profile.
            if (!this.onGround && this.y > bounceRedeployMinY
                    && this.velocity.getY() < CONFIG.client.extra.elytraPilot.bounceRedeployMaxVy
                    && tryToStartFallFlying()) {
                sendClientPacketAsync(new ServerboundPlayerCommandPacket(CACHE.getPlayerCache().getEntityId(), PlayerState.START_ELYTRA_FLYING));
            }
        }
        if (isFlying) {
            int verticalDirection = 0;
            if (this.movementInput.isSneaking()) {
                verticalDirection--;
            }

            if (this.movementInput.isJumping()) {
                verticalDirection++;
            }

            if (verticalDirection != 0) {
                velocity.add(
                    0.0,
                    verticalDirection * flyingSpeed * 3.0f,
                    0
                );
            }
        }

        if (movementInput.isJumping()) {
            if (this.onGround && this.noJumpDelay == 0 && (!isTouchingWater && !isTouchingLava)) {
                jump();
                this.noJumpDelay = 10;
            } else if (isTouchingWater || isTouchingLava) {
                this.velocity.setY(this.velocity.getY() + 0.04F);
            }
            // todo: lava swimming
            // todo: full jump when at water surface
        } else this.noJumpDelay = 0;

        final MutableVec3d movementInputVec = getMovementInputVec();
        if (isTouchingWater && isSneaking && !isFlying) velocity.setY(velocity.getY() - 0.04f);
        if (CACHE.getPlayerCache().getGameMode() == GameMode.SPECTATOR) {
            // todo: handle creative and spectator mode movement
            //  for now, we just stay still (unless in a vehicle)
            //  ideally we'd check if isFlying = true
            //  but we don't cache or intercept where this would be set server side yet
            velocity.set(0, 0, 0);
        } else if (eBounceActive) {
            tickEBounce();   // synthesize the exact MovePlayerPos trajectory; skip the physics engine entirely
        } else if (hoverFlightActive) {
            tickHoverFlight();
        } else {
            playerTravel(movementInputVec);
            tryCheckInsideBlocks();
        }
        if (this.jumpTriggerTime > 0) --this.jumpTriggerTime;
        if (this.noJumpDelay > 0) --this.noJumpDelay;

        if (onGround && isFlying && CACHE.getPlayerCache().getGameMode() != GameMode.SPECTATOR) {
            isFlying = false;
            this.onUpdateAbilities();
        }

        if (CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
            this.isSneaking = this.wasSneaking = false;
            this.isSprinting = this.lastSprinting = false;
            syncPlayerCollisionBox();
            updateAttributes();

            // If the Boat module is driving, simulate + report the boat ourselves (it sends MoveVehicle/Paddle/Input).
            // Otherwise ride passively: just send a look-rotation and an empty input so the server keeps us seated.
            boolean drove = boatControlActive && tickBoatControl();
            if (!drove) {
                sendClientPacketsAsync(
                    new ServerboundMovePlayerRotPacket(false, horizontalCollision, this.yaw, this.pitch),
                    new ServerboundPlayerInputPacket(false, false, false, false, movementInput.jumping, movementInput.sneaking, false)
                );
            }
            lastSentMovementInput = Input.builder().build();
        } else {
            // send movement packets based on position
            if (wasSneaking != isSneaking) {
                sendClientPacketAsync(new ServerboundPlayerCommandPacket(
                    CACHE.getPlayerCache().getEntityId(),
                    isSneaking ? PlayerState.START_SNEAKING : PlayerState.STOP_SNEAKING));
            }
            if (lastSprinting != isSprinting) {
                sendClientPacketAsync(new ServerboundPlayerCommandPacket(
                    CACHE.getPlayerCache().getEntityId(),
                    isSprinting ? PlayerState.START_SPRINTING : PlayerState.STOP_SPRINTING));
            }
            if (!lastSentMovementInput.equals(movementInput)) {
                sendClientPacketAsync(new ServerboundPlayerInputPacket(
                    movementInput.pressingForward,
                    movementInput.pressingBack,
                    movementInput.pressingLeft,
                    movementInput.pressingRight,
                    movementInput.jumping,
                    movementInput.sneaking,
                    movementInput.sprinting
                ));
                lastSentMovementInput = new Input(movementInput);
            }
            double xDelta = this.x - this.lastX;
            double yDelta = this.y - this.lastY;
            double zDelta = this.z - this.lastZ;
            double pitchDelta = this.pitch - this.lastPitch;
            double yawDelta = this.yaw - this.lastYaw;
            ++this.ticksSinceLastPositionPacketSent;
            boolean shouldUpdatePos = MathHelper.squareLen(xDelta, yDelta, zDelta) > MathHelper.square(2.0E-4) || this.ticksSinceLastPositionPacketSent >= 20;
            boolean shouldUpdateRot = pitchDelta != 0.0 || yawDelta != 0.0;
            if (shouldUpdatePos && shouldUpdateRot) {
                sendClientPacketAsync(new ServerboundMovePlayerPosRotPacket(this.onGround, horizontalCollision, this.x, this.y, this.z, this.yaw, this.pitch));
            } else if (shouldUpdatePos) {
                sendClientPacketAsync(new ServerboundMovePlayerPosPacket(this.onGround, horizontalCollision, this.x, this.y, this.z));
            } else if (shouldUpdateRot) {
                sendClientPacketAsync(new ServerboundMovePlayerRotPacket(this.onGround, horizontalCollision, this.yaw, this.pitch));
            } else if (this.lastOnGround != this.onGround) {
                sendClientPacketAsync(new ServerboundMovePlayerStatusOnlyPacket(this.onGround, horizontalCollision));
            }

            if (shouldUpdatePos) {
                this.lastX = this.x;
                this.lastY = this.y;
                this.lastZ = this.z;
                this.ticksSinceLastPositionPacketSent = 0;
            }

            if (shouldUpdateRot) {
                this.lastYaw = this.yaw;
                this.lastPitch = this.pitch;
            }

            this.lastOnGround = this.onGround;
            this.wasSneaking = this.isSneaking;
            this.lastSprinting = this.isSprinting;
        }
        tickEntityPushing();
        var currentPose = pose;
        updatePlayerPose();
        if (currentPose != pose) {
            SpectatorSync.sendPlayerPose();
        }
        tickEntities();
        this.wasJumpPressed = movementInput.jumping;
        this.wasSneakPressed = movementInput.sneaking;
        this.movementInput.reset();
    }

    void postTick(ClientBotTick event) {
        this.inputRequestFuture.complete(!tickSkipped);
        if (this.inputRequestFuture.getNow()) {
            this.inputRequestFuture.notifyListeners();
        }
        this.inputRequestFuture = InputRequestFuture.rejected;
        sendClientPacketAwait(ServerboundClientTickEndPacket.INSTANCE);
    }

    void updatingUsingItem() {
        if (startedUsingItem) {
            if (useItem != CACHE.getPlayerCache().getEquipment(usingItemHand)) {
                this.stopUsingItem();
            }
        }
    }

    void startUsingItem(Hand hand) {
        var item = CACHE.getPlayerCache().getEquipment(hand);
        if (item != Container.EMPTY_STACK && !startedUsingItem) {
            startedUsingItem = true;
            usingItemHand = hand;
            useItem = item;
        }
    }

    void stopUsingItem() {
        this.useItem = Container.EMPTY_STACK;
        this.startedUsingItem = false;
    }

    public boolean isUsingItem() {
        return startedUsingItem;
    }

    void releaseUsingItem() {
        if (useItem != Container.EMPTY_STACK) {
            // todo: only impl for crossbow
//            if (this.useItem.useOnRelease()) {
//                this.updatingUsingItem();
//            }
        }
        stopUsingItem();
    }

    void completeUsingItem() {
        if (this.isUsingItem()) {
            if (!Objects.equals(this.useItem, CACHE.getPlayerCache().getEquipment(usingItemHand))) {
                releaseUsingItem();
            } else {
                if (useItem != Container.EMPTY_STACK && this.isUsingItem()) {
                    stopUsingItem();
                }
            }
        }
    }

    public void onEntityEvent(EntityEvent event) {
        if (event == EntityEvent.PLAYER_FINISH_USING_ITEM) {
            completeUsingItem();
        }
    }

    public void onMetadataUpdated(final List<EntityMetadata<?, ?>> metadata) {
        for (var m : metadata) {
            if (m.getId() == 8) { // https://minecraft.wiki/w/Java_Edition_protocol/Entity_metadata?oldid=2849368#Living_Entity
                Byte mdVal = (Byte) m.getValue();
                // from LivingEntity
                if (startedUsingItem && useItem == Container.EMPTY_STACK) {
                    useItem = CACHE.getPlayerCache().getEquipment(usingItemHand);
                } else if (!startedUsingItem && useItem != Container.EMPTY_STACK) {
                    useItem = Container.EMPTY_STACK;
                }
                // from LocalPlayer
                var handActiveFlag = (mdVal & 1) > 0;
                var hand = (mdVal & 2) > 0 ? Hand.OFF_HAND : Hand.MAIN_HAND;
                if (handActiveFlag && !startedUsingItem) {
                    startUsingItem(hand);
                } else if (!handActiveFlag && startedUsingItem) {
                    stopUsingItem();
                }
            }
        }
    }

    private void tickEntities() {
        for (var entity : CACHE.getEntityCache().getEntities().values()) {
            if (!entity.isRemoved()) {
                entity.setTickCount(entity.getTickCount() + 1);
            }
            if (entity == CACHE.getPlayerCache().getThePlayer()) continue;
            switch (entity.getEntityType()) {
                case FIREWORK_ROCKET -> {
                    var attachedEntityId = entity.getMetadataValue(9, MetadataTypes.OPTIONAL_VARINT, OptionalInt.class);
                    if (attachedEntityId == null) continue;
                    if (attachedEntityId.getAsInt() != CACHE.getPlayerCache().getEntityId()) continue;
                    if (!isFallFlying) continue;
                    var lookVector = MathHelper.calculateViewVector(yaw, pitch);
                    velocity.add(
                        lookVector.getX() * 0.1 + (lookVector.getX() * 1.5 - this.velocity.getX()) * 0.5,
                        lookVector.getY() * 0.1 + (lookVector.getY() * 1.5 - velocity.getY()) * 0.5,
                        lookVector.getZ() * 0.1 + (lookVector.getZ() * 1.5 - this.velocity.getZ()) * 0.5
                    );
                }
            }
        }
    }

    private void updateFallFlying() {
        var fallFlyingMetadata = CACHE.getPlayerCache().getThePlayer().getMetadata().get(0);
        if (fallFlyingMetadata instanceof ByteEntityMetadata byteEntityMetadata) {
            var b = byteEntityMetadata.getPrimitiveValue();
            isFallFlying = (b & 0x80) != 0;
        } else {
            isFallFlying = false;
        }
    }

    // returns true if a container is open
    private boolean handleOpenContainer() {
        boolean isContainerOpen = CONFIG.client.inventory.ncpStrict
            ? CACHE.getPlayerCache().getInventoryCache().getActiveContainerId() != -1
            : CACHE.getPlayerCache().getInventoryCache().getOpenContainerId() != 0;
        if (isContainerOpen) {
            int containerId = CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
            if (INVENTORY.hasActiveRequest()) {
                if (containerId != INVENTORY.requestedContainerId()) {
                    debug("Closing open container: {} for inventory request: {}", containerId, INVENTORY.requestedContainerId());
                    sendClientPacketAwait(new ServerboundContainerClosePacket(
                        CACHE.getPlayerCache().getInventoryCache().getOpenContainerId()
                    ));
                    isContainerOpen = false;
                }
            } else if (CONFIG.client.inventory.autoCloseOpenContainers) {
                long containerOpenedAt = CACHE.getPlayerCache().getInventoryCache().getContainerOpenedAt();
                long lastContainerClick = CACHE.getPlayerCache().getInventoryCache().getLastContainerClick();
                if (System.currentTimeMillis() - Math.max(containerOpenedAt, lastContainerClick) >= TimeUnit.SECONDS.toMillis(CONFIG.client.inventory.autoCloseOpenContainerAfterSeconds)) {
                    debug("Auto closing open container: {}", containerId);
                    sendClientPacketAwait(new ServerboundContainerClosePacket(
                        CACHE.getPlayerCache().getInventoryCache().getOpenContainerId()
                    ));
                    isContainerOpen = false;
                }
            }
        }
        return isContainerOpen;
    }

    public CollisionBox getCollisionBox(Pose pose) {
        return poseDimensions.get(pose).getCollisionBox();
    }

    public EntityDimensions getEntityDimensions(Pose pose) {
        return poseDimensions.get(pose);
    }

    private static final String SPRINT_ATTRIBUTE_ID = "minecraft:sprinting";
    private static final AttributeModifier SPRINT_ATTRIBUTE_MODIFIER = new AttributeModifier(
        SPRINT_ATTRIBUTE_ID,
        0.3f,
        ModifierOperation.ADD_MULTIPLIED_TOTAL
    );

    // the server will send us this attribute
    // but not in time for us to apply it on the first tick
    // the vanilla client also applies this attribute locally ahead of time
    private void applySprintingSpeedAttributeModifier() {
        getLocalAttributeValue(speedAttribute, 0.10000000149011612f);
        if (speedAttribute == null) return;
        List<AttributeModifier> modifiers = speedAttribute.getModifiers();
        if (isSprinting) {
            for (AttributeModifier modifier : modifiers) {
                if (SPRINT_ATTRIBUTE_ID.equals(modifier.getId())) {
                    return;
                }
            }
            modifiers.add(SPRINT_ATTRIBUTE_MODIFIER);
            this.speed = getLocalAttributeValue(speedAttribute, 0.10000000149011612f);
        } else {
            for (AttributeModifier modifier : modifiers) {
                if (SPRINT_ATTRIBUTE_ID.equals(modifier.getId())) {
                    modifiers.remove(modifier);
                    this.speed = getLocalAttributeValue(speedAttribute, 0.10000000149011612f);
                    return;
                }
            }
        }
    }

    private MutableVec3d getMovementInputVec() {
        float strafe = 0.0F;
        if (movementInput.pressingLeft) ++strafe;
        if (movementInput.pressingRight) --strafe;
        var usingItem = startedUsingItem && !CACHE.getPlayerCache().getThePlayer().isInVehicle();
        if (usingItem) strafe *= 0.2F;
        if (isSlowMovement) strafe *= sneakSpeed;
        strafe = strafe * 0.98f;
        float fwd = 0.0F;
        if (movementInput.pressingForward) ++fwd;
        if (movementInput.pressingBack) --fwd;
        if (usingItem) fwd *= 0.2F;
        if (isSlowMovement) fwd *= sneakSpeed;
        fwd = fwd * 0.98f;
        return new MutableVec3d(strafe, 0, fwd);
    }

    private void jump() {
        float jumpPower = getJumpPower();
        if (!(jumpPower <= 1.0E-5f)) {
            this.velocity.setY(Math.max(jumpPower, velocity.getY()));
            if (this.isSprinting) {
                float sprintAngle = yaw * (float) (Math.PI / 180.0);
                this.velocity.setX(this.velocity.getX() - (Math.sin(sprintAngle) * 0.2F));
                this.velocity.setZ(this.velocity.getZ() + (Math.cos(sprintAngle) * 0.2F));
            }
        }
    }

    private float getJumpPower() {
        Block inBlock = World.getBlock(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z));
        float inBlockJumpFactor = inBlock.jumpFactor();
        float supportingBlockJumpFactor = 1.0f;
        if (supportingBlockPos.isPresent()) {
            Block supportingBlock = World.getBlock(supportingBlockPos.get());
            supportingBlockJumpFactor = supportingBlock.jumpFactor();
        }
        float blockJumpFactor = inBlockJumpFactor == 1.0f ? supportingBlockJumpFactor : inBlockJumpFactor;
        float jumpBoostPower = 0f;
        if (CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().containsKey(Effect.JUMP_BOOST)) {
            jumpBoostPower = 0.1f * (CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().get(Effect.JUMP_BOOST).getAmplifier() + 1.0f);
        }

        return jumpStrength * blockJumpFactor + jumpBoostPower;
    }

    public void handlePlayerPosRotate(final int teleportId) {
        syncFromCache(false);
        CLIENT_LOG.info("Server teleport {} to: {}, {}, {}", teleportId, String.format("%.8f", this.x), String.format("%.8f", this.y), String.format("%.8f", this.z));
        sendClientPacketAwait(new ServerboundAcceptTeleportationPacket(teleportId));
        sendClientPacketAwait(new ServerboundMovePlayerPosRotPacket(false, false, this.x, this.y, this.z, this.yaw, this.pitch));
        CLIENT_LOG.debug("Accepted teleport: {}", teleportId);
        this.velocity.set(CACHE.getPlayerCache().getVelX(), CACHE.getPlayerCache().getVelY(), CACHE.getPlayerCache().getVelZ());
    }

    public void handlePlayerRotate() {
        syncFromCache(false);
    }

    public void handleRespawn() {
        syncFromCache(true);
    }

    private void playerTravel(MutableVec3d movementInputVec) {
        if (!CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
             if (isSwimming) {
                 var lookAngle = MathHelper.calculateViewVector(yaw, pitch);
                 double lookY = lookAngle.getY();
                 double yFactor = lookY < -0.2 ? 0.085 : 0.06;
                 if (lookY <= 0.0
                     || movementInput.isJumping()
                     || World.getFluidState(MathHelper.floorI(x), MathHelper.floorI(y + 1.0 - 0.1), MathHelper.floorI(z)) != null
                 ) {
                     velocity.add(0, ((lookY - velocity.getY()) * yFactor), 0);
                 }
             }
            if (isFlying) {
                var d = velocity.getY();
                travel(movementInputVec);
                velocity.setY(d * 0.6);
            } else {
                travel(movementInputVec);
            }
        } else {
            travel(movementInputVec);
        }
    }

    private void travel(MutableVec3d movementInputVec) {
        if (isTouchingWater || isTouchingLava) {
            travelInFluid(movementInputVec);
        } else if (isFallFlying) {
            travelFallFlying(movementInputVec);
        } else {
            travelInAir(movementInputVec);
        }
    }

    private void travelInFluid(MutableVec3d movementInputVec) {
        double beforeMoveY = getY();
        if (isTouchingWater) {
            boolean falling = velocity.getY() <= 0.0;
            float waterSlowdown = isSprinting ? 0.9f : 0.8f;
            float waterSpeed = 0.02f;
            float movementEfficiency = this.waterMovementEfficiency;
            if (!onGround) movementEfficiency *= 0.5f;
            if (movementEfficiency > 0.0f) {
                waterSlowdown += (0.54600006F - waterSlowdown) * movementEfficiency;
                waterSpeed += (this.speed - waterSpeed) * movementEfficiency;
            }
            if (CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().containsKey(Effect.DOLPHINS_GRACE)) {
                waterSlowdown = 0.96f;
            }
            updateVelocity(waterSpeed, movementInputVec);
            move(MoverType.SELF, new MutableVec3d(velocity));
            if (horizontalCollision && onClimbable()) {
                velocity.setY(0.2);
            }
            velocity.multiply(waterSlowdown, 0.8f, waterSlowdown);
            double fluidFallingAdjustedY;
            if (falling && Math.abs(velocity.getY() - 0.005) >= 0.003 && Math.abs(velocity.getY() - gravity / 16.0) < 0.003) {
                fluidFallingAdjustedY = -0.003;
            } else {
                fluidFallingAdjustedY = velocity.getY() - gravity / 16.0;
            }
            velocity.setY(fluidFallingAdjustedY);
        } else { // lava
            updateVelocity(0.02f, movementInputVec);
            move(MoverType.SELF, new MutableVec3d(velocity));
            if (lavaHeight <= 0.4) {
                velocity.multiply(0.5, 0.8, 0.5);
                double fluidFallingAdjustedY;
                boolean falling = velocity.getY() <= 0.0;
                if (falling && Math.abs(velocity.getY() - 0.005) >= 0.003 && Math.abs(velocity.getY() - gravity / 16.0) < 0.003) {
                    fluidFallingAdjustedY = -0.003;
                } else {
                    fluidFallingAdjustedY = velocity.getY() - gravity / 16.0;
                }
                velocity.setY(fluidFallingAdjustedY);
            } else {
                velocity.multiply(0.5);
            }
            if (gravity != 0.0) {
                velocity.add(0, -gravity / 4.0, 0);
            }
        }
        // todo: autojump when near shore block. need more checks for water level collisions
        if (horizontalCollision && isFree(playerCollisionBox.move(velocity.getX(), velocity.getY() + 0.6 - getY() + beforeMoveY, velocity.getZ()))) {
            velocity.setY(0.3);
        }
    }

    private boolean isFree(final LocalizedCollisionBox cb) {
        return World.getCollidingBlockStatesInside(cb).isEmpty() && !World.containsLiquid(cb);
    }

    private void travelFallFlying(MutableVec3d movementInputVec) {
        if (velocity.getY() > -0.5 && fallDistance < 1) {
            fallDistance = 1;
        }
        var lookVec = MathHelper.calculateViewVector(yaw, pitch);
        float pitchRad = pitch * (float) (Math.PI / 180.0);
        double hLookVec = Math.sqrt(lookVec.getX() * lookVec.getX() + lookVec.getZ() * lookVec.getZ());
        double hVel = velocity.horizontalDistance();
        double lookVecLen = lookVec.length();
        double cosPitch = Math.cos(pitchRad);
        cosPitch = cosPitch * cosPitch * Math.min(1.0, lookVecLen / 0.4);
        velocity.add(0, gravity * (-1.0 + cosPitch * 0.75), 0);
        if (velocity.getY() < 0 && hLookVec > 0) {
            double m = velocity.getY() * -0.1 * cosPitch;
            velocity.add(lookVec.getX() * m / hLookVec, m, lookVec.getZ() * m / hLookVec);
        }
        if (pitchRad < 0 && hLookVec > 0) {
            double m = hVel * -Math.sin(pitchRad) * 0.04;
            velocity.add(-lookVec.getX() * m / hLookVec, m * 3.2, -lookVec.getZ() * m / hLookVec);
        }
        if (hLookVec > 0) {
            velocity.add((lookVec.getX() / hLookVec * hVel - velocity.getX()) * 0.1, 0, (lookVec.getZ() / hLookVec * hVel - velocity.getZ()) * 0.1);
        }
        velocity.multiply(0.99, 0.98, 0.99);
        move(MoverType.SELF, new MutableVec3d(velocity));
    }

    private void travelInAir(MutableVec3d movementInputVec) {
        final Block floorBlock = World.getBlock(getVelocityAffectingPos());
        float floorSlipperiness = this.onGround ? floorBlock.friction() : 1.0f;
        float friction = floorSlipperiness * 0.91f;
        applyMovementInput(movementInputVec, floorSlipperiness);
        if (!isFlying) velocity.setY(velocity.getY() - gravity);
        velocity.multiply(friction, 0.9800000190734863, friction);
    }

    private double[] collectCandidateStepUpHeights(LocalizedCollisionBox playerCB, List<LocalizedCollisionBox> colliders, double deltaY, double maxUpStep) {
        DoubleSet doubleSet = new DoubleArraySet(4);
        for (var cb : colliders) {
            double minYDelta = cb.minY() - playerCB.minY();
            if (!(minYDelta < 0) && minYDelta != deltaY) {
                if (minYDelta > maxUpStep) {
                    continue;
                }
                doubleSet.add(minYDelta);
            }
            double maxYDelta = cb.maxY() - playerCB.minY();
            if (!(maxYDelta < 0) && maxYDelta != deltaY) {
                if (maxYDelta > maxUpStep) {
                    continue;
                }
                doubleSet.add(maxYDelta);
            }
        }
        double[] doubleArray = doubleSet.toDoubleArray();
        DoubleArrays.unstableSort(doubleArray);
        return doubleArray;
    }

    private MutableVec3d collide(MutableVec3d movement) {
        List<LocalizedCollisionBox> blockCollisionBoxes = getCollidingCbsWithMojank(
            playerCollisionBox.stretch(movement.getX(), movement.getY(), movement.getZ()));
        MutableVec3d adjustedMovement = collidePlayerBoundingBox(movement, playerCollisionBox, blockCollisionBoxes);
        boolean isYAdjusted = movement.getY() != adjustedMovement.getY();
        boolean isXAdjusted = movement.getX() != adjustedMovement.getX();
        boolean isZAdjusted = movement.getZ() != adjustedMovement.getZ();
        boolean isYAdjustedAndPrevFalling = isYAdjusted && movement.getY() < 0;
        if (stepHeight > 0 && ((isYAdjustedAndPrevFalling) || onGround) && (isXAdjusted || isZAdjusted)) {
            LocalizedCollisionBox playerCB = isYAdjustedAndPrevFalling ? playerCollisionBox.move(0, adjustedMovement.getY(), 0) : playerCollisionBox;
            LocalizedCollisionBox stepUpXZCb = playerCB.stretch(movement.getX(), stepHeight, movement.getZ());
            if (!isYAdjustedAndPrevFalling) {
                stepUpXZCb = stepUpXZCb.stretch(0, -1.0E-5, 0);
            }

            blockCollisionBoxes.addAll(getCollidingCbsWithMojank(stepUpXZCb));
            double[] stepUpHeights = collectCandidateStepUpHeights(playerCB, blockCollisionBoxes, adjustedMovement.getY(), stepHeight);

            for (double stepUpHeight : stepUpHeights) {
                var stepCollision = collidePlayerBoundingBox(new MutableVec3d(movement.getX(), stepUpHeight, movement.getZ()), playerCB, blockCollisionBoxes);
                if (stepCollision.horizontalLengthSquared() > adjustedMovement.horizontalLengthSquared()) {
                    double deltaY = playerCollisionBox.minY() - playerCB.minY();
                    stepCollision.setY(stepCollision.getY() - deltaY);
                    return stepCollision;
                }
            }
        }
        return adjustedMovement;
    }

    private void move(MoverType type, MutableVec3d movement) {
        if (type == MoverType.PISTON) {
            limitPistonMovement(movement);
            if (movement.lengthSquared() == 0) return;
        }
        if (stuckSpeedMultiplier.lengthSquared() > 1.0E-7) {
            movement.multiply(stuckSpeedMultiplier.getX(), stuckSpeedMultiplier.getY(), stuckSpeedMultiplier.getZ());
            stuckSpeedMultiplier.set(0, 0, 0);
            velocity.set(0, 0, 0);
        }

        // in-place velocity update
        if (type == MoverType.SELF) {
            maybeBackOffFromEdge(movement);
        }

        var collidedVec = collide(movement);

        boolean isXAdjusted = !MathHelper.equal(collidedVec.getX(), movement.getX());
        boolean isYAdjusted = !MathHelper.equal(collidedVec.getY(), movement.getY());
        boolean isZAdjusted = !MathHelper.equal(collidedVec.getZ(), movement.getZ());

        horizontalCollision = isXAdjusted || isZAdjusted;
        verticalCollision = isYAdjusted;
        boolean verticalCollisionBelow = verticalCollision && movement.getY() < 0;
        setOnGround(verticalCollisionBelow, collidedVec);
        horizontalCollisionMinor = horizontalCollision && isHorizontalCollisionMinor();

        if (horizontalCollision) {
            if (isXAdjusted) velocity.setX(0.0);
            if (isZAdjusted) velocity.setZ(0.0);
        }
        if (isYAdjusted) velocity.setY(0.0);

        final LocalizedCollisionBox movedPlayerCollisionBox = playerCollisionBox.move(
            collidedVec.getX(),
            collidedVec.getY(),
            collidedVec.getZ());

        // todo: apply block falling effects like bouncing off slime blocks

        this.x = ((movedPlayerCollisionBox.minX() + movedPlayerCollisionBox.maxX()) / 2.0);
        this.y = movedPlayerCollisionBox.minY();
        this.z = ((movedPlayerCollisionBox.minZ() + movedPlayerCollisionBox.maxZ()) / 2.0);
        syncPlayerCollisionBox();
        float velocityMultiplier = MathHelper.lerp(movementEfficiency, this.getBlockSpeedFactor(), 1.0f);
        velocity.multiply(velocityMultiplier, 1.0, velocityMultiplier);
    }

    private void limitPistonMovement(MutableVec3d movement) {
        if (movement.lengthSquared() <= 1.0E-7) return;
        int gameTime = CACHE.getPlayerCache().getThePlayer().getTickCount();
        if (gameTime != pistonDeltasGameTime) {
            Arrays.fill(pistonDeltas, 0.0);
            pistonDeltasGameTime = gameTime;
        }
        if (movement.getX() != 0.0) {
            double d = applyPistonMovementRestriction(Direction.Axis.X, movement.getX());
            movement.set(Math.abs(d) <= 1.0E-5F ? 0 : d, 0, 0);
        } else if (movement.getY() != 0.0) {
            double d = applyPistonMovementRestriction(Direction.Axis.Y, movement.getY());
            movement.set(0, Math.abs(d) <= 1.0E-5F ? 0 : d, 0);
        } else if (movement.getZ() != 0.0) {
            double d = applyPistonMovementRestriction(Direction.Axis.Z, movement.getZ());
            movement.set(0, 0, Math.abs(d) <= 1.0E-5F ? 0 : d);
        }
    }

    private double applyPistonMovementRestriction(Direction.Axis axis, double distance) {
        int i = axis.ordinal();
        double clamped = Math.clamp(distance + pistonDeltas[i], -0.51, 0.51);
        distance = clamped - pistonDeltas[i];
        pistonDeltas[i] = clamped;
        return distance;
    }

    public boolean canBePushedByPistons() {
        return !Proxy.getInstance().hasActivePlayer()
            && CACHE.getPlayerCache().getGameMode() != GameMode.SPECTATOR
            && !CACHE.getPlayerCache().getThePlayer().isInVehicle();
    }

    public void moveByPiston(MutableVec3d movement) {
        move(MoverType.PISTON, movement);
        tryCheckInsideBlocks();
    }

    public boolean isSupportedBy(BlockPos pos) {
        return supportingBlockPos.isPresent() && supportingBlockPos.get().equals(pos);
    }

    private boolean isHorizontalCollisionMinor() {
        float yawRads = yaw * (float) (Math.PI / 180.0);
        double sinYaw = Math.sin(yawRads);
        double cosYaw = Math.cos(yawRads);
        double leftImpulse = movementInput.pressingLeft && movementInput.pressingRight
            ? 0
            : (movementInput.pressingRight
                ? -1
                : (movementInput.pressingLeft
                    ? 1
                    : 0));
        double forwardImpulse = movementInput.pressingForward && movementInput.pressingBack
            ? 0
            : (movementInput.pressingBack
                ? -1
                : (movementInput.pressingForward
                    ? 1
                    : 0));
        double g = leftImpulse * cosYaw - forwardImpulse * sinYaw;
        double h = forwardImpulse * cosYaw + leftImpulse * sinYaw;
        double i = MathHelper.square(g) + MathHelper.square(h);
        double j = MathHelper.square(velocity.getX()) + MathHelper.square(velocity.getZ());
        if (!(i < 1.0E-5F) && !(j < 1.0E-5F)) {
            double k = g * velocity.getX() + h * velocity.getZ();
            double l = Math.acos(k / Math.sqrt(i * j));
            return l < 0.13962634F;
        } else {
            return false;
        }
    }

    private void tryCheckInsideBlocks() {
        // blockstates we're checking don't all have collision boxes, so no intersect check
        var collidingBlockStates = World.getBlockStatesInside(playerCollisionBox);
        if (collidingBlockStates.isEmpty()) return;
        for (int i = 0; i < collidingBlockStates.size(); i++) {
            var localState = collidingBlockStates.get(i);
            if (localState.block() == BlockRegistry.BUBBLE_COLUMN) {
                var dragDownState = World.getBlockStateProperty(localState.block(), localState.id(), BlockStateProperties.DRAG);
                if (dragDownState == null) continue;
                if (dragDownState) {
                    if (World.getBlock(localState.x(), localState.y() + 1, localState.z()).isAir()) {
                        velocity.setY(Math.max(-0.9, velocity.getY() - 0.03));
                    } else {
                        velocity.setY(Math.max(-0.3, velocity.getY() - 0.03));
                    }
                } else {
                    if (World.getBlock(localState.x(), localState.y() + 1, localState.z()).isAir()) {
                        velocity.setY(Math.min(1.8, velocity.getY() + 0.1));
                    } else {
                        velocity.setY(Math.min(0.7, velocity.getY() + 0.06));
                    }
                }
            } else if (localState.block() == BlockRegistry.COBWEB) {
                fallDistance = 0.0;
                stuckSpeedMultiplier.set(0.25, 0.05, 0.25);
            } else if (localState.block() == BlockRegistry.HONEY_BLOCK) {
                // todo: changes in 1.21.3
                if (isSlidingDownHoneyBlock(localState.x(), localState.y(), localState.z())) {
                    if (velocity.getY() < -0.13) {
                        double d = -0.05 / velocity.getY();
                        velocity.multiply(d, 1, d);
                        velocity.setY(-0.05);
                    } else {
                        velocity.setY(-0.05);
                    }
                }
            } else if (localState.block() == BlockRegistry.POWDER_SNOW) {
                int floorX = MathHelper.floorI(getX());
                int floorY = MathHelper.floorI(getY());
                int floorZ = MathHelper.floorI(getZ());
                if (floorX == localState.x() && floorY == localState.y() && floorZ == localState.z()) {
                    fallDistance = 0.0;
                    stuckSpeedMultiplier.set(0.9, 1.5, 0.9);
                }
            } else if (localState.block() == BlockRegistry.SWEET_BERRY_BUSH) {
                fallDistance = 0.0;
                stuckSpeedMultiplier.set(0.8, 0.75, 0.8);
            }
        }
    }

    private boolean isSlidingDownHoneyBlock(int x, int y, int z) {
        if (onGround) {
            return false;
        } else if (getY() > (double)y + 0.9375 - 1.0E-7) {
            return false;
        } else if (velocity.getY() >= -0.08) {
            return false;
        } else {
            double xDiff = Math.abs((double)x + 0.5 - getX());
            double zDiff = Math.abs((double)z + 0.5 - getZ());
            double inBB = 0.4375 + 0.3;
            return xDiff + 1.0E-7 > inBB || zDiff + 1.0E-7 > inBB;
        }
    }

    private void setOnGround(boolean onGround, MutableVec3d movement) {
        this.onGround = onGround;
        updateSupportingBlockPos(onGround, movement);
    }

    private void updateSupportingBlockPos(boolean onGround, MutableVec3d movement) {
        if (onGround) {
            var cb = new LocalizedCollisionBox(
                playerCollisionBox.minX(), playerCollisionBox.maxX(),
                playerCollisionBox.minY() - 1.0E-6, playerCollisionBox.minY(),
                playerCollisionBox.minZ(), playerCollisionBox.maxZ(),
                x, y, z)
                .move(movement.getX(), movement.getY(), movement.getZ());
            var supportPos = World.findSupportingBlockPos(cb);
            if (supportPos.isEmpty() && !this.onGroundNoBlocks) {
                var beforeMoveCb = cb.move(-movement.getX(), 0, -movement.getZ());
                this.supportingBlockPos = supportPos = World.findSupportingBlockPos(beforeMoveCb);
            } else {
                this.supportingBlockPos = supportPos;
            }
            this.onGroundNoBlocks = supportPos.isEmpty();
        } else {
            this.onGroundNoBlocks = false;
            if (this.supportingBlockPos.isPresent()) this.supportingBlockPos = Optional.empty();
        }
    }

    private BlockPos getVelocityAffectingPos() {
        if (this.supportingBlockPos.isPresent()) {
            BlockPos blockPos = this.supportingBlockPos.get();
            // todo: fences and walls calcs
            return new BlockPos(blockPos.x(), MathHelper.floorI(this.y - 0.500001), blockPos.z());
        } else {
            return new BlockPos(MathHelper.floorI(this.x), MathHelper.floorI(this.y - 0.500001), MathHelper.floorI(this.z));
        }
    }

    private MutableVec3d collidePlayerBoundingBox(MutableVec3d movement, LocalizedCollisionBox pCollisionBox, List<LocalizedCollisionBox> blockCollisionBoxes) {
        double xVel = movement.getX();
        double yVel = movement.getY();
        double zVel = movement.getZ();
        if (yVel != 0.0) {
            for (LocalizedCollisionBox cb : blockCollisionBoxes) {
                yVel = cb.collideY(pCollisionBox, yVel);
            }
            pCollisionBox = pCollisionBox.move(0.0, yVel, 0.0);
        }
        boolean isMoreZMovement = Math.abs(xVel) < Math.abs(zVel);
        if (isMoreZMovement && zVel != 0.0) {
            for (LocalizedCollisionBox cb : blockCollisionBoxes) {
                zVel = cb.collideZ(pCollisionBox, zVel);
            }
            pCollisionBox = pCollisionBox.move(0.0, 0.0, zVel);
        }
        if (xVel != 0.0) {
            for (LocalizedCollisionBox cb : blockCollisionBoxes) {
                xVel = cb.collideX(pCollisionBox, xVel);
            }
            pCollisionBox = pCollisionBox.move(xVel, 0.0, 0.0);
        }
        if (!isMoreZMovement && zVel != 0.0) {
            for (LocalizedCollisionBox cb : blockCollisionBoxes) {
                zVel = cb.collideZ(pCollisionBox, zVel);
            }
        }
        return new MutableVec3d(xVel, yVel, zVel);
    }

    private boolean shouldAdjustLedgeSneak() {
        return this.isOnGround()
//            || this.fallDistance < this.stepHeight
            && !World.isSpaceEmpty(playerCollisionBox.move(0.0, -this.stepHeight, 0.0));
    }

    private void maybeBackOffFromEdge(MutableVec3d movement) {
        if (!this.isFlying
            && movement.getY() <= 0.0
            && isSneaking
            && shouldAdjustLedgeSneak()) {
            double xMovement = movement.getX();
            double zMovement = movement.getZ();

            while(xMovement != 0.0 && World.isSpaceEmpty(playerCollisionBox.move(xMovement, -this.stepHeight, 0.0))) {
                if (xMovement < 0.05 && xMovement >= -0.05)
                    xMovement = 0.0;
                else if (xMovement > 0.0)
                    xMovement -= 0.05;
                else
                    xMovement += 0.05;
            }
            while(zMovement != 0.0 && World.isSpaceEmpty(playerCollisionBox.move(0.0, -this.stepHeight, zMovement))) {
                if (zMovement < 0.05 && zMovement >= -0.05)
                    zMovement = 0.0;
                else if (zMovement > 0.0)
                    zMovement -= 0.05;
                else
                    zMovement += 0.05;
            }
            while(xMovement != 0.0 && zMovement != 0.0 && World.isSpaceEmpty(playerCollisionBox.move(xMovement, -this.stepHeight, zMovement))) {
                if (xMovement < 0.05 && xMovement >= -0.05)
                    xMovement = 0.0;
                else if (xMovement > 0.0)
                    xMovement -= 0.05;
                else
                    xMovement += 0.05;

                if (zMovement < 0.05 && zMovement >= -0.05)
                    zMovement = 0.0;
                else if (zMovement > 0.0)
                    zMovement -= 0.05;
                else
                    zMovement += 0.05;
            }
            movement.setX(xMovement);
            movement.setZ(zMovement);
        }
    }

    private void syncPlayerCollisionBox() {
        // todo: handle sneaking collision box y change
        //  need to store some additional state about the player's sneaking status in the cb or elsewhere
        playerCollisionBox = new LocalizedCollisionBox(getCollisionBox(pose), x, y, z);
    }

    private void applyMovementInput(MutableVec3d movementInputVec, float slipperiness) {
        float movementSpeed = this.getMovementSpeed(slipperiness);
        updateVelocity(movementSpeed, movementInputVec);
        if (onClimbable()) {
            float maxV = 0.15F;
            double velX = Math.clamp(velocity.getX(), -maxV, maxV);
            double velZ = Math.clamp(velocity.getZ(), -maxV, maxV);
            double velY = Math.max(velocity.getY(), -maxV);
            if (velY < 0.0
                && World.getBlock(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z)) != BlockRegistry.SCAFFOLDING
                && isSneaking
            ) {
                velY = 0.0;
            }

            velocity.set(velX, velY, velZ);
        }
        move(MoverType.SELF, new MutableVec3d(velocity));
        if (horizontalCollision || movementInput.jumping) {
            Block inBlock = World.getBlock(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z));
            if (onClimbable() || inBlock == BlockRegistry.POWDER_SNOW) { // todo: or inside powder snow
                velocity.setY(0.2);
            }
        }
    }

    private void tickEntityPushing() {
        if (!CONFIG.debug.entityPushing) return;
        if (CACHE.getPlayerCache().getGameMode() == GameMode.SPECTATOR) return;
        var selfTeam = CACHE.getTeamCache().getTeamsByPlayer().get(CACHE.getProfileCache().getProfile().getName());
        var selfCollisionRule = selfTeam == null ? CollisionRule.ALWAYS : selfTeam.getCollisionRule();
        if (selfCollisionRule == CollisionRule.NEVER) return;
        List<EntityLiving> pushableEntities = new ArrayList<>(0);
        for (var it = CACHE.getEntityCache().getEntities().values().iterator(); it.hasNext(); ) {
            var entity = it.next();
            if (entity == CACHE.getPlayerCache().getThePlayer()) continue;
            if (!(entity instanceof EntityLiving entityLiving)) continue;
            var otherScoreboardName = entity.getUuid().toString();
            if (entity instanceof EntityPlayer entityPlayer) {
                var playerListEntry = CACHE.getTabListCache().get(entityPlayer.getUuid());
                if (playerListEntry.isPresent()) {
                    if (playerListEntry.get().getGameMode() == GameMode.SPECTATOR) continue;
                    otherScoreboardName = playerListEntry.get().getName();
                }
            }
            var otherTeam = CACHE.getTeamCache().getTeamsByPlayer().get(otherScoreboardName);
            var otherCollisionRule = otherTeam == null ? CollisionRule.ALWAYS : otherTeam.getCollisionRule();
            if (otherCollisionRule == CollisionRule.NEVER) {
                continue;
            } else {
                var teamsAllied = selfTeam != null && selfTeam.equals(otherTeam);
                if ((selfCollisionRule == CollisionRule.PUSH_OWN_TEAM || otherCollisionRule == CollisionRule.PUSH_OWN_TEAM) && teamsAllied) {
                    continue;
                } else {
                    if ((selfCollisionRule == CollisionRule.PUSH_OTHER_TEAMS || otherCollisionRule == CollisionRule.PUSH_OTHER_TEAMS) && !teamsAllied) {
                        continue;
                    }
                }
            }
            if (CACHE.getPlayerCache().distanceSqToSelf(entity) > 16.0) continue;
            EntityType entityType = entityLiving.getEntityType();
            if (entityType == EntityType.HORSE
                || entityType == EntityType.CAMEL
                || entityType == EntityType.DONKEY
                || entityType == EntityType.LLAMA
                || entityType == EntityType.MULE
                || entityType == EntityType.SKELETON_HORSE
                || entityType == EntityType.TRADER_LLAMA
                || entityType == EntityType.ZOMBIE_HORSE
            ) {
                // todo: cache passenger data in entity cache
                //  we should be store both its has passengers, and if it is a passenger to which other entity
                boolean hasPassenger = CACHE.getEntityCache().getEntities().values().stream()
                    .anyMatch(e -> e.isInVehicle() && e.getVehicleId() == entityLiving.getEntityId());
                if (hasPassenger) continue;
                else pushableEntities.add(entityLiving);
            }
            if (entityType == EntityType.MINECART
                || entityType == EntityType.CHEST_MINECART
                || entityType == EntityType.COMMAND_BLOCK_MINECART
                || entityType == EntityType.FURNACE_MINECART
                || entityType == EntityType.HOPPER_MINECART
                || entityType == EntityType.TNT_MINECART
                || entityType == EntityType.SPAWNER_MINECART
            ) {
                boolean hasPassenger = entityType == EntityType.MINECART
                    && CACHE.getEntityCache().getEntities().values().stream()
                        .anyMatch(e -> e.isInVehicle() && e.getVehicleId() == entityLiving.getEntityId());
                if (hasPassenger) continue;
                pushableEntities.add(entityLiving);
            }
            if (entityType == EntityType.ARMOR_STAND) continue;
            if (entityType == EntityType.BAT) continue;
            if (entityType.toString().endsWith("_BOAT") || entityType.toString().endsWith("_RAFT")) {
                boolean hasPassenger = CACHE.getEntityCache().getEntities().values().stream()
                    .anyMatch(e -> e.isInVehicle() && e.getVehicleId() == entityLiving.getEntityId());
                if (hasPassenger) continue;
                pushableEntities.add(entityLiving);
            }
            if (entityType == EntityType.PARROT) {
                pushableEntities.add(entityLiving);
            }
            EntityData entityData = ENTITY_DATA.getEntityData(entityType);
            if (entityData == null) continue;
            if (entityData.livingEntity()) {
                boolean isSpectator = false;
                if (entityLiving instanceof EntityPlayer player) {
                    isSpectator = CACHE.getTabListCache().get(player.getUuid())
                        .map(PlayerListEntry::getGameMode)
                        .filter(gm -> gm == GameMode.SPECTATOR)
                        .isPresent();
                }
                if (entityLiving.isAlive() && !isSpectator && !World.onClimbable(entityLiving)) {
                    pushableEntities.add(entityLiving);
                }
            }
        }
        if (pushableEntities.isEmpty()) return;
        var playerCB = getPlayerCollisionBox().inflate(0.2, -0.1, 0.2);
        for (int i = 0; i < pushableEntities.size(); i++) {
            var entity = pushableEntities.get(i);
            var entityCB = ENTITY_DATA.getCollisionBox(entity);
            if (!playerCB.intersects(entityCB)) continue;
            double xDiff = entity.getX() - getX();
            double zDiff = entity.getZ() - getZ();
            double maxAbsDiff = MathHelper.absMax(xDiff, zDiff);
            if (maxAbsDiff >= 0.01) {
                maxAbsDiff = Math.sqrt(maxAbsDiff);
                xDiff /= maxAbsDiff;
                zDiff /= maxAbsDiff;
                double inside = Math.min(1.0, 1.0 / maxAbsDiff);
                xDiff *= inside;
                zDiff *= inside;
                xDiff *= 0.05;
                zDiff *= 0.05;
                velocity.add(-xDiff, 0, -zDiff);
            }
        }
    }

    private void updateVelocity(float speed, MutableVec3d movementInput) {
        MutableVec3d vec3d = movementInputToVelocity(movementInput, speed, this.yaw);
        this.velocity.add(vec3d);
    }

    private MutableVec3d movementInputToVelocity(MutableVec3d movementInput, float speed, float yaw) {
        double movementLengthSquared = movementInput.lengthSquared();
        if (movementLengthSquared < 1.0E-7) {
            return MutableVec3d.ZERO;
        } else {
            if (movementLengthSquared > 1.0) movementInput.normalize();
            movementInput.multiply(speed);
            float yawSin = (float) Math.sin(yaw * 0.017453292f);
            float yawCos = (float) Math.cos(yaw * 0.017453292f);
            return new MutableVec3d(
                movementInput.getX() * (double)yawCos - movementInput.getZ() * (double)yawSin,
                movementInput.getY(),
                movementInput.getZ() * (double)yawCos + movementInput.getX() * (double)yawSin);
        }
    }

    private float getMovementSpeed(float slipperiness) {
        return this.onGround ? this.speed * (0.21600002f / (slipperiness * slipperiness * slipperiness)) : getPlayerFlyingSpeed();
    }

    private float getPlayerFlyingSpeed() {
        if (isFlying && !CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
            return isSprinting() ? this.flyingSpeed * 2.0f : this.flyingSpeed;
        } else {
            return this.isSprinting() ? 0.025999999F : 0.02F;
        }
    }

    private float getBlockSpeedFactor() {
        if (this.isFallFlying || this.isFlying) return 1.0f;
        int blockX = MathHelper.floorI(x);
        int blockY = MathHelper.floorI(y);
        int blockZ = MathHelper.floorI(z);
        Block inBlock = World.getBlock(blockX, blockY, blockZ);
        float inBlockSpeedFactor = inBlock.speedFactor();
        if (inBlockSpeedFactor != 1.0f || World.isWater(World.getBlockStateId(blockX, blockY, blockZ))) return inBlockSpeedFactor;
        if (supportingBlockPos.isPresent()) {
            BlockPos pos = supportingBlockPos.get();
            blockX = pos.x();
            blockY = MathHelper.floorI(y - 0.500001);
            blockZ = pos.z();
        } else {
            blockX = MathHelper.floorI(x);
            blockY = MathHelper.floorI(y - 0.500001);
            blockZ = MathHelper.floorI(z);
        }
        Block underPlayer = World.getBlock(blockX, blockY, blockZ);
        return underPlayer.speedFactor();
    }

    public void handleSetMotion(final double motionX, final double motionY, final double motionZ) {
        this.velocity.set(motionX, motionY, motionZ);
    }

    public void handleExplosion(final ClientboundExplodePacket packet) {
        var knockback = packet.getPlayerKnockback();
        if (knockback != null) {
            this.velocity.add(knockback.getX(), knockback.getY(), knockback.getZ());
        }
    }

    public void syncFromCache(boolean full) {
        this.x = CACHE.getPlayerCache().getX();
        this.y = CACHE.getPlayerCache().getY();
        this.z = CACHE.getPlayerCache().getZ();
        this.yaw = this.lastYaw = this.requestedYaw = CACHE.getPlayerCache().getYaw();
        this.pitch = this.lastPitch = this.requestedPitch = CACHE.getPlayerCache().getPitch();
        this.onGround = this.lastOnGround = true; // todo: cache
        this.isFlying = CACHE.getPlayerCache().isFlying();
        this.wasJumpPressed = false;
        this.wasSneakPressed = false;
        this.velocity.set(0, 0, 0);
        this.supportingBlockPos = Optional.empty();
        this.onGroundNoBlocks = false;
        this.startedUsingItem = false;
        this.useItem = Container.EMPTY_STACK;
        this.usingItemHand = Hand.MAIN_HAND;
        if (full) {
            this.isSneaking = this.wasSneaking = isSlowMovement = false;
            this.isSprinting = this.lastSprinting = false;
        } else {
            this.isSneaking = this.wasSneaking = isSlowMovement = CACHE.getPlayerCache().isSneaking();
            this.isSprinting = this.lastSprinting = CACHE.getPlayerCache().isSprinting();
        }
        this.isSwimming = CACHE.getPlayerCache().getThePlayer().isSwimming();
        updateFallFlying();
        syncPlayerCollisionBox();
        updateAttributes();
    }

    // will cause desync unless we know that player is in a vehicle
    private void syncRiddenPosition() {
        if (!CACHE.getPlayerCache().getThePlayer().isInVehicle()) return;
        this.x = CACHE.getPlayerCache().getX();
        this.y = CACHE.getPlayerCache().getY();
        this.z = CACHE.getPlayerCache().getZ();
        this.yaw = CACHE.getPlayerCache().getYaw();
        this.pitch = CACHE.getPlayerCache().getPitch();
        syncPlayerCollisionBox();
    }

    private void updateInWaterStateAndDoFluidPushing() {
        updateInWaterStateAndDoWaterCurrentPushing();
        var currentDim = CACHE.getChunkCache().getCurrentDimension();
        double lavaSpeedMult = currentDim != null && currentDim == DimensionRegistry.THE_NETHER.get()
            ? 0.007
            : 0.0023333333333333335;
        if (updateFluidHeightAndDoFluidPushing(false, lavaSpeedMult)) {
            fallDistance = 0;
            isTouchingLava = true;
        } else {
            isTouchingLava = false;
        }
    }

    private void updateInWaterStateAndDoWaterCurrentPushing() {
        if (CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
            var vehicle = CACHE.getEntityCache().get(CACHE.getPlayerCache().getThePlayer().getVehicleId());
            // todo: check if boat is underwater
            if (vehicle != null && World.isBoat(vehicle.getEntityType())) {
                isTouchingWater = false;
                return;
            }
        }

        if (updateFluidHeightAndDoFluidPushing(true, 0.014)) {
            fallDistance = 0;
            isTouchingWater = true;
        } else {
            isTouchingWater = false;
        }
    }

    // todo: handle lava and water next to each other?
    private boolean updateFluidHeightAndDoFluidPushing(boolean waterFluid, double motionScale) {
        int floorX = MathHelper.floorI(playerCollisionBox.minX() + 0.001);
        int ceilX = MathHelper.ceilI(playerCollisionBox.maxX() - 0.001);
        int floorY = MathHelper.floorI(playerCollisionBox.minY() + 0.001);
        int ceilY = MathHelper.ceilI(playerCollisionBox.maxY() - 0.001);
        int floorZ = MathHelper.floorI(playerCollisionBox.minZ() + 0.001);
        int ceilZ = MathHelper.ceilI(playerCollisionBox.maxZ() - 0.001);
        double topFluidHDelta = 0.0;
        MutableVec3d pushVec = new MutableVec3d(0, 0, 0);
        int affectingFluidsCount = 0;
        boolean touched = false;

        for (int x = floorX; x < ceilX; x++) {
            for (int y = floorY; y < ceilY; y++) {
                for (int z = floorZ; z < ceilZ; z++) {
                    double fluidHeightToWorld;
                    var blockState = World.getBlockState(x, y, z);
                    var fluidState = World.getFluidState(blockState.id());
                    if (fluidState == null) continue;
                    if (waterFluid) {
                        if (!fluidState.water()) {
                            continue;
                        }
                    } else {
                        if (!fluidState.lava()) {
                            continue;
                        }
                    }
                    float fluidHeight = World.getFluidHeight(fluidState, x, y, z);
                    if (fluidHeight == 0 || (fluidHeightToWorld = y + fluidHeight) < playerCollisionBox.minY() + 0.001) continue;
                    touched = true;
                    topFluidHDelta = Math.max(fluidHeightToWorld - (playerCollisionBox.minY() + 0.001), topFluidHDelta);
                    if (!isFlying) {
                        var flowVec = World.getFluidFlow(blockState);
                        if (topFluidHDelta < 0.4) {
                            flowVec.multiply(topFluidHDelta);
                        }
                        pushVec.add(flowVec);
                        affectingFluidsCount++;
                    }
                }
            }
        }

        if (pushVec.lengthSquared() > 0) {
            if (affectingFluidsCount > 0) {
                pushVec.multiply(1.0 / affectingFluidsCount);
            }
            if (CACHE.getPlayerCache().getThePlayer().isInVehicle()) {
                pushVec.normalize();
            }
            pushVec.multiply(motionScale);
            if (Math.abs(velocity.getX()) < 0.003 && Math.abs(velocity.getZ()) < 0.003 && pushVec.length() < 0.0045000000000000005) {
                pushVec.normalize();
                pushVec.multiply(0.0045000000000000005);
            }
            velocity.add(pushVec);
        }
        if (waterFluid) {
            waterHeight = topFluidHDelta;
        } else {
            lavaHeight = topFluidHDelta;
        }
        return touched;
    }

    private boolean onClimbable() {
        var inBlock = World.getBlock(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z));
        if (inBlock.blockTags().contains(BlockTags.CLIMBABLE)) {
            return true;
        } else if (inBlock.blockTags().contains(BlockTags.TRAPDOORS)) {
            int blockStateId = World.getBlockStateId(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z));
            var openProperty = World.getBlockStateProperty(blockStateId, BlockStateProperties.OPEN);
            if (openProperty != null && openProperty) {
                int blockStateIdBelow = World.getBlockStateId(MathHelper.floorI(x), MathHelper.floorI(y) - 1, MathHelper.floorI(z));
                Block blockBelow = World.getBlock(blockStateIdBelow);
                if (blockBelow == BlockRegistry.LADDER) {
                    var ladderFacing = World.getBlockStateProperty(blockStateIdBelow, BlockStateProperties.FACING);
                    var trapdoorFacing = World.getBlockStateProperty(blockStateId, BlockStateProperties.FACING);
                    return ladderFacing == trapdoorFacing;
                }
            }
        }
        return false;
    }

    private void moveTowardsClosestSpace(double x, double z) {
        int posX = MathHelper.floorI(x);
        int posY = MathHelper.floorI(getY());
        int posZ = MathHelper.floorI(z);
        if (!suffocatesAt(posX, posY, posZ)) return;
        Direction resultDir = null;
        var minAxisOff = Double.MAX_VALUE;
        var directions = new Direction[]{Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH};
        for (var dir : directions) {
            double axisDir = dir.getAxis().choose(x - posX, 0, z - posZ);
            double axisOff = dir.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0 - axisDir : axisDir;
            if (axisOff < minAxisOff && !suffocatesAt(posX + dir.getNormal().getX(), posY + dir.getNormal().getY(), posZ + dir.getNormal().getZ())) {
                minAxisOff = axisOff;
                resultDir = dir;
            }
        }

        if (resultDir != null) {
            if (resultDir.getAxis() == Direction.Axis.X) {
                this.velocity.setX(0.1 * resultDir.getNormal().getX());
            } else {
                this.velocity.setZ(0.1 * resultDir.getNormal().getZ());
            }
        }
    }

    private boolean suffocatesAt(int blockPosX, int blockPosY, int blockPosZ) {
        var cb = new LocalizedCollisionBox(blockPosX, blockPosX + 1, playerCollisionBox.minY(), playerCollisionBox.maxY(), blockPosZ, blockPosZ + 1, blockPosX, blockPosY, blockPosZ)
            .inflate(-1.0E-7, -1.0E-7, -1.0E-7);
        var states = World.getCollidingBlockStatesInside(cb);
        // todo: this is not correct, there's more state we don't have in the blockstate
        // todo: extract all this logic from data generator, vanilla has a `isSuffocating` lambda property on blockstate
        return states.stream().anyMatch(state -> {
            if (state.block() == BlockRegistry.FARMLAND
                || state.block() == BlockRegistry.SOUL_SAND
                || state.block() == BlockRegistry.DIRT_PATH
                || state.block() == BlockRegistry.MUD
            ) {
                return true;
            }
            return state.block() != BlockRegistry.COBWEB
                && state.block() != BlockRegistry.BAMBOO_SAPLING
                && state.block() != BlockRegistry.MANGROVE_ROOTS
                && state.block() != BlockRegistry.MOVING_PISTON
                && state.block() != BlockRegistry.COPPER_GRATE
                && !state.block().blockTags().contains(BlockTags.LEAVES)
                && !state.block().name().contains("glass")
                && state.isSolidBlock() && state.isShapeFullBlock();
        });
    }

    private boolean resyncTeleport() {
        // can occur when a connected player disconnects in an unusual way like crashing
        if (!CACHE.getPlayerCache().getTeleportQueue().isEmpty()) {
            warn("Detected teleport desync, resyncing. queueSize: {}", CACHE.getPlayerCache().getTeleportQueue().size());
            int count = 0;
            while (!CACHE.getPlayerCache().getTeleportQueue().isEmpty() && count++ < 25) {
                var packet = CACHE.getPlayerCache().getTeleportQueue().poll();
                var cache = CACHE.getPlayerCache();
                cache
                    .setRespawning(false)
                    .setX((packet.getRelatives().contains(PositionElement.X) ? cache.getX() : 0.0d) + packet.getX())
                    .setY((packet.getRelatives().contains(PositionElement.Y) ? cache.getY() : 0.0d) + packet.getY())
                    .setZ((packet.getRelatives().contains(PositionElement.Z) ? cache.getZ() : 0.0d) + packet.getZ())
                    .setVelX((packet.getRelatives().contains(PositionElement.DELTA_X) ? cache.getVelX() : 0.0d) + packet.getDeltaX())
                    .setVelY((packet.getRelatives().contains(PositionElement.DELTA_Y) ? cache.getVelY() : 0.0d) + packet.getDeltaY())
                    .setVelZ((packet.getRelatives().contains(PositionElement.DELTA_Z) ? cache.getVelZ() : 0.0d) + packet.getDeltaZ())
                    .setYaw((packet.getRelatives().contains(PositionElement.Y_ROT) ? cache.getYaw() : 0.0f) + packet.getYaw())
                    .setPitch((packet.getRelatives().contains(PositionElement.X_ROT) ? cache.getPitch() : 0.0f) + packet.getPitch());
                debug("Sending queued teleport: {}", packet.getId());
                syncFromCache(false);
                this.velocity.set(CACHE.getPlayerCache().getVelX(), CACHE.getPlayerCache().getVelY(), CACHE.getPlayerCache().getVelZ());
                sendClientPacketAwait(new ServerboundAcceptTeleportationPacket(packet.getId()));
                sendClientPacketAwait(new ServerboundMovePlayerPosRotPacket(false, false, x, y, z, yaw, pitch));
            }
        }
        return !CACHE.getPlayerCache().getTeleportQueue().isEmpty();
    }

    public void updateAttributes() {
        this.speedAttribute = getClonedAttribute(AttributeType.Builtin.MOVEMENT_SPEED, DEFAULT_SPEED_ATTRIBUTE);
        this.speed = getLocalAttributeValue(speedAttribute, 0.10000000149011612f);
        applySprintingSpeedAttributeModifier();
        this.movementEfficiency = getAttributeValue(AttributeType.Builtin.MOVEMENT_EFFICIENCY, 0.0f);
        this.waterMovementEfficiency = getAttributeValue(AttributeType.Builtin.WATER_MOVEMENT_EFFICIENCY, 0.0f);
        this.stepHeight = getAttributeValue(AttributeType.Builtin.STEP_HEIGHT, 0.6f);
        this.gravity = getAttributeValue(AttributeType.Builtin.GRAVITY, 0.08f);
        this.jumpStrength = getAttributeValue(AttributeType.Builtin.JUMP_STRENGTH, 0.42f);
        this.sneakSpeed = getAttributeValue(AttributeType.Builtin.SNEAKING_SPEED, 0.3f);
        this.flyingSpeed = getAttributeValue(AttributeType.Builtin.FLYING_SPEED, 0.05f);
    }

    public float getAttributeValue(final AttributeType.Builtin attributeType, float defaultValue) {
        var attribute = CACHE.getPlayerCache().getThePlayer().getAttributes().get(attributeType);
        if (attribute == null) return defaultValue;
        double v1 = attribute.getValue();
        for (AttributeModifier modifier : attribute.getModifiers()) {
            if (modifier.getOperation() == ModifierOperation.ADD) {
                v1 += modifier.getAmount();
            }
        }
        double v2 = v1;
        for (AttributeModifier modifier : attribute.getModifiers()) {
            if (modifier.getOperation() == ModifierOperation.ADD_MULTIPLIED_BASE) {
                v2 += v1 * modifier.getAmount();
            }
        }
        for (AttributeModifier modifier : attribute.getModifiers()) {
            if (modifier.getOperation() == ModifierOperation.ADD_MULTIPLIED_TOTAL) {
                v2 *= 1.0 + modifier.getAmount();
            }
        }
        return (float) v2;
    }

    // todo: better solution for local attribute cache
    public float getLocalAttributeValue(final Attribute attribute, float defaultValue) {
        if (attribute == null) return defaultValue;
        double v1 = attribute.getValue();
        for (AttributeModifier modifier : attribute.getModifiers()) {
            if (modifier.getOperation() == ModifierOperation.ADD) {
                v1 += modifier.getAmount();
            }
        }
        double v2 = v1;
        for (AttributeModifier modifier : attribute.getModifiers()) {
            if (modifier.getOperation() == ModifierOperation.ADD_MULTIPLIED_BASE) {
                v2 += v1 * modifier.getAmount();
            }
        }
        for (AttributeModifier modifier : attribute.getModifiers()) {
            if (modifier.getOperation() == ModifierOperation.ADD_MULTIPLIED_TOTAL) {
                v2 *= 1.0 + modifier.getAmount();
            }
        }
        return (float) v2;
    }

    private Attribute getClonedAttribute(final AttributeType attributeType, final Attribute defaultAttribute) {
        var attribute = CACHE.getPlayerCache().getThePlayer().getAttributes().get(attributeType);
        if (attribute == null) return defaultAttribute;
        return new Attribute(attribute.getType(), attribute.getValue(), Lists.newArrayList(attribute.getModifiers()));
    }

    private boolean canPlayerFitWithinBlocksAndEntitiesWhen(CollisionBox poseCb) {
        var localizedPoseCb = new LocalizedCollisionBox(poseCb, x, y, z).inflate(-1.0E-7, -1.0E-7, -1.0E-7);
        var levelCbs = getCollidingCbsWithMojank(localizedPoseCb);
        for (int i = 0; i < levelCbs.size(); i++) {
            final var cb = levelCbs.get(i);
            if (localizedPoseCb.intersects(cb)) {
                return false;
            }
        }
        return true;
    }

    // todo: more general and less hacky solution
    //  needs api in cb accessor with entity collider context
    List<LocalizedCollisionBox> getCollidingCbsWithMojank(LocalizedCollisionBox playerCb) {
        var levelCbs = World.getIntersectingCollisionBoxes(playerCb);
        var collidingBlockStates = World.getCollidingBlockStatesInside(playerCb);
        for (var bs : collidingBlockStates) {
            if (bs.block() == BlockRegistry.SCAFFOLDING) {
                var defaultScaffoldCbs = bs.getLocalizedCollisionBoxes();
                if (getY() > bs.y() + 1 - 1.0E-5 && !movementInput.sneaking) {
                    // keep solid cbs
                } else {
                    var distProp = bs.getProperty(BlockStateProperties.STABILITY_DISTANCE);
                    var bottomProp = bs.getProperty(BlockStateProperties.BOTTOM);
                    levelCbs.removeAll(defaultScaffoldCbs);
                    if (distProp != null && bottomProp != null && distProp != 0 && bottomProp && getY() > bs.y() - 1.0E-5) {
                        var unstableBottomCb = new LocalizedCollisionBox(new CollisionBox(0, 1, 0, 0.125, 0, 1), bs.x(), bs.y(), bs.z());
                        levelCbs.add(unstableBottomCb);
                        // replaced cbs
                    } else {
                        // no cbs, removed above
                    }
                }
            }
        }
        return levelCbs;
    }

    // ============================== Boat control (AbstractBoat tick port) ==============================
    // Engaged by the Boat module. While active and seated in a boat, the in-vehicle branch of tick() calls
    // tickBoatControl(): we run Minecraft's boat physics locally, write the result onto the boat entity in the
    // cache (so EntityCache's passenger tick snaps the bot onto it), and report it to the server via MoveVehicle —
    // the same packets a vanilla client sends while rowing.

    public void startBoatControl() {
        boatControlActive = true;
        boatVehicleId = -1; // force a re-seed from the server transform on the next mounted tick
    }

    public void stopBoatControl() {
        boatControlActive = false;
        boatVehicleId = -1;
        boatInForward = boatInBack = boatInLeft = boatInRight = false;
    }

    public boolean isBoatControlActive() { return boatControlActive; }
    public double getBoatX() { return boatX; }
    public double getBoatZ() { return boatZ; }
    public float getBoatYaw() { return boatYaw; }

    /** Submit this tick's steering input. Called by the Boat module's guidance loop before tick() runs. */
    public void submitBoatInput(boolean forward, boolean back, boolean left, boolean right) {
        boatInForward = forward;
        boatInBack = back;
        boatInLeft = left;
        boatInRight = right;
    }

    /** @return true if we drove a boat this tick (simulated + sent vehicle packets); false to fall back to passive. */
    private boolean tickBoatControl() {
        var player = CACHE.getPlayerCache().getThePlayer();
        var vehicle = CACHE.getEntityCache().get(player.getVehicleId());
        if (vehicle == null || !World.isBoat(vehicle.getEntityType())) return false;

        if (boatVehicleId != vehicle.getEntityId()) {
            // (re)seed the local sim from the server's last known boat transform on (re)mount
            boatVehicleId = vehicle.getEntityId();
            boatX = vehicle.getX();
            boatY = vehicle.getY();
            boatZ = vehicle.getZ();
            boatYaw = vehicle.getYaw();
            boatVel.set(0, 0, 0);
            boatDeltaRotation = 0f;
            boatLastYd = 0;
            boatWaterLevel = -Double.MAX_VALUE;
            boatStatus = boatOldStatus = BoatStatus.IN_AIR;
            boatLeftPaddleTurning = boatRightPaddleTurning = false;
        }

        tickBoatPhysics();

        // Publish the new transform onto the boat entity so the passenger tick positions the bot on the moved boat.
        vehicle.setX(boatX).setY(boatY).setZ(boatZ).setYaw(boatYaw).setPitch(0f);
        this.yaw = boatYaw; // face the bot along the boat heading

        boolean inputChanged = boatInForward != lastBoatInputForward || boatInBack != lastBoatInputBack
            || boatInLeft != lastBoatInputLeft || boatInRight != lastBoatInputRight;
        if (inputChanged) {
            sendClientPacketAsync(new ServerboundPlayerInputPacket(
                boatInForward, boatInBack, boatInLeft, boatInRight, false, false, false));
            lastBoatInputForward = boatInForward;
            lastBoatInputBack = boatInBack;
            lastBoatInputLeft = boatInLeft;
            lastBoatInputRight = boatInRight;
        }
        sendClientPacketsAsync(
            new ServerboundMovePlayerRotPacket(false, false, boatYaw, 0f),
            new ServerboundMoveVehiclePacket(boatX, boatY, boatZ, boatYaw, 0f, boatOnGround),
            new ServerboundPaddleBoatPacket(boatRightPaddleTurning, boatLeftPaddleTurning)
        );
        return true;
    }

    private void tickBoatPhysics() {
        boatOldStatus = boatStatus;
        boatStatus = boatGetStatus();
        boatFloat();
        boatControl();
        boatMove();
    }

    private LocalizedCollisionBox boatBox() {
        return new LocalizedCollisionBox(
            new CollisionBox(-BOAT_HALF_W, BOAT_HALF_W, 0.0, BOAT_HEIGHT, -BOAT_HALF_W, BOAT_HALF_W),
            boatX, boatY, boatZ);
    }

    private BoatStatus boatGetStatus() {
        BoatStatus under = boatUnderwaterStatus();
        if (under != null) {
            boatWaterLevel = boatBox().maxY();
            return under;
        }
        if (boatCheckInWater()) return BoatStatus.IN_WATER;
        float friction = boatGroundFriction();
        if (friction > 0.0f) {
            boatLandFriction = friction;
            return BoatStatus.ON_LAND;
        }
        return BoatStatus.IN_AIR;
    }

    /** Scan the hull footprint for water it sits in; records the highest water surface in boatWaterLevel. */
    private boolean boatCheckInWater() {
        var box = boatBox();
        int i = MathHelper.floorI(box.minX());
        int j = MathHelper.ceilI(box.maxX());
        int k = MathHelper.floorI(box.minY());
        int l = MathHelper.ceilI(box.minY() + 0.001);
        int i1 = MathHelper.floorI(box.minZ());
        int j1 = MathHelper.ceilI(box.maxZ());
        boolean inWater = false;
        boatWaterLevel = -Double.MAX_VALUE;
        for (int x = i; x < j; x++) {
            for (int z = i1; z < j1; z++) {
                for (int y = k; y < l; y++) {
                    var fluidState = World.getFluidState(x, y, z);
                    if (fluidState != null && fluidState.water()) {
                        float surface = y + World.getFluidHeight(fluidState, x, y, z);
                        boatWaterLevel = Math.max(boatWaterLevel, surface);
                        inWater |= box.minY() < surface;
                    }
                }
            }
        }
        return inWater;
    }

    /** @return UNDER_WATER / UNDER_FLOWING_WATER if the hull top is submerged, else null. */
    private BoatStatus boatUnderwaterStatus() {
        var box = boatBox();
        double top = box.maxY() + 0.001;
        int i = MathHelper.floorI(box.minX());
        int j = MathHelper.ceilI(box.maxX());
        int k = MathHelper.floorI(box.maxY());
        int l = MathHelper.ceilI(top);
        int i1 = MathHelper.floorI(box.minZ());
        int j1 = MathHelper.ceilI(box.maxZ());
        boolean under = false;
        for (int x = i; x < j; x++) {
            for (int z = i1; z < j1; z++) {
                for (int y = k; y < l; y++) {
                    var fluidState = World.getFluidState(x, y, z);
                    if (fluidState != null && fluidState.water() && top < y + World.getFluidHeight(fluidState, x, y, z)) {
                        if (!fluidState.source()) return BoatStatus.UNDER_FLOWING_WATER;
                        under = true;
                    }
                }
            }
        }
        return under ? BoatStatus.UNDER_WATER : null;
    }

    /** Average block friction of the surface directly under the hull (0 if nothing supports it → IN_AIR). */
    private float boatGroundFriction() {
        var box = boatBox();
        var slab = new LocalizedCollisionBox(
            box.minX(), box.maxX(), box.minY() - 0.001, box.minY(), box.minZ(), box.maxZ(),
            boatX, boatY, boatZ);
        var states = World.getCollidingBlockStatesInside(slab);
        if (states.isEmpty()) return 0.0f;
        float sum = 0f;
        int n = 0;
        for (var bs : states) {
            sum += bs.block().friction();
            n++;
        }
        return n == 0 ? 0.0f : sum / n;
    }

    /** Find the water surface height above the hull — used on the IN_AIR -> IN_WATER landing transition. */
    private double boatWaterLevelAbove() {
        var box = boatBox();
        int i = MathHelper.floorI(box.minX());
        int j = MathHelper.ceilI(box.maxX());
        int k = MathHelper.floorI(box.maxY());
        int l = MathHelper.ceilI(box.maxY() - boatLastYd);
        int i1 = MathHelper.floorI(box.minZ());
        int j1 = MathHelper.ceilI(box.maxZ());
        for (int y = k; y < l; y++) {
            float f = 0.0f;
            for (int x = i; x < j; x++) {
                for (int z = i1; z < j1; z++) {
                    var fluidState = World.getFluidState(x, y, z);
                    if (fluidState != null && fluidState.water()) {
                        f = Math.max(f, World.getFluidHeight(fluidState, x, y, z));
                    }
                    if (f >= 1.0f) break;
                }
                if (f >= 1.0f) break;
            }
            if (f < 1.0f) return y + f;
        }
        return l + 1;
    }

    /** Vertical buoyancy / gravity + horizontal drag per boat status (AbstractBoat.floatBoat). */
    private void boatFloat() {
        double gravity = -0.04;
        double buoyancy = 0.0;
        boatInvFriction = 0.05f;
        if (boatOldStatus == BoatStatus.IN_AIR
            && boatStatus != BoatStatus.IN_AIR && boatStatus != BoatStatus.ON_LAND) {
            // just splashed down: snap to the surface and kill vertical momentum
            boatWaterLevel = boatBox().maxY();
            boatY = boatWaterLevelAbove() - BOAT_HEIGHT + 0.101;
            boatVel.set(boatVel.getX(), 0.0, boatVel.getZ());
            boatLastYd = 0.0;
            boatStatus = BoatStatus.IN_WATER;
        } else {
            switch (boatStatus) {
                case IN_WATER -> {
                    buoyancy = (boatWaterLevel - boatY) / BOAT_HEIGHT;
                    boatInvFriction = 0.9f;
                }
                case UNDER_FLOWING_WATER -> {
                    gravity = -7.0E-4;
                    boatInvFriction = 0.9f;
                }
                case UNDER_WATER -> {
                    buoyancy = 0.01;
                    boatInvFriction = 0.45f;
                }
                case IN_AIR -> boatInvFriction = 0.9f;
                case ON_LAND -> {
                    boatInvFriction = boatLandFriction;
                    boatLandFriction /= 2.0f; // controlling passenger is a player
                }
            }
            boatVel.set(boatVel.getX() * boatInvFriction, boatVel.getY() + gravity, boatVel.getZ() * boatInvFriction);
            boatDeltaRotation *= boatInvFriction;
            if (buoyancy > 0.0) {
                boatVel.set(boatVel.getX(), (boatVel.getY() + buoyancy * 0.06153846016296973) * 0.75, boatVel.getZ());
            }
        }
    }

    /** Apply steering input: turn, thrust along the heading, set paddle animation (AbstractBoat.controlBoat). */
    private void boatControl() {
        float thrust = 0.0f;
        if (boatInLeft) boatDeltaRotation -= 1.0f;
        if (boatInRight) boatDeltaRotation += 1.0f;
        if (boatInRight != boatInLeft && !boatInForward && !boatInBack) {
            thrust += 0.005f; // turning in place creeps forward slightly
        }
        boatYaw += boatDeltaRotation;
        if (boatInForward) thrust += 0.04f;
        if (boatInBack) thrust -= 0.005f;
        boatVel.add(
            Math.sin(-boatYaw * (Math.PI / 180.0)) * thrust,
            0.0,
            Math.cos(boatYaw * (Math.PI / 180.0)) * thrust
        );
        boatRightPaddleTurning = boatInForward || boatInLeft;
        boatLeftPaddleTurning = boatInForward || boatInRight;
    }

    /** Swept-AABB move of the hull against the world, zeroing blocked velocity components. */
    private void boatMove() {
        var box = boatBox();
        MutableVec3d movement = new MutableVec3d(boatVel);
        var colliders = World.getIntersectingCollisionBoxes(
            box.stretch(movement.getX(), movement.getY(), movement.getZ()));
        MutableVec3d adjusted = collidePlayerBoundingBox(movement, box, colliders);
        boolean xAdjusted = !MathHelper.equal(adjusted.getX(), movement.getX());
        boolean yAdjusted = !MathHelper.equal(adjusted.getY(), movement.getY());
        boolean zAdjusted = !MathHelper.equal(adjusted.getZ(), movement.getZ());
        boatOnGround = yAdjusted && movement.getY() < 0.0;
        boatX += adjusted.getX();
        boatY += adjusted.getY();
        boatZ += adjusted.getZ();
        if (xAdjusted) boatVel.setX(0.0);
        if (zAdjusted) boatVel.setZ(0.0);
        if (yAdjusted) boatVel.setY(0.0);
        boatLastYd = boatVel.getY();
    }

    public void onUpdateAbilities() {
        sendClientPacketAsync(new ServerboundPlayerAbilitiesPacket(CACHE.getPlayerCache().isFlying()));
    }

    public double getEyeY() {
        return getY() + getEntityDimensions(pose).getEyeHeight();
    }

    private void updateSwimming() {
        if (isFlying) {
            isSwimming = false;
        } else {
            if (isSwimming) {
                isSwimming = isSprinting && isTouchingWater() && !CACHE.getPlayerCache().getThePlayer().isInVehicle();
            } else {
                isSwimming = isSprinting && isUnderWater() && !CACHE.getPlayerCache().getThePlayer().isInVehicle() && isTouchingWater();
            }
        }
    }

    private boolean isUnderWater() {
        var eyeFluid = World.getFluidState(MathHelper.floorI(x), MathHelper.ceilI(getEyeY()), MathHelper.floorI(z));
        if (eyeFluid == null) return false;
        return eyeFluid.water();
    }

    private void updatePlayerPose() {
        var swimCb = getCollisionBox(Pose.SWIMMING);
        if (canPlayerFitWithinBlocksAndEntitiesWhen(swimCb)) {
            Pose pose;
            if (isFallFlying) {
                pose = Pose.FALL_FLYING;
            } else if (CACHE.getPlayerCache().getThePlayer().isSleeping()) {
                pose = Pose.SLEEPING;
            } else if (isSwimming) {
                pose = Pose.SWIMMING;
            } else if (isSneaking) {
                pose = Pose.SNEAKING;
            } else {
                pose = Pose.STANDING;
            }

            Pose pose2;
            if (CACHE.getPlayerCache().getGameMode() == GameMode.SPECTATOR || CACHE.getPlayerCache().getThePlayer().isInVehicle() || canPlayerFitWithinBlocksAndEntitiesWhen(getCollisionBox(pose))) {
                pose2 = pose;
            } else if (canPlayerFitWithinBlocksAndEntitiesWhen(getCollisionBox(Pose.SNEAKING))) {
                pose2 = Pose.SNEAKING;
            } else {
                pose2 = Pose.SWIMMING;
            }
            this.pose = pose2;
            var metadata = MetadataTypes.POSE.getMetadataFactory().create(6, MetadataTypes.POSE, pose2);
            CACHE.getPlayerCache().getThePlayer().getMetadata().put(6, metadata);
        }
    }

    boolean tryToStartFallFlying() {
        if (!this.isFallFlying() && this.canGlide() && !this.isTouchingWater()) {
            this.startFallFlying();
            return true;
        } else {
            return false;
        }
    }

    void startFallFlying() {
        var metadata0 = CACHE.getPlayerCache().getThePlayer().getMetadata().get(0);
        if (metadata0 instanceof ByteEntityMetadata bmd0) {
            var b = bmd0.getPrimitiveValue();
            bmd0.setValue((byte) (b | 0x80));
        } else {
            var md = new ByteEntityMetadata(0, MetadataTypes.BYTE, (byte) 0x80);
            CACHE.getPlayerCache().getThePlayer().getMetadata().put(0, md);
        }
        updateFallFlying();
    }

    public void stopFallFlying() {
        var metadata0 = CACHE.getPlayerCache().getThePlayer().getMetadata().get(0);
        if (metadata0 instanceof ByteEntityMetadata bmd0) {
            var b = bmd0.getPrimitiveValue();
            bmd0.setValue((byte) (b & ~(0x80)));
        }
        updateFallFlying();
    }

    /**
     * e-bounce: deploy the elytra now. Mirrors a vanilla client pressing jump in the air -- flips fall-flying TRUE
     * LOCALLY (optimistic, so our physics glides this very tick instead of waiting on the server metadata round-trip)
     * AND sends START_ELYTRA_FLYING to the server. Only deploys when airborne with a usable elytra (canGlide). Returns
     * true if it deployed. Lets the e-bounce drive deploy by packet, with no jump input (which would emit a
     * ServerboundPlayerInputPacket the real client never sends during a bounce).
     */
    /**
     * E-bounce: request a fall-flying re-deploy for THIS tick, applied inside {@link #tick} after the server metadata
     * is read but before physics (so the server's ground-clear echo can't race it onto air-drag for a frame). The
     * module must call this every airborne bounce tick; it's consumed once. {@code minY} = the world Y above which the
     * deploy is allowed (deploying too near the ground gets server-rejected).
     */
    /** One-line walking state for builder diagnostics. */
    public String movementDebugState() {
        return String.format("pos %.3f,%.3f,%.3f v %.3f,%.3f,%.3f ground=%s pose=%s slow=%s using=%s ff=%s hcol=%s speed=%.3f sneak=%.2f container=%d/%d input=%s",
            x, y, z, velocity.getX(), velocity.getY(), velocity.getZ(), onGround, pose, isSlowMovement, startedUsingItem, isFallFlying,
            horizontalCollision, speed, sneakSpeed, CACHE.getPlayerCache().getInventoryCache().getOpenContainerId(),
            CACHE.getPlayerCache().getInventoryCache().getActiveContainerId(), movementInput)
            + String.format(" gravity=%.4f flying=%s canFly=%s step=%.2f jump=%.3f eff=%.2f floor=%s fr=%.3f effects=%s",
                gravity, isFlying, CACHE.getPlayerCache().isCanFly(), stepHeight, jumpStrength, movementEfficiency,
                World.getBlock(getVelocityAffectingPos()).name(), World.getBlock(getVelocityAffectingPos()).friction(),
                CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().keySet());
    }

    /** One-line physics state for e-bounce telemetry. */
    public String bounceDebugState() {
        return "pose=" + pose + " njd=" + noJumpDelay + " slow=" + isSlowMovement + " hcol=" + horizontalCollision
            + " ffInt=" + isFallFlying + " skip=" + tickSkipped
            + " chunk=" + CACHE.getChunkCache().isChunkLoaded(MathHelper.floorI(x) >> 4, MathHelper.floorI(z) >> 4);
    }

    /** Jump-toggle e-bounce: allow a same-tick jump press if fall-flying is found cleared this tick. Consume-once. */
    public void requestBounceEdgeDeploy() {
        this.bounceEdgeDeploy = true;
    }

    public void requestBounceRedeploy(double minY) {
        this.bounceRedeploy = true;
        this.bounceRedeployMinY = minY;
    }

    public boolean deployElytra() {
        if (tryToStartFallFlying()) {
            sendClientPacketAsync(new ServerboundPlayerCommandPacket(
                CACHE.getPlayerCache().getEntityId(), PlayerState.START_ELYTRA_FLYING));
            return true;
        }
        return false;
    }

    /**
     * e-bounce SYNTH (airborne glide): take over movement and emit a byte-for-byte copy of the real Rusherhack
     * ElytraFly stream (decoded from a PacketLogger capture). Each tick {@link #tickEBounce()} synthesizes the
     * position DIRECTLY (no physics sim, so the proxy's travelFallFlying can't re-transform it into something the
     * server rejects) and emits ONE MovePlayerPos per tick. The caller updates yaw/roadY/pitch/target live.
     */
    public void startEBounce(float yaw, float pitch, double roadY, double perTick) {
        if (!eBounceActive) {
            eBounceActive = true;
            eBounceTick = 0;
            eBounceVx = 0.0;
            eBounceVy = 0.0;
        }
        eBounceYaw = yaw;
        eBouncePitch = pitch;
        eBounceRoadY = roadY;
        eBouncePerTick = perTick;
    }

    public void stopEBounce() { eBounceActive = false; }

    public boolean isEBounceActive() { return eBounceActive; }

    /**
     * Synthesize one tick of the AIRBORNE GLIDE directly into position/rotation/onGround (decoded from the real
     * capture, tools/rusher_ebounce_capture_decoded.txt): ONE vanilla jump to leave the road, deploy the elytra
     * mid-rise, then a CONTINUOUS airborne fall-flying glide -- level pitch, onGround=false, fall-flying never
     * toggled -- with a smooth horizontal ramp {@code v += (target-v)*0.5} (0 -> target over ~8 ticks then hold) and
     * a gentle vertical porpoise above the road. Rotation held constant so the emitter sends MovePlayerPos (no Rot).
     */
    private void tickEBounce() {
        eBounceTick++;
        double yawRad = Math.toRadians(eBounceYaw);
        double nx = -Math.sin(yawRad), nz = Math.cos(yawRad);

        // LIFTOFF: one vanilla jump on the first tick IF on the ground (else we're already airborne -> just glide).
        if (eBounceTick == 1 && this.onGround) eBounceVy = 0.42;

        boolean airborne = this.y > eBounceRoadY + 0.05;
        // DEPLOY once, clearly airborne and mid-rise (matches the capture: jump -> deploy -> ramp).
        if (airborne && !isFallFlying) {
            startFallFlying();
            sendClientPacketAsync(new ServerboundPlayerCommandPacket(
                CACHE.getPlayerCache().getEntityId(), PlayerState.START_ELYTRA_FLYING));
        }

        // VERTICAL: ride the jump arc (gravity) until past the apex, then a gentle porpoise band above the road.
        if (eBounceVy > 0.02 || !isFallFlying) {
            eBounceVy -= 0.08;                                // jump arc (rise + start of fall)
        } else {
            double lo = eBounceRoadY + 0.8, hi = eBounceRoadY + 1.4;
            if (this.y <= lo) eBounceVy = 0.04;              // gentle climb (capture climbs ~+0.01/tick)
            else if (this.y >= hi) eBounceVy = -0.04;        // gentle sink
            // else: keep drifting at the current vy
        }

        // HORIZONTAL: ramp only once airborne + fall-flying + past the jump apex (jump -> deploy -> THEN inject, like
        // the capture). Smooth boost v += (target - v)*0.5 reaches target in ~8 ticks then holds (the captured shape).
        if (isFallFlying && eBounceVy <= 0.05) {
            eBounceVx += (eBouncePerTick - eBounceVx) * 0.5;
        }

        // integrate position DIRECTLY (no physics sim)
        this.x += nx * eBounceVx;
        this.z += nz * eBounceVx;
        this.y += eBounceVy;
        this.onGround = this.y <= eBounceRoadY + 0.001;
        this.yaw = this.requestedYaw = eBounceYaw;
        this.pitch = this.requestedPitch = eBouncePitch;
        this.velocity.set(nx * eBounceVx, eBounceVy, nz * eBounceVx);
        CACHE.getPlayerCache().getThePlayer().setX(this.x).setY(this.y).setZ(this.z);
    }

    /**
     * Hover flight: (re)arm the synth and set/update this tick's target position. Safe to call every tick while
     * active (that's how the caller drives travel) -- only the first call (while inactive) resets the redeploy
     * backoff state.
     */
    public void startHoverFlight(double targetX, double targetY, double targetZ) {
        if (!hoverFlightActive) {
            hoverFlightActive = true;
            hoverTicksSinceRedeployAttempt = 0;
            hoverFailedRedeploys = 0;
        }
        this.hoverTargetX = targetX;
        this.hoverTargetY = targetY;
        this.hoverTargetZ = targetZ;
    }

    public void stopHoverFlight() { hoverFlightActive = false; }

    public boolean isHoverFlightActive() { return hoverFlightActive; }

    /**
     * Synthesize one tick of hover flight directly into position (no physics sim). While genuinely gliding
     * (server-confirmed via {@link #isFallFlying}), assert the caller's target position outright -- this IS the
     * flight, there is no velocity/acceleration to simulate. The server drops the gliding flag periodically even
     * mid-hover (routine, not a failure): hold position and redeploy every {@link #HOVER_REDEPLOY_GAP_TICKS},
     * backing off to {@link #HOVER_SLOW_REDEPLOY_GAP_TICKS} after {@link #HOVER_MAX_FAILED_REDEPLOYS} consecutive
     * refusals, rather than falling out of the sky or aborting.
     */
    private void tickHoverFlight() {
        if (!isFallFlying) {
            if (++hoverTicksSinceRedeployAttempt >= (hoverFailedRedeploys >= HOVER_MAX_FAILED_REDEPLOYS
                    ? HOVER_SLOW_REDEPLOY_GAP_TICKS : HOVER_REDEPLOY_GAP_TICKS)) {
                hoverTicksSinceRedeployAttempt = 0;
                if (!this.onGround && tryToStartFallFlying()) {
                    sendClientPacketAsync(new ServerboundPlayerCommandPacket(
                        CACHE.getPlayerCache().getEntityId(), PlayerState.START_ELYTRA_FLYING));
                    hoverFailedRedeploys = 0;
                } else {
                    hoverFailedRedeploys++;
                }
            }
            this.velocity.set(0, 0, 0);
            return; // hold the last asserted position until gliding is confirmed again
        }
        this.x = hoverTargetX;
        this.y = hoverTargetY;
        this.z = hoverTargetZ;
        this.onGround = false; // never lie about this mid-air -- the one thing the server can check for free
        this.velocity.set(0, 0, 0);
        CACHE.getPlayerCache().getThePlayer().setX(this.x).setY(this.y).setZ(this.z);
    }

    boolean canGlide() {
        if (isFlying) return false;
        if (!onGround && !CACHE.getPlayerCache().getThePlayer().isInVehicle() && CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().get(Effect.LEVITATION) == null) {
            var chestItemStack = CACHE.getPlayerCache().getEquipment(EquipmentSlot.CHESTPLATE);
            if (chestItemStack == Container.EMPTY_STACK) return false;
            var itemData = ItemRegistry.REGISTRY.get(chestItemStack.getId());
            if (itemData == null) return false;
            if (itemData != ItemRegistry.ELYTRA) return false;
            var components = chestItemStack.getDataComponentsOrEmpty();
            var damageComponent = components.get(DataComponentTypes.DAMAGE);
            if (damageComponent == null) return true;
            var maxDamage = itemData.components().get(DataComponentTypes.MAX_DAMAGE);
            if (maxDamage == null) return true;
            return damageComponent < maxDamage;
        }
        return false;
    }

    public void absMoveTo(double x, double y, double z) {
        double d = MathHelper.clamp(x, -3.0E7, 3.0E7);
        double e = MathHelper.clamp(z, -3.0E7, 3.0E7);
        this.x = d;
        this.y = y;
        this.z = e;
        syncPlayerCollisionBox();
    }

    public double getBlockReachDistance() {
        return MathHelper.clamp(getAttributeValue(AttributeType.Builtin.BLOCK_INTERACTION_RANGE, 4.5f) + CONFIG.client.extra.click.additionalBlockReach, 0, Float.MAX_VALUE);
    }

    public double getEntityInteractDistance() {
        return MathHelper.clamp(getAttributeValue(AttributeType.Builtin.ENTITY_INTERACTION_RANGE, 3.0f) + CONFIG.client.extra.click.additionalEntityReach, 0, Float.MAX_VALUE);
    }

    public BlockPos blockPosition() {
        return new BlockPos(MathHelper.floorI(x), MathHelper.floorI(y), MathHelper.floorI(z));
    }
}
