package com.aquarius.module.impl;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.inventory.actions.CloseContainer;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.inventory.actions.ShiftClick;
import com.aquarius.feature.inventory.util.InventoryUtil;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.mc.item.ItemTags;
import com.aquarius.module.api.Module;
import com.aquarius.util.math.MathHelper;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INVENTORY;

/**
 * Shared scaffolding for the field-automation modules ({@link Regear}, {@link KitMaker}) that drive a
 * place / open / shift-items / close / break / pickup container cycle on 2b2t. The primitives here are a
 * distilled, generic copy of the ones that {@link AquariusMiner} stabilised the hard way (drops fly up to
 * two blocks, close packets get dropped on lag, the server silently rejects a place under load, …). The
 * miner keeps its own private copies; this base is deliberately a separate, lighter implementation so the
 * miner's battle-tested code is never touched.
 *
 * <p>Subclasses own their own tick loop and state machine; this class only provides reusable building
 * blocks: container actions, a precise-count placer, placement-spot + open-ground finders, a world block
 * scan, coordinate pathing, item predicates, and the {@link #setBreakingAllowed(boolean)} gate that lets
 * KitMaker forbid block-breaking outside the shulker-harvest phase.
 */
public abstract class AbstractFieldModule extends Module {
    protected static final int ACTION_PRIORITY = 3000;
    /** GoalNear range² for "at" a container — within ~3 blocks, vanilla interaction reach (mirrors the miner). */
    protected static final int REACH_RANGE_SQ = 9;

    // breaking gate (KitMaker forbids breaking outside BREAK_SHULKER) -------------------------------------
    private boolean breakOverridden = false;
    private boolean breakSaved;

    /** Force pathfinder.allowBreak on/off, remembering the original so {@link #restoreBreaking()} can undo it. */
    protected void setBreakingAllowed(boolean allowed) {
        if (!breakOverridden) { breakSaved = CONFIG.client.extra.pathfinder.allowBreak; breakOverridden = true; }
        CONFIG.client.extra.pathfinder.allowBreak = allowed;
    }

    /** Restore pathfinder.allowBreak to whatever it was before the first {@link #setBreakingAllowed}. */
    protected void restoreBreaking() {
        if (breakOverridden) { CONFIG.client.extra.pathfinder.allowBreak = breakSaved; breakOverridden = false; }
    }

    // placing gate (the stash modules forbid placing entirely) -------------------------------------------
    private boolean placeOverridden = false;
    private boolean placeSaved;

    /** Force pathfinder.allowPlace on/off, remembering the original so {@link #restorePlacing()} can undo it. */
    protected void setPlacingAllowed(boolean allowed) {
        if (!placeOverridden) { placeSaved = CONFIG.client.extra.pathfinder.allowPlace; placeOverridden = true; }
        CONFIG.client.extra.pathfinder.allowPlace = allowed;
    }

    /** Restore pathfinder.allowPlace to whatever it was before the first {@link #setPlacingAllowed}. */
    protected void restorePlacing() {
        if (placeOverridden) { CONFIG.client.extra.pathfinder.allowPlace = placeSaved; placeOverridden = false; }
    }

    // ---------------------------------------------------------------- tick gating helpers

    /** True when the bot can't act yet this tick: dead, or its own chunk isn't loaded (just (re)connected). */
    protected boolean notReady() {
        if (!CACHE.getPlayerCache().isAlive()) return true;
        int cx = (int) Math.floor(CACHE.getPlayerCache().getX()) >> 4;
        int cz = (int) Math.floor(CACHE.getPlayerCache().getZ()) >> 4;
        return !World.isChunkLoadedChunkPos(cx, cz);
    }

    /** True if a non-self player is within {@code range} blocks (used for the optional safety soft-pause). */
    protected boolean playerNearby(double range) {
        double rsq = range * range;
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        long selfId = CACHE.getPlayerCache().getEntityId();
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (e == null || !(e instanceof com.aquarius.cache.data.entity.EntityPlayer)) continue;
            if (e.getEntityId() == selfId) continue;
            double dx = e.getX() - px, dy = e.getY() - py, dz = e.getZ() - pz;
            if (dx * dx + dy * dy + dz * dz <= rsq) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- container / world primitives

    protected void place(@Nullable BlockPos pos, @Nullable ItemData item) {
        if (pos != null && item != null) BARITONE.placeBlock(pos.x(), pos.y(), pos.z(), item);
    }
    protected void open(@Nullable BlockPos pos) {
        if (pos != null) BARITONE.rightClickBlock(pos.x(), pos.y(), pos.z());
    }
    /**
     * Ghost-hand open: send the use-on-block packet directly (no Baritone path/raytrace), clicking the face that
     * points toward the bot. Lets the bot open a container it can't get a clean sightline to (walled in). The
     * caller must already be within a sane reach ({@code regear.ghostReach}); the server bounds it at ~6 blocks.
     */
    protected void openGhost(@Nullable BlockPos pos) {
        if (pos == null) return;
        BOT.getInteractions().ghostUseItemOn(pos.x(), pos.y(), pos.z(), faceTowardBot(pos), Hand.MAIN_HAND);
    }
    /** 3D distance from the bot to a block's centre. */
    protected double distToBot(BlockPos p) {
        return MathHelper.distance3d(
            CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY(), CACHE.getPlayerCache().getZ(),
            p.x() + 0.5, p.y() + 0.5, p.z() + 0.5);
    }
    /** The block face pointing toward the bot (dominant axis) — a natural face to claim for a ghost click. */
    private Direction faceTowardBot(BlockPos p) {
        double dx = CACHE.getPlayerCache().getX() - (p.x() + 0.5);
        double dy = (CACHE.getPlayerCache().getY() + 1.0) - (p.y() + 0.5);
        double dz = CACHE.getPlayerCache().getZ() - (p.z() + 0.5);
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) return dy >= 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx >= 0 ? Direction.EAST : Direction.WEST;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }
    protected void breakAt(@Nullable BlockPos pos, boolean autoTool) {
        if (pos != null) BARITONE.breakBlock(pos.x(), pos.y(), pos.z(), autoTool);
    }
    protected void closeContainer() {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(new CloseContainer()).priority(ACTION_PRIORITY).build());
    }
    protected void shiftClick(Container c, int slot) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this)
            .actions(new ShiftClick(c.getContainerId(), slot, ShiftClickItemAction.LEFT_CLICK)).priority(ACTION_PRIORITY).build());
    }
    /** Left-click a slot in the open container window (pick up / drop the whole cursor). */
    protected void leftClick(Container c, int slot) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this)
            .actions(new ClickItem(c.getContainerId(), slot, ClickItemAction.LEFT_CLICK)).priority(ACTION_PRIORITY).build());
    }
    /** Right-click a slot in the open container window (deposit one from the cursor). */
    protected void rightClick(Container c, int slot) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this)
            .actions(new ClickItem(c.getContainerId(), slot, ClickItemAction.RIGHT_CLICK)).priority(ACTION_PRIORITY).build());
    }
    /** Select a player-inventory slot (9-44) as the held hotbar item (one swap if it's in the main inv). */
    protected void holdItemAt(int slot) {
        if (slot >= 36 && slot <= 44) {
            INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(new SetHeldItem(slot - 36)).priority(ACTION_PRIORITY).build());
        } else if (slot >= 9 && slot <= 35) {
            INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                .actions(new MoveToHotbarSlot(slot, MoveToHotbarAction.from(0)), new SetHeldItem(0)).priority(ACTION_PRIORITY).build());
        }
    }
    /** Move the item at player-inventory slot {@code slot} (9-44) into the offhand. */
    protected void moveToOffhand(int slot) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this)
            .actions(new MoveToHotbarSlot(slot, MoveToHotbarAction.OFF_HAND)).priority(ACTION_PRIORITY).build());
    }

    protected boolean placed(@Nullable BlockPos p) { return p != null && !World.getBlock(p.x(), p.y(), p.z()).isAir(); }
    protected boolean isAir(@Nullable BlockPos p) { return p != null && World.getBlock(p.x(), p.y(), p.z()).isAir(); }

    protected int openContainerId() { return CACHE.getPlayerCache().getInventoryCache().getOpenContainerId(); }
    protected @Nullable Container openContainer() { return CACHE.getPlayerCache().getInventoryCache().getOpenContainer(); }
    protected @Nullable ItemStack mouseStack() { return CACHE.getPlayerCache().getInventoryCache().getMouseStack(); }
    protected boolean cursorEmpty() { return mouseStack() == Container.EMPTY_STACK; }
    protected boolean inventoryBusy() { return INVENTORY.hasActiveRequest(); }

    // ---------------------------------------------------------------- slot finders

    /** First CONTAINER-half slot (0 .. size-37) matching {@code pred}, or -1. */
    protected int findContainerSlot(Container c, Predicate<ItemStack> pred) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) if (pred.test(c.getItemStack(i))) return i;
        return -1;
    }
    /** First PLAYER-half slot (size-36 .. size-1) of the open window matching {@code pred}, or -1. */
    protected int findPlayerWindowSlot(Container c, Predicate<ItemStack> pred) {
        int size = c.getSize();
        for (int i = Math.max(0, size - 36); i < size; i++) if (pred.test(c.getItemStack(i))) return i;
        return -1;
    }
    /** First empty PLAYER-half slot of the open window, or -1 (used to stash a leftover cursor stack). */
    protected int findEmptyPlayerWindowSlot(Container c) {
        return findPlayerWindowSlot(c, s -> s == Container.EMPTY_STACK);
    }
    /** CONTAINER-half slot (0 .. size-37) of the first shulker box whose nested contents match {@code pred},
     *  read via its CONTAINER component — the same passive, no-opening peek {@link StashScanner} uses for its
     *  census. Lets a caller ask "is there a shulker in here holding X" without placing/opening anything. -1 if
     *  no shulker in the window has a match. */
    protected int findShulkerSlotContaining(Container c, Predicate<ItemStack> pred) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isShulkerBox(s)) continue;
            for (ItemStack inner : containerContents(s)) if (pred.test(inner)) return i;
        }
        return -1;
    }
    /** Like {@link #findShulkerSlotContaining}, but among shulkers with a match, picks the one where the total
     *  quantity of matching items is highest — "the shulker with the MOST elytras/food/totems," not just the
     *  first one with any. Fewer, richer pulls beat many thin ones (less time spent stopped mid-trip). Ties keep
     *  whichever was found first. -1 if no shulker in the window has a match. */
    protected int findRichestShulkerSlot(Container c, Predicate<ItemStack> pred) {
        int chestSlots = Math.max(0, c.getSize() - 36);
        int best = -1, bestQty = 0;
        for (int i = 0; i < chestSlots; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isShulkerBox(s)) continue;
            int qty = 0;
            for (ItemStack inner : containerContents(s)) if (pred.test(inner)) qty += inner.getAmount();
            if (qty > bestQty) { bestQty = qty; best = i; }
        }
        return best;
    }
    /** First standalone player-inventory slot (9-44) matching {@code pred}, or -1. */
    protected int findInInv(Predicate<ItemStack> pred) {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (pred.test(inv.get(i))) return i;
        return -1;
    }
    /** Count standalone player-inventory slots (9-44) matching {@code pred}. */
    protected int countInInv(Predicate<ItemStack> pred) {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int i = 9; i <= 44; i++) if (pred.test(inv.get(i))) n++;
        return n;
    }
    /** Empty standalone main-inventory slots (9-35) — the room gathered kit material may land in. */
    protected int emptyMainSlots() {
        List<ItemStack> inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int i = 9; i <= 35; i++) if (inv.get(i) == Container.EMPTY_STACK) n++;
        return n;
    }
    protected @Nullable ItemData itemDataAt(int slot) {
        ItemStack s = CACHE.getPlayerCache().getPlayerInventory().get(slot);
        return s == Container.EMPTY_STACK ? null : ItemRegistry.REGISTRY.get(s.getId());
    }

    // ---------------------------------------------------------------- item predicates

    protected @Nullable String itemName(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return null;
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d == null ? null : d.name();
    }
    protected boolean matchesName(@Nullable ItemStack s, String name) {
        String n = itemName(s);
        return n != null && n.equals(name);
    }
    /** Items inside a container item (shulker) via its CONTAINER component — positional: list index = slot,
     *  null for an empty slot, trailing empties trimmed. Empty list if the item carries no container. */
    protected List<ItemStack> containerContents(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return List.of();
        List<ItemStack> c = s.getDataComponentsOrEmpty().get(DataComponentTypes.CONTAINER);
        return c == null ? List.of() : c;
    }
    /** The custom display name (plain text) of an item, or null if it has none. */
    protected @Nullable String customName(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return null;
        var comp = s.getDataComponentsOrEmpty().get(DataComponentTypes.CUSTOM_NAME);
        return comp == null ? null : com.aquarius.util.ComponentSerializer.serializePlain(comp);
    }
    protected boolean isShulkerBox(@Nullable ItemStack s) {
        String n = itemName(s);
        return n != null && n.endsWith("shulker_box");
    }
    protected boolean isEmptyShulker(@Nullable ItemStack s) { return isShulkerBox(s) && contentsAllEmpty(containerContents(s)); }
    protected boolean isFilledShulker(@Nullable ItemStack s) { return isShulkerBox(s) && !contentsAllEmpty(containerContents(s)); }
    private boolean contentsAllEmpty(List<ItemStack> c) {
        for (ItemStack i : c) if (i != Container.EMPTY_STACK) return false;
        return true;
    }
    /** Any bundle item (default + all 16 dyed variants) — identified by the {@code BUNDLES} item tag. */
    protected boolean isBundle(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return false;
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d != null && d.itemTags().contains(ItemTags.BUNDLES);
    }
    /** Items packed inside a bundle item via its BUNDLE_CONTENTS component (flat list, empty if none). */
    protected List<ItemStack> bundleContents(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return List.of();
        List<ItemStack> c = s.getDataComponentsOrEmpty().get(DataComponentTypes.BUNDLE_CONTENTS);
        return c == null ? List.of() : c;
    }
    protected boolean isEmptyBundle(@Nullable ItemStack s) { return isBundle(s) && contentsAllEmpty(bundleContents(s)); }
    protected boolean isFilledBundle(@Nullable ItemStack s) { return isBundle(s) && !contentsAllEmpty(bundleContents(s)); }
    /** The configured ender-chest item that the miner / regear places as a buffer. */
    protected boolean isEnderChestItem(@Nullable ItemStack s) { return matchesName(s, "ender_chest"); }
    protected boolean hasEnderChest() { return InventoryUtil.searchPlayerInventory(this::isEnderChestItem) != -1; }

    // ---------------------------------------------------------------- placement-spot finders

    /** A clear air cell beside the bot, on solid non-fluid floor, that neither the bot's own body nor a
     *  cached entity occupies (those make a place fail with "entity blocking the place position"). Null if
     *  none. {@code avoid} skips a cell a place just failed at. Mirrors AquariusMiner.selectStorageSpot. */
    /**
     * Pick an empty cell beside the bot to place a shulker/echest. A shulker attaches to ANY face of a
     * neighbouring block (Baritone's {@code placeBlock} picks a reachable face), so don't demand a flat floor —
     * that was failing on uneven spawn terrain (walls but no floor-neighbour). Two passes: (1) prefer a clean
     * flat spot — solid floor with air above, so the lid opens upward; (2) fall back to ANY reachable air cell
     * that has at least one solid neighbour to attach to (wall, ceiling, or floor), scanning a block lower too.
     */
    protected @Nullable BlockPos selectSpotBeside(@Nullable BlockPos avoid) {
        BlockPos pf = BARITONE.getPlayerContext().playerFeet();
        int[][] dirs = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        // Pass 1 — preferred: flat floor + air above (shulker sits on the ground and opens cleanly upward).
        for (int dy = 0; dy <= 1; dy++) {
            for (int[] d : dirs) {
                BlockPos cand = pf.add(d[0], dy, d[1]);
                if (!placeCellOpen(cand, pf, avoid)) continue;
                Block floor = World.getBlock(cand.x(), cand.y() - 1, cand.z());
                if (floor.isAir() || World.isFluid(floor)) continue;
                if (!World.getBlock(cand.x(), cand.y() + 1, cand.z()).isAir()) continue; // lid clearance
                return cand;
            }
        }
        // Pass 2 — fallback: any open cell with a face to attach to (wall/ceiling/floor); also one block lower.
        for (int dy = -1; dy <= 1; dy++) {
            for (int[] d : dirs) {
                BlockPos cand = pf.add(d[0], dy, d[1]);
                if (!placeCellOpen(cand, pf, avoid)) continue;
                if (hasSolidNeighbor(cand)) return cand;
            }
        }
        return null;
    }

    /** The cell is empty air, not the bot's own footprint, not the avoid spot, and not occupied by an entity. */
    private boolean placeCellOpen(BlockPos cand, BlockPos pf, @Nullable BlockPos avoid) {
        if (cand.equals(pf) || cand.equals(pf.above())) return false;
        if (avoid != null && cand.equals(avoid)) return false;
        if (!World.getBlock(cand.x(), cand.y(), cand.z()).isAir()) return false;
        if (playerBoxIntersects(cand)) return false;
        return !entityOccupies(cand);
    }

    /** Any of the 6 neighbouring blocks is solid (non-air, non-fluid) — a face the shulker can attach to. */
    private boolean hasSolidNeighbor(BlockPos c) {
        int[][] faces = {{0, -1, 0}, {0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] f : faces) {
            Block b = World.getBlock(c.x() + f[0], c.y() + f[1], c.z() + f[2]);
            if (!b.isAir() && !World.isFluid(b)) return true;
        }
        return false;
    }

    private boolean entityOccupies(BlockPos p) {
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (e == null) continue;
            if ((int) Math.floor(e.getX()) != p.x() || (int) Math.floor(e.getZ()) != p.z()) continue;
            double feetY = e.getY();
            if (feetY < p.y() + 1 && feetY + 2.0 > p.y()) return true;
        }
        return false;
    }

    protected boolean playerBoxIntersects(BlockPos p) {
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        double half = 0.32, height = 1.8;
        boolean xo = p.x() < px + half && p.x() + 1 > px - half;
        boolean zo = p.z() < pz + half && p.z() + 1 > pz - half;
        boolean yo = p.y() < py + height && p.y() + 1 > py;
        return xo && yo && zo;
    }

    // ---------------------------------------------------------------- coordinate pathing

    /** Begin pathing to within interaction reach of a block. Returns the goal; poll {@link #arrivedAt}. */
    protected GoalNear pathToNear(BlockPos pos) {
        GoalNear goal = new GoalNear(pos.x(), pos.y(), pos.z(), REACH_RANGE_SQ);
        BARITONE.pathTo(goal);
        return goal;
    }
    protected boolean arrivedAt(@Nullable GoalNear goal) {
        if (goal == null) return true;
        BlockPos feet = BARITONE.getPlayerContext().playerFeet();
        return goal.isInGoal(feet.x(), feet.y(), feet.z());
    }
    protected BlockPos playerFeet() { return BARITONE.getPlayerContext().playerFeet(); }

    // ---------------------------------------------------------------- world block scan

    /** Nearest loaded block within a horizontal {@code radius} and Y in [yLo, yHi] whose name passes
     *  {@code nameTest}, by squared distance from the bot's feet. Null if none. */
    protected @Nullable BlockPos nearestBlock(int radius, int yLo, int yHi, Predicate<String> nameTest) {
        BlockPos pf = playerFeet();
        BlockPos best = null;
        long bestD = Long.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = pf.x() + dx, z = pf.z() + dz;
                if (dx * dx + dz * dz > radius * radius) continue;
                if (!World.isChunkLoadedBlockPos(x, z)) continue;
                for (int y = yLo; y <= yHi; y++) {
                    Block b = World.getBlock(x, y, z);
                    if (b.isAir() || !nameTest.test(b.name())) continue;
                    long d = (long) dx * dx + (long) dz * dz + (long) (y - pf.y()) * (y - pf.y());
                    if (d < bestD) { bestD = d; best = new BlockPos(x, y, z); }
                }
            }
        }
        return best;
    }

    /** Every loaded block within a horizontal {@code radius} and Y in [yLo, yHi] whose name passes
     *  {@code nameTest}. Used for the KitMaker floor-level container discovery. */
    protected List<BlockPos> findBlocks(int radius, int yLo, int yHi, Predicate<String> nameTest) {
        BlockPos pf = playerFeet();
        List<BlockPos> out = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = pf.x() + dx, z = pf.z() + dz;
                if (dx * dx + dz * dz > radius * radius) continue;
                if (!World.isChunkLoadedBlockPos(x, z)) continue;
                for (int y = yLo; y <= yHi; y++) {
                    Block b = World.getBlock(x, y, z);
                    if (!b.isAir() && nameTest.test(b.name())) out.add(new BlockPos(x, y, z));
                }
            }
        }
        return out;
    }

    /** A container block name we treat as a kit chest/barrel (NOT an ender chest). */
    protected boolean isContainerBlockName(String n) {
        return n.equals("chest") || n.equals("trapped_chest") || n.equals("barrel");
    }

    // ---------------------------------------------------------------- unpack a shulker kept in a chest

    /**
     * Unpacks one shulker box kept (as an item) in a chest: takes it out, holds it in hotbar slot 1 so the place uses
     * this shulker and not one of the bot's own of the same colour, places it beside the bot, takes what the
     * {@link Taker} asks for (whole stacks by shift-click, or an exact count by cursor clicks), breaks it, picks it
     * up and puts it back in its chest. Driven by {@link #tick()}; wait {@link #waitTicks()} between calls.
     */
    protected final class ShulkerUnpack {
        /** The next take from the open shulker window: {container slot, count} (count 0 = the whole stack), or null when done. */
        public interface Taker { int @Nullable [] next(Container shulker); }
        public enum Status { RUNNING, DONE, FAILED }

        private @Nullable BlockPos chest, placedAt, avoid;
        private @Nullable Taker taker;
        private java.util.function.@Nullable Consumer<Container> onChest;
        private java.util.Set<Integer> before = new java.util.HashSet<>();
        private int step, attempts, placeTries, slot = -1, lastTake = -1, wait, taken;
        private int settle = 10, fill = 4, action = 5;
        private String reason = "";

        public int waitTicks() { return wait; }
        public String reason() { return reason; }
        public int taken() { return taken; }
        public @Nullable BlockPos chest() { return chest; }
        public @Nullable BlockPos placedAt() { return placedAt; }

        /** Take the shulker at container slot {@code chestSlot} out of {@code chest} (open as {@code c}). {@code onChest}
         *  sees the chest window once the shulker is back in it. False (see {@link #reason()}) if there's no room. */
        public boolean start(Container c, int chestSlot, BlockPos chest, Taker taker,
                             java.util.function.@Nullable Consumer<Container> onChest, int settle, int fill, int action) {
            int free = 0;
            for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) if (!realItem(c.getItemStack(i))) free++;
            if (free < 2) { reason = "inventory full - free at least 2 slots so a shulker can be unpacked"; return false; }
            this.chest = chest; this.taker = taker; this.onChest = onChest;
            this.settle = settle; this.fill = fill; this.action = action;
            step = 0; attempts = 0; placeTries = 0; slot = -1; lastTake = -1; taken = 0; placedAt = null; avoid = null; reason = "";
            before = shulkerSlots();
            shiftClick(c, chestSlot);
            wait = fill;
            return true;
        }

        private Status fail(String r) {
            reason = r;
            if (BARITONE.isActive()) BARITONE.stop();
            setBreakingAllowed(false);
            return Status.FAILED;
        }

        public Status tick() {
            wait = 0;
            var inv = CACHE.getPlayerCache().getPlayerInventory();
            switch (step) {
                case 0 -> {     // the shulker reaches the inventory
                    if (inventoryBusy()) return Status.RUNNING;
                    int s = newShulkerSlot();
                    if (s == -1) {
                        if (++attempts >= 12) return fail("took a shulker out of " + chest + " but it didn't reach the inventory");
                        wait = fill; return Status.RUNNING;
                    }
                    slot = s;
                    closeContainer();
                    step = 1; attempts = 0; wait = Math.max(action, 5);
                }
                case 1 -> {     // hold it in hotbar slot 1
                    if (openContainerId() != 0) { closeContainer(); wait = action; return Status.RUNNING; }
                    if (inventoryBusy()) return Status.RUNNING;
                    ItemStack mine = inv.get(slot);
                    if (!isShulkerBox(mine)) {      // the inventory cache catches up a moment after the window closes
                        if (++attempts < 40) { wait = 1; return Status.RUNNING; }
                        return fail("lost track of the shulker taken from " + chest);
                    }
                    ItemStack off = inv.get(45);
                    if (realItem(off) && off.getId() == mine.getId())
                        return fail("the offhand holds a shulker of the same colour, so it can't place the right one");
                    var req = InventoryActionRequest.builder().owner(AbstractFieldModule.this).priority(ACTION_PRIORITY);
                    if (slot == 36) req.actions(new SetHeldItem(0));
                    else req.actions(new MoveToHotbarSlot(slot, MoveToHotbarAction.SLOT_1), new SetHeldItem(0));
                    INVENTORY.submit(req.build());
                    slot = 36;
                    step = 2; attempts = 0; wait = fill;
                }
                case 2 -> {     // place it beside the bot
                    if (inventoryBusy()) return Status.RUNNING;
                    if (!isShulkerBox(inv.get(36))) {
                        if (++attempts < 40) { wait = 1; return Status.RUNNING; }
                        return fail("lost track of the shulker taken from " + chest);
                    }
                    if (BARITONE.isActive()) BARITONE.stop();
                    BlockPos spot = selectSpotBeside(avoid);
                    if (spot == null) {
                        if (++placeTries > 8) return fail("no free spot beside the bot to place a shulker");
                        wait = action; return Status.RUNNING;
                    }
                    place(spot, itemDataAt(36));
                    placedAt = spot;
                    step = 3; attempts = 0; wait = settle;
                }
                case 3 -> {     // wait for it to appear
                    if (isShulkerBlockAt(placedAt)) {
                        if (BARITONE.isActive()) BARITONE.stop();
                        step = 4; attempts = 0; return Status.RUNNING;
                    }
                    if (++attempts > 10) {
                        avoid = placedAt; placedAt = null;
                        if (++placeTries > 8) return fail("couldn't place the shulker");
                        step = 2; return Status.RUNNING;
                    }
                    wait = 2;
                }
                case 4 -> {     // open it
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(placedAt); wait = settle; step = 5; attempts = 0;
                }
                case 5 -> {
                    Container c = openContainer();
                    if (openContainerId() == 0 || c == null
                        || c.getType() != org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType.SHULKER_BOX) {
                        if (++attempts >= 6) return fail("the placed shulker at " + placedAt + " wouldn't open");
                        open(placedAt); wait = settle; return Status.RUNNING;
                    }
                    step = 6; attempts = 0; lastTake = -1;
                }
                case 6 -> {     // take what's asked for
                    if (inventoryBusy()) return Status.RUNNING;
                    Container c = openContainer();
                    if (c == null || openContainerId() == 0) { step = 4; return Status.RUNNING; }
                    int[] t = taker == null ? null : taker.next(c);
                    if (t != null) {
                        if (t[0] != lastTake) { lastTake = t[0]; attempts = 0; }
                        else if (++attempts >= 40) return fail("stuck taking from the shulker at " + placedAt);
                        take(c, t[0], t[1]);
                        wait = fill;
                        return Status.RUNNING;
                    }
                    closeContainer();
                    step = 7; attempts = 0; wait = action;
                }
                case 7 -> {     // break it (it always drops itself, contents kept)
                    if (openContainerId() != 0) { closeContainer(); wait = action; return Status.RUNNING; }
                    if (inventoryBusy()) return Status.RUNNING;
                    before = shulkerSlots();
                    setBreakingAllowed(true);
                    step = 8; attempts = 0;
                }
                case 8 -> {
                    if (isShulkerBlockAt(placedAt)) {
                        if (++attempts > 200) return fail("couldn't break the shulker at " + placedAt);
                        breakAt(placedAt, true);
                        return Status.RUNNING;
                    }
                    step = 9; attempts = 0;
                }
                case 9 -> {     // pick it up
                    int s = newShulkerSlot();
                    if (s != -1) {
                        if (BARITONE.isActive()) BARITONE.stop();
                        setBreakingAllowed(false);
                        placedAt = null;
                        slot = s;
                        step = 10; attempts = 0; wait = action;
                        return Status.RUNNING;
                    }
                    if (!BARITONE.isActive()) BARITONE.pickup();
                    if (++attempts > 80) return fail("the shulker from " + chest + " wasn't picked up (it dropped near " + placedAt + ")");
                    wait = 2;
                }
                case 10 -> {    // back to its chest
                    if (chest == null) return fail("lost the chest the shulker came from");
                    if (!arrivedAt(new GoalNear(chest, REACH_RANGE_SQ))) { pathToNear(chest); wait = action; return Status.RUNNING; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    open(chest); wait = settle; step = 11; attempts = 0;
                }
                case 11 -> {
                    if (openContainerId() == 0 || openContainer() == null) {
                        if (++attempts >= 6) return fail("couldn't reopen " + chest + " to put the shulker back");
                        open(chest); wait = settle; return Status.RUNNING;
                    }
                    step = 12; attempts = 0;
                }
                default -> {    // put it back
                    if (inventoryBusy()) return Status.RUNNING;
                    Container c = openContainer();
                    if (c == null || openContainerId() == 0) { step = 10; return Status.RUNNING; }
                    int w = c.getSize() - 36 + (slot - 9);
                    if (!isShulkerBox(c.getItemStack(w))) {      // gone from the inventory = back in the chest
                        if (onChest != null) onChest.accept(c);
                        closeContainer();
                        wait = action;
                        return Status.DONE;
                    }
                    if (findContainerSlot(c, st -> !realItem(st)) == -1) return fail("no room in " + chest + " to put the shulker back");
                    if (++attempts > 12) return fail("couldn't put the shulker back in " + chest);
                    shiftClick(c, w);
                    wait = fill;
                }
            }
            return Status.RUNNING;
        }

        /** Take {@code count} from container slot {@code from} ({@code count} 0 or the whole stack: shift-click; up to 16
         *  of a bigger stack: pick it up, drop them one by one in a player slot, put the rest back). */
        private void take(Container c, int from, int count) {
            ItemStack s = c.getItemStack(from);
            int amount = realItem(s) ? s.getAmount() : 0;
            if (count <= 0 || count >= amount || count > 16) {
                shiftClick(c, from);
                taken += amount;
                return;
            }
            int to = -1;
            int base = c.getSize() - 36;
            for (int i = base; i < c.getSize() && to == -1; i++) {
                ItemStack w = c.getItemStack(i);
                if (realItem(w) && w.getId() == s.getId() && java.util.Objects.equals(w.getDataComponents(), s.getDataComponents())
                    && w.getAmount() + count <= ItemRegistry.REGISTRY.get(s.getId()).stackSize()) to = i;
            }
            for (int i = base; i < c.getSize() && to == -1; i++) if (!realItem(c.getItemStack(i))) to = i;
            if (to == -1) { shiftClick(c, from); taken += amount; return; }
            List<com.aquarius.feature.inventory.actions.InventoryAction> acts = new ArrayList<>();
            acts.add(new ClickItem(c.getContainerId(), from, ClickItemAction.LEFT_CLICK));
            for (int k = 0; k < count; k++) acts.add(new ClickItem(c.getContainerId(), to, ClickItemAction.RIGHT_CLICK));
            acts.add(new ClickItem(c.getContainerId(), from, ClickItemAction.LEFT_CLICK));
            INVENTORY.submit(InventoryActionRequest.builder().owner(AbstractFieldModule.this)
                .actions(acts.toArray(new com.aquarius.feature.inventory.actions.InventoryAction[0])).priority(ACTION_PRIORITY).build());
            taken += count;
        }

        /** Player-inventory slots (9-44) holding a shulker box, read from the open window when one is open. */
        private java.util.Set<Integer> shulkerSlots() {
            java.util.Set<Integer> out = new java.util.HashSet<>();
            Container c = openContainerId() != 0 ? openContainer() : null;
            if (c != null) {
                int base = c.getSize() - 36;
                for (int k = 0; k < 36; k++) if (isShulkerBox(c.getItemStack(base + k))) out.add(9 + k);
            } else {
                var inv = CACHE.getPlayerCache().getPlayerInventory();
                for (int i = 9; i <= 44; i++) if (isShulkerBox(inv.get(i))) out.add(i);
            }
            return out;
        }

        private int newShulkerSlot() {
            for (int i : shulkerSlots()) if (!before.contains(i)) return i;
            return -1;
        }
    }

    /** A placed shulker box at {@code p}. */
    protected boolean isShulkerBlockAt(@Nullable BlockPos p) {
        return p != null && World.getBlock(p.x(), p.y(), p.z()).name().endsWith("shulker_box");
    }

    /** A genuine, non-empty item (empty slots can arrive as air stacks with count 0). */
    protected boolean realItem(@Nullable ItemStack s) {
        return s != null && s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }
}
