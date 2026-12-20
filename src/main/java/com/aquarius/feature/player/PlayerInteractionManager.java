package com.aquarius.feature.player;

import com.aquarius.Proxy;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.feature.player.raycast.BlockRaycastResult;
import com.aquarius.feature.player.raycast.EntityRaycastResult;
import com.aquarius.feature.spectator.SpectatorSync;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.block.BlockTags;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.enchantment.EnchantmentData;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.mc.item.ToolTag;
import com.aquarius.mc.item.ToolTier;
import com.aquarius.util.math.MathHelper;
import lombok.Getter;
import net.kyori.adventure.key.Key;
import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.data.game.entity.Effect;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.AttributeType;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.*;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponents;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.ItemEnchantments;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundInteractPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerActionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundUseItemOnPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundUseItemPacket;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

import static com.aquarius.Globals.*;

@Getter
public class PlayerInteractionManager {
    private int destroyBlockPosX = -1;
    private int destroyBlockPosY = -1;
    private int destroyBlockPosZ = -1;
    private @Nullable ItemStack destroyingItem = Container.EMPTY_STACK;
    private double destroyProgress;
    private double destroyTicks;
    private int destroyDelay;
    private final int destroyDelayInterval = 5;
    private boolean isDestroying;

    private boolean sameDestroyTarget(final int x, final int y, final int z) {
        ItemStack itemStack = CACHE.getPlayerCache().getEquipment(EquipmentSlot.MAIN_HAND);
        return x == this.destroyBlockPosX && y == this.destroyBlockPosY && z == this.destroyBlockPosZ
            && Objects.equals(this.destroyingItem, itemStack);
    }

    public boolean isDestroying(final int x, final int y, final int z) {
        return this.isDestroying && this.sameDestroyTarget(x, y, z);
    }

    public interface PredictiveAction {
        MinecraftPacket predict(int sequence);
    }

    boolean startPrediction(PredictiveAction action) {
        try (var predictionHandler = CACHE.getChunkCache().getBlockStatePredictionHandler().startPredicting()) {
            int i = predictionHandler.currentSequence();
            var packet = action.predict(i);
            if (packet != null) {
                Proxy.getInstance().getClient().send(packet);
            } else {
                predictionHandler.abortPrediction();
            }
            return packet != null;
        }
    }

    protected boolean startDestroyBlock(final int x, final int y, final int z, Direction face) {
        if (CACHE.getPlayerCache().getGameMode() == GameMode.CREATIVE) {
            BOT.debug("[{}] [{}, {}, {}] StartDestroyBlock START: Creative break", System.currentTimeMillis(), x, y, z);
            var res = startPrediction(seqId -> {
                destroyBlock(x, y, z);
                return new ServerboundPlayerActionPacket(
                    PlayerAction.START_DESTROY_BLOCK,
                    x, y, z,
                    face.mcpl(),
                    seqId
                );
            });
            this.destroyDelay = destroyDelayInterval;
            return res;
        } else if (!this.isDestroying || !this.sameDestroyTarget(x, y, z)) {
            if (this.isDestroying) {
                BOT.debug("[{}] [{}, {}, {}] StartDestroyBlock CANCEL: Changed destroy target", System.currentTimeMillis(), x, y, z);
                Proxy.getInstance().getClient().sendAsync(
                    new ServerboundPlayerActionPacket(
                        PlayerAction.ABORT_DESTROY_BLOCK,
                        this.destroyBlockPosX, this.destroyBlockPosY, this.destroyBlockPosZ,
                        face.mcpl(),
                        0
                    )
                );
                SpectatorSync.sendBlockBreakProgress(x, y, z, BlockBreakStage.RESET);
            }

            var res = startPrediction(seqId -> {
                Block block = World.getBlock(x, y, z);
                if (!block.isAir() && blockBreakSpeed(block) >= 1.0) {
                    destroyBlock(x, y, z);
                    BOT.debug("[{}] [{}, {}, {}] StartDestroyBlock START: Instant break", System.currentTimeMillis(), x, y, z);
                } else {
                    if (this.destroyDelay > 0) {
                        // non-vanilla logic here, but grimac will flag otherwise
                        --this.destroyDelay;
                        return null;
                    }
                    this.isDestroying = true;
                    this.destroyBlockPosX = x;
                    this.destroyBlockPosY = y;
                    this.destroyBlockPosZ = z;
                    this.destroyingItem = CACHE.getPlayerCache().getEquipment(EquipmentSlot.MAIN_HAND);
                    this.destroyProgress = 0.0;
                    this.destroyTicks = 0.0F;
                    BOT.debug("[{}] [{}, {}, {}] StartDestroyBlock START: Start multi-tick break", System.currentTimeMillis(), x, y, z);
                }

                return new ServerboundPlayerActionPacket(
                    PlayerAction.START_DESTROY_BLOCK,
                    x, y, z,
                    face.mcpl(),
                    seqId);
            });
            if (isDestroying) {
                SpectatorSync.sendBlockBreakProgress(x, y, z, getDestroyStageMcpl());
            }
            return res;
        }
        return false;
    }

    protected void stopDestroyBlock() {
        if (this.isDestroying) {
            BOT.debug("[{}] [{}, {}, {}] StopDestroyBlock CANCEL", System.currentTimeMillis(), this.destroyBlockPosX, this.destroyBlockPosY, this.destroyBlockPosZ);
            Proxy.getInstance().getClient()
                .send(new ServerboundPlayerActionPacket(
                    PlayerAction.ABORT_DESTROY_BLOCK,
                    this.destroyBlockPosX, this.destroyBlockPosY, this.destroyBlockPosZ,
                    Direction.DOWN.mcpl(),
                    0
                ));
            SpectatorSync.sendBlockBreakProgress(this.destroyBlockPosX, this.destroyBlockPosY, this.destroyBlockPosZ, BlockBreakStage.RESET);
        }
        this.isDestroying = false;
        this.destroyProgress = 0;
    }

    protected boolean continueDestroyBlock(final int x, final int y, final int z, Direction directionFacing) {
        if (this.destroyDelay > 0) {
            --this.destroyDelay;
            return false;
        } else if (CACHE.getPlayerCache().getGameMode() == GameMode.CREATIVE) {
            this.destroyDelay = destroyDelayInterval;
            BOT.debug("[{}] [{}, {}, {}] ContinueDestroyBlock START: Creative Break", System.currentTimeMillis(), x, y, z);
            return startPrediction(seqId -> {
                destroyBlock(x, y, z);
                return new ServerboundPlayerActionPacket(
                    PlayerAction.START_DESTROY_BLOCK,
                    x, y, z,
                    directionFacing.mcpl(),
                    seqId
                );
            });
        } else if (this.sameDestroyTarget(x, y, z)) {
            Block block = World.getBlock(x, y, z);
            if (block.isAir()) {
                this.isDestroying = false;
                return false;
            } else {
                this.destroyProgress += blockBreakSpeed(block);
                ++this.destroyTicks;
                if (this.destroyProgress >= 1.0F) {
                    this.isDestroying = false;
                    startPrediction(seqId -> {
                        destroyBlock(x, y, z);
                        return new ServerboundPlayerActionPacket(
                            PlayerAction.STOP_DESTROY_BLOCK,
                            x, y, z,
                            directionFacing.mcpl(),
                            seqId
                        );
                    });
                    this.destroyProgress = 0.0F;
                    this.destroyTicks = 0.0F;
                    this.destroyDelay = destroyDelayInterval;
                    BOT.debug("[{}] [{}, {}, {}] ContinueDestroyBlock FINISH", System.currentTimeMillis(), x, y, z);
                }
                if (isDestroying) {
                    SpectatorSync.sendBlockBreakProgress(x, y, z, getDestroyStageMcpl());
                }
                return true;
            }
        } else {
            return this.startDestroyBlock(x, y, z, directionFacing);
        }
    }

    public int getDestroyStage() {
        return this.destroyProgress > 0.0 ? (int)(this.destroyProgress * 10.0) : -1;
    }

    public BlockBreakStage getDestroyStageMcpl() {
        int stageInt = getDestroyStage();
        if (stageInt != -1) {
            var index = stageInt % 10;
            return BlockBreakStage.STAGES[index];
        }
        return BlockBreakStage.RESET;
    }

    public double blockBreakSpeed(Block block) {
        double destroySpeed = block.destroySpeed();
        double toolFactor = hasCorrectToolForDrops(block, CACHE.getPlayerCache().getEquipment(EquipmentSlot.MAIN_HAND))
            ? 30.0
            : 100.0;
        double playerDestroySpeed = getPlayerDestroySpeed(block);
        return playerDestroySpeed / destroySpeed / toolFactor;
    }

    public double blockBreakSpeed(Block block, ItemStack item) {
        double destroySpeed = block.destroySpeed();
        double toolFactor = hasCorrectToolForDrops(block, item) ? 30.0 : 100.0;
        double playerDestroySpeed = getPlayerDestroySpeed(block, item);
        return playerDestroySpeed / destroySpeed / toolFactor;
    }

    public boolean hasCorrectToolForDrops(Block block, ItemStack item) {
        if (CONFIG.debug.chainBreakSpeed2b2tFix && block == BlockRegistry.CHAIN && Proxy.getInstance().isOn2b2t()) {
            return false;
        }
        if (!block.requiresCorrectToolForDrops()) return true;
        if (item == Container.EMPTY_STACK) return false;
        ItemData itemData = ItemRegistry.REGISTRY.get(item.getId());
        if (itemData == null) return false;
        ToolTag toolTag = itemData.toolTag();
        if (toolTag == null) return false;
        var blockTags = block.blockTags();
        if (!blockTags.contains(toolTag.type().getBlockTag())) return false;
        if (blockTags.contains(BlockTags.NEEDS_STONE_TOOL)) {
            return toolTag.tier() == ToolTier.STONE || toolTag.tier() == ToolTier.IRON || toolTag.tier() == ToolTier.DIAMOND || toolTag.tier() == ToolTier.GOLD || toolTag.tier() == ToolTier.NETHERITE;
        }
        if (blockTags.contains(BlockTags.NEEDS_IRON_TOOL)) {
            return toolTag.tier() == ToolTier.IRON || toolTag.tier() == ToolTier.DIAMOND || toolTag.tier() == ToolTier.GOLD || toolTag.tier() == ToolTier.NETHERITE;
        }
        if (blockTags.contains(BlockTags.NEEDS_DIAMOND_TOOL)) {
            return toolTag.tier() == ToolTier.DIAMOND || toolTag.tier() == ToolTier.GOLD || toolTag.tier() == ToolTier.NETHERITE;
        }
        return true;
    }

    public boolean matchingTool(ItemStack item, Block block) {
        return isItemCorrectForDrops(block, item);
    }

    public int getEnchantmentLevel(ItemStack item, EnchantmentData enchantmentData) {
        if (item == Container.EMPTY_STACK) return 0;
        DataComponents dataComponents = item.getDataComponentsOrEmpty();
        ItemEnchantments itemEnchantments = dataComponents.get(DataComponentTypes.ENCHANTMENTS);
        if (itemEnchantments == null) return 0;
        if (!itemEnchantments.getEnchantments().containsKey(enchantmentData.id())) return 0;
        return itemEnchantments.getEnchantments().get(enchantmentData.id());
    }

    public double getPlayerDestroySpeed(Block block) {
        return getPlayerDestroySpeed(block, CACHE.getPlayerCache().getEquipment(EquipmentSlot.MAIN_HAND));
    }

    public double getPlayerDestroySpeed(Block block, ItemStack item) {
        double speed = getItemDestroySpeed(block, item);

        if (speed > 1.0) {
            var effLevel = getEnchantmentLevel(item, EnchantmentRegistry.EFFICIENCY.get());
            if (effLevel > 0) {
                speed += (effLevel * effLevel) + 1.0;
            }
            // todo: check if server sends us updated attribute when we equip item with eff
            //  would need to offset by that amount when we are calcing speed with other items
//            float miningEfficiencyAttribute = BOT
//                .getAttributeValue(AttributeType.Builtin.MINING_EFFICIENCY, 0);
//            speed += miningEfficiencyAttribute;
        }

        boolean hasDigSpeedEffect = false;
        int hasteAmplifier = 0;
        var hasteEffect = CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().get(Effect.HASTE);
        if (hasteEffect != null) {
            hasDigSpeedEffect = true;
            hasteAmplifier = hasteEffect.getAmplifier();
        }
        int conduitPowerAmplifier = 0;
        var conduitPowerEffect = CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().get(Effect.CONDUIT_POWER);
        if (conduitPowerEffect != null) {
            hasDigSpeedEffect = true;
            conduitPowerAmplifier = conduitPowerEffect.getAmplifier();
        }

        if (hasDigSpeedEffect) {
            int digSpeedAmplification = Math.max(hasteAmplifier, conduitPowerAmplifier);
            speed *= 1.0 + (digSpeedAmplification + 1) * 0.2;
        }

        var miningFatigueEffect = CACHE.getPlayerCache().getThePlayer().getPotionEffectMap().get(Effect.MINING_FATIGUE);

        if (miningFatigueEffect != null) {
            speed *= switch(miningFatigueEffect.getAmplifier()) {
                case 0 -> 0.3;
                case 1 -> 0.09;
                case 2 -> 0.0027;
                default -> 8.1E-4;
            };
        }

        speed *= BOT.getAttributeValue(AttributeType.Builtin.BLOCK_BREAK_SPEED, 1.0f);

        boolean isEyeInWater = World.isWater(
            World.getBlockStateId(
                MathHelper.floorI(BOT.getX()),
                MathHelper.floorI(BOT.getEyeY()),
                MathHelper.floorI(BOT.getZ())));
        if (isEyeInWater) {
            speed *= BOT.getAttributeValue(AttributeType.Builtin.SUBMERGED_MINING_SPEED, 0.2f);
        }

        if (!BOT.isOnGround()) {
            speed /= 5.0;
        }

        return speed;
    }

    public double getItemDestroySpeed(Block block, ItemStack item) {
        if (item == Container.EMPTY_STACK) return 1.0;
        if (CONFIG.debug.chainBreakSpeed2b2tFix && block == BlockRegistry.CHAIN && Proxy.getInstance().isOn2b2t()) {
            return 1.0;
        }
        var itemData = ItemRegistry.REGISTRY.get(item.getId());
        if (itemData == null) return 1.0f;
        var itemComponents = item.withAddedComponents(itemData.components()).getDataComponents();
        var toolComponent = itemComponents.get(DataComponentTypes.TOOL);
        if (toolComponent == null) return 1.0;
        ToolTag toolTag = itemData.toolTag();
        if (toolTag == null) return 1.0;
        var rules = toolComponent.getRules();
        for (int i = 0; i < rules.size(); i++) {
            final var rule = rules.get(i);
            if (rule.getSpeed() == null) continue;
            var ruleBlocksHolder = rule.getBlocks();
            var tag = ruleBlocksHolder.getLocation();
            if (tag != null) {
                var tagKey = Key.key(tag);
                try {
                    // todo: i don't think all tag strings will align with our enum names exactly
                    var blockTag = BlockTags.valueOf(tagKey.value().toUpperCase());
                    if (block.blockTags().contains(blockTag)) {
                        return rule.getSpeed();
                    }
                } catch (Exception e) {
                    // todo: def incorrect for some cases
                    if (block.blockTags().contains(toolTag.type().getBlockTag())) {
                        return rule.getSpeed();
                    }
                }
            } else {
                var blockIdsArray = ruleBlocksHolder.getHolders();
                if (blockIdsArray != null) {
                    for (int j = 0; j < blockIdsArray.length; j++) {
                        if (block.id() == blockIdsArray[j]) {
                            return rule.getSpeed();
                        }
                    }
                }
            }
        }
        return toolComponent.getDefaultMiningSpeed();
    }

    public boolean isItemCorrectForDrops(Block block, ItemStack item) {
        if (item == Container.EMPTY_STACK) return false;
        var itemData = ItemRegistry.REGISTRY.get(item.getId());
        if (itemData == null) return false;
        var itemComponents = item.withAddedComponents(itemData.components()).getDataComponents();
        var toolComponent = itemComponents.get(DataComponentTypes.TOOL);
        if (toolComponent == null) return false;
        ToolTag toolTag = itemData.toolTag();
        if (toolTag == null) return false;
        var rules = toolComponent.getRules();
        for (int i = 0; i < rules.size(); i++) {
            final var rule = rules.get(i);
            if (rule.getCorrectForDrops() == null) continue;
            var ruleBlocksHolder = rule.getBlocks();
            var tag = ruleBlocksHolder.getLocation();
            if (tag != null) {
                var tagKey = Key.key(tag);
                try {
                    // todo: i don't think all tag strings will align with our enum names exactly
                    var blockTag = BlockTags.valueOf(tagKey.value().toUpperCase());
                    if (block.blockTags().contains(blockTag)) {
                        return rule.getCorrectForDrops();
                    }
                } catch (Exception e) {
                    // todo: def incorrect for some cases
                    if (block.blockTags().contains(toolTag.type().getBlockTag())) {
                        return rule.getCorrectForDrops();
                    }
                }
            } else {
                var blockIdsArray = ruleBlocksHolder.getHolders();
                if (blockIdsArray != null) {
                    for (int j = 0; j < blockIdsArray.length; j++) {
                        if (block.id() == blockIdsArray[j]) {
                            return rule.getCorrectForDrops();
                        }
                    }
                }
            }
        }
        return false;
    }

    private void destroyBlock(int x, int y, int z) {
        CACHE.getChunkCache().updateBlock(x, y, z, BlockRegistry.AIR.id());
    }

    protected InteractionResult interact(Hand hand, EntityRaycastResult ray) {
        Proxy.getInstance().getClient().send(new ServerboundInteractPacket(
            ray.entity().getEntityId(),
            InteractAction.INTERACT,
            0, 0, 0,
            hand,
            BOT.isSneaking()
        ));
        return InteractionResult.PASS;
    }

    protected InteractionResult interactAt(Hand hand, EntityRaycastResult ray) {
        Proxy.getInstance().getClient().send(new ServerboundInteractPacket(
            ray.entity().getEntityId(),
            InteractAction.INTERACT_AT,
            0, 0, 0,
            hand,
            BOT.isSneaking()
        ));
        return InteractionResult.PASS;
    }

    protected InteractionResult useItemOn(Hand hand, BlockRaycastResult ray) {
        var veto = com.aquarius.feature.pathfinder.movement.MovementHelper.PLACE_VETO;
        if (veto != null) {
            var d = ray.direction();
            int tx = ray.x() + d.x(), ty = ray.y() + d.y(), tz = ray.z() + d.z();
            var held = CACHE.getPlayerCache().getEquipment(org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot.MAIN_HAND);
            var hd = held == null ? null : com.aquarius.mc.item.ItemRegistry.REGISTRY.get(held.getId());
            boolean throwaway = hd != null && CONFIG.client.extra.pathfinder.acceptableThrowawayItems.contains(hd.name());
            if (throwaway && veto.veto(tx, ty, tz)) {
                return InteractionResult.PASS;
            }
        }
        startPrediction(seqId -> {
            return new ServerboundUseItemOnPacket(
                ray.x(), ray.y(), ray.z(),
                ray.direction().mcpl(),
                hand,
                // todo: cursor raytrace
                0, 0, 0,
                false,
                false,
                seqId
            );
        });
        // todo: check if we are placing a block
        //  if so, add the block to the world so we don't have a brief desync
        return InteractionResult.PASS;
    }

    /**
     * Ghost-hand: send a use-item-on-block for an arbitrary block + face with NO line-of-sight raytrace or
     * adjacency check (unlike {@link InteractWithProcess}, which raytraces and paths to a clean sightline first).
     * 2b2t does not enforce strict reach/LOS on interactions, so this opens containers through walls / from a few
     * blocks away. The CALLER is responsible for staying within a sane reach (the server still bounds it ~6 blocks).
     */
    /**
     * Place the held block the way a normal client does: click face {@code face} of the existing block at (x,y,z) at
     * an exact cursor point (main hand, not inside the block), then swing. The block lands at (x,y,z) + face.
     */
    public void placeAgainst(int x, int y, int z, Direction face, float cx, float cy, float cz) {
        startPrediction(seqId -> new ServerboundUseItemOnPacket(
            x, y, z, face.mcpl(), Hand.MAIN_HAND, cx, cy, cz, false, false, seqId));
        Proxy.getInstance().getClient().send(new org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSwingPacket(Hand.MAIN_HAND));
    }

    public void useItemFacing(float yaw, float pitch) {
        startPrediction(seqId -> new ServerboundUseItemPacket(Hand.MAIN_HAND, seqId, yaw, pitch));
        Proxy.getInstance().getClient().send(new org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSwingPacket(Hand.MAIN_HAND));
    }

    public void interactEntity(int entityId, float hx, float hy, float hz, boolean sneaking, boolean offhand) {
        var client = Proxy.getInstance().getClient();
        Hand h = offhand ? Hand.OFF_HAND : Hand.MAIN_HAND;
        client.send(new ServerboundInteractPacket(entityId, InteractAction.INTERACT_AT, hx, hy, hz, h, sneaking));
        client.send(new ServerboundInteractPacket(entityId, InteractAction.INTERACT, 0, 0, 0, h, sneaking));
        client.send(new org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSwingPacket(h));
    }

    public void ghostUseItemOn(int x, int y, int z, Direction face, Hand hand) {
        startPrediction(seqId -> new ServerboundUseItemOnPacket(
            x, y, z,
            face.mcpl(),
            hand,
            0, 0, 0,
            false,
            false,
            seqId));
    }

    /**
     * AirPlace: place a block at an arbitrary position with NO line-of-sight / adjacency check, using the
     * "offhand-swap" technique decoded from a working client capture. The
     * block to place must be held in the MAIN hand. This swaps it to the offhand, places from {@code OFF_HAND}
     * with {@code insideBlock=true} and a randomized cursor hit-vec (the signals that make Grim/2b2t skip the
     * reach/LOS check), then swaps back — net-zero hand state.
     *
     * <p>AutoTotem coexistence: a totem pops from EITHER hand, and all three packets are emitted ATOMICALLY
     * within one tick, so {@link com.aquarius.module.impl.AutoTotem} (which runs on tick boundaries and owns the
     * offhand) never observes the half-swapped state and the offhand totem is always restored before the next
     * tick. As belt-and-suspenders we also YIELD the placement on any tick AutoTotem would act (low HP), so
     * totem restoration wins the offhand during combat building.
     *
     * @return true if the placement was emitted; false if suppressed (disabled, or yielded to AutoTotem).
     */
    public boolean airPlaceOn(int x, int y, int z, Direction face) {
        if (!CONFIG.client.extra.airPlace.enabled) return false;
        return emitAirPlace(x, y, z, face);
    }

    /**
     * Emit one offhand-swap airplace, BYPASSING the {@code airPlace.enabled} master switch — for authorized internal
     * consumers (e.g. {@link com.aquarius.module.impl.AutoPortal}) that own their own enable gate. Still honors the
     * AutoTotem yield and {@code randomizeCursor}. Prefer {@link #airPlaceOn} for anything user-facing.
     *
     * @return true if emitted; false if yielded to AutoTotem this tick.
     */
    public boolean emitAirPlace(int x, int y, int z, Direction face) {
        if (yieldToAutoTotemThisTick()) return false;
        var client = Proxy.getInstance().getClient();
        // swap the held block into the offhand
        client.send(swapOffhandPacket());
        // place from the offhand with the airplace signals; the prediction handler supplies the sequence id
        final float cx, cy, cz;
        if (CONFIG.client.extra.airPlace.randomizeCursor) {
            var r = java.util.concurrent.ThreadLocalRandom.current();
            cx = r.nextFloat(); cy = r.nextFloat(); cz = r.nextFloat();
        } else {
            cx = 0.5f; cy = 0.5f; cz = 0.5f;
        }
        startPrediction(seqId -> new ServerboundUseItemOnPacket(
            x, y, z,
            face.mcpl(),
            Hand.OFF_HAND,
            cx, cy, cz,
            true,   // insideBlock — claims head-inside-block so the server skips reach/LOS (Grim-accepted)
            false,  // hitWorldBorder
            seqId));
        // swap back — net-zero hand state; the totem (if any) returns to the offhand
        client.send(swapOffhandPacket());
        return true;
    }

    /**
     * Offhand-swap airplace with an EXACT cursor on the clicked face, for callers whose result depends on it (stair /
     * slab / trapdoor halves read the cursor height). Same signals as {@link #emitAirPlace(int, int, int, Direction)}
     * otherwise; bypasses the {@code airPlace.enabled} switch (the Litematica builder owns its own gate).
     *
     * @return true if emitted; false if yielded to AutoTotem this tick.
     */
    public boolean emitAirPlace(int x, int y, int z, Direction face, float cx, float cy, float cz) {
        if (yieldToAutoTotemThisTick()) return false;
        var client = Proxy.getInstance().getClient();
        client.send(swapOffhandPacket());
        startPrediction(seqId -> new ServerboundUseItemOnPacket(
            x, y, z, face.mcpl(), Hand.OFF_HAND, cx, cy, cz, true, false, seqId));
        client.send(swapOffhandPacket());
        return true;
    }

    private static ServerboundPlayerActionPacket swapOffhandPacket() {
        return new ServerboundPlayerActionPacket(
            PlayerAction.SWAP_ITEM_WITH_OFFHAND,
            0, 0, 0,
            Direction.DOWN.mcpl(),
            0);
    }

    /** True if AirPlace should defer this tick because AutoTotem is (or is about to be) restoring the offhand totem. */
    private boolean yieldToAutoTotemThisTick() {
        if (!CONFIG.client.extra.airPlace.yieldToAutoTotem) return false;
        if (!CONFIG.client.extra.autoTotem.enabled) return false;
        var player = CACHE.getPlayerCache().getThePlayer();
        if (player == null || !player.isAlive() || player.getHealth() > CONFIG.client.extra.autoTotem.healthThreshold) return false;
        // AutoTotem only acts when the offhand lacks a totem and the inventory has one; otherwise there's nothing to
        // yield to (a threshold at full health would otherwise block every airplace forever)
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        if (isTotem(inv.get(45))) return false;
        for (int i = 9; i <= 44; i++) if (isTotem(inv.get(i))) return true;
        return false;
    }

    private static boolean isTotem(org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack s) {
        if (s == null || s == com.aquarius.cache.data.inventory.Container.EMPTY_STACK) return false;
        var d = com.aquarius.mc.item.ItemRegistry.REGISTRY.get(s.getId());
        return d != null && "totem_of_undying".equals(d.name());
    }

    // todo: is this allowed if we are not holding a usable item? or any item at all?
    protected InteractionResult useItem(Hand hand) {
        if (CACHE.getPlayerCache().getGameMode() == GameMode.SPECTATOR) {
            return InteractionResult.PASS;
        }
        // todo: must check item use cooldown state (not tracked yet)
//        if (player.getCooldowns().isOnCooldown(itemstack)) {
//
//        }
        var result = useItem0(hand);
        startPrediction(seqId -> {
            return new ServerboundUseItemPacket(
                hand,
                seqId,
                BOT.getYaw(),
                BOT.getPitch()
            );
        });
        return result;
    }

    // InteractionResult.CONSUME -> multi-tick use item
    // InteractionResult.PASS -> single-tick use item or item is not consumable
    // InteractionResult.FAIL -> fail to use multi-tick item
    private InteractionResult useItem0(Hand hand) {
        var itemStack = CACHE.getPlayerCache().getEquipment(hand);
        var itemData = ItemRegistry.REGISTRY.get(itemStack.getId());
        if (itemData == null) return InteractionResult.PASS;
        var itemWithDefaultComponents = itemStack.withAddedComponents(itemData.components());
        var consumableComponent = itemWithDefaultComponents.getDataComponentsOrEmpty().get(DataComponentTypes.CONSUMABLE);
        if (consumableComponent != null) {
            var foodComponent = itemWithDefaultComponents.getDataComponentsOrEmpty().get(DataComponentTypes.FOOD);
            if (foodComponent != null) {
                var canEat = foodComponent.isCanAlwaysEat() || CACHE.getPlayerCache().getThePlayer().getFood() < 20;
                if (!canEat) {
                    return InteractionResult.FAIL;
                }
            }
            var consumeTicks = (int) (consumableComponent.consumeSeconds() * 20.0f);
            if (consumeTicks > 0) {
                return InteractionResult.CONSUME;
            } else {
                // todo: verify this doesn't cause desync
                //  idk what consumables would even be in this state
//                if (itemStack.getAmount() == 1) {
//                    var playerCache = CACHE.getPlayerCache();
//                    var invCache = playerCache.getPlayerInventory();
//                    invCache.set(playerCache.getHeldItemSlot() + 36, Container.EMPTY_STACK);
//                } else {
//                    itemStack.setAmount(itemStack.getAmount() - 1);
//                }
                // todo: vanilla passes item instance in the InteractionResult back up the call stack
                return InteractionResult.SUCCESS;
            }
        } else {
            if (itemData == ItemRegistry.BOW
                || itemData == ItemRegistry.CROSSBOW
                || itemData == ItemRegistry.SHIELD
                || itemData == ItemRegistry.TRIDENT
                || itemData == ItemRegistry.SPYGLASS
                || itemData == ItemRegistry.GOAT_HORN
                || itemData == ItemRegistry.BRUSH
            ) {
                // todo: some of these items have more specific conditions to begin consuming
                //  for example, bows require an available arrow in inventory
                return InteractionResult.CONSUME;
            }
            return InteractionResult.PASS;
        }
    }

    protected void attackEntity(final EntityRaycastResult entity) {
        BOT.debug("[{}] [{}, {}, {}] Attack Entity", System.currentTimeMillis(), entity.entity().getX(), entity.entity().getY(), entity.entity().getZ());
        Proxy.getInstance().getClient().sendAsync(new ServerboundInteractPacket(entity.entity().getEntityId(), InteractAction.ATTACK, false));
    }

    protected void releaseUsingItem() {
        BOT.debug("[{}] Release Use Item");
        Proxy.getInstance().getClient().sendAsync(new ServerboundPlayerActionPacket(
            PlayerAction.RELEASE_USE_ITEM,
            0, 0, 0,
            Direction.DOWN.mcpl(),
            0
        ));
    }
}
