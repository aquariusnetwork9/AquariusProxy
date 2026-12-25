package com.aquarius.module.impl;

import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.discord.Embed;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.inventory.actions.CloseContainer;
import com.aquarius.feature.inventory.actions.SelectTrade;
import com.aquarius.feature.pathfinder.PathingRequestFuture;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.RotationHelper;
import com.aquarius.feature.player.World;
import com.aquarius.feature.trader.RollerCatalog;
import com.aquarius.feature.trader.VillagerPricing;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.impl.VillagerTrader.VillagerProfession;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.PacketHandlerCodec;
import com.aquarius.network.codec.PacketHandlerStateCodec;
import com.aquarius.util.config.Config.Client.Extra.VillagerRoller.Found;
import com.aquarius.util.config.Config.Client.Extra.VillagerRoller.Want;
import com.aquarius.util.math.MathHelper;
import com.github.rfresh2.EventConsumer;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.VillagerData;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.VillagerTrade;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundMerchantOffersPacket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;
import static com.aquarius.Globals.saveConfigAsync;
import static com.github.rfresh2.EventConsumer.of;

/**
 * Rolls villager trades: breaks a first-level villager's workstation, puts it back and reads the new offers, until one
 * is on the wanted list. A villager that has traded, or that already sells something wanted, is never touched.
 *
 * <p>2b2t now and then doesn't answer the click that opens a villager. The click is repeated every
 * {@code retryTicks}, and after {@code maxRetries} the villager is rolled again instead of waiting forever.
 */
public class VillagerRoller extends AbstractFieldModule {
    /** How far a villager may be from its workstation. */
    private static final double PAIR_RANGE = 4.5;
    /** Around a workstation, other villagers this close may be the ones that really use it. */
    private static final double NEIGHBOUR_RANGE = 10;
    private static final int RECENT = 14;
    /** Above the pathfinder and AntiAFK. */
    private static final int STEP_PRIORITY = 6000;
    private static final String KEPT = "kept, it sells ";

    public enum State { SCAN, NEXT, OPEN, BREAK, WAIT_CLEAR, PLACE, WAIT_JOB, LOCK, DONE }

    private static final class Station {
        final BlockPos pos;
        final boolean byHand;
        @Nullable UUID villager;
        String status = "waiting", note = "";
        int rolls = 0, jobFails = 0, silent = 0;
        /** The villager's offers from before the first break were read, so there is nothing left to protect. */
        boolean looked = false;
        /** Found in an earlier run but not bought: only opened to buy it. */
        boolean recheck = false;

        Station(BlockPos pos, boolean byHand) { this.pos = pos; this.byHand = byHand; }
    }

    private record Roll(String text, String verdict, long time) {}

    private volatile @Nullable ClientboundMerchantOffersPacket offers = null;
    private State state = State.SCAN;
    private List<Station> stations = new ArrayList<>();
    private int index = -1;
    /** Ticks in the current state (paused ticks don't count) and until the next action. */
    private int ticks = 0, wait = 0;
    /** The villager this run was in the middle of rolling: after a reconnect it goes on without protecting its offers. */
    private @Nullable BlockPos resume = null;
    /** Where the bot stood when it broke the workstation: it goes back there after fetching a dropped one. */
    private @Nullable BlockPos stand = null;
    /** The workstation block this run looks for. */
    private String rollingWith = "";
    private int scanTries = 0, openTries = 0, sinceClick = 0, placeFails = 0;
    /** How long it has been looking for a dropped workstation. */
    private int fetchTicks = 0, outTicks = 0;
    private boolean swept = false;
    /** Just joined, the area may still be loading. */
    private boolean joined = false;
    private int settled = 0;
    private String lastLook = "";
    private PathingRequestFuture action = PathingRequestFuture.rejected;
    private Map<UUID, VillagerProfession> jobsBefore = new HashMap<>();
    /** Set when a workstation is only put back, not rolled on: why the villager is left alone. */
    private @Nullable String giveUpAfterPlace = null;
    private @Nullable Found lockFound = null;
    private int lockCountBefore = 0;

    private String pauseReason = "", doneReason = "";
    private int rolls = 0, retries = 0, unanswered = 0, foundThisRun = 0;
    private long activeTicks = 0;
    private final Deque<Roll> recent = new ArrayDeque<>();
    /** Villagers to roll although they sell a good book, by workstation (until the bot restarts). */
    private final Set<BlockPos> forced = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @Override
    public boolean enabledSetting() { return CONFIG.client.extra.villagerRoller.enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, e -> onTick()),
            of(ClientBotTick.Starting.class, e -> { restart(); joined = true; settled = 0; lastLook = ""; }),
            of(ClientBotTick.Stopped.class, e -> restart())
        );
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("villager-roller")
            .state(ProtocolState.GAME, PacketHandlerStateCodec.clientBuilder()
                .inbound(ClientboundMerchantOffersPacket.class, (ClientboundMerchantOffersPacket p, ClientSession s) -> { offers = p; return p; })
                .build())
            .build();
    }

    @Override
    public void onEnable() {
        rolls = retries = unanswered = foundThisRun = 0;
        activeTicks = 0;
        recent.clear();
        doneReason = "";
        resume = null;
        restart();
    }

    @Override
    public void onDisable() {
        if (state != State.DONE) {
            if (BARITONE.isActive()) BARITONE.stop();
            if (merchantOpen()) closeContainer();
        }
        restoreBreaking();
        restorePlacing();
        pauseReason = "";
    }

    /** Look for villagers again from scratch (settings changed, or the bot reconnected). Counters stay. */
    public void restart() {
        stations = new ArrayList<>();
        index = -1;
        scanTries = 0;
        giveUpAfterPlace = null;
        lockFound = null;
        offers = null;
        pauseReason = "";
        setState(State.SCAN);
    }

    /** Roll the villager at this workstation even if it sells a good book. */
    public void force(BlockPos pos) {
        forced.add(pos);
        for (Station s : stations) if (s.pos.equals(pos) && s.status.equals("skipped")) mark(s, "waiting", "");
    }

    private void setState(State s) {
        state = s;
        ticks = 0;
        wait = 0;
        action = PathingRequestFuture.rejected;
        fetchTicks = 0;
        swept = false;
    }

    // ---------------------------------------------------------------- tick

    private void onTick() {
        if (state == State.DONE || Proxy.getInstance().isInQueue() || notReady()) return;
        // digging or bridging its way to a villager would take the hall apart; the roller's own clicks don't need these
        setBreakingAllowed(false);
        setPlacingAllowed(false);
        String pause = pauseWanted();
        if (pause != null) {
            if (!pause.equals(pauseReason)) {
                info("Paused: {}", pause);
                if (BARITONE.isActive()) BARITONE.stop();
                if (merchantOpen()) closeContainer();
            }
            pauseReason = pause;
            action = PathingRequestFuture.rejected;
            return;
        }
        if (!pauseReason.isEmpty() && state != State.PLACE) pauseReason = "";
        if (state != State.SCAN && state != State.LOCK && !rollingWith.equals(CONFIG.client.extra.villagerRoller.workstation)) {
            restart();      // another workstation was picked
            return;
        }
        activeTicks++;
        ticks++;
        if (wait > 0) { wait--; return; }
        if (state != State.OPEN && state != State.LOCK && merchantOpen()) {   // also a late answer to a repeated click
            closeContainer();
            wait = 2;
            return;
        }
        switch (state) {
            case SCAN -> scan();
            case NEXT -> next();
            case OPEN -> open();
            case BREAK -> breakIt();
            case WAIT_CLEAR -> waitClear();
            case PLACE -> placeIt();
            case WAIT_JOB -> waitJob();
            case LOCK -> lock();
            case DONE -> { }
        }
    }

    private @Nullable String pauseWanted() {
        var cfg = CONFIG.client.extra.villagerRoller;
        if (state == State.LOCK) return null;
        if (CONFIG.client.extra.villagerTrader.enabled) return "the Villager Trader is on, switch it off to roll";
        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) return "a player is nearby";
        return null;
    }

    private void scan() {
        var cfg = CONFIG.client.extra.villagerRoller;
        if (RollerCatalog.job(cfg.workstation) == null) { finish("unknown workstation: " + cfg.workstation); return; }
        if (activeWants().isEmpty()) {
            finish(cfg.wants.isEmpty() ? "nothing on the wanted list" : "everything on the wanted list is found");
            return;
        }
        rollingWith = cfg.workstation;
        List<Station> found = findStations();
        for (Station s : found) if (s.pos.equals(resume)) s.looked = true;
        if (joined) {       // chunks and villagers come in bit by bit after joining: wait until nothing new shows up for 3 s
            String now = found.stream().map(s -> s.pos + "=" + s.villager).sorted().toList().toString();
            settled = now.equals(lastLook) ? settled + 1 : 0;
            lastLook = now;
            if (settled < 3) { wait = 20; return; }
            joined = false;
        }
        if (found.stream().noneMatch(s -> s.villager != null)) {     // entities arrive a moment after joining
            if (++scanTries < 8) { wait = 20; return; }
            finish(found.isEmpty()
                ? "no " + pretty(cfg.workstation) + " within " + cfg.scanRadius + " blocks"
                : "no villager next to a " + pretty(cfg.workstation));
            return;
        }
        stations = found;
        index = -1;
        info("Rolling {} villager(s)", stations.stream().filter(s -> s.villager != null).count());
        setState(State.NEXT);
    }

    /** Workstations with the villager standing closest to each. Every villager belongs to one of them. */
    private List<Station> findStations() {
        var cfg = CONFIG.client.extra.villagerRoller;
        List<Station> out = new ArrayList<>();
        if (!cfg.stations.isEmpty()) {
            for (BlockPos p : new ArrayList<>(cfg.stations)) if (World.isChunkLoadedBlockPos(p.x(), p.z())) out.add(new Station(p, true));
        } else if (!cfg.workstation.equals("barrel")) {     // a barrel is far more often storage: those only by hand
            int y = playerFeet().y();
            for (BlockPos p : findBlocks(Math.clamp(cfg.scanRadius, 1, 32), y - 3, y + 3, cfg.workstation::equals)) out.add(new Station(p, false));
            BlockPos c = cfg.current;       // broken when the bot stopped
            if (!isZero(c) && isAir(c) && distToBot(c) <= cfg.scanRadius + 1) {
                var s = new Station(c, false);
                s.looked = true;
                out.add(s);
            }
        }
        out.sort(Comparator.comparingDouble(s -> distToBot(s.pos)));

        record Pair(Station station, EntityLiving villager, double distance) {}
        List<Pair> pairs = new ArrayList<>();
        for (EntityLiving v : villagers()) {
            var prof = profession(v);
            if (prof != VillagerProfession.NONE && prof != wantedProfession()) continue;
            for (Station s : out) {
                double d = distance(v, s.pos);
                if (d <= PAIR_RANGE) pairs.add(new Pair(s, v, d));
            }
        }
        pairs.sort(Comparator.comparingDouble(Pair::distance));
        Set<UUID> taken = new HashSet<>();
        for (Pair p : pairs) {
            if (p.station.villager != null || !taken.add(p.villager.getUuid())) continue;
            p.station.villager = p.villager.getUuid();
        }
        for (Station s : out) if (s.villager == null) mark(s, "skipped", "no villager next to it");
        return out;
    }

    private void next() {
        if (sweep()) return;
        if (activeWants().isEmpty()) { finish("everything on the wanted list is found"); return; }
        index = -1;
        for (int i = 0; i < stations.size(); i++) {
            Station c = stations.get(i);
            if (c.status.equals("waiting") && (index < 0 || c.silent < stations.get(index).silent)) index = i;
        }
        if (index < 0) {
            finish("no more villagers to roll, still wanted: " + String.join(", ", activeWants().keySet().stream().map(VillagerRoller::pretty).toList()));
            return;
        }
        Station s = stations.get(index);
        Found earlier = CONFIG.client.extra.villagerRoller.found.get(String.valueOf(s.villager));
        EntityLiving v = villager(s);
        if (earlier != null) {
            // not bought then (no emeralds, or the connection dropped while buying): look again, never roll
            if (earlier.locked || !CONFIG.client.extra.villagerRoller.lockTrade || v == null) { mark(s, "found", "found earlier"); return; }
            s.status = "found";
            s.recheck = true;
            startOpen();
            return;
        }
        if (v == null) { mark(s, "skipped", "the villager is gone"); return; }
        if (level(v) > 1) { mark(s, "skipped", "has traded already, its offers are fixed"); return; }
        s.status = "rolling";
        if (!s.pos.equals(CONFIG.client.extra.villagerRoller.current)) {
            CONFIG.client.extra.villagerRoller.current = s.pos;
            saveConfigAsync();
        }
        if (!isWorkstation(s.pos)) {
            if (profession(v) != VillagerProfession.NONE) { mark(s, "skipped", "works at another " + pretty(CONFIG.client.extra.villagerRoller.workstation)); return; }
            snapshotJobs(s);
            stand = playerFeet();
            placeFails = 0;
            setState(State.PLACE);
        } else if (profession(v) == VillagerProfession.NONE) {
            snapshotJobs(s);
            setState(State.WAIT_JOB);
        } else {
            startOpen();
        }
    }

    // ---------------------------------------------------------------- reading the offers

    private void startOpen() {
        setState(State.OPEN);
        openTries = 0;
        sinceClick = 0;
    }

    private void open() {
        var cfg = CONFIG.client.extra.villagerRoller;
        Station s = stations.get(index);
        var o = offers;
        if (openTries > 0 && o != null && merchantOpen() && o.getContainerId() == openContainerId()) {
            offers = null;
            evaluate(s, o);
            return;
        }
        EntityLiving v = villager(s);
        if (v == null) { giveUp(s, "the villager is gone"); return; }
        if (openTries > 0) {
            // the walk there is not part of the wait for an answer
            if (!action.isCompleted() && ++sinceClick < 300) return;
            if (action.isCompleted() && ++sinceClick < Math.max(5, cfg.retryTicks)) return;
            if (openTries > Math.max(0, cfg.maxRetries)) {
                unanswered++;
                if (s.recheck) { mark(s, "found", "found earlier"); setState(State.NEXT); return; }
                if (!s.looked && !s.byHand && !forced.contains(s.pos) && cfg.keepGoodBooks) {
                    // its offers from before the first roll are unknown and may be good ones: try again after the others
                    if (++s.silent < 3) {
                        info("The villager at {} {} {} doesn't answer, coming back to it later", s.pos.x(), s.pos.y(), s.pos.z());
                        mark(s, "waiting", "didn't answer yet");
                        setState(State.NEXT);
                    } else {
                        giveUp(s, "never answered, so its offers are unknown (out of reach, or someone is trading with it?)");
                    }
                    return;
                }
                s.looked = true;
                warn("No answer from the villager after {} tries, rolling again", openTries);
                startBreak(s);
                return;
            }
            retries++;
            debug("No answer from the villager, clicking again ({}/{})", openTries, cfg.maxRetries);
        }
        openTries++;
        sinceClick = 0;
        offers = null;
        action = BARITONE.rightClickEntity(v);
        action.addExecutedListener(f -> sinceClick = 0);
    }

    private record Hit(String key, Want want, int offer, int level, int price) {}

    private void evaluate(Station s, ClientboundMerchantOffersPacket o) {
        var cfg = CONFIG.client.extra.villagerRoller;
        if (s.recheck) { lockEarlier(s, o); return; }
        boolean first = !s.looked;
        s.looked = true;
        VillagerTrade[] trades = o.getTrades();
        if (!first) { rolls++; s.rolls++; }

        Hit hit = null;
        String near = null;
        // before anything is broken every listed trade counts, even one that is switched off or found often enough
        for (var w : (first ? new LinkedHashMap<>(cfg.wants) : activeWants()).entrySet()) {
            for (int i = 0; i < trades.length && hit == null; i++) {
                int price = trades[i].getFirstInput().getAmount();
                int level = offeredLevel(trades[i], w.getKey());
                if (level < 0) continue;
                int need = neededLevel(w.getKey(), w.getValue());
                if (level < need) near = "level too low";
                else if (price > w.getValue().maxPrice) near = "too expensive";
                else hit = new Hit(w.getKey(), w.getValue(), i, level, price);
            }
        }
        String text = describe(trades);
        if (hit != null) {
            log(text, "found");
            onFound(s, o, hit);
            return;
        }
        if (o.getVillagerLevel() > 1 || o.getExperience() > 0) {
            log(text, "locked");
            giveUp(s, "has traded already, its offers are fixed");
            return;
        }
        if (first && !s.byHand && !forced.contains(s.pos) && cfg.keepGoodBooks) {
            String good = goodBook(trades);
            if (good != null) {
                log(text, "kept");
                giveUp(s, KEPT + good);
                return;
            }
        }
        log(text, near != null ? near : first ? "start" : "no");
        if (cfg.maxRolls > 0 && s.rolls >= cfg.maxRolls) { giveUp(s, "nothing wanted in " + s.rolls + " rolls"); return; }
        startBreak(s);
    }

    private void onFound(Station s, ClientboundMerchantOffersPacket o, Hit h) {
        var cfg = CONFIG.client.extra.villagerRoller;
        var f = new Found();
        f.want = h.key;
        f.level = h.level;
        f.price = h.price;
        f.x = s.pos.x(); f.y = s.pos.y(); f.z = s.pos.z();
        f.time = System.currentTimeMillis();
        f.locked = o.getVillagerLevel() > 1 || o.getExperience() > 0;
        cfg.found.put(String.valueOf(s.villager), f);
        foundThisRun++;
        saveConfigAsync();
        String what = name(h.key, h.level) + " for " + h.price;
        info("Found {} after {} roll(s)", what, s.rolls);
        if (cfg.notifyDiscord) {
            discordNotification(Embed.builder().title("Found " + name(h.key, h.level)).successColor()
                .addField("Price", h.price + "")
                .addField("Rolls", s.rolls + "")
                .addField("Still wanted", activeWants().size() + ""));
        }
        mark(s, "found", what);
        if (!f.locked && cfg.lockTrade && buyOnce(o, h)) {
            lockFound = f;
            setState(State.LOCK);
            wait = 12;       // the closed window hands the change back a moment later
            return;
        }
        if (!f.locked && cfg.lockTrade) s.note += ", not bought (needs the price in the inventory)";
        closeContainer();
        setState(State.NEXT);
        wait = 5;
    }

    /** A find from an earlier run that wasn't bought back then. */
    private void lockEarlier(Station s, ClientboundMerchantOffersPacket o) {
        Found f = CONFIG.client.extra.villagerRoller.found.get(String.valueOf(s.villager));
        mark(s, "found", "found earlier");
        if (f != null) {
            if (o.getVillagerLevel() > 1 || o.getExperience() > 0) {
                f.locked = true;
                saveConfigAsync();
            } else {
                for (int i = 0; i < o.getTrades().length; i++) {
                    if (offeredLevel(o.getTrades()[i], f.want) != f.level) continue;
                    if (buyOnce(o, new Hit(f.want, new Want(), i, f.level, o.getTrades()[i].getFirstInput().getAmount()))) {
                        lockFound = f;
                        setState(State.LOCK);
                        wait = 12;
                        return;
                    }
                    s.note += ", not bought (needs the price in the inventory)";
                    break;
                }
            }
        }
        closeContainer();
        setState(State.NEXT);
        wait = 5;
    }

    /** Buys the found offer exactly once. False if the bot can't pay or has no room. */
    private boolean buyOnce(ClientboundMerchantOffersPacket o, Hit h) {
        Container c = openContainer();
        VillagerTrade t = o.getTrades()[h.offer];
        if (c == null || t.isTradeDisabled()) return false;
        int price = MathHelper.clamp(h.price + VillagerPricing.surcharge(h.price, t.getDemand(), t.getPriceMultiplier()) + t.getSpecialPrice(), 1, 64);
        if (count(t.getFirstInput().getId()) < price) return false;
        if (realItem(t.getSecondInput()) && count(t.getSecondInput().getId()) < t.getSecondInput().getAmount()) return false;
        int free = 0, slot = -1;
        for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) {
            if (realItem(c.getItemStack(i))) continue;
            if (slot == -1) slot = i;
            free++;
        }
        if (free < 3) return false;      // the bought item and both inputs coming back
        lockCountBefore = count(t.getOutput().getId());
        lockOutput = t.getOutput().getId();
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).priority(ACTION_PRIORITY).actions(
            new SelectTrade(o.getContainerId(), h.offer),
            new ClickItem(o.getContainerId(), 2, ClickItemAction.LEFT_CLICK),
            new ClickItem(o.getContainerId(), slot, ClickItemAction.LEFT_CLICK),
            new CloseContainer(o.getContainerId())).build());
        return true;
    }

    private int lockOutput = -1;

    private void lock() {
        if (inventoryBusy() && ticks < 60) return;
        if (openContainerId() != 0) { closeContainer(); wait = 5; if (ticks < 80) return; }
        boolean bought = count(lockOutput) > lockCountBefore;
        if (!bought && ticks < 40) return;
        Station s = stations.get(index);
        if (lockFound != null) lockFound.locked = bought;
        s.note += bought ? ", bought once to lock it" : ", buying it didn't work";
        if (!bought) warn("Couldn't buy the found trade, the villager isn't locked: keep its {} in place", pretty(CONFIG.client.extra.villagerRoller.workstation));
        lockFound = null;
        saveConfigAsync();
        setState(State.NEXT);
    }

    // ---------------------------------------------------------------- the roll

    private void startBreak(Station s) {
        closeContainer();
        snapshotJobs(s);
        resume = s.pos;
        stand = playerFeet();
        placeFails = 0;
        setState(State.BREAK);
        wait = 1;
    }

    private void breakIt() {
        Station s = stations.get(index);
        if (isAir(s.pos)) {
            setState(State.WAIT_CLEAR);
            return;
        }
        if (!isWorkstation(s.pos)) { giveUp(s, "something else is in its place"); return; }
        if (ticks > 600) { giveUp(s, "can't break the " + pretty(CONFIG.client.extra.villagerRoller.workstation)); return; }
        if (inventoryBusy() || !action.isCompleted() && BARITONE.isActive()) return;
        action = BARITONE.breakBlock(s.pos.x(), s.pos.y(), s.pos.z(), true);
    }

    private void waitClear() {
        Station s = stations.get(index);
        if (isWorkstation(s.pos)) { setState(State.BREAK); return; }     // the server took the break back
        EntityLiving v = villager(s);
        if (v != null && profession(v) == VillagerProfession.NONE) { setState(State.PLACE); return; }
        if (ticks < jobTimeout()) return;
        // someone else lost the job: that one worked here
        EntityLiving other = neighbour(s, u -> jobsBefore.get(u.getUuid()) == wantedProfession() && profession(u) == VillagerProfession.NONE);
        if (other != null) {
            info("The {} belonged to another villager, rolling that one", pretty(CONFIG.client.extra.villagerRoller.workstation));
            adopt(s, other);
        } else {
            giveUpAfterPlace = v == null ? "the villager is gone" : "keeps its job: it has traded, or it uses another " + pretty(CONFIG.client.extra.villagerRoller.workstation);
        }
        setState(State.PLACE);
    }

    private void placeIt() {
        var cfg = CONFIG.client.extra.villagerRoller;
        Station s = stations.get(index);
        if (isWorkstation(s.pos)) {
            pauseReason = "";
            if (BARITONE.isActive()) BARITONE.stop();
            if (giveUpAfterPlace != null) {
                String why = giveUpAfterPlace;
                giveUpAfterPlace = null;
                giveUp(s, why);
                return;
            }
            setState(State.WAIT_JOB);
            return;
        }
        if (!World.getBlock(s.pos).replaceable()) { giveUp(s, "something else is in its place"); return; }
        ItemData item = ItemRegistry.REGISTRY.get(cfg.workstation);
        if (item == null) { finish("unknown workstation: " + cfg.workstation); return; }
        if (count(item.id()) == 0 && !holdsInOffhand(item.id())) {
            // the broken one lies around here somewhere
            if (ticks > 300 && pauseReason.isEmpty()) {
                pauseReason = "out of " + pretty(cfg.workstation) + "s, put one in the bot's inventory";
                warn("Paused: {}", pauseReason);
            }
            fetchDrop(s, item, 40);
            return;
        }
        if (fetchTicks > 0) {      // got it, stop looking for more
            fetchTicks = 0;
            if (BARITONE.isActive()) BARITONE.stop();
        }
        if (!pauseReason.isEmpty()) pauseReason = "";
        if (!action.isCompleted() && BARITONE.isActive()) return;
        if (placeFails > 120) {      // about a minute
            giveUp(s, "can't put the " + pretty(cfg.workstation) + " back (is something standing there?)");
            return;
        }
        if (inventoryBusy()) return;
        if (playerBoxIntersects(s.pos) && stand != null && !stand.equals(s.pos)) {     // it walked in there to fetch the dropped one
            stepOut();
            return;
        }
        placeFails++;
        action = BARITONE.placeBlock(s.pos.x(), s.pos.y(), s.pos.z(), item);
        wait = placeFails < 10 ? 1 : 10;
    }

    /**
     * Back to where it broke the workstation from. The pathfinder is done as soon as the feet are in that block, which
     * can leave the body half in the workstation's spot, so the last bit is walked straight to the middle of the block.
     */
    private void stepOut() {
        if (!playerFeet().equals(stand)) {
            placeFails++;
            action = BARITONE.pathTo(stand.x(), stand.y(), stand.z());
            wait = 5;
            return;
        }
        if (++outTicks % 10 == 0) placeFails++;
        walk(stand.x() + 0.5, stand.z() + 0.5, false);
    }

    /**
     * Goes for a dropped workstation. One that fell in with the villager can't be walked to, but it is within reach from
     * the empty workstation spot, or pressed up against the corner next to it, so all three are tried in turn. The
     * pickup itself never gives up on its own.
     */
    private void fetchDrop(Station s, ItemData item, int turn) {
        Entity drop = dropNear(s.pos, item.id());
        if (drop == null) { fetchTicks = 0; return; }      // not there yet, or gone
        boolean start = fetchTicks % turn == 0;
        int way = fetchTicks / turn % 3;
        fetchTicks++;
        if (start) {
            if (BARITONE.isActive()) BARITONE.stop();
            action = PathingRequestFuture.rejected;
        }
        if (way == 1) {
            double dx = drop.getX() - CACHE.getPlayerCache().getX(), dz = drop.getZ() - CACHE.getPlayerCache().getZ();
            if (dx * dx + dz * dz < 9) walk(drop.getX(), drop.getZ(), true);
        } else if (start) {
            action = way == 0 ? BARITONE.pickup(item) : BARITONE.pathTo(s.pos.x(), s.pos.y(), s.pos.z());
        }
    }

    /** Straight ahead, without the pathfinder. Sneaking keeps it from walking off an edge. */
    private void walk(double x, double z, boolean sneak) {
        INPUTS.submit(InputRequest.builder()
            .owner(this)
            .input(Input.builder().pressingForward(true).sneaking(sneak).build())
            .yaw(RotationHelper.yawToXZ(x, z))
            .priority(STEP_PRIORITY)
            .build());
    }

    /** Before the next villager: collects the workstations that were left lying around, for up to 3 seconds. */
    private boolean sweep() {
        if (rolls == 0 || swept || ticks > 60) { stopSweep(); return false; }
        ItemData item = ItemRegistry.REGISTRY.get(CONFIG.client.extra.villagerRoller.workstation);
        if (item == null || count(item.id()) >= 2 || dropNear(playerFeet(), item.id()) == null) { stopSweep(); return false; }
        if (fetchTicks++ == 0) action = BARITONE.pickup(item);
        return true;
    }

    private void stopSweep() {
        if (fetchTicks > 0 && BARITONE.isActive()) BARITONE.stop();
        fetchTicks = 0;
        swept = true;
    }

    /** The nearest dropped item of that kind within 8 blocks. */
    private static @Nullable Entity dropNear(BlockPos pos, int itemId) {
        Entity best = null;
        double range = 64;
        for (Entity e : CACHE.getEntityCache().getEntities().values()) {
            if (e.getEntityType() != EntityType.ITEM) continue;
            ItemStack i = e instanceof EntityLiving l ? l.getMetadataValue(8, MetadataTypes.ITEM, ItemStack.class) : null;
            if (i == null || i.getId() != itemId) continue;
            double dx = e.getX() - pos.x() - 0.5, dy = e.getY() - pos.y(), dz = e.getZ() - pos.z() - 0.5;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < range) { range = d; best = e; }
        }
        return best;
    }

    private void waitJob() {
        Station s = stations.get(index);
        if (isAir(s.pos)) { setState(State.PLACE); return; }              // the server took the place back
        EntityLiving v = villager(s);
        if (v != null && profession(v) == wantedProfession()) {
            s.jobFails = 0;
            startOpen();
            return;
        }
        if (ticks < jobTimeout()) return;
        EntityLiving other = neighbour(s, u -> jobsBefore.getOrDefault(u.getUuid(), VillagerProfession.NONE) == VillagerProfession.NONE
            && profession(u) == wantedProfession());
        if (other != null) {
            info("Another villager took the {}, rolling that one", pretty(CONFIG.client.extra.villagerRoller.workstation));
            adopt(s, other);
            startOpen();
            return;
        }
        if (++s.jobFails >= 4) { giveUp(s, "doesn't take the job (can it reach the " + pretty(CONFIG.client.extra.villagerRoller.workstation) + "?)"); return; }
        warn("The villager didn't take the job, putting the {} down again", pretty(CONFIG.client.extra.villagerRoller.workstation));
        startBreak(s);
    }

    private int jobTimeout() { return Math.max(3, CONFIG.client.extra.villagerRoller.jobTimeoutSeconds) * 20; }

    // ---------------------------------------------------------------- moving on

    private void giveUp(Station s, String why) {
        info("Leaving the villager at {} {} {} alone: {}", s.pos.x(), s.pos.y(), s.pos.z(), why);
        mark(s, "skipped", why);
        if (merchantOpen()) closeContainer();
        setState(State.NEXT);
        wait = 5;
    }

    private void mark(Station s, String status, String note) {
        s.status = status;
        s.note = note;
        if (s.pos.equals(resume)) resume = null;
    }

    private void adopt(Station s, EntityLiving other) {
        for (Station o : stations) if (o != s && other.getUuid().equals(o.villager)) o.villager = s.villager;
        s.villager = other.getUuid();
    }

    private void finish(String reason) {
        doneReason = reason;
        if (BARITONE.isActive()) BARITONE.stop();
        setState(State.DONE);
        var cfg = CONFIG.client.extra.villagerRoller;
        if (index >= 0 && !isAir(cfg.current)) cfg.current = BlockPos.ZERO;
        cfg.enabled = false;
        info("Finished: {}. {} roll(s), {} found", reason, rolls, foundThisRun);
        if (cfg.notifyDiscord && rolls > 0) {
            discordNotification(Embed.builder().title("Finished").description(reason)
                .addField("Rolls", rolls + "").addField("Found", foundThisRun + "").primaryColor());
        }
        boolean leave = cfg.autoDisconnect && rolls > 0;
        syncEnabledFromConfig();
        saveConfigAsync();
        if (leave) executeCommand("disconnect", true);
    }

    // ---------------------------------------------------------------- villagers

    private static VillagerProfession wantedProfession() {
        var job = RollerCatalog.job(CONFIG.client.extra.villagerRoller.workstation);
        return job == null ? VillagerProfession.LIBRARIAN : VillagerProfession.valueOf(job.profession());
    }

    /** Grown-up villagers in view. */
    private static List<EntityLiving> villagers() {
        List<EntityLiving> out = new ArrayList<>();
        for (var e : CACHE.getEntityCache().getEntities().values()) {
            if (e.getEntityType() != EntityType.VILLAGER || !(e instanceof EntityLiving v)) continue;
            if (Boolean.TRUE.equals(e.getMetadataValue(16, MetadataTypes.BOOLEAN, Boolean.class))) continue;
            out.add(v);
        }
        return out;
    }

    private static @Nullable EntityLiving villager(Station s) {
        for (EntityLiving v : villagers()) if (v.getUuid().equals(s.villager)) return v;
        return null;
    }

    private static @Nullable VillagerData data(EntityLiving v) { return v.getMetadataValue(18, MetadataTypes.VILLAGER_DATA, VillagerData.class); }

    private static VillagerProfession profession(EntityLiving v) {
        var d = data(v);
        return d == null ? VillagerProfession.NONE : VillagerProfession.from(d.getProfession());
    }

    private static int level(EntityLiving v) {
        var d = data(v);
        return d == null ? 1 : d.getLevel();
    }

    private static double distance(EntityLiving v, BlockPos p) {
        return MathHelper.distance3d(v.getX(), v.getY(), v.getZ(), p.x() + 0.5, p.y(), p.z() + 0.5);
    }

    private void snapshotJobs(Station s) {
        jobsBefore = new HashMap<>();
        for (EntityLiving v : villagers()) if (distance(v, s.pos) <= NEIGHBOUR_RANGE) jobsBefore.put(v.getUuid(), profession(v));
    }

    private @Nullable EntityLiving neighbour(Station s, java.util.function.Predicate<EntityLiving> test) {
        return villagers().stream()
            .filter(v -> !v.getUuid().equals(s.villager) && distance(v, s.pos) <= NEIGHBOUR_RANGE && level(v) <= 1)
            .filter(v -> !CONFIG.client.extra.villagerRoller.found.containsKey(v.getUuid().toString()))
            .filter(test)
            .min(Comparator.comparingDouble(v -> distance(v, s.pos))).orElse(null);
    }

    private static boolean isWorkstation(BlockPos p) { return World.getBlock(p).name().equals(CONFIG.client.extra.villagerRoller.workstation); }
    private static boolean isZero(@Nullable BlockPos p) { return p == null || p.x() == 0 && p.y() == 0 && p.z() == 0; }

    // ---------------------------------------------------------------- offers and wants

    /** Wants that are on, fit the workstation and are not found often enough yet. */
    public static Map<String, Want> activeWants() {
        var cfg = CONFIG.client.extra.villagerRoller;
        Map<String, Want> out = new LinkedHashMap<>();
        for (var w : cfg.wants.entrySet()) {
            if (w.getValue().enabled && fits(w.getKey(), cfg.workstation) && got(w.getKey()) < w.getValue().copies) out.put(w.getKey(), w.getValue());
        }
        return out;
    }

    public static int got(String key) {
        int n = 0;
        for (var f : CONFIG.client.extra.villagerRoller.found.values()) if (key.equals(f.want)) n++;
        return n;
    }

    /** Whether a first-level villager of this workstation can offer it at all. */
    public static boolean fits(String key, String workstation) {
        if (RollerCatalog.LECTERN.equals(workstation) && RollerCatalog.book(key) != null) return true;
        var job = RollerCatalog.job(workstation);
        return job != null && !key.equals("enchanted_book") && job.trades().contains(key);
    }

    private static boolean isBook(String key) { return RollerCatalog.book(key) != null; }

    public static int neededLevel(String key, Want w) {
        var e = RollerCatalog.book(key);
        return e == null ? 0 : w.level <= 0 ? e.maxLevel() : Math.min(w.level, e.maxLevel());
    }

    /** The level this offer has of the wanted thing (0 for an item), or -1 if it is something else. */
    private static int offeredLevel(VillagerTrade t, String key) {
        var ench = RollerCatalog.book(key);
        if (ench != null) return bookEnchants(t).getOrDefault(ench.id(), -1);
        return key.equals(itemNameOf(t.getOutput())) || key.equals(itemNameOf(t.getFirstInput())) ? 0 : -1;
    }

    private static Map<Integer, Integer> bookEnchants(VillagerTrade t) {
        if (!"enchanted_book".equals(itemNameOf(t.getOutput()))) return Map.of();
        var stored = t.getOutput().getDataComponentsOrEmpty().get(DataComponentTypes.STORED_ENCHANTMENTS);
        return stored == null ? Map.of() : stored.getEnchantments();
    }

    private static @Nullable String goodBook(VillagerTrade[] trades) {
        for (VillagerTrade t : trades) for (var e : bookEnchants(t).entrySet()) {
            var d = EnchantmentRegistry.REGISTRY.get(e.getKey());
            if (d != null && e.getValue() >= d.maxLevel() && !RollerCatalog.isCurse(d.name())) return name(d.name(), e.getValue());
        }
        return null;
    }

    private static String describe(VillagerTrade[] trades) {
        List<String> out = new ArrayList<>();
        for (VillagerTrade t : trades) {
            int price = t.getFirstInput().getAmount();
            var book = bookEnchants(t);
            if (!book.isEmpty()) for (var e : book.entrySet()) {
                var d = EnchantmentRegistry.REGISTRY.get(e.getKey());
                out.add((d == null ? "?" : name(d.name(), e.getValue())) + " for " + price);
            }
            else if ("emerald".equals(itemNameOf(t.getOutput()))) out.add("buys " + price + " " + pretty(String.valueOf(itemNameOf(t.getFirstInput()))));
            else out.add(pretty(String.valueOf(itemNameOf(t.getOutput()))) + " for " + price);
        }
        return String.join(", ", out);
    }

    private void log(String text, String verdict) {
        debug("Offers: {} ({})", text, verdict);
        synchronized (recent) {
            recent.addFirst(new Roll(text, verdict, System.currentTimeMillis()));
            while (recent.size() > RECENT) recent.removeLast();
        }
    }

    private static @Nullable String itemNameOf(@Nullable ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return null;
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d == null ? null : d.name();
    }

    public static String pretty(String id) { return id.replace('_', ' '); }

    public static String name(String key, int level) {
        var e = RollerCatalog.book(key);
        return e == null || e.maxLevel() == 1 || level <= 0 ? pretty(key) : pretty(key) + " " + level;
    }

    private int count(int itemId) {
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) if (realItem(inv.get(i)) && inv.get(i).getId() == itemId) n += inv.get(i).getAmount();
        return n;
    }

    private boolean holdsInOffhand(int itemId) {
        var s = CACHE.getPlayerCache().getPlayerInventory().get(45);
        return realItem(s) && s.getId() == itemId;
    }

    private boolean merchantOpen() {
        Container c = openContainer();
        return openContainerId() != 0 && c != null
            && c.getType() == org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType.MERCHANT;
    }

    // ---------------------------------------------------------------- status

    /** Chance that one roll gives any of the active wants. */
    public static double odds() {
        double miss = 1;
        for (var w : activeWants().entrySet()) miss *= 1 - oddsOf(w.getKey(), w.getValue());
        return 1 - miss;
    }

    private static double oddsOf(String key, Want w) {
        var e = RollerCatalog.book(key);
        return e != null ? RollerCatalog.bookOdds(e, neededLevel(key, w), w.maxPrice)
            : RollerCatalog.itemOdds(CONFIG.client.extra.villagerRoller.workstation, key);
    }

    public String statusLine() {
        if (!isEnabled()) return doneReason.isEmpty() ? "off" : "finished: " + doneReason;
        if (!pauseReason.isEmpty()) return "paused: " + pauseReason;
        return state.name().toLowerCase().replace('_', ' ') + ", " + rolls + " roll(s), " + foundThisRun + " found";
    }

    /** Which villagers a run would roll, without touching them. */
    public List<String> previewStations() {
        List<String> out = new ArrayList<>();
        for (Station s : isEnabled() && !stations.isEmpty() ? stations : findStations()) {
            EntityLiving v = villager(s);
            out.add(s.pos.x() + " " + s.pos.y() + " " + s.pos.z() + ": " + (!s.note.isEmpty() ? s.note
                : v == null ? "no villager" : level(v) > 1 ? "has traded already" : profession(v) == VillagerProfession.NONE ? "villager without a job" : s.status));
        }
        return out;
    }

    /** Live status for the dashboard (GET /control/state, modules[].status). Called off the tick thread. */
    public Map<String, Object> statusJson() {
        var cfg = CONFIG.client.extra.villagerRoller;
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("running", isEnabled() && state != State.DONE && pauseReason.isEmpty());
            m.put("paused", isEnabled() && !pauseReason.isEmpty());
            m.put("reason", !pauseReason.isEmpty() ? pauseReason : doneReason);
            m.put("state", state.name().toLowerCase());
            m.put("rolls", rolls);
            m.put("found", foundThisRun);
            m.put("seconds", activeTicks / 20);
            m.put("retries", retries);
            m.put("unanswered", unanswered);
            m.put("odds", odds());

            List<Object> st = new ArrayList<>();
            var list = stations;
            for (int i = 0; i < list.size(); i++) {
                Station s = list.get(i);
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("pos", List.of(s.pos.x(), s.pos.y(), s.pos.z()));
                o.put("status", s.status);
                o.put("note", s.note);
                o.put("rolls", s.rolls);
                o.put("kept", s.note.startsWith(KEPT));
                st.add(o);
            }
            m.put("stations", st);

            List<Object> wants = new ArrayList<>();
            for (var w : new ArrayList<>(cfg.wants.entrySet())) {
                String k = w.getKey();
                Want v = w.getValue();
                int need = neededLevel(k, v);
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", k);
                o.put("enabled", v.enabled);
                o.put("book", isBook(k));
                o.put("level", v.level);
                o.put("need", need);
                o.put("maxPrice", v.maxPrice);
                o.put("copies", v.copies);
                o.put("got", got(k));
                o.put("fits", fits(k, cfg.workstation));
                o.put("odds", oddsOf(k, v));
                wants.add(o);
            }
            m.put("wants", wants);

            List<Object> found = new ArrayList<>();
            for (var f : new ArrayList<>(cfg.found.entrySet())) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("villager", f.getKey());
                o.put("id", f.getValue().want);
                o.put("level", f.getValue().level);
                o.put("price", f.getValue().price);
                o.put("pos", List.of(f.getValue().x, f.getValue().y, f.getValue().z));
                o.put("locked", f.getValue().locked);
                o.put("time", f.getValue().time);
                found.add(o);
            }
            m.put("finds", found);

            List<Object> rec = new ArrayList<>();
            synchronized (recent) {
                for (Roll r : recent) rec.add(Map.of("text", r.text, "verdict", r.verdict, "time", r.time));
            }
            m.put("recent", rec);

            Map<String, Object> carry = new LinkedHashMap<>();
            ItemData ws = ItemRegistry.REGISTRY.get(cfg.workstation);
            carry.put("workstations", ws == null ? 0 : count(ws.id()) + (holdsInOffhand(ws.id()) ? 1 : 0));
            carry.put("emeralds", count(ItemRegistry.EMERALD.id()));
            carry.put("books", count(ItemRegistry.BOOK.id()));
            carry.put("axe", countInInv(i -> String.valueOf(itemName(i)).endsWith("_axe")) > 0);
            m.put("carry", carry);

            // what can be asked for: books with their price range per level, and the items per workstation
            List<Object> books = new ArrayList<>();
            for (var e : RollerCatalog.books()) books.add(List.of(e.name(), e.maxLevel(), RollerCatalog.minPrice(e.name(), 1) > RollerCatalog.minPrice("sharpness", 1) ? 2 : 1));
            m.put("books", books);
            Map<String, Object> jobs = new LinkedHashMap<>();
            for (var j : RollerCatalog.jobs().entrySet()) jobs.put(j.getKey(), j.getValue().trades().stream().filter(t -> !t.equals("enchanted_book")).toList());
            m.put("jobs", jobs);
        } catch (RuntimeException e) {
            m.put("partial", true);
        }
        return m;
    }
}
