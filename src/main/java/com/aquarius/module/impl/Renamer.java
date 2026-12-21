package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.enchant.EnchantCost;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.RenameItem;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import com.aquarius.network.codec.PacketHandlerCodec;
import com.aquarius.network.codec.PacketHandlerStateCodec;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;

public class Renamer extends AbstractFieldModule {

    public static final String ANY = "*";
    public static final String SHULKERS = "shulkers";
    public static final int MAX_NAME = 50;

    private enum State { IDLE, SCAN, PICK, GATHER, BOTTLES, ANVIL, DEPOSIT, RETURN }

    private State state = State.IDLE;
    private int step, timer, attempts;
    private @Nullable GoalNear pathGoal;

    private @Nullable BlockPos anvilPos, outputPos, xpChest, srcPos;
    private final List<BlockPos> sources = new ArrayList<>();
    private final List<BlockPos> scanQueue = new ArrayList<>();
    private final Map<BlockPos, List<ItemStack>> snapshot = new LinkedHashMap<>();
    private final Map<String, Integer> ownCounts = new HashMap<>();

    private volatile int anvilCost = -1;
    private volatile int costCid = -1;
    private int xpNeed, throwState, anvilStable, pillarWait;
    private final List<Integer> recentThrows = new ArrayList<>();
    private @Nullable String working;
    private int workingCount;
    private int renamed, stacks, skipped;
    private String result = "idle";
    private boolean paused, complete;
    private int startBottles;
    private @Nullable String pendingFinish;

    @Override
    public boolean enabledSetting() { return CONFIG.client.extra.renamer.enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(of(ClientBotTick.class, this::onTick), of(ClientBotTick.Starting.class, e -> { if (state != State.IDLE && !complete) onEnable(); }));
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("renamer")
            .setPriority(-5)
            .state(ProtocolState.GAME, PacketHandlerStateCodec.clientBuilder()
                .inbound(ClientboundContainerSetDataPacket.class,
                    (ClientEventLoopPacketHandler<ClientboundContainerSetDataPacket, ClientSession>) (pk, session) -> {
                        if (pk.getRawProperty() == 0) { anvilCost = pk.getValue(); costCid = pk.getContainerId(); }
                        return true;
                    })
                .build())
            .build();
    }

    @Override
    public void onEnable() {
        paused = false; complete = false;
        renamed = 0; stacks = 0; skipped = 0;
        anvilPos = null; xpChest = null; srcPos = null;
        sources.clear(); scanQueue.clear(); snapshot.clear(); ownCounts.clear();
        working = null; throwState = 0; pendingFinish = null;
        var cfg = CONFIG.client.extra.renamer;
        if (cfg.rules.isEmpty()) { finish("no rename rules (.rename add <item> <name>)"); return; }
        ownDoneStacks = 0;
        startBottles = 0;
        for (int i = 9; i <= 44; i++) {
            ItemStack s = CACHE.getPlayerCache().getPlayerInventory().get(i);
            if (needsRename(s)) ownCounts.merge(itemName(s), s.getAmount(), Integer::sum);
            if (isDone(s)) ownDoneStacks++;
            if (matchesName(s, "experience_bottle")) startBottles += s.getAmount();
        }
        setBreakingAllowed(false);
        result = "scanning";
        go(State.SCAN);
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        state = State.IDLE;
    }

    private void go(State s) { state = s; step = 0; timer = 0; attempts = 0; }

    private void finish(String why) {
        if (BARITONE.isActive()) BARITONE.stop();
        if (openContainerId() != 0) closeContainer();
        restoreBreaking();
        complete = true;
        state = State.IDLE;
        result = why;
        String msg = "Renamer done: " + why + " (" + renamed + " items in " + stacks + " stacks" + (skipped > 0 ? ", " + skipped + " skipped" : "") + ")";
        info(msg);
        inGameAlertActivePlayer("<green>" + msg);
        CONFIG.client.extra.renamer.enabled = false;
        syncEnabledFromConfig();
    }

    private void abort(String why) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        paused = true;
        state = State.IDLE;
        result = "paused: " + why;
        warn("Renamer paused: {}. Fix it and toggle .rename off/on.", why);
        inGameAlertActivePlayer("<red>Renamer paused: " + why);
    }

    private void onTick(ClientBotTick event) {
        if (notReady() || state == State.IDLE || paused || complete) return;
        if (timer > 0) { timer--; return; }
        switch (state) {
            case SCAN -> tickScan();
            case PICK -> tickPick();
            case GATHER -> tickGather();
            case BOTTLES -> tickBottles();
            case ANVIL -> tickAnvil();
            case DEPOSIT -> tickDeposit();
            case RETURN -> tickReturn();
            default -> { }
        }
    }

    // ---------------------------------------------------------------- rules

    public static @Nullable String ruleFor(String item) {
        var rules = CONFIG.client.extra.renamer.rules;
        String n = rules.get(item);
        if (n != null) return n;
        if (item.endsWith("shulker_box") && rules.containsKey(SHULKERS)) return rules.get(SHULKERS);
        if (item.equals("experience_bottle") || item.endsWith("anvil")) return null;
        return rules.get(ANY);
    }

    private @Nullable String targetName(@Nullable ItemStack s) {
        String it = itemName(s);
        return it == null ? null : ruleFor(it);
    }

    private boolean needsRename(@Nullable ItemStack s) {
        if (!real(s)) return false;
        String t = targetName(s);
        return t != null && !t.equals(customName(s));
    }

    private boolean isDone(@Nullable ItemStack s) {
        if (!real(s)) return false;
        String t = targetName(s);
        return t != null && t.equals(customName(s));
    }

    private boolean real(@Nullable ItemStack s) {
        return s != null && s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }

    private List<ItemStack> invStacks() {
        List<ItemStack> l = new ArrayList<>(36);
        Container c = openContainerId() != 0 ? openContainer() : null;
        if (c != null) {
            int size = c.getSize();
            for (int i = Math.max(0, size - 36); i < size; i++) l.add(c.getItemStack(i));
        } else {
            for (int i = 9; i <= 44; i++) l.add(CACHE.getPlayerCache().getPlayerInventory().get(i));
        }
        return l;
    }

    private int carriedNeeding(String item) {
        int n = 0;
        for (ItemStack s : invStacks()) if (needsRename(s) && item.equals(itemName(s))) n += s.getAmount();
        return n;
    }

    private boolean pulledToRename(@Nullable ItemStack s) {
        if (!needsRename(s)) return false;
        String it = itemName(s);
        return carriedNeeding(it) > ownCounts.getOrDefault(it, 0);
    }

    private boolean reachedMax() {
        int max = CONFIG.client.extra.renamer.maxItems;
        return max > 0 && renamed >= max;
    }

    // ---------------------------------------------------------------- scan

    private void tickScan() {
        var cfg = CONFIG.client.extra.renamer;
        switch (step) {
            case 0 -> {
                if (openContainerId() != 0) closeContainer();
                BlockPos pf = playerFeet();
                int r = Math.min(32, cfg.scanRadius);
                anvilPos = nearestBlock(r, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, n -> n.endsWith("anvil"));
                if (anvilPos == null) { abort("no anvil within " + r + " blocks"); return; }
                outputPos = cfg.outputSet ? new BlockPos(cfg.outputX, cfg.outputY, cfg.outputZ) : null;
                scanQueue.clear(); snapshot.clear(); sources.clear(); xpChest = null;
                for (BlockPos p : findBlocks(r, pf.y() - cfg.bandDown, pf.y() + cfg.bandUp, this::isContainerBlockName)) {
                    if (World.getBlock(p.x(), p.y(), p.z()).name().endsWith("shulker_box")) continue;
                    scanQueue.add(p);
                }
                if (cfg.inputSet) {
                    BlockPos in = new BlockPos(cfg.inputX, cfg.inputY, cfg.inputZ);
                    if (!scanQueue.contains(in)) scanQueue.add(in);
                }
                if (outputPos != null && !scanQueue.contains(outputPos)) scanQueue.add(outputPos);
                info("Renamer: anvil @ {}, checking {} containers.", anvilPos, scanQueue.size());
                step = 1;
            }
            case 1 -> {
                if (scanQueue.isEmpty()) { finishScan(); return; }
                BlockPos p = scanQueue.get(0);
                if (!arrivedAt(new GoalNear(p, REACH_RANGE_SQ))) { pathGoal = pathToNear(p); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(p); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            default -> {
                BlockPos p = scanQueue.get(0);
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { scanQueue.remove(0); step = 1; return; }
                    open(p); timer = cfg.settleTicks; return;
                }
                Container c = openContainer();
                if (c != null) snapshot.put(p, chestStacks(c));
                closeContainer();
                scanQueue.remove(0);
                step = 1; timer = cfg.actionDelayTicks;
            }
        }
    }

    private List<ItemStack> chestStacks(Container c) {
        List<ItemStack> l = new ArrayList<>();
        int n = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < n; i++) l.add(c.getItemStack(i));
        return l;
    }

    private void finishScan() {
        var cfg = CONFIG.client.extra.renamer;
        BlockPos input = cfg.inputSet ? new BlockPos(cfg.inputX, cfg.inputY, cfg.inputZ) : null;
        for (var e : snapshot.entrySet()) {
            boolean bottles = e.getValue().stream().anyMatch(s -> matchesName(s, "experience_bottle"));
            if (bottles && xpChest == null && !e.getKey().equals(input)) xpChest = e.getKey();
        }
        if (outputPos == null) {
            for (var e : snapshot.entrySet()) {
                if (e.getKey().equals(input) || e.getKey().equals(xpChest)) continue;
                if (e.getValue().stream().noneMatch(this::real)) { outputPos = e.getKey(); break; }
            }
        }
        if (outputPos == null) { abort("no output chest: set one with .rename output here, or add an empty chest nearby"); return; }
        for (BlockPos p : snapshot.keySet()) {
            if (p.equals(outputPos) || p.equals(xpChest)) continue;
            if (input != null && !p.equals(input)) continue;
            sources.add(p);
        }
        if (cfg.throwXp && xpChest == null && curLevel() < 1) { abort("no XP-bottle chest and the bot has no levels (or .rename xp off)"); return; }
        info("Renamer: output @ {}, {} source container(s){}.", outputPos, sources.size(), xpChest != null ? ", XP chest @ " + xpChest : "");
        result = "renaming";
        go(State.PICK);
    }

    // ---------------------------------------------------------------- pick next action

    private void tickPick() {
        if (openContainerId() != 0) { closeContainer(); timer = CONFIG.client.extra.renamer.actionDelayTicks; return; }
        if (!reachedMax() && findInInv(this::pulledToRename) != -1) { go(State.ANVIL); return; }
        if (findInInv(this::isDone) != -1 && depositableCount() > 0) { go(State.DEPOSIT); return; }
        if (reachedMax()) { wrapUp("renamed " + renamed + " items (max reached)"); return; }
        srcPos = null;
        for (BlockPos p : sources) {
            if (snapshot.getOrDefault(p, List.of()).stream().anyMatch(this::needsRename)) { srcPos = p; break; }
        }
        if (srcPos == null) { wrapUp(renamed > 0 ? "nothing left to rename" : "nothing to rename in range"); return; }
        go(State.GATHER);
    }

    private int depositableCount() {
        int n = 0;
        for (ItemStack s : invStacks()) if (isDone(s)) n++;
        return n - ownDoneStacks;
    }

    private int ownDoneStacks;

    private void wrapUp(String why) {
        if (xpChest != null && countBottles() > startBottles) { pendingFinish = why; go(State.RETURN); return; }
        finish(why);
    }

    private void tickReturn() {
        var cfg = CONFIG.client.extra.renamer;
        String why = pendingFinish == null ? "done" : pendingFinish;
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(xpChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(xpChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(xpChest); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() != 0) { step = 2; attempts = 0; }
                else if (++attempts >= 6) finish(why);
                else { open(xpChest); timer = cfg.settleTicks; }
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { finish(why); return; }
                int slot = countBottles() > startBottles ? findPlayerWindowSlot(c, st -> matchesName(st, "experience_bottle")) : -1;
                if (slot == -1 || !chestTakes(c, c.getItemStack(slot))) { closeContainer(); finish(why); return; }
                shiftClick(c, slot);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    // ---------------------------------------------------------------- gather

    private void tickGather() {
        var cfg = CONFIG.client.extra.renamer;
        if (srcPos == null) { go(State.PICK); return; }
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(srcPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(srcPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(srcPos); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { snapshot.remove(srcPos); sources.remove(srcPos); go(State.PICK); return; }
                    open(srcPos); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                snapshot.put(srcPos, chestStacks(c));
                int free = 0, size = c.getSize();
                for (int i = Math.max(0, size - 36); i < size; i++) if (!real(c.getItemStack(i))) free++;
                int max = cfg.maxItems;
                int pending = 0;
                for (int i = Math.max(0, size - 36); i < size; i++) { ItemStack s = c.getItemStack(i); if (needsRename(s)) pending += s.getAmount(); }
                pending -= ownCounts.values().stream().mapToInt(Integer::intValue).sum();
                boolean enough = max > 0 && renamed + Math.max(0, pending) >= max;
                int slot = findContainerSlot(c, this::needsRename);
                if (slot == -1 || free <= cfg.reserveSlots || enough) {
                    closeContainer();
                    go(State.PICK); timer = cfg.actionDelayTicks;
                    return;
                }
                shiftClick(c, slot);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    // ---------------------------------------------------------------- xp bottles

    private void tickBottles() {
        var cfg = CONFIG.client.extra.renamer;
        if (xpChest == null) { abort("not enough XP for the anvil (" + xpNeed + " levels) and no XP-bottle chest"); return; }
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(xpChest, REACH_RANGE_SQ))) { pathGoal = pathToNear(xpChest); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(xpChest); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() == 0) {
                    if (++attempts >= 6) { abort("XP-bottle chest wouldn't open"); return; }
                    open(xpChest); timer = cfg.settleTicks; return;
                }
                step = 2;
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                if (countBottles() >= cfg.xpBottleReserve || findEmptyPlayerWindowSlot(c) == -1) { closeContainer(); go(State.ANVIL); timer = cfg.actionDelayTicks; return; }
                int slot = findContainerSlot(c, s -> matchesName(s, "experience_bottle"));
                if (slot == -1) {
                    closeContainer();
                    if (countBottles() == 0) { abort("XP-bottle chest is empty"); return; }
                    go(State.ANVIL); timer = cfg.actionDelayTicks; return;
                }
                shiftClick(c, slot);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    private int curLevel() { return CACHE.getPlayerCache().getThePlayer().getLevel(); }

    private int curPoints() {
        var p = CACHE.getPlayerCache().getThePlayer();
        int l = p.getLevel();
        int base = EnchantCost.xpForLevel(l);
        return base + (int) (p.getExperience() * (EnchantCost.xpForLevel(l + 1) - base));
    }

    private int pendingOrbXp() {
        var p = CACHE.getPlayerCache().getThePlayer();
        int sum = 0;
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (!(e instanceof com.aquarius.cache.data.entity.EntityExperienceOrb orb)) continue;
            double dx = e.getX() - p.getX(), dy = e.getY() - p.getY(), dz = e.getZ() - p.getZ();
            if (dx * dx + dy * dy + dz * dz <= 16) sum += orb.getExp();
        }
        return sum;
    }

    private int countBottles() {
        if (openContainerId() != 0) {
            Container c = openContainer();
            if (c != null) {
                int n = 0, size = c.getSize();
                for (int i = Math.max(0, size - 36); i < size; i++) { ItemStack st = c.getItemStack(i); if (matchesName(st, "experience_bottle")) n += st.getAmount(); }
                return n;
            }
        }
        int n = 0;
        for (int i = 9; i <= 44; i++) { ItemStack st = CACHE.getPlayerCache().getPlayerInventory().get(i); if (matchesName(st, "experience_bottle")) n += st.getAmount(); }
        return n;
    }

    private void useBottle(boolean press) {
        var pc = CACHE.getPlayerCache();
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder()
                .pressingForward(false).pressingBack(false).sneaking(false).sprinting(false)
                .rightClick(press).hand(Hand.MAIN_HAND)
                .clickTarget(ClickTarget.None.INSTANCE).clickRequiresRotation(false)
                .build())
            .yaw(pc.getYaw())
            .pitch(press ? CONFIG.client.extra.renamer.xpThrowPitch : pc.getPitch())
            .priority(ACTION_PRIORITY)
            .build());
    }

    private boolean tickThrow() {
        var cfg = CONFIG.client.extra.renamer;
        if (curLevel() >= xpNeed) { if (throwState == 1) { useBottle(false); throwState = 0; } return true; }
        if (countBottles() == 0) {
            if (!cfg.throwXp) { abort("needs " + xpNeed + " levels for the anvil (XP bottles are off)"); return false; }
            go(State.BOTTLES); return false;
        }
        ItemStack held = CACHE.getPlayerCache().getPlayerInventory().get(36 + CACHE.getPlayerCache().getHeldItemSlot());
        if (!matchesName(held, "experience_bottle")) {
            int b = findInInv(s -> matchesName(s, "experience_bottle"));
            if (b != -1) holdItemAt(b);
            throwState = 0; timer = cfg.fillDelayTicks; return false;
        }
        int need = EnchantCost.xpForLevel(xpNeed) - curPoints();
        int tick = (int) (System.nanoTime() / 50_000_000L);
        recentThrows.removeIf(t -> tick - t > 8);
        if (pendingOrbXp() + recentThrows.size() * 7 >= need) {
            if (throwState == 1) { useBottle(false); throwState = 0; }
            timer = 1; return false;
        }
        if (throwState == 0) { useBottle(true); recentThrows.add(tick); throwState = 1; }
        else { useBottle(false); throwState = 0; }
        return false;
    }

    // ---------------------------------------------------------------- anvil

    private boolean anvilPresent() {
        return anvilPos != null && World.getBlock(anvilPos.x(), anvilPos.y(), anvilPos.z()).name().endsWith("anvil");
    }

    private void tickAnvil() {
        var cfg = CONFIG.client.extra.renamer;
        switch (step) {
            case 0 -> {
                if (xpNeed > 0 && curLevel() < xpNeed) {
                    if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
                    if (BARITONE.isActive()) BARITONE.stop();
                    if (!tickThrow()) return;
                }
                if (xpNeed == 0 && curLevel() < 1) {
                    xpNeed = 1;
                    return;
                }
                xpNeed = 0;
                step = 1;
            }
            case 1 -> {
                if (!anvilPresent()) {
                    anvilStable = 0;
                    if (++pillarWait > cfg.pillarTimeoutTicks) { abort("the anvil is gone"); return; }
                    timer = 2; return;
                }
                if (++anvilStable < cfg.anvilSettleTicks) { timer = 2; return; }
                pillarWait = 0;
                Container open = openContainer();
                if (openContainerId() != 0 && open != null && open.getType() == ContainerType.ANVIL) { step = 3; return; }
                if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
                if (!arrivedAt(new GoalNear(anvilPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(anvilPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(anvilPos); timer = cfg.settleTicks; step = 2; attempts = 0;
            }
            case 2 -> {
                Container c = openContainer();
                if (openContainerId() == 0 || c == null || c.getType() != ContainerType.ANVIL) {
                    if (!anvilPresent()) { step = 1; return; }
                    if (++attempts >= 6) { abort("the anvil wouldn't open"); return; }
                    open(anvilPos); timer = cfg.settleTicks; return;
                }
                step = 3; attempts = 0;
            }
            case 3 -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0 || c.getType() != ContainerType.ANVIL) { step = 1; return; }
                if (real(c.getItemStack(0))) {
                    if (needsRename(c.getItemStack(0))) { working = itemName(c.getItemStack(0)); workingCount = c.getItemStack(0).getAmount(); step = 4; attempts = 0; return; }
                    shiftClick(c, 0); timer = cfg.fillDelayTicks; return;
                }
                if (reachedMax()) { closeContainer(); go(State.PICK); timer = cfg.actionDelayTicks; return; }
                int slot = findPlayerWindowSlot(c, this::pulledToRename);
                if (slot == -1) { closeContainer(); go(State.PICK); timer = cfg.actionDelayTicks; return; }
                if (++attempts > 20) { abort("couldn't put " + itemName(c.getItemStack(slot)) + " in the anvil"); return; }
                shiftClick(c, slot);
                timer = cfg.fillDelayTicks;
            }
            case 4 -> {
                Container c = openContainer();
                if (c == null || openContainerId() == 0 || c.getType() != ContainerType.ANVIL) { step = 1; return; }
                String name = ruleFor(working);
                if (name == null) { shiftClick(c, 0); step = 3; return; }
                anvilCost = -1;
                INVENTORY.submit(InventoryActionRequest.builder().owner(this)
                    .actions(new RenameItem(c.getContainerId(), name)).priority(ACTION_PRIORITY).build());
                timer = cfg.anvilSettleTicks; step = 5; attempts = 0;
            }
            case 5 -> {
                Container c = openContainer();
                if (c == null || openContainerId() == 0 || c.getType() != ContainerType.ANVIL) { step = 1; return; }
                ItemStack out = c.getItemStack(2);
                String name = ruleFor(working);
                if (!real(out) || name == null || !name.equals(customName(out))) {
                    if (++attempts >= 10) {
                        skipped += c.getItemStack(0).getAmount();
                        warn("Renamer: the anvil wouldn't rename {} - skipping it.", working);
                        ownCounts.merge(working, c.getItemStack(0).getAmount(), Integer::sum);
                        shiftClick(c, 0); step = 3; attempts = 0; timer = cfg.fillDelayTicks; return;
                    }
                    if (attempts % 4 == 0) step = 4;
                    timer = cfg.anvilSettleTicks; return;
                }
                if (costCid != c.getContainerId() || anvilCost < 0) {
                    if (++attempts < 6) { timer = cfg.anvilSettleTicks; return; }
                }
                int cost = Math.max(1, anvilCost);
                if (curLevel() < cost) {
                    xpNeed = cost;
                    closeContainer();
                    step = 0; timer = cfg.actionDelayTicks; return;
                }
                if (inventoryBusy()) return;
                shiftClick(c, 2);
                timer = cfg.anvilSettleTicks; step = 6; attempts = 0;
            }
            default -> {
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 1; return; }
                if (!real(c.getItemStack(0)) && !real(c.getItemStack(2))) {
                    renamed += workingCount;
                    stacks++;
                    working = null;
                    step = 3; timer = cfg.fillDelayTicks;
                    return;
                }
                if (++attempts >= 12) { abort("couldn't take the renamed item out of the anvil"); return; }
                timer = cfg.anvilSettleTicks;
            }
        }
    }

    // ---------------------------------------------------------------- deposit

    private void tickDeposit() {
        var cfg = CONFIG.client.extra.renamer;
        switch (step) {
            case 0 -> {
                if (!arrivedAt(new GoalNear(outputPos, REACH_RANGE_SQ))) { pathGoal = pathToNear(outputPos); timer = cfg.actionDelayTicks; return; }
                if (BARITONE.isActive()) BARITONE.stop();
                open(outputPos); timer = cfg.settleTicks; step = 1; attempts = 0;
            }
            case 1 -> {
                if (openContainerId() != 0) { step = 2; attempts = 0; }
                else if (++attempts >= 6) abort("output chest wouldn't open");
                else { open(outputPos); timer = cfg.settleTicks; }
            }
            default -> {
                if (inventoryBusy()) return;
                Container c = openContainer();
                if (c == null || openContainerId() == 0) { step = 0; return; }
                int src = depositableCount() > 0 ? findPlayerWindowSlot(c, this::isDone) : -1;
                if (src == -1) {
                    snapshot.put(outputPos, chestStacks(c));
                    closeContainer();
                    go(State.PICK); timer = cfg.actionDelayTicks;
                    return;
                }
                if (!chestTakes(c, c.getItemStack(src))) { closeContainer(); finish("output chest is full"); return; }
                shiftClick(c, src);
                timer = cfg.fillDelayTicks;
            }
        }
    }

    private boolean chestTakes(Container c, ItemStack s) {
        int n = Math.max(0, c.getSize() - 36);
        for (int i = 0; i < n; i++) {
            ItemStack w = c.getItemStack(i);
            if (!real(w)) return true;
            if (w.getId() == s.getId() && w.getAmount() < 64 && java.util.Objects.equals(w.getDataComponents(), s.getDataComponents())) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- status

    public String statusLine() {
        String base = complete || paused || state == State.IDLE ? result : state.name().toLowerCase() + (working != null ? " " + working : "");
        return base + " (" + renamed + " renamed" + (skipped > 0 ? ", " + skipped + " skipped" : "") + ")";
    }

    public String layoutLine() {
        return "anvil " + (anvilPos != null ? anvilPos : "-") + ", output " + (outputPos != null ? outputPos : "-")
            + ", xp chest " + (xpChest != null ? xpChest : "-") + ", sources " + sources.size();
    }

    public int levels() { return curLevel(); }
}
