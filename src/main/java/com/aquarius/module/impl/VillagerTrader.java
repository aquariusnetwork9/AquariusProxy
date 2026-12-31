package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.collect.Lists;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.discord.Embed;
import com.aquarius.discord.EmbedSerializer;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.*;
import com.aquarius.feature.inventory.util.InventoryActionMacros;
import com.aquarius.feature.inventory.util.InventoryUtil;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.pathfinder.Baritone;
import com.aquarius.feature.pathfinder.PathingRequestFuture;
import com.aquarius.feature.trader.BookSigns;
import com.aquarius.feature.trader.VillagerPricing;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ContainerTypeInfoRegistry;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.Module;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.PacketHandlerCodec;
import com.aquarius.network.codec.PacketHandlerStateCodec;
import com.aquarius.util.RequestFuture;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.Trade;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.Trade.PostTradeStoreMode;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.TradeGroup;
import com.aquarius.util.math.MathHelper;
import com.aquarius.util.timer.Timer;
import com.aquarius.util.timer.Timers;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.VillagerData;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.VillagerTrade;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundMerchantOffersPacket;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.*;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;

public class VillagerTrader extends Module implements Job {
    private State state = State.ENTRYPOINT;
    private final Cache<UUID, Boolean> interactedVillagersCache = CacheBuilder.newBuilder()
        .build();
    private final TradeIterator tradeIterator = new TradeIterator();
    private PathingRequestFuture restockPathingFuture = PathingRequestFuture.rejected;
    private RequestFuture restockWithdrawFuture = RequestFuture.rejected;
    private RequestFuture emeraldBlockCraftFuture = RequestFuture.rejected;
    private PathingRequestFuture interactWithVillagerFuture = PathingRequestFuture.rejected;
    private ClientboundMerchantOffersPacket offersPacket = null;
    private RequestFuture purchaseFuture = RequestFuture.rejected;
    private PathingRequestFuture storePathingFuture = PathingRequestFuture.rejected;
    private RequestFuture storeDepositFuture = RequestFuture.rejected;
    private PathingRequestFuture postTradePathingFuture = PathingRequestFuture.rejected;
    private RequestFuture postTradeDepositFuture = RequestFuture.rejected;
    private final Timer waitForRestockTimer = Timers.tickTimer();
    private final Timer waitForInteractTimer = Timers.tickTimer();
    private final Timer idleRecheckTimer = Timers.tickTimer();
    private final Set<String> exhaustedTrades = new HashSet<>();
    private int preTradeOutputCount = 0;
    private int preTradeInput1Count = 0;
    private int preTradeInput2Count = 0;
    private int outputBuyCount = 0;
    private int input1SellCount = 0;
    private int input2SellCount = 0;
    private long tradeStartTime = System.nanoTime();
    private final Map<UUID, Set<String>> villagerTradeCapabilities = new HashMap<>();
    private final Set<UUID> uselessVillagers = new HashSet<>();
    private UUID currentVillagerUuid = null;
    private Trade cooldownTrade = null;
    private boolean outputChestFull = false;
    private final Set<String> warnedUnset = new HashSet<>();
    private @Nullable String reportedIdle = null;
    private final Map<UUID, Map<Integer, OfferSeen>> offersSeen = new HashMap<>();
    private final Map<UUID, Map<String, Long>> nothingToBuyUntil = new HashMap<>();
    private static final long REVISIT_MILLIS = 150_000;
    private final Cache<UUID, Boolean> unreachableVillagers = CacheBuilder.newBuilder()
        .expireAfterWrite(Duration.ofMinutes(10))
        .build();
    private double walkAnchorX, walkAnchorY, walkAnchorZ;
    private int ticksAtAnchor = 0;
    private int walkTicks = 0;
    private static final int STUCK_TICKS = 200;
    private static final int WALK_MAX_TICKS = 1200;
    private boolean purchaseHadClicks = false;
    private int purchaseSettleTicks = 0;

    @Override
    public String jobName() { return "Villager Trader"; }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.villagerTrader.enabled;
    }

    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, e -> reset()),
            of(ClientBotTick.Stopped.class, e -> reset())
        );
    }

    @Override
    public void onEnable() {
        reset();
    }

    @Override
    public void onDisable() {
        reset();
        reportedIdle = null;
    }

    private int getPriority() {
        return Baritone.getPriority() + 100;
    }

    private int effectiveCooldownSeconds(Trade trade) {
        var g = groupOf(trade);
        int secs = (g != null) ? g.cycleCooldownSeconds : trade.cycleCooldownSeconds;
        return MathHelper.clamp(secs, 0, 1200);
    }

    private long effectiveCooldownTicks(Trade trade) {
        return effectiveCooldownSeconds(trade) * 20L;
    }

    private static boolean isEarner(Trade trade) {
        return trade.getOutputItem() == ItemRegistry.EMERALD;
    }

    private static @Nullable TradeGroup groupOf(Trade trade) {
        if (trade.group == null || trade.group.isEmpty()) return null;
        var g = CONFIG.client.extra.villagerTrader.groups.get(trade.group);
        return (g != null && g.enabled) ? g : null;
    }

    static boolean groupActive(Trade t) {
        if (t.group == null || t.group.isEmpty()) return true;
        var g = CONFIG.client.extra.villagerTrader.groups.get(t.group);
        return g == null || g.enabled;
    }

    private static boolean isUnset(BlockPos p) { return p == null || (p.x() == 0 && p.y() == 0 && p.z() == 0); }

    private void reportIdle() {
        String reason = idleReason();
        if (reason == null || reason.equals(reportedIdle)) return;
        reportedIdle = reason;
        warn("Nothing to do: {}", reason);
        Jobs.waiting(this, "nothing to do: " + reason);
        if (CONFIG.client.extra.villagerTrader.logTradeStatusToDiscord) {
            discordNotification(Embed.builder()
                .title("Villager Trader Has Nothing To Do")
                .description(reason)
                .errorColor());
        }
    }

    public static @Nullable String idleReason() {
        var trades = CONFIG.client.extra.villagerTrader.trades;
        if (trades.isEmpty()) return "no trades are set up";
        List<String> off = new ArrayList<>(), offInActiveGroup = new ArrayList<>(), noChest = new ArrayList<>();
        Set<String> groupsOff = new TreeSet<>();
        for (var e : trades.entrySet()) {
            var t = e.getValue();
            boolean grouped = t.group != null && !t.group.isEmpty();
            if (!t.enabled) {
                off.add(e.getKey());
                if (grouped && groupActive(t)) offInActiveGroup.add(e.getKey());
            } else if (!groupActive(t)) {
                groupsOff.add(t.group);
            } else if (chestsSet(t)) {
                return null;
            } else {
                noChest.add(e.getKey());
            }
        }
        List<String> parts = new ArrayList<>();
        if (!noChest.isEmpty()) parts.add("no supply or output chest set for " + names(noChest));
        if (!offInActiveGroup.isEmpty()) parts.add("switched off although the group is on: " + names(offInActiveGroup));
        else if (!off.isEmpty()) parts.add("switched off: " + names(off));
        if (!groupsOff.isEmpty()) parts.add("groups switched off: " + names(groupsOff));
        String fix = !offInActiveGroup.isEmpty() ? offInActiveGroup.getFirst() : !off.isEmpty() ? off.getFirst() : null;
        return String.join("; ", parts) + (fix != null ? ". Turn a trade on with `trader set " + fix + " on`" : "");
    }

    private static String names(Collection<String> names) {
        String list = names.stream().limit(5).collect(java.util.stream.Collectors.joining(", "));
        return names.size() > 5 ? list + " and " + (names.size() - 5) + " more" : list;
    }

    private static boolean chestsSet(Trade t) {
        if (isUnset(give1Chest(t))) return false;
        if (t.has2InputTrade() && isUnset(give2Chest(t))) return false;
        return isEarner(t) || !isUnset(t.outputChest);
    }

    private boolean skipTradesWithoutChests() {
        for (int i = 0; i < tradeIterator.backingArray.length; i++) {
            var trade = tradeIterator.current();
            if (chestsSet(trade)) return true;
            var id = Objects.requireNonNullElse(getTradeId(trade), "?");
            if (warnedUnset.add(id)) warn("Skipping trade '{}': its supply or output chest is not set", id);
            tradeIterator.next();
        }
        return false;
    }

    private static @Nullable TradeGroup supplyGroup(Trade trade) {
        if (isEarner(trade)) return null;
        var g = groupOf(trade);
        if (g == null || isUnset(g.inputItem1Chest)) return null;
        return g;
    }

    private static BlockPos give1Chest(Trade t)        { var g = supplyGroup(t); return g != null ? g.inputItem1Chest : t.inputItem1Chest; }
    private static BlockPos give2Chest(Trade t)        { var g = supplyGroup(t); return g != null ? g.inputItem2Chest : t.inputItem2Chest; }
    private int give1RestockStacks(Trade t)     { var g = supplyGroup(t); return g != null ? g.inputItem1RestockStacks : t.inputItem1RestockStacks; }
    private int give1RestockThreshold(Trade t)  { var g = supplyGroup(t); return g != null ? g.inputItem1RestockCountThreshold : t.inputItem1RestockCountThreshold; }
    private int give2RestockStacks(Trade t)     { var g = supplyGroup(t); return g != null ? g.inputItem2RestockStacks : t.inputItem2RestockStacks; }
    private int give2RestockThreshold(Trade t)  { var g = supplyGroup(t); return g != null ? g.inputItem2RestockCountThreshold : t.inputItem2RestockCountThreshold; }
    private int give1MaxCarry(Trade t)          { var g = supplyGroup(t); return g != null ? g.inputItem1MaxCarryStacks : t.inputItem1MaxCarryStacks; }
    private int give2MaxCarry(Trade t)          { var g = supplyGroup(t); return g != null ? g.inputItem2MaxCarryStacks : t.inputItem2MaxCarryStacks; }
    private PostTradeStoreMode postTradeMode(Trade t) { var g = supplyGroup(t); return g != null ? g.postTradeStoreMode : t.postTradeStoreMode; }
    private BlockPos overflowChest(Trade t)     { var g = supplyGroup(t); return g != null ? g.overflowChestPos : t.overflowChestPos; }

    private static final int RESERVED_SLOTS = 3;

    private static java.util.function.Predicate<ItemStack> supplyFilter(com.aquarius.mc.item.ItemData input, int stacks) {
        if (input != ItemRegistry.EMERALD) return i -> i.getId() == input.id();
        int[] worth = {0};
        return i -> {
            boolean block = i.getId() == ItemRegistry.EMERALD_BLOCK.id();
            if (!block && i.getId() != input.id() || worth[0] >= stacks * 64) return false;
            worth[0] += i.getAmount() * (block ? 9 : 1);
            return true;
        };
    }

    private int carriedEmeralds() {
        return countItem(ItemRegistry.EMERALD.id()) + 9 * countItem(ItemRegistry.EMERALD_BLOCK.id());
    }

    private int heldInputCount(com.aquarius.mc.item.ItemData item) {
        return item == ItemRegistry.EMERALD ? carriedEmeralds() : countItem(item.id());
    }

    private boolean tradeInputsAvailable(Trade trade) {
        if (heldInputCount(trade.getInputItem1()) <= 0) return false;
        if (trade.has2InputTrade() && heldInputCount(trade.getInputItem2()) <= 0) return false;
        return true;
    }

    private boolean needsEmeraldRefill(Trade trade) {
        if (isEarner(trade) || !trade.hasEmeraldInputs()) return false;
        var g = supplyGroup(trade);
        if (g == null) return false;
        int floor = Math.max(g.minEmeralds, 0);
        return carriedEmeralds() <= floor;
    }

    private @Nullable Trade pickGroupEarner(Trade spender) {
        if (spender.group == null || spender.group.isEmpty()) return null;
        for (var e : CONFIG.client.extra.villagerTrader.trades.entrySet()) {
            var t = e.getValue();
            if (!t.enabled || !isEarner(t)) continue;
            if (!spender.group.equals(t.group)) continue;
            if (exhaustedTrades.contains(e.getKey()) || !chestsSet(t)) continue;
            return t;
        }
        return null;
    }

    private boolean allEnabledTradesExhausted() {
        boolean any = false;
        for (var e : CONFIG.client.extra.villagerTrader.trades.entrySet()) {
            if (!e.getValue().enabled || !groupActive(e.getValue()) || !chestsSet(e.getValue())) continue;
            any = true;
            if (!exhaustedTrades.contains(e.getKey())) return false;
        }
        return any;
    }

    private void onTradeOutOfSupply(Trade trade) {
        var id = getTradeId(trade);
        if (id != null) exhaustedTrades.add(id);
        if (needsEmeraldRefill(trade)) {
            var earner = pickGroupEarner(trade);
            if (earner != null && earner != trade) {
                info("Group '{}' out of emeralds — running earner '{}' to refill", trade.group, getTradeId(earner));
                tradeIterator.pointAt(earner);
                setState(State.ENTRYPOINT);
                return;
            }
        }
        if (allEnabledTradesExhausted()) {
            warn("All trades out of supply — parking until the supply chests are refilled");
            BARITONE.stop();
            idleRecheckTimer.reset();
            setState(State.IDLE_PARKED);
            return;
        }
        setState(State.READY_NEXT_TRADE);
    }

    private void reset() {
        state = State.ENTRYPOINT;
        interactedVillagersCache.invalidateAll();
        offersPacket = null;
        currentVillagerUuid = null;
        cooldownTrade = null;
        clearVillagerCache();
        waitForInteractTimer.reset();
        waitForRestockTimer.reset();
        idleRecheckTimer.reset();
        exhaustedTrades.clear();
        outputChestFull = false;
        warnedUnset.clear();
        tradeIterator.reset();
        resetTradeCounter();
    }

    public void clearVillagerCache() {
        villagerTradeCapabilities.clear();
        uselessVillagers.clear();
        nothingToBuyUntil.clear();
        unreachableVillagers.invalidateAll();
    }

    public String villagerCacheSummary() {
        return "known villagers: " + villagerTradeCapabilities.size()
            + ", skipped (offer nothing wanted): " + uselessVillagers.size()
            + ", unreachable: " + unreachableVillagers.asMap().size();
    }

    private void resetTradeCounter() {
        preTradeOutputCount = 0;
        preTradeInput1Count = 0;
        preTradeInput2Count = 0;;
        outputBuyCount = 0;
        input1SellCount = 0;
        input2SellCount = 0;
        tradeStartTime = System.nanoTime();
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("villager-trader")
            .state(ProtocolState.GAME, PacketHandlerStateCodec.clientBuilder()
                .inbound(ClientboundMerchantOffersPacket.class, this::onMerchantOffers)
                .build())
            .build();
    }

    private ClientboundMerchantOffersPacket onMerchantOffers(ClientboundMerchantOffersPacket packet, ClientSession session) {
        this.offersPacket = packet;
        debug("Offers: {}", packet);
        return packet;
    }

    private void markUnreachable() {
        unreachableVillagers.put(currentVillagerUuid, true);
        warn("Can't get to a villager, skipping it for 10 minutes ({} skipped now, `trader rescan` tries them again)", unreachableVillagers.asMap().size());
    }

    private boolean walkIsStuck() {
        if (!BARITONE.isActive()) {
            ticksAtAnchor = 0;
            walkTicks = 0;
            return false;
        }
        var pc = CACHE.getPlayerCache();
        walkTicks++;
        if (MathHelper.distance3d(pc.getX(), pc.getY(), pc.getZ(), walkAnchorX, walkAnchorY, walkAnchorZ) > 2) {
            walkAnchorX = pc.getX();
            walkAnchorY = pc.getY();
            walkAnchorZ = pc.getZ();
            ticksAtAnchor = 0;
        } else {
            ticksAtAnchor++;
        }
        if (ticksAtAnchor < STUCK_TICKS && walkTicks < WALK_MAX_TICKS) return false;
        ticksAtAnchor = 0;
        walkTicks = 0;
        return true;
    }

    private void onTick(ClientBotTick event) {
        if (Proxy.getInstance().isInQueue() || !CACHE.getPlayerCache().getThePlayer().isAlive()) {
            state = State.ENTRYPOINT;
            return;
        }
        if (walkIsStuck()) {
            BARITONE.stop();
            if (state == State.TRADING_AWAIT_INTERACT_WITH_VILLAGER && currentVillagerUuid != null) {
                markUnreachable();
                setState(State.TRADING_INTERACT_WITH_VILLAGER);
                return;
            }
            warn("Stuck on the way ({}), trying again", state);
        }
        switch (state) {
            case ENTRYPOINT -> {
                if (!tradeIterator.hasNext() || !skipTradesWithoutChests()) {
                    reportIdle();
                    return;
                }
                if (reportedIdle != null) Jobs.started(this);
                reportedIdle = null;
                outputChestFull = false;
                resetTradeCounter();
                interactedVillagersCache.invalidateAll();
                setState(State.EVAL_RESTOCK);
            }
            case EVAL_RESTOCK -> {
                var trade = tradeIterator.current();
                if (needsEmeraldRefill(trade)) {
                    var earner = pickGroupEarner(trade);
                    if (earner != null && earner != trade) {
                        debug("Group '{}' below emerald floor — running earner '{}' first", trade.group, getTradeId(earner));
                        tradeIterator.pointAt(earner);
                        setState(State.ENTRYPOINT);
                        return;
                    }
                }
                if (overCarryCap(trade.getInputItem2(), give2MaxCarry(trade))) {
                    setState(State.DEPOSIT_EXCESS_INPUT_2_GO_TO_CHEST);
                    return;
                }
                if (overCarryCap(trade.getInputItem1(), give1MaxCarry(trade))) {
                    setState(State.DEPOSIT_EXCESS_INPUT_1_GO_TO_CHEST);
                    return;
                }
                var input1 = ItemRegistry.REGISTRY.get(trade.inputItem1);
                int input1Count = heldInputCount(input1);
                if (give1RestockThreshold(trade) > input1Count) {
                    setState(State.RESTOCK_INPUT_1_GO_TO_CHEST);
                    return;
                }
                if (trade.has2InputTrade()) {
                    var input2 = ItemRegistry.REGISTRY.get(trade.inputItem2);
                    int input2Count = heldInputCount(input2);
                    if (give2RestockThreshold(trade) > input2Count) {
                        setState(State.RESTOCK_INPUT_2_GO_TO_CHEST);
                        return;
                    }
                }
                if (!isEarner(trade) && !outputChestFull && countInvEmptySlots() <= RESERVED_SLOTS && countOutput(trade) > 0) {
                    setState(State.STORE_GO_TO_CHEST);
                    return;
                }
                if (!isEarner(trade)) {
                    if (!outputChestFull && countOutput(trade) > trade.outputItemStoreCountThreshold) {
                        setState(State.STORE_GO_TO_CHEST);
                        return;
                    }
                }
                setState(State.CRAFT_EMERALD_BLOCKS);
            }
            case RESTOCK_INPUT_1_GO_TO_CHEST -> {
                var trade = tradeIterator.current();
                var chest = give1Chest(trade);
                restockPathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                restockPathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.RESTOCK_INPUT_1_WITHDRAW);
            }
            case RESTOCK_INPUT_1_WITHDRAW -> {
                if (restockPathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var input1 = ItemRegistry.REGISTRY.get(trade.inputItem1);
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() != 0) {
                        var actions = Lists.newArrayList(
                            InventoryActionMacros.withdraw(
                                openContainer.getContainerId(),
                                supplyFilter(input1, give1RestockStacks(trade)),
                                give1RestockStacks(trade)));
                        actions.add(new CloseContainer(openContainer.getContainerId()));
                        var request = InventoryActionRequest.builder()
                            .owner(this)
                            .actions(actions)
                            .priority(getPriority())
                            .build();
                        restockWithdrawFuture = INVENTORY.submit(request);
                        setState(State.RESTOCK_INPUT_1_AWAIT_WITHDRAW);
                    } else {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            error("Timed out waiting for input 1 container to open");
                            setState(State.RESTOCK_INPUT_1_AWAIT_WITHDRAW);
                        }
                    }
                }
            }
            case RESTOCK_INPUT_1_AWAIT_WITHDRAW -> {
                if (restockWithdrawFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var input1 = ItemRegistry.REGISTRY.get(trade.inputItem1);
                    int input1Count = heldInputCount(input1);
                    if (give1RestockThreshold(trade) > input1Count) {
                        error("Failed restocking sufficient {} for trade: {}", input1.name(), trade.outputItem);
                    }
                    if (trade.has2InputTrade()) {
                        setState(State.RESTOCK_INPUT_2_GO_TO_CHEST);
                    } else {
                        setState(State.CRAFT_EMERALD_BLOCKS);
                    }
                }
            }
            case RESTOCK_INPUT_2_GO_TO_CHEST -> {
                var trade = tradeIterator.current();
                var chest = give2Chest(trade);
                restockPathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                restockPathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.RESTOCK_INPUT_2_WITHDRAW);
            }
            case RESTOCK_INPUT_2_WITHDRAW -> {
                if (restockPathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var input2 = ItemRegistry.REGISTRY.get(trade.inputItem2);
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() != 0) {
                        var actions = Lists.newArrayList(
                            InventoryActionMacros.withdraw(
                                openContainer.getContainerId(),
                                supplyFilter(input2, give2RestockStacks(trade)),
                                give2RestockStacks(trade)));
                        actions.add(new CloseContainer(openContainer.getContainerId()));
                        var request = InventoryActionRequest.builder()
                            .owner(this)
                            .actions(actions)
                            .priority(getPriority())
                            .build();
                        restockWithdrawFuture = INVENTORY.submit(request);
                        setState(State.RESTOCK_INPUT_2_AWAIT_WITHDRAW);
                    } else {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            error("Timed out waiting for input 2 container to open");
                            setState(State.RESTOCK_INPUT_2_AWAIT_WITHDRAW);
                        }
                    }
                }
            }
            case RESTOCK_INPUT_2_AWAIT_WITHDRAW -> {
                if (restockWithdrawFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var input2 = ItemRegistry.REGISTRY.get(trade.inputItem2);
                    int input2Count = heldInputCount(input2);
                    if (give2RestockThreshold(trade) > input2Count) {
                        error("Failed restocking sufficient {} for trade: {}", input2.name(), trade.outputItem);
                    }
                    setState(State.CRAFT_EMERALD_BLOCKS);
                }
            }
            case DEPOSIT_EXCESS_INPUT_1_GO_TO_CHEST -> {
                var trade = tradeIterator.current();
                var chest = give1Chest(trade);
                storePathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                storePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.DEPOSIT_EXCESS_INPUT_1_DEPOSIT);
            }
            case DEPOSIT_EXCESS_INPUT_1_DEPOSIT -> {
                if (storePathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() == 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.DEPOSIT_EXCESS_INPUT_1_GO_TO_CHEST);
                        }
                        return;
                    }
                    var input1 = trade.getInputItem1();
                    int slotsToDeposit = Math.max(0, countSlotUsages(input1.id()) - give1MaxCarry(trade));
                    var actions = Lists.newArrayList(
                        InventoryActionMacros.deposit(
                            openContainer.getContainerId(),
                            i -> input1.id() == i.getId(),
                            slotsToDeposit));
                    actions.add(new CloseContainer(openContainer.getContainerId()));
                    storeDepositFuture = INVENTORY.submit(InventoryActionRequest.builder()
                        .owner(this)
                        .priority(getPriority())
                        .actions(actions)
                        .build());
                    setState(State.DEPOSIT_EXCESS_INPUT_1_AWAIT_DEPOSIT);
                }
            }
            case DEPOSIT_EXCESS_INPUT_1_AWAIT_DEPOSIT -> {
                if (storeDepositFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    info("Deposited excess {} back to chest (cap {} stacks)", trade.inputItem1, give1MaxCarry(trade));
                    setState(State.EVAL_RESTOCK);
                }
            }
            case DEPOSIT_EXCESS_INPUT_2_GO_TO_CHEST -> {
                var trade = tradeIterator.current();
                var chest = give2Chest(trade);
                storePathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                storePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.DEPOSIT_EXCESS_INPUT_2_DEPOSIT);
            }
            case DEPOSIT_EXCESS_INPUT_2_DEPOSIT -> {
                if (storePathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() == 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.DEPOSIT_EXCESS_INPUT_2_GO_TO_CHEST);
                        }
                        return;
                    }
                    var input2 = trade.getInputItem2();
                    int slotsToDeposit = Math.max(0, countSlotUsages(input2.id()) - give2MaxCarry(trade));
                    var actions = Lists.newArrayList(
                        InventoryActionMacros.deposit(
                            openContainer.getContainerId(),
                            i -> input2.id() == i.getId(),
                            slotsToDeposit));
                    actions.add(new CloseContainer(openContainer.getContainerId()));
                    storeDepositFuture = INVENTORY.submit(InventoryActionRequest.builder()
                        .owner(this)
                        .priority(getPriority())
                        .actions(actions)
                        .build());
                    setState(State.DEPOSIT_EXCESS_INPUT_2_AWAIT_DEPOSIT);
                }
            }
            case DEPOSIT_EXCESS_INPUT_2_AWAIT_DEPOSIT -> {
                if (storeDepositFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    info("Deposited excess {} back to chest (cap {} stacks)", trade.inputItem2, give2MaxCarry(trade));
                    setState(State.EVAL_RESTOCK);
                }
            }
            case CRAFT_EMERALD_BLOCKS -> {
                int emeraldBlockCount = countItem(ItemRegistry.EMERALD_BLOCK.id());
                if (emeraldBlockCount == 0) {
                    setState(State.TRADING_INTERACT_WITH_VILLAGER);
                    return;
                }
                boolean roomForStack = countInvEmptySlots() >= 9 + RESERVED_SLOTS;
                int loose = countItem(ItemRegistry.EMERALD.id());
                if (loose >= (roomForStack ? 256 : 64) || countInvEmptySlots() <= RESERVED_SLOTS) {
                    setState(State.TRADING_INTERACT_WITH_VILLAGER);
                    return;
                }
                int emeraldBlockSlot = InventoryUtil.searchPlayerInventory(i -> i.getId() == ItemRegistry.EMERALD_BLOCK.id());
                if (emeraldBlockSlot == -1) {
                    setState(State.TRADING_INTERACT_WITH_VILLAGER);
                    return;
                }
                List<InventoryAction> actions = Lists.newArrayList();
                actions.add(new PlaceRecipe(0, "minecraft:emerald", roomForStack));
                actions.add(new ShiftClick(0, ShiftClickItemAction.LEFT_CLICK));
                actions.add(new CloseContainer(0));
                emeraldBlockCraftFuture = INVENTORY.submit(InventoryActionRequest.builder()
                    .owner(this)
                    .actions(actions)
                    .priority(getPriority())
                    .build());
                setState(State.AWAIT_CRAFT_EMERALD_BLOCKS);
            }
            case AWAIT_CRAFT_EMERALD_BLOCKS -> {
                if (emeraldBlockCraftFuture.isCompleted()) {
                    int emeraldBlockCount = countItem(ItemRegistry.EMERALD_BLOCK.id());
                    if (emeraldBlockCount > 0) {
                        setState(State.CRAFT_EMERALD_BLOCKS);
                    } else {
                        setState(State.TRADING_INTERACT_WITH_VILLAGER);
                    }
                }
            }
            case TRADING_INTERACT_WITH_VILLAGER -> {
                var trade = tradeIterator.current();
                if (!tradeInputsAvailable(trade)) {
                    onTradeOutOfSupply(trade);
                    return;
                }
                var id = getTradeId(trade);
                if (id != null) exhaustedTrades.remove(id);
                var nextVillagerOptional = nextVillager(trade);
                if (nextVillagerOptional.isEmpty()) {
                    if (!interactedVillagersCache.asMap().isEmpty()) {
                        if (!outputChestFull && !isEarner(trade) && countOutput(trade) > 0) {
                            setState(State.STORE_GO_TO_CHEST);
                        } else {
                            setState(State.READY_NEXT_TRADE);
                        }
                    } else if (CONFIG.client.extra.villagerTrader.targetKnownVillagers && anyMatchingProfessionVillager(trade)) {
                        debug("No villager offers trade {}; advancing", getTradeId(trade));
                        setState(State.READY_NEXT_TRADE);
                    } else {
                        warn("No villagers found to trade with, going back to restock chest");
                        setState(State.EVAL_RESTOCK);
                    }
                    return;
                }
                var nextVillager = nextVillagerOptional.get();
                currentVillagerUuid = nextVillager.getUuid();
                offersPacket = null;
                ticksAtAnchor = 0;
                walkTicks = 0;
                interactWithVillagerFuture = BARITONE.rightClickEntity(nextVillager);
                interactWithVillagerFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                interactedVillagersCache.put(nextVillager.getUuid(), true);
                setState(State.TRADING_AWAIT_INTERACT_WITH_VILLAGER);
            }
            case TRADING_AWAIT_INTERACT_WITH_VILLAGER -> {
                if (interactWithVillagerFuture.isCompleted()) {
                    if (offersPacket == null && !interactWithVillagerFuture.getNow() && currentVillagerUuid != null) {
                        markUnreachable();
                        setState(State.TRADING_INTERACT_WITH_VILLAGER);
                        return;
                    }
                    if (offersPacket == null) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.TRADING_INTERACT_WITH_VILLAGER);
                        }
                        return;
                    }
                    if (offersPacket.getContainerId() != CACHE.getPlayerCache().getInventoryCache().getOpenContainerId()) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.TRADING_INTERACT_WITH_VILLAGER);
                        }
                        return;
                    }
                    setState(State.TRADING_TRY_START_PURCHASE);
                }
            }
            case TRADING_TRY_START_PURCHASE -> {
                var trade = tradeIterator.current();
                recordVillagerCapabilities(currentVillagerUuid, offersPacket);
                var trades = offersPacket.getTrades();
                List<InventoryAction> actions = Lists.newArrayList();
                boolean boughtAllAtNormalPrice = trade.priceControlEnabled;
                var slots = tradeWindowPlayerSlots();
                for (int i = 0; i < trades.length; i++) {
                    var villagerTrade = trades[i];
                    if (villagerTrade.isTradeDisabled()) continue;
                    if (!villagerOfferMatchesTrade(villagerTrade, trade)) continue;

                    int availableTradeCount = villagerTrade.getMaxUses() - villagerTrade.getNumUses();

                    int input1StackSize = ItemRegistry.REGISTRY.get(trade.inputItem1).stackSize();

                    int baseCostInput1 = villagerTrade.getFirstInput().getAmount();
                    int input1DemandCost = VillagerPricing.surcharge(baseCostInput1, villagerTrade.getDemand(), villagerTrade.getPriceMultiplier());
                    int input1Cost = MathHelper.clamp(baseCostInput1 + input1DemandCost + villagerTrade.getSpecialPrice(), 1, input1StackSize);
                    if (input1Cost > trade.maxInput1PerTrade) continue;
                    int maxTradesPerInputStack = input1StackSize / input1Cost;
                    int input1Count = countItem(trade.getInputItem1().id());
                    int maxTradesForInput1 = input1Count / input1Cost;
                    int maxTradeCount = Math.min(availableTradeCount, maxTradesForInput1);

                    if (maxTradeCount == 0) {
                        info("Can't trade because not enough {} (have {}, need at least {})", ItemRegistry.REGISTRY.get(trade.inputItem1).name(), input1Count, input1Cost);
                    }

                    if (trade.has2InputTrade()) {
                        int input2Cost = villagerTrade.getSecondInput().getAmount();
                        if (input2Cost > trade.maxInput2PerTrade) continue;
                        int tradersPerInput2Stack = villagerTrade.getSecondInput().getAmount() / input2Cost;
                        maxTradesPerInputStack = Math.min(maxTradesPerInputStack, tradersPerInput2Stack);
                        int input2Count = countItem(trade.getInputItem2().id());
                        int maxTradesForInput2 = input2Count / input2Cost;
                        boolean hadEnoughInput1ToTrade = maxTradeCount > 0;
                        maxTradeCount = Math.min(maxTradeCount, maxTradesForInput2);
                        if (maxTradeCount == 0 && hadEnoughInput1ToTrade) {
                            info("Can't trade because not enough {} (have {}, need {})", ItemRegistry.REGISTRY.get(trade.inputItem2).name(), input2Count, input2Cost);
                        }
                    }

                    if (maxTradeCount > 0 && countEmpty(slots) <= RESERVED_SLOTS) {
                        warn("Not buying: the inventory is almost full, unspent items would be dropped");
                        maxTradeCount = 0;
                    }

                    boolean limited = false;
                    if (trade.priceControlEnabled) {
                        int allowed = VillagerPricing.tradesAtNormalPrice(baseCostInput1, villagerTrade.getDemand(),
                            villagerTrade.getPriceMultiplier(), villagerTrade.getMaxUses(), villagerTrade.getNumUses());
                        if (input1DemandCost > 0) debug("Not buying at {} emeralds, {} is the normal price", input1Cost, input1Cost - input1DemandCost);
                        limited = allowed < availableTradeCount;
                        if (maxTradeCount < allowed) boughtAllAtNormalPrice = false;
                        maxTradeCount = Math.min(maxTradeCount, allowed);
                    }

                    if (!limited && canShiftClickPurchase(villagerTrade)) {
                        int outputsStackSize = ItemRegistry.REGISTRY.get(villagerTrade.getOutput().getId()).stackSize();
                        int maxTradesPerOutputStack = outputsStackSize / villagerTrade.getOutput().getAmount();
                        int maxTradesPerShiftClick = Math.min(maxTradesPerInputStack, maxTradesPerOutputStack);
                        int tradeCount = 0;
                        for (int j = 0; j < maxTradeCount; j+= maxTradesPerShiftClick) {
                            tradeCount++;
                            actions.add(new SelectTrade(offersPacket.getContainerId(), i));
                            actions.add(new ShiftClick(offersPacket.getContainerId(), 2, ShiftClickItemAction.LEFT_CLICK));
                        }
                        debug("shift clicking {} times, trade count: {} trades per shift click: {}", tradeCount, maxTradeCount, maxTradesPerShiftClick);
                    } else {
                        var output = villagerTrade.getOutput();
                        int bought = 0;
                        for (; bought < maxTradeCount; bought++) {
                            int outputSlot = outputSlotFor(output, slots);
                            if (outputSlot == -1) break;
                            var held = slots.get(outputSlot);
                            int amount = held == Container.EMPTY_STACK ? 0 : held.getAmount();
                            slots.put(outputSlot, new ItemStack(output.getId(), amount + output.getAmount(), output.getDataComponents()));
                            actions.add(new SelectTrade(offersPacket.getContainerId(), i));
                            actions.add(new ClickItem(offersPacket.getContainerId(), 2, ClickItemAction.LEFT_CLICK));
                            actions.add(new ClickItem(offersPacket.getContainerId(), outputSlot, ClickItemAction.LEFT_CLICK));
                        }
                        if (bought < maxTradeCount) boughtAllAtNormalPrice = false;
                        maxTradeCount = bought;
                        debug("click trading {} times", maxTradeCount);
                    }
                }
                var boughtTradeId = getTradeId(trade);
                if (boughtAllAtNormalPrice && currentVillagerUuid != null && boughtTradeId != null) {
                    nothingToBuyUntil.computeIfAbsent(currentVillagerUuid, k -> new HashMap<>())
                        .put(boughtTradeId, System.currentTimeMillis() + REVISIT_MILLIS);
                }
                purchaseHadClicks = !actions.isEmpty();
                purchaseSettleTicks = 0;
                actions.add(new CloseContainer(offersPacket.getContainerId()));
                purchaseFuture = INVENTORY.submit(InventoryActionRequest.builder()
                    .owner(this)
                    .priority(getPriority())
                    .actions(actions)
                    .build());
                preTradeInput1Count = countItem(trade.getInputItem1().id());
                preTradeInput2Count = trade.has2InputTrade() ? countItem(trade.getInputItem2().id()) : 0;
                preTradeOutputCount = countOutput(trade);
                setState(State.TRADING_AWAIT_PURCHASE);
            }
            case TRADING_AWAIT_PURCHASE -> {
                if (purchaseFuture.isCompleted()) {
                    if (purchaseHadClicks && ++purchaseSettleTicks < 8) return;
                    var trade = tradeIterator.current();
                    var input1Sold = preTradeInput1Count - countItem(trade.getInputItem1().id());
                    info("Sold {} {}", input1Sold, trade.inputItem1);
                    input1SellCount += input1Sold;
                    if (trade.has2InputTrade()) {
                        var input2Sold = preTradeInput2Count - countItem(trade.getInputItem2().id());;
                        info("Sold {} {}", input2Sold, trade.inputItem2);
                        input2SellCount += input2Sold;
                    }
                    var outputBought = countOutput(trade) - preTradeOutputCount;
                    info("Bought {} {}", outputBought, trade.outputItem);
                    outputBuyCount += outputBought;
                    if (!isEarner(trade) && !outputChestFull && countOutput(trade) > trade.outputItemStoreCountThreshold) {
                        setState(State.STORE_GO_TO_CHEST);
                    } else {
                        setState(State.EVAL_RESTOCK);
                    }
                }
            }
            case STORE_GO_TO_CHEST -> {
                var trade = tradeIterator.current();
                var storeChest = trade.outputChest;
                storePathingFuture = BARITONE.rightClickBlock(storeChest.x(), storeChest.y(), storeChest.z());
                storePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.STORE_DEPOSIT);
            }
            case STORE_DEPOSIT -> {
                if (storePathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() == 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.STORE_GO_TO_CHEST);
                        }
                        return;
                    }
                    var actions = Lists.newArrayList(
                        InventoryActionMacros.deposit(
                            openContainer.getContainerId(),
                            i -> isOutput(trade, i)
                        ));
                    actions.add(new CloseContainer(openContainer.getContainerId()));
                    storeDepositFuture = INVENTORY.submit(InventoryActionRequest.builder()
                        .owner(this)
                        .priority(getPriority())
                        .actions(actions)
                        .build());
                    storePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                    setState(State.STORE_AWAIT_DEPOSIT);
                }
            }
            case STORE_AWAIT_DEPOSIT -> {
                if (storeDepositFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    int buyItemCount = countOutput(trade);
                    if (buyItemCount > 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            warn("Output chest of trade '{}' is full ({} left over), going on to the next trade", getTradeId(trade), buyItemCount);
                            outputChestFull = true;
                            setState(State.READY_NEXT_TRADE);
                        }
                        return;
                    }
                    setState(State.EVAL_RESTOCK);
                }
            }
            case READY_NEXT_TRADE -> {
                var trade = tradeIterator.current();
                switch (postTradeMode(trade)) {
                    case NONE -> {
                        setState(State.NEXT_TRADE);
                    }
                    case TO_RESTOCK -> {
                        setState(State.POST_TRADE_INPUT_1_GO_TO);
                    }
                    case TO_OVERFLOW -> {
                        setState(State.POST_TRADE_OVERFLOW_GO_TO);
                    }
                }
            }
            case POST_TRADE_INPUT_1_GO_TO -> {
                var trade = tradeIterator.current();
                var chest = give1Chest(trade);
                postTradePathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                postTradePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.POST_TRADE_INPUT_1_DEPOSIT);
            }
            case POST_TRADE_INPUT_1_DEPOSIT -> {
                if (postTradePathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var inputItem1 = trade.getInputItem1();
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() == 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.POST_TRADE_INPUT_1_GO_TO);
                        }
                        return;
                    }
                    var actions = Lists.newArrayList(
                        InventoryActionMacros.deposit(
                            openContainer.getContainerId(),
                            i -> inputItem1.id() == i.getId()
                        ));
                    actions.add(new CloseContainer(openContainer.getContainerId()));
                    var request = InventoryActionRequest.builder()
                        .owner(this)
                        .priority(getPriority())
                        .actions(actions)
                        .build();
                    postTradeDepositFuture = INVENTORY.submit(request);
                    postTradePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                    setState(State.POST_TRADE_INPUT_1_AWAIT_DEPOSIT);
                }
            }
            case POST_TRADE_INPUT_1_AWAIT_DEPOSIT -> {
                if (postTradeDepositFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var inputItem1 = trade.getInputItem1();
                    if (countItem(inputItem1.id()) > 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            warn("Unable to fully deposit post trade input item 1, trying to continue anyway");
                        } else {
                            return;
                        }
                    }
                    if (trade.has2InputTrade()) {
                        setState(State.POST_TRADE_INPUT_2_GO_TO);
                    } else {
                        setState(State.NEXT_TRADE);
                    }
                }
            }
            case POST_TRADE_INPUT_2_GO_TO -> {
                var trade = tradeIterator.current();
                var chest = give2Chest(trade);
                postTradePathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                postTradePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.POST_TRADE_INPUT_2_DEPOSIT);
            }
            case POST_TRADE_INPUT_2_DEPOSIT -> {
                if (postTradePathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var inputItem2 = trade.getInputItem2();
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() == 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.POST_TRADE_INPUT_2_GO_TO);
                        }
                        return;
                    }
                    var actions = Lists.newArrayList(
                        InventoryActionMacros.deposit(
                            openContainer.getContainerId(),
                            i -> inputItem2.id() == i.getId()
                        ));
                    actions.add(new CloseContainer(openContainer.getContainerId()));
                    var request = InventoryActionRequest.builder()
                        .owner(this)
                        .priority(getPriority())
                        .actions(actions)
                        .build();
                    postTradeDepositFuture = INVENTORY.submit(request);
                    postTradePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                    setState(State.POST_TRADE_INPUT_2_AWAIT_DEPOSIT);
                }
            }
            case POST_TRADE_INPUT_2_AWAIT_DEPOSIT -> {
                if (postTradeDepositFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var inputItem2 = trade.getInputItem2();
                    if (countItem(inputItem2.id()) > 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            warn("Unable to fully deposit post trade input item 2, trying to continue anyway");
                        } else {
                            return;
                        }
                    }
                    setState(State.NEXT_TRADE);
                }
            }
            case POST_TRADE_OVERFLOW_GO_TO -> {
                var trade = tradeIterator.current();
                var chest = overflowChest(trade);
                postTradePathingFuture = BARITONE.rightClickBlock(chest.x(), chest.y(), chest.z());
                postTradePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                setState(State.POST_TRADE_OVERFLOW_DEPOSIT);
            }
            case POST_TRADE_OVERFLOW_DEPOSIT -> {
                if (postTradePathingFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
                    if (openContainer.getContainerId() == 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            setState(State.POST_TRADE_OVERFLOW_GO_TO);
                        }
                        return;
                    }
                    var inputItem1 = trade.getInputItem1();
                    var actions = Lists.newArrayList(
                        InventoryActionMacros.deposit(
                            openContainer.getContainerId(),
                            i -> inputItem1.id() == i.getId()
                        ));
                    if (trade.has2InputTrade()) {
                        var inputItem2 = trade.getInputItem2();
                        actions.addAll(
                            InventoryActionMacros.deposit(
                                openContainer.getContainerId(),
                                i -> inputItem2.id() == i.getId()
                            ));
                    }
                    actions.add(new CloseContainer(openContainer.getContainerId()));
                    var request = InventoryActionRequest.builder()
                        .owner(this)
                        .priority(getPriority())
                        .actions(actions)
                        .build();
                    postTradeDepositFuture = INVENTORY.submit(request);
                    postTradePathingFuture.addExecutedListener(f -> waitForInteractTimer.reset());
                    setState(State.POST_TRADE_OVERFLOW_AWAIT_DEPOSIT);
                }
            }
            case POST_TRADE_OVERFLOW_AWAIT_DEPOSIT -> {
                if (postTradeDepositFuture.isCompleted()) {
                    var trade = tradeIterator.current();
                    var inputItem1 = trade.getInputItem2();
                    if (countItem(inputItem1.id()) > 0) {
                        if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                            warn("Unable to fully deposit post trade input item 1, trying to continue anyway");
                        } else {
                            return;
                        }
                    }
                    if (trade.has2InputTrade()) {
                        var inputItem2 = trade.getInputItem2();
                        if (countItem(inputItem2.id()) > 0) {
                            if (waitForInteractTimer.tick(CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks)) {
                                warn("Unable to fully deposit post trade input item 2, trying to continue anyway");
                            } else {
                                return;
                            }
                        }
                    }
                    setState(State.NEXT_TRADE);
                }
            }
            case NEXT_TRADE -> {
                var trade = tradeIterator.current();
                var nextTrade = tradeIterator.next();
                var tradeDuration = Duration.ofNanos(System.nanoTime() - tradeStartTime);
                var tradeResult = Embed.builder()
                    .title("Trade Completed")
                    .addField("Trade ID", Objects.requireNonNullElse(getTradeId(trade), "?"))
                    .addField("Duration", MathHelper.formatDuration(tradeDuration))
                    .addField("Input 1", trade.inputItem1)
                    .addField("Input 1 Sell Count", input1SellCount);
                if (trade.has2InputTrade()) {
                    tradeResult
                        .addField("Input 2", trade.inputItem2)
                        .addField("Input 2 Sell Count", input2SellCount);
                }
                tradeResult
                    .addField("Output", trade.outputItem)
                    .addField("Output Buy Count", outputBuyCount)
                    .addField("Next Trade", Objects.requireNonNullElse(getTradeId(nextTrade), "?"));
                if (CONFIG.client.extra.villagerTrader.logTradeStatusToDiscord) {
                    discordNotification(tradeResult);
                } else {
                    info(EmbedSerializer.serialize(tradeResult));
                }
                boolean boundary = trade.group == null || trade.group.isEmpty()
                                || !trade.group.equals(nextTrade.group)
                                || tradeIterator.lastNextWrapped();
                int cooldownSecs = effectiveCooldownSeconds(trade);
                if (boundary && cooldownSecs > 0) {
                    info("Trade segment '{}' complete — cooling down {}s before the next sweep",
                        Objects.requireNonNullElse(getTradeId(trade), "?"), cooldownSecs);
                    cooldownTrade = trade;
                    BARITONE.stop();
                    waitForRestockTimer.reset();
                    setState(State.AWAIT_RESTOCK);
                } else {
                    setState(State.ENTRYPOINT);
                }
            }
            case AWAIT_RESTOCK -> {
                long ticks = cooldownTrade != null ? effectiveCooldownTicks(cooldownTrade) : 0L;
                if (waitForRestockTimer.tick(ticks)) {
                    debug("Cycle cooldown elapsed — starting next trade sweep");
                    setState(State.ENTRYPOINT);
                }
            }
            case IDLE_PARKED -> {
                if (idleRecheckTimer.tick(CONFIG.client.extra.villagerTrader.idleRecheckTicks)) {
                    debug("Re-probing supply chests after park");
                    exhaustedTrades.clear();
                    setState(State.EVAL_RESTOCK);
                }
            }
        }
    }

    private boolean enchantmentFilter(Trade trade, @NonNull ItemStack output) {
        var dataComponents = output.getDataComponents();
        if (dataComponents == null)
            return false;
        var storedEnchantments = dataComponents.get(DataComponentTypes.STORED_ENCHANTMENTS);
        var enchantments = dataComponents.get(DataComponentTypes.ENCHANTMENTS);
        if (storedEnchantments == null && enchantments == null)
            return false;
        var itemEnchants = (storedEnchantments != null ? storedEnchantments : enchantments).getEnchantments();

        for (var bookEnchantEntry : trade.outputItemEnchantments.object2IntEntrySet()) {
            String desiredEnchantKey = bookEnchantEntry.getKey();
            var desiredEnchant = EnchantmentRegistry.REGISTRY.get(desiredEnchantKey);
            if (desiredEnchant == null) {
                error("Enchanted book enchantment id: {} not found in registry", desiredEnchantKey);
                continue;
            }
            var enchantId = desiredEnchant.id();
            int desiredLevel = bookEnchantEntry.getIntValue();
            if (!itemEnchants.containsKey(enchantId))
                continue;
            int actualLevel = itemEnchants.get(enchantId);
            if (actualLevel >= desiredLevel) {
                return true;
            }
        }
        return false;
    }

    private void stop() {
        CONFIG.client.extra.villagerTrader.enabled = false;
        syncEnabledFromConfig();
        saveConfigAsync();
    }

    private void setState(State newState) {
        debug("State change: {} -> {}", state, newState);
        this.state = newState;
    }

    private Optional<EntityLiving> nextVillager(final Trade trade) {
        var tradeId = getTradeId(trade);
        boolean targeting = CONFIG.client.extra.villagerTrader.targetKnownVillagers && tradeId != null;
        return CACHE.getEntityCache().getEntities().values().stream()
            .filter(e -> e.getEntityType() == EntityType.VILLAGER)
            .filter(e -> !interactedVillagersCache.asMap().containsKey(e.getUuid()))
            .filter(e -> unreachableVillagers.getIfPresent(e.getUuid()) == null)
            .map(e -> (EntityLiving) e)
            .filter(e -> trade.villagerProfession == getVillagerProfession(e))
            .filter(e -> !targeting || villagerIsCandidate(e.getUuid(), tradeId))
            .min(Comparator.comparingDouble(e -> e.distanceSqTo(CACHE.getPlayerCache().getThePlayer())));
    }

    private boolean villagerIsCandidate(UUID uuid, String tradeId) {
        if (uselessVillagers.contains(uuid)) return false;
        Long until = nothingToBuyUntil.getOrDefault(uuid, Map.of()).get(tradeId);
        if (until != null && System.currentTimeMillis() < until) return false;
        var caps = villagerTradeCapabilities.get(uuid);
        if (caps == null) return true;
        return caps.contains(tradeId);
    }

    private boolean anyMatchingProfessionVillager(final Trade trade) {
        return CACHE.getEntityCache().getEntities().values().stream()
            .filter(e -> e.getEntityType() == EntityType.VILLAGER)
            .map(e -> (EntityLiving) e)
            .anyMatch(e -> trade.villagerProfession == getVillagerProfession(e));
    }

    private void recordVillagerCapabilities(UUID villagerUuid, ClientboundMerchantOffersPacket offers) {
        if (villagerUuid == null || offers == null) return;
        Set<String> caps = new HashSet<>();
        var trades = offers.getTrades();
        for (var entry : CONFIG.client.extra.villagerTrader.trades.entrySet()) {
            var t = entry.getValue();
            if (!t.enabled) continue;
            for (int i = 0; i < trades.length; i++) {
                if (villagerOfferMatchesTrade(trades[i], t)) {
                    caps.add(entry.getKey());
                    offersSeen.computeIfAbsent(villagerUuid, k -> new HashMap<>()).put(i, new OfferSeen(entry.getKey(), trades[i], System.currentTimeMillis()));
                }
            }
        }
        if (caps.isEmpty()) {
            uselessVillagers.add(villagerUuid);
            villagerTradeCapabilities.remove(villagerUuid);
        } else {
            uselessVillagers.remove(villagerUuid);
            villagerTradeCapabilities.put(villagerUuid, caps);
        }
    }

    private record OfferSeen(String tradeId, VillagerTrade offer, long atMillis) {}

    public record PriceStatusEntry(UUID villagerUuid, String tradeId, int normalPrice, int price, int uses, int maxUses,
                                   int canBuy, long secondsAgo) {}

    public List<PriceStatusEntry> snapshotPriceStatus(@Nullable String tradeIdFilter) {
        List<PriceStatusEntry> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (var villager : offersSeen.entrySet()) {
            for (var seen : villager.getValue().values()) {
                if (tradeIdFilter != null && !tradeIdFilter.equals(seen.tradeId)) continue;
                var o = seen.offer;
                int base = o.getFirstInput().getAmount();
                int normal = MathHelper.clamp(base + o.getSpecialPrice(), 1, 64);
                int price = MathHelper.clamp(base + o.getSpecialPrice() + VillagerPricing.surcharge(base, o.getDemand(), o.getPriceMultiplier()), 1, 64);
                out.add(new PriceStatusEntry(villager.getKey(), seen.tradeId, normal, price, o.getNumUses(), o.getMaxUses(),
                    VillagerPricing.tradesAtNormalPrice(base, o.getDemand(), o.getPriceMultiplier(), o.getMaxUses(), o.getNumUses()),
                    (now - seen.atMillis) / 1000));
            }
        }
        out.sort(Comparator.comparing(PriceStatusEntry::tradeId).thenComparingInt(PriceStatusEntry::price));
        return out;
    }

    private boolean villagerOfferMatchesTrade(VillagerTrade villagerTrade, Trade trade) {
        if (villagerTrade.getOutput() == null) return false;
        if (villagerTrade.getOutput().getId() != ItemRegistry.REGISTRY.get(trade.outputItem).id()) return false;
        if (villagerTrade.getFirstInput().getId() != ItemRegistry.REGISTRY.get(trade.inputItem1).id()) return false;
        if (trade.has2InputTrade()) {
            if (villagerTrade.getSecondInput() == null) return false;
            if (villagerTrade.getSecondInput().getId() != ItemRegistry.REGISTRY.get(trade.inputItem2).id()) return false;
        } else {
            if (villagerTrade.getSecondInput() != null) return false;
        }
        if (!trade.outputItemEnchantments.isEmpty()) {
            return enchantmentFilter(trade, villagerTrade.getOutput());
        }
        return true;
    }

    private boolean overCarryCap(com.aquarius.mc.item.ItemData item, int maxStacks) {
        if (maxStacks <= 0) return false;
        return countItem(item.id()) > maxStacks * item.stackSize();
    }

    private VillagerProfession getVillagerProfession(EntityLiving villager) {
        var data = villager.getMetadataValue(18, MetadataTypes.VILLAGER_DATA, VillagerData.class);
        if (data == null) {
            return VillagerProfession.NONE;
        }
        return VillagerProfession.from(data.getProfession());
    }

    private int countItem(int id) {
        int count = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            var item = inv.get(i);
            if (item == Container.EMPTY_STACK) continue;
            if (item.getId() == id) {
                count += item.getAmount();
            }
        }
        return count;
    }

    private boolean isOutput(Trade trade, ItemStack item) {
        return item.getId() == trade.getOutputItem().id()
            && (trade.outputItemEnchantments.isEmpty() || enchantmentFilter(trade, item));
    }

    private int countOutput(Trade trade) {
        int count = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            var item = inv.get(i);
            if (item == Container.EMPTY_STACK || !isOutput(trade, item)) continue;
            count += item.getAmount();
        }
        return count;
    }

    private int countInvEmptySlots() {
        int count = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            if (inv.get(i) == Container.EMPTY_STACK) {
                count++;
            }
        }
        return count;
    }

    private int countSlotUsages(int id) {
        int count = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            var item = inv.get(i);
            if (item == Container.EMPTY_STACK) continue;
            if (item.getId() == id) {
                count++;
            }
        }
        return count;
    }

    private boolean canShiftClickPurchase(VillagerTrade villagerTrade) {
        int count = 0;
        for (var offer : offersPacket.getTrades()) {
            if (villagerTrade.getOutput().getId() != offer.getOutput().getId()) continue;
            if (villagerTrade.getFirstInput().getId() != offer.getFirstInput().getId()) continue;
            boolean offerHasInput2 = offer.getSecondInput() != Container.EMPTY_STACK;
            boolean villagerTradeHasInput2 = villagerTrade.getSecondInput() != Container.EMPTY_STACK;
            if (offerHasInput2 && villagerTradeHasInput2) {
                if (villagerTrade.getSecondInput().getId() == offer.getSecondInput().getId()) {
                    count++;
                }
            } else if (!offerHasInput2 && !villagerTradeHasInput2) {
                count++;
            }

        }
        if (count > 1) return false;
        return true;
    }

    private Map<Integer, ItemStack> tradeWindowPlayerSlots() {
        var openContainer = CACHE.getPlayerCache().getInventoryCache().getOpenContainer();
        Map<Integer, ItemStack> slots = new LinkedHashMap<>();
        if (openContainer.getType() != ContainerType.MERCHANT) return slots;
        var containerInfo = ContainerTypeInfoRegistry.REGISTRY.get(openContainer.getType());
        for (int i = containerInfo.topSlots(); i < containerInfo.totalSlots(); i++) {
            slots.put(i, openContainer.getItemStack(i));
        }
        return slots;
    }

    private static int countEmpty(Map<Integer, ItemStack> slots) {
        int count = 0;
        for (var stack : slots.values()) if (stack == Container.EMPTY_STACK) count++;
        return count;
    }

    static int outputSlotFor(ItemStack output, Map<Integer, ItemStack> slots) {
        int stackSize = ItemRegistry.REGISTRY.get(output.getId()).stackSize();
        int empty = -1;
        for (var entry : slots.entrySet()) {
            var stack = entry.getValue();
            if (stack == Container.EMPTY_STACK) {
                if (empty == -1) empty = entry.getKey();
            } else if (stack.getId() == output.getId()
                && stack.getAmount() + output.getAmount() <= stackSize
                && Objects.equals(stack.getDataComponents(), output.getDataComponents())) {
                return entry.getKey();
            }
        }
        return countEmpty(slots) > RESERVED_SLOTS ? empty : -1;
    }

    public void onTradeListChange() {
        reset();
    }

    public static final String SIGN_GROUP = "books";

    public record SignResult(BookSigns.Label label, @Nullable String tradeId, boolean created) {}

    public List<SignResult> applyBookSigns(BookSigns.Row row) {
        var cfg = CONFIG.client.extra.villagerTrader;
        List<SignResult> out = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (var label : row.labels()) {
            var m = label.match();
            String ench = m.enchantment().name();
            String id = findBookTrade(ench, m.level(), m.levelWritten());
            boolean create = id == null;
            if (create) id = "book_" + ench + (m.isMaxLevel() ? "" : "_" + m.level());
            if (!used.add(id)) {
                out.add(new SignResult(label, null, false));
                continue;
            }
            if (create) {
                var t = new Trade();
                t.villagerProfession = VillagerProfession.LIBRARIAN;
                t.inputItem1 = ItemRegistry.EMERALD.name();
                t.inputItem2 = ItemRegistry.BOOK.name();
                t.outputItem = ItemRegistry.ENCHANTED_BOOK.name();
                t.outputItemEnchantments.put(ench, m.level());
                t.outputItemStoreCountThreshold = 8;
                t.group = SIGN_GROUP;
                if (!cfg.groups.containsKey(SIGN_GROUP)) {
                    var g = new TradeGroup();
                    g.inputItem1RestockStacks = 18;
                    g.inputItem2RestockStacks = 1;
                    g.inputItem2RestockCountThreshold = 8;
                    cfg.groups.put(SIGN_GROUP, g);
                }
                cfg.trades.put(id, t);
            }
            cfg.trades.get(id).outputChest = label.container();
            out.add(new SignResult(label, id, create));
        }
        reset();
        return out;
    }

    private static @Nullable String findBookTrade(String enchantment, int level, boolean levelWritten) {
        String best = null;
        int bestLevel = -1;
        for (var e : CONFIG.client.extra.villagerTrader.trades.entrySet()) {
            var t = e.getValue();
            if (!ItemRegistry.ENCHANTED_BOOK.name().equals(t.outputItem)) continue;
            if (t.outputItemEnchantments.size() != 1 || !t.outputItemEnchantments.containsKey(enchantment)) continue;
            int l = t.outputItemEnchantments.getInt(enchantment);
            if (levelWritten ? l == level : l > bestLevel) {
                best = e.getKey();
                bestLevel = l;
                if (levelWritten) break;
            }
        }
        return best;
    }

    public static boolean signGroupNeedsSupply() {
        var g = CONFIG.client.extra.villagerTrader.groups.get(SIGN_GROUP);
        return g != null && (isUnset(g.inputItem1Chest) || isUnset(g.inputItem2Chest));
    }

    @Nullable String getTradeId(Trade trade) {
        for (var entry : CONFIG.client.extra.villagerTrader.trades.entrySet()) {
            if (entry.getValue() == trade) {
                return entry.getKey();
            }
        }
        return null;
    }

    public enum State {
        ENTRYPOINT,
        EVAL_RESTOCK,
        RESTOCK_INPUT_1_GO_TO_CHEST,
        RESTOCK_INPUT_1_WITHDRAW,
        RESTOCK_INPUT_1_AWAIT_WITHDRAW,
        RESTOCK_INPUT_2_GO_TO_CHEST,
        RESTOCK_INPUT_2_WITHDRAW,
        RESTOCK_INPUT_2_AWAIT_WITHDRAW,
        DEPOSIT_EXCESS_INPUT_1_GO_TO_CHEST,
        DEPOSIT_EXCESS_INPUT_1_DEPOSIT,
        DEPOSIT_EXCESS_INPUT_1_AWAIT_DEPOSIT,
        DEPOSIT_EXCESS_INPUT_2_GO_TO_CHEST,
        DEPOSIT_EXCESS_INPUT_2_DEPOSIT,
        DEPOSIT_EXCESS_INPUT_2_AWAIT_DEPOSIT,
        CRAFT_EMERALD_BLOCKS,
        AWAIT_CRAFT_EMERALD_BLOCKS,
        TRADING_INTERACT_WITH_VILLAGER,
        TRADING_AWAIT_INTERACT_WITH_VILLAGER,
        TRADING_TRY_START_PURCHASE,
        TRADING_AWAIT_PURCHASE,
        STORE_GO_TO_CHEST,
        STORE_DEPOSIT,
        STORE_AWAIT_DEPOSIT,
        READY_NEXT_TRADE,
        POST_TRADE,
        POST_TRADE_INPUT_1_GO_TO,
        POST_TRADE_INPUT_1_DEPOSIT,
        POST_TRADE_INPUT_1_AWAIT_DEPOSIT,
        POST_TRADE_INPUT_2_GO_TO,
        POST_TRADE_INPUT_2_DEPOSIT,
        POST_TRADE_INPUT_2_AWAIT_DEPOSIT,
        POST_TRADE_OVERFLOW_GO_TO,
        POST_TRADE_OVERFLOW_DEPOSIT,
        POST_TRADE_OVERFLOW_AWAIT_DEPOSIT,
        NEXT_TRADE,
        AWAIT_RESTOCK,
        IDLE_PARKED
    }

    public enum VillagerProfession {
        NONE,
        ARMORER,
        BUTCHER,
        CARTOGRAPHER,
        CLERIC,
        FARMER,
        FISHERMAN,
        FLETCHER,
        LEATHERWORKER,
        LIBRARIAN,
        MASON,
        NITWIT,
        SHEPHERD,
        TOOLSMITH,
        WEAPONSMITH;

        private static final VillagerProfession[] VALUES = values();

        public static VillagerProfession from(int id) {
            return VALUES[id];
        }
    }

    public static class TradeIterator implements Iterator<Trade> {
        int index = 0;
        boolean lastNextWrapped = false;
        Trade[] backingArray = CONFIG.client.extra.villagerTrader.trades.values()
            .stream()
            .filter(trade -> trade.enabled && groupActive(trade))
            .toArray(Trade[]::new);

        @Override
        public boolean hasNext() {
            return backingArray.length > 0;
        }

        public Trade current() {
            return backingArray[index];
        }

        public boolean lastNextWrapped() {
            return lastNextWrapped;
        }

        public boolean pointAt(Trade t) {
            for (int i = 0; i < backingArray.length; i++) {
                if (backingArray[i] == t) {
                    index = i;
                    lastNextWrapped = false;
                    return true;
                }
            }
            return false;
        }

        @Override
        public Trade next() {
            if (++index >= backingArray.length) {
                index = 0;
                lastNextWrapped = true;
            } else {
                lastNextWrapped = false;
            }
            return backingArray[index];
        }

        public void refresh() {
            backingArray = CONFIG.client.extra.villagerTrader.trades.values()
                .stream()
                .filter(trade -> trade.enabled && groupActive(trade))
                .toArray(Trade[]::new);
            if (index >= backingArray.length) {
                index = 0;
            }
        }

        public void reset() {
            index = 0;
            lastNextWrapped = false;
            refresh();
        }
    }
}
