package com.aquarius.module.impl;

import com.aquarius.Proxy;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.litematica.TargetState;
import com.aquarius.feature.inventory.menu.QuickMoveMenu;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.PacketHandler;
import com.aquarius.network.codec.PacketHandlerCodec;
import com.aquarius.network.codec.PacketHandlerStateCodec;
import com.github.rfresh2.EventConsumer;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.kyori.adventure.text.Component;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerActionType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.SpreadItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.RecipeDisplay;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.RecipeDisplayEntry;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.ShapedCraftingRecipeDisplay;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.ShapelessCraftingRecipeDisplay;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.slot.ItemSlotDisplay;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.slot.ItemStackSlotDisplay;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.slot.SlotDisplay;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundDisconnectPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundOpenScreenPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundPlaceGhostRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static com.aquarius.Globals.CACHE;
import static com.github.rfresh2.EventConsumer.of;

/**
 * Inventory probe: measures how fast a server takes inventory clicks, container opens and crafting, standing still
 * next to chests. Every run is checked against the server's own view of the window: the chest is closed and opened
 * again (the server then sends the whole window) and compared slot by slot with what the clicks should have done.
 * Used to line the Grim rig up with 2b2t and to pick AutoCrafter / KitMaker paces.
 *
 * <ul>
 *   <li><b>scan</b>: open every chest/barrel in reach once, list what is in it (and the open time).</li>
 *   <li><b>shift|swap|pickup &lt;x y z&gt; &lt;rate&gt;</b>: move the chest's stacks into the inventory and back with
 *       shift-clicks, hotbar-key swaps or pick-up/put-down pairs at a click rate: {@code eN} = one click every N
 *       ticks, {@code N} = N clicks a tick, {@code all} = every click in one tick.</li>
 *   <li><b>sweep &lt;x y z&gt;</b>: the three kinds at rising rates, stopping a kind at its first miss.</li>
 *   <li><b>recipe &lt;output&gt; &lt;n&gt; &lt;gap&gt;</b>: n recipe-book clicks at the crafting table, one every gap
 *       ticks; how many the server takes.</li>
 *   <li><b>craft &lt;input&gt; &lt;stack|recipe|drag&gt; [rounds]</b>: reversible block crafts (iron ingots to blocks and
 *       back...) at the table, crafts per second for each way of filling the grid.</li>
 * </ul>
 * Items the clicks move are always moved back; nothing is crafted that is not uncrafted again.
 */
public class InvProbe extends AbstractFieldModule {
    private static volatile boolean armed;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Path RESULTS = Path.of("invprobe-results.txt");
    private static final double REACH = 4.5;

    /** Reversible pairs: input (9 make one block) -> block. */
    static final Map<String, String> PAIRS = new LinkedHashMap<>();
    static {
        String[][] p = {
            {"iron_ingot", "iron_block"}, {"gold_ingot", "gold_block"}, {"diamond", "diamond_block"},
            {"emerald", "emerald_block"}, {"redstone", "redstone_block"}, {"lapis_lazuli", "lapis_block"},
            {"coal", "coal_block"}, {"copper_ingot", "copper_block"}, {"slime_ball", "slime_block"},
            {"bone_meal", "bone_block"}, {"wheat", "hay_block"}, {"dried_kelp", "dried_kelp_block"},
            {"raw_iron", "raw_iron_block"}, {"raw_gold", "raw_gold_block"}, {"raw_copper", "raw_copper_block"},
            {"iron_nugget", "iron_ingot"}, {"gold_nugget", "gold_ingot"}, {"netherite_ingot", "netherite_block"}
        };
        for (String[] e : p) PAIRS.put(e[0], e[1]);
    }

    @Override
    public boolean enabledSetting() { return armed; }

    // ------------------------------------------------------------------ packet observation (netty thread)
    private final AtomicInteger inSlot = new AtomicInteger(), inContent = new AtomicInteger(), inOpen = new AtomicInteger();
    private final AtomicInteger inClose = new AtomicInteger(), inGhost = new AtomicInteger(), inGrid = new AtomicInteger();
    private final AtomicInteger outClicks = new AtomicInteger(), outRecipe = new AtomicInteger();
    private volatile long lastInNs, lastOpenNs;
    /** Packet trace while a click run is active (dumped when a run misses). */
    private final java.util.concurrent.ConcurrentLinkedQueue<String> trace = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private volatile boolean tracing;
    private void tr(String s) { if (tracing && trace.size() < 400) trace.add("t" + tick + " " + s); }
    private volatile @Nullable String kickReason;

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(of(ClientBotTick.class, this::onTick),
            of(com.aquarius.event.client.ClientDisconnectEvent.class, e -> { if (armed) stop("disconnected: " + e.reason()); }));
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("invprobe")
            .setPriority(1000)
            .state(ProtocolState.GAME, PacketHandlerStateCodec.clientBuilder()
                .inbound(ClientboundContainerSetSlotPacket.class, (PacketHandler<ClientboundContainerSetSlotPacket, ClientSession>) (p, s) -> {
                    inSlot.incrementAndGet();
                    tr("IN slot c" + p.getContainerId() + " s" + p.getStateId() + " #" + p.getSlot() + " " + amt(p.getItem()));
                    if (p.getContainerId() != 0 && p.getSlot() >= 0 && p.getSlot() <= 9 && craftingOpen()) inGrid.incrementAndGet();
                    lastInNs = System.nanoTime();
                    return p;
                })
                .inbound(ClientboundContainerSetContentPacket.class, (PacketHandler<ClientboundContainerSetContentPacket, ClientSession>) (p, s) -> {
                    inContent.incrementAndGet();
                    tr("IN content c" + p.getContainerId() + " s" + p.getStateId() + " carried " + amt(p.getCarriedItem()));
                    lastInNs = System.nanoTime();
                    return p;
                })
                .inbound(ClientboundOpenScreenPacket.class, (PacketHandler<ClientboundOpenScreenPacket, ClientSession>) (p, s) -> {
                    inOpen.incrementAndGet();
                    lastOpenNs = System.nanoTime();
                    lastInNs = lastOpenNs;
                    return p;
                })
                .inbound(ClientboundContainerClosePacket.class, (PacketHandler<ClientboundContainerClosePacket, ClientSession>) (p, s) -> {
                    inClose.incrementAndGet();
                    return p;
                })
                .inbound(ClientboundPlaceGhostRecipePacket.class, (PacketHandler<ClientboundPlaceGhostRecipePacket, ClientSession>) (p, s) -> {
                    inGhost.incrementAndGet();
                    return p;
                })
                .inbound(ClientboundDisconnectPacket.class, (PacketHandler<ClientboundDisconnectPacket, ClientSession>) (p, s) -> {
                    kickReason = String.valueOf(p.getReason());
                    return p;
                })
                .outbound(ServerboundContainerClickPacket.class, (PacketHandler<ServerboundContainerClickPacket, ClientSession>) (p, s) -> {
                    outClicks.incrementAndGet();
                    tr("OUT click c" + p.getContainerId() + " s" + p.getStateId() + " #" + p.getSlot() + " " + p.getActionType() + "/" + p.getActionParam()
                        + " carried " + amt(p.getCarriedItem()) + " changed " + p.getChangedSlots().keySet());
                    return p;
                })
                .outbound(ServerboundPlaceRecipePacket.class, (PacketHandler<ServerboundPlaceRecipePacket, ClientSession>) (p, s) -> {
                    outRecipe.incrementAndGet();
                    return p;
                })
                .build())
            .build();
    }

    private boolean craftingOpen() {
        Container c = openContainer();
        return c != null && c.getContainerId() != 0 && c.getType() == ContainerType.CRAFTING;
    }

    // ------------------------------------------------------------------ runner
    /** One unit of work, run every tick until it returns true. */
    private interface Step { boolean run(); }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private @Nullable Step current;
    private long tick;
    private String status = "idle";
    private final List<String> results = new ArrayList<>();
    private boolean savedAntiAfk;

    public String status() { return status; }
    public List<String> results() { return results; }
    public boolean busy() { return armed && (current != null || !steps.isEmpty()); }

    /** Start a job (a list of steps). Null if started, else why not. */
    private @Nullable String startJob(String what, List<Step> job) {
        if (busy()) return "A probe is already running (" + status + "); invprobe stop first";
        if (!Proxy.getInstance().isConnected()) return "Not connected";
        if (!cursorEmpty()) return "The cursor holds an item; put it down first";
        steps.clear();
        steps.addAll(job);
        current = null;
        kickReason = null;
        status = what;
        armed = true;
        syncEnabledFromConfig();
        var aa = com.aquarius.Globals.CONFIG.client.extra.antiafk;
        savedAntiAfk = aa.enabled;
        if (aa.enabled) { aa.enabled = false; com.aquarius.Globals.MODULE.get(AntiAFK.class).syncEnabledFromConfig(); }
        record("== " + what + " (ping " + ping() + " ms)");
        return null;
    }

    public void stop(String why) {
        steps.clear();
        current = null;
        if (armed) {
            if (tracing && liveRun != null) {
                tracing = false;
                record(String.format("  %s %s @%s cut off after %d clicks in %d ticks (first click t%d)", liveRun.kind, liveRun.phase,
                    liveRun.rate.label(), liveRun.clicks, tick - liveRun.firstTick, liveRun.firstTick));
                for (String t : trace) fileOnly("      " + t);
            }
            record("-- stopped: " + why);
            if (openContainerId() != 0) closeContainer();
            var aa = com.aquarius.Globals.CONFIG.client.extra.antiafk;
            if (savedAntiAfk && !aa.enabled) { aa.enabled = true; com.aquarius.Globals.MODULE.get(AntiAFK.class).syncEnabledFromConfig(); }
        }
        status = "idle (" + why + ")";
        armed = false;
        syncEnabledFromConfig();
    }

    private void onTick(ClientBotTick e) {
        tick++;
        if (!armed) return;
        if (kickReason != null) { stop("disconnected: " + kickReason); return; }
        if (notReady()) return;
        if (current == null) {
            current = steps.poll();
            if (current == null) { stop("done"); return; }
        }
        try {
            int chained = 0;
            while (current != null && current.run()) {
                current = steps.poll();
                if (current == null) { stop("done"); return; }
                if (++chained >= 40) break;
            }
        } catch (Exception ex) {
            error("probe step failed: {}", ex.toString());
            stop("error: " + ex);
        }
    }

    private void record(String line) {
        results.add(line);
        if (results.size() > 400) results.remove(0);
        info(line);
        try {
            Files.writeString(RESULTS, LocalDateTime.now().format(TS) + " " + line + System.lineSeparator(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) { }
    }

    private void fileOnly(String line) {
        try {
            Files.writeString(RESULTS, LocalDateTime.now().format(TS) + " " + line + System.lineSeparator(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) { }
    }

    private static int ping() {
        try { return (int) Proxy.getInstance().getClient().getPing(); } catch (Exception e) { return -1; }
    }

    // ------------------------------------------------------------------ shadow window (our own prediction)
    private ItemStack @Nullable [] shadow;
    private @Nullable ItemStack shadowCursor;
    private int shadowSize;
    private ContainerType shadowType = ContainerType.GENERIC_9X3;

    private void snapshot() {
        Container c = Objects.requireNonNull(openContainer());
        shadowSize = c.getSize();
        shadowType = c.getType();
        shadow = new ItemStack[shadowSize];
        for (int i = 0; i < shadowSize; i++) shadow[i] = copy(c.getItemStack(i));
        shadowCursor = copy(mouseStack());
    }

    private static @Nullable ItemStack copy(@Nullable ItemStack s) {
        return s == Container.EMPTY_STACK || s.getAmount() <= 0 ? Container.EMPTY_STACK : s.clone();
    }

    private static boolean empty(@Nullable ItemStack s) { return s == Container.EMPTY_STACK || s.getAmount() <= 0; }

    private static boolean same(@Nullable ItemStack a, @Nullable ItemStack b) {
        if (empty(a)) return empty(b);
        if (empty(b)) return false;
        return a.getId() == b.getId() && a.getAmount() == b.getAmount();
    }

    private static String nameOf(@Nullable ItemStack s) {
        if (empty(s)) return "air";
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d == null ? "#" + s.getId() : d.name();
    }

    private int topSlots() { return Math.max(0, shadowSize - 36); }

    private int stateId() {
        Container c = openContainer();
        return c == null ? 0 : c.getStateId();
    }

    private int cid() { return openContainerId(); }

    private void send(org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket p) {
        Proxy.getInstance().getClient().send(p);
    }

    /** Shift-click predicted on the shadow with the client's own quick-move rules. */
    private void clickShift(int slot) {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        if (empty(sh[slot])) return;
        Container tmp = new Container(cid(), shadowType, Component.empty());
        tmp.setContents(sh.clone());
        QuickMoveMenu menu = QuickMoveMenu.forContainer(tmp);
        Int2ObjectMap<ItemStack> changed = menu == null ? new Int2ObjectArrayMap<>() : menu.quickMove(slot);
        changed.forEach((k, v) -> sh[k] = copy(v));
        send(new ServerboundContainerClickPacket(cid(), stateId(), slot, ContainerActionType.SHIFT_CLICK_ITEM,
            ShiftClickItemAction.LEFT_CLICK, Container.EMPTY_STACK, changed));
    }

    /** Left click: pick up a whole stack onto an empty cursor, or put the whole cursor down on an empty slot. */
    private void clickLeft(int slot) {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        Int2ObjectMap<ItemStack> changed = new Int2ObjectArrayMap<>();
        ItemStack slotStack = sh[slot], cur = shadowCursor;
        sh[slot] = cur;
        shadowCursor = slotStack;
        changed.put(slot, copy(cur));
        send(new ServerboundContainerClickPacket(cid(), stateId(), slot, ContainerActionType.CLICK_ITEM,
            ClickItemAction.LEFT_CLICK, copy(shadowCursor), changed));
    }

    /** Hotbar-key swap of a window slot with hotbar slot k (0-8). */
    private void clickSwap(int slot, int k) {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        int hot = shadowSize - 9 + k;
        ItemStack a = sh[slot], b = sh[hot];
        sh[slot] = b;
        sh[hot] = a;
        Int2ObjectMap<ItemStack> changed = new Int2ObjectArrayMap<>();
        changed.put(hot, copy(a));
        changed.put(slot, copy(b));
        send(new ServerboundContainerClickPacket(cid(), stateId(), slot, ContainerActionType.MOVE_TO_HOTBAR_SLOT,
            MoveToHotbarAction.from(k), Container.EMPTY_STACK, changed));
    }

    /** Left-drag the cursor evenly over {@code slots} (begin, one add per slot, end) - what AutoCrafter does. */
    private void clickSpread(List<Integer> slots) {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        ItemStack cur = Objects.requireNonNull(shadowCursor);
        send(new ServerboundContainerClickPacket(cid(), stateId(), -999, ContainerActionType.SPREAD_ITEM,
            SpreadItemAction.LEFT_MOUSE_BEGIN_DRAG, copy(cur), new Int2ObjectArrayMap<>()));
        for (int s : slots)
            send(new ServerboundContainerClickPacket(cid(), stateId(), s, ContainerActionType.SPREAD_ITEM,
                SpreadItemAction.LEFT_MOUSE_ADD_SLOT, copy(cur), new Int2ObjectArrayMap<>()));
        int max = ItemRegistry.REGISTRY.get(cur.getId()).stackSize();
        int per = cur.getAmount() / Math.max(1, slots.size()), used = 0;
        Int2ObjectMap<ItemStack> changed = new Int2ObjectArrayMap<>();
        for (int s : slots) {
            int have = empty(sh[s]) ? 0 : sh[s].getAmount();
            int now = Math.min(max, have + per);
            used += now - have;
            sh[s] = new ItemStack(cur.getId(), now, cur.getDataComponents());
            changed.put(s, copy(sh[s]));
        }
        int left = cur.getAmount() - used;
        shadowCursor = left <= 0 ? Container.EMPTY_STACK : new ItemStack(cur.getId(), left, cur.getDataComponents());
        send(new ServerboundContainerClickPacket(cid(), stateId(), -999, ContainerActionType.SPREAD_ITEM,
            SpreadItemAction.LEFT_MOUSE_END_DRAG, copy(shadowCursor), changed));
    }

    /** Shift-click without a prediction (crafting results): a bumped state id asks the server for the whole window. */
    private void clickShiftUnpredicted(int slot) {
        Container c = Objects.requireNonNull(openContainer());
        send(new ServerboundContainerClickPacket(cid(), c.getStateId() + 1, slot, ContainerActionType.SHIFT_CLICK_ITEM,
            ShiftClickItemAction.LEFT_CLICK, Container.EMPTY_STACK, new Int2ObjectArrayMap<>()));
    }

    // ------------------------------------------------------------------ rate
    /** Parsed rate: perTick clicks every {@code every} ticks; all = everything in one tick. */
    public record Rate(int perTick, int every, boolean all, String label) {
        public static @Nullable Rate parse(String s) {
            s = s.toLowerCase(java.util.Locale.ROOT);
            try {
                if (s.equals("all")) return new Rate(Integer.MAX_VALUE, 1, true, "all");
                if (s.contains("x")) {                       // NxM = N clicks every M ticks
                    String[] nm = s.split("x", 2);
                    int n = Integer.parseInt(nm[0]), m = Integer.parseInt(nm[1]);
                    return n >= 1 && n <= 200 && m >= 1 && m <= 400 ? new Rate(n, m, false, n + "/" + m + "t") : null;
                }
                if (s.startsWith("e")) { int n = Integer.parseInt(s.substring(1)); return n >= 1 && n <= 40 ? new Rate(1, n, false, "1/" + n + "t") : null; }
                int n = Integer.parseInt(s.replace("/t", ""));
                return n >= 1 && n <= 64 ? new Rate(n, 1, false, n + "/t") : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------ generic steps
    private Step waitTicks(int n) {
        long[] until = {-1};
        return () -> {
            if (until[0] < 0) until[0] = tick + n;
            return tick >= until[0];
        };
    }

    private Step note(Supplier<String> s) { return () -> { record(s.get()); return true; }; }

    /** Open the container at {@code pos}; records the ms from the click to the server's open-screen packet. */
    private Step openAt(BlockPos pos, @Nullable List<Long> openMs) {
        return new Step() {
            long clickedTick = -1, clickNs;
            int tries, openSeen;
            @Override public boolean run() {
                if (clickedTick < 0) {
                    if (openContainerId() != 0) { closeContainer(); return false; }
                    openSeen = inOpen.get();
                    clickNs = System.nanoTime();
                    openGhost(pos);   // direct use-on packet: no pathing, no Baritone hotbar shuffling
                    clickedTick = tick;
                    return false;
                }
                if (inOpen.get() > openSeen && openContainerId() != 0) {
                    if (tick - clickedTick < 2) return false;          // let the contents packet land
                    if (openMs != null) openMs.add((lastOpenNs - clickNs) / 1_000_000L);
                    return true;
                }
                if (tick - clickedTick > 60) {
                    if (++tries > 2) { stop("could not open " + pos); return false; }
                    clickedTick = -1;
                }
                return false;
            }
        };
    }

    private Step close(int afterTicks) {
        long[] t = {-1};
        return () -> {
            if (t[0] < 0) { if (openContainerId() != 0) closeContainer(); t[0] = tick; return false; }
            return openContainerId() == 0 && tick - t[0] >= afterTicks;
        };
    }

    // ------------------------------------------------------------------ click runs
    /** Measured result of one click run. */
    private final class Run {
        final String kind, phase;
        final Rate rate;
        int clicks, slotsIn, contentsIn, firstTick = -1, lastTick, quietTicks;
        long firstNs, quietNs;
        int preMismatch;
        List<String> trace = List.of();
        Run(String kind, String phase, Rate rate) { this.kind = kind; this.phase = phase; this.rate = rate; }
    }

    /**
     * Send {@code plan} (one Runnable per click, predicted on the shadow) at {@code rate}, then wait until the server
     * has gone quiet: 10 ticks after the last click and no inventory packet for 5 ticks (max 100 ticks).
     */
    private Step clickRun(Run run, Supplier<List<Runnable>> planner) {
        return new Step() {
            List<Runnable> plan;
            int idx, slot0, content0, runCid;
            long lastClick = -1;
            @Override public boolean run() {
                if (plan == null) {
                    snapshot();
                    runCid = openContainerId();
                    liveRun = run;
                    plan = planner.get();
                    trace.clear();
                    tracing = true;
                    slot0 = inSlot.get();
                    content0 = inContent.get();
                    run.firstNs = System.nanoTime();
                    run.firstTick = (int) tick;
                    if (plan.isEmpty()) { record("  " + run.kind + " " + run.phase + ": nothing to move"); return true; }
                }
                if (idx < plan.size()) {
                    if (openContainerId() != runCid) { stop("the window closed mid-run (container " + runCid + " -> " + openContainerId() + ")"); return false; }
                    if (lastClick >= 0 && tick - lastClick < run.rate.every()) return false;
                    int n = run.rate.all() ? plan.size() : run.rate.perTick();
                    for (int i = 0; i < n && idx < plan.size(); i++) { plan.get(idx++).run(); run.clicks++; }
                    lastClick = tick;
                    run.lastTick = (int) tick;
                    return false;
                }
                long sinceLast = tick - lastClick;
                long quietMs = (System.nanoTime() - lastInNs) / 1_000_000L;
                if ((sinceLast >= 10 && quietMs >= 250) || sinceLast >= 100) {
                    run.slotsIn = inSlot.get() - slot0;
                    run.contentsIn = inContent.get() - content0;
                    run.quietTicks = (int) (tick - run.firstTick);
                    run.quietNs = lastInNs > run.firstNs ? lastInNs - run.firstNs : 0;
                    run.preMismatch = mismatches(false);
                    tracing = false;
                    run.trace = new ArrayList<>(trace);
                    return true;
                }
                return false;
            }
        };
    }

    /** Slots where the cached window differs from the shadow (after a reopen: the server's view). */
    private int mismatches(boolean log) {
        Container c = openContainer();
        ItemStack[] sh = shadow;
        if (c == null || sh == null) return -1;
        int n = 0;
        for (int i = 0; i < Math.min(sh.length, c.getSize()); i++) {
            if (!same(sh[i], c.getItemStack(i))) {
                n++;
                if (log && n <= 6) record("    slot " + i + ": expected " + amt(sh[i]) + ", server has " + amt(c.getItemStack(i)));
            }
        }
        if (!same(shadowCursor, mouseStack())) n++;
        return n;
    }

    private static String amt(@Nullable ItemStack s) { return empty(s) ? "empty" : s.getAmount() + " " + nameOf(s); }

    private Map<String, Integer> totals(@Nullable ItemStack[] arr, @Nullable ItemStack cursor) {
        Map<String, Integer> m = new TreeMap<>();
        if (arr != null) for (ItemStack s : arr) if (!empty(s)) m.merge(nameOf(s), s.getAmount(), Integer::sum);
        if (!empty(cursor)) m.merge(nameOf(cursor), cursor.getAmount(), Integer::sum);
        return m;
    }

    private Map<String, Integer> liveTotals() {
        Container c = openContainer();
        if (c == null) return Map.of();
        ItemStack[] arr = new ItemStack[c.getSize()];
        for (int i = 0; i < arr.length; i++) arr[i] = c.getItemStack(i);
        return totals(arr, mouseStack());
    }

    /** Compare the reopened window with the shadow and write the run's line. */
    private Step verify(Run run, List<Run> sink) {
        return () -> {
            int mm = mismatches(true);
            boolean totalsOk = totals(shadow, shadowCursor).equals(liveTotals());
            double sendMs = (run.lastTick - run.firstTick) * 50.0;
            record(String.format("  %-6s %-4s @%-5s %3d clicks in %3d ticks (%.0f ms), server answers: %d slot + %d window packets, done after %d ms; "
                    + "check: %s%s",
                run.kind, run.phase, run.rate.label(), run.clicks, run.lastTick - run.firstTick + 1, sendMs, run.slotsIn, run.contentsIn,
                run.quietNs / 1_000_000L,
                mm == 0 ? "all slots match" : mm + " slots differ (" + run.preMismatch + " before reopen)",
                totalsOk ? "" : ", ITEM TOTALS DIFFER"));
            if (mm != 0 || !totalsOk) {
                missed = true;
                int k = 0;
                for (String t : run.trace) { if (k++ >= 60) break; record("      " + t); }
            } else {
                for (String t : run.trace) fileOnly("      " + t);
            }
            sink.add(run);
            return true;
        };
    }

    private boolean missed;
    private @Nullable Run liveRun;

    // ------------------------------------------------------------------ public entry points
    private static boolean isStorage(String n) { return n.equals("chest") || n.equals("trapped_chest") || n.equals("barrel"); }

    private static double eyeDist(BlockPos p) {
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + 1.62, ez = CACHE.getPlayerCache().getZ();
        double cx = Math.max(p.x(), Math.min(ex, p.x() + 1)), cy = Math.max(p.y(), Math.min(ey, p.y() + 1)), cz = Math.max(p.z(), Math.min(ez, p.z() + 1));
        return Math.sqrt((cx - ex) * (cx - ex) + (cy - ey) * (cy - ey) + (cz - ez) * (cz - ez));
    }

    private static @Nullable BlockPos partner(BlockPos c) {
        var bl = World.getBlock(c.x(), c.y(), c.z());
        if (!bl.name().endsWith("chest")) return null;
        int id = World.getBlockStateId(c.x(), c.y(), c.z());
        String type = TargetState.propOf(id, bl, "type"), facing = TargetState.propOf(id, bl, "facing");
        if (type == null || facing == null || type.equals("single")) return null;
        boolean left = type.equals("left");
        int dx = 0, dz = 0;
        switch (facing) {
            case "north" -> dx = left ? 1 : -1;
            case "east" -> dz = left ? 1 : -1;
            case "south" -> dx = left ? -1 : 1;
            case "west" -> dz = left ? -1 : 1;
            default -> { return null; }
        }
        return new BlockPos(c.x() + dx, c.y(), c.z() + dz);
    }

    /** Every chest/barrel within reach, one per double chest, nearest first. */
    private static List<BlockPos> storageInReach() {
        List<BlockPos> out = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        int bx = (int) Math.floor(CACHE.getPlayerCache().getX()), by = (int) Math.floor(CACHE.getPlayerCache().getY()), bz = (int) Math.floor(CACHE.getPlayerCache().getZ());
        for (int dx = -5; dx <= 5; dx++) for (int dy = -3; dy <= 4; dy++) for (int dz = -5; dz <= 5; dz++) {
            BlockPos p = new BlockPos(bx + dx, by + dy, bz + dz);
            if (!isStorage(World.getBlock(p.x(), p.y(), p.z()).name()) || eyeDist(p) > REACH) continue;
            if (seen.contains(p)) continue;
            seen.add(p);
            BlockPos q = partner(p);
            if (q != null) seen.add(q);
            out.add(p);
        }
        out.sort((a, b) -> Double.compare(eyeDist(a), eyeDist(b)));
        return out;
    }

    public @Nullable String startScan() {
        List<BlockPos> list = storageInReach();
        if (list.isEmpty()) return "No chest or barrel within reach";
        List<Step> job = new ArrayList<>();
        List<Long> openMs = new ArrayList<>();
        for (BlockPos p : list) {
            job.add(openAt(p, openMs));
            job.add(() -> {
                snapshot();
                Map<String, Integer> top = new TreeMap<>();
                int free = 0, shulkers = 0;
                for (int i = 0; i < topSlots(); i++) {
                    ItemStack s = shadow[i];
                    if (empty(s)) { free++; continue; }
                    if (isShulkerBox(s)) shulkers++;
                    top.merge(nameOf(s), s.getAmount(), Integer::sum);
                }
                record(String.format("  %d %d %d (%d slots, %d free%s): %s", p.x(), p.y(), p.z(), topSlots(), free,
                    shulkers > 0 ? ", " + shulkers + " shulkers" : "", top.isEmpty() ? "empty" : top.toString()));
                return true;
            });
            job.add(close(3));
        }
        job.add(note(() -> "  open times (click to open packet, ms): " + openMs + ", ping " + ping()));
        return startJob("scan: " + list.size() + " containers", job);
    }

    private @Nullable String checkTarget(BlockPos pos) {
        if (!isStorage(World.getBlock(pos.x(), pos.y(), pos.z()).name())) return "No chest or barrel at " + pos;
        if (eyeDist(pos) > REACH) return pos + " is out of reach (" + String.format("%.1f", eyeDist(pos)) + ")";
        return null;
    }

    /** One out-and-back run of a kind at a rate. */
    private List<Step> roundTrip(BlockPos pos, String kind, Rate rate, List<Run> sink) {
        List<Step> job = new ArrayList<>();
        Run out = new Run(kind, "out", rate), back = new Run(kind, "back", rate);
        // pairs (from, to) remembered between the out and the back run
        List<int[]> moved = new ArrayList<>();
        int[] hot = {-1};
        job.add(openAt(pos, null));
        job.add(clickRun(out, () -> planOut(kind, moved, hot)));
        job.add(close(4));
        job.add(openAt(pos, null));
        job.add(verify(out, sink));
        job.add(clickRun(back, () -> planBack(kind, moved, hot)));
        job.add(close(4));
        job.add(openAt(pos, null));
        job.add(verify(back, sink));
        job.add(close(2));
        return job;
    }

    /** Chest stacks that may move into the inventory without merging into the bot's own stacks. */
    private List<Integer> movableChestSlots(int limit) {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        Set<Integer> playerIds = new HashSet<>();
        for (int i = topSlots(); i < shadowSize; i++) if (!empty(sh[i])) playerIds.add(sh[i].getId());
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < topSlots() && out.size() < limit; i++) {
            if (empty(sh[i]) || playerIds.contains(sh[i].getId())) continue;
            out.add(i);
        }
        return out;
    }

    private List<Integer> emptyPlayerSlots() {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        List<Integer> out = new ArrayList<>();
        for (int i = topSlots(); i < shadowSize - 9; i++) if (empty(sh[i])) out.add(i);   // main inventory only
        return out;
    }

    private List<Runnable> planOut(String kind, List<int[]> moved, int[] hot) {
        List<Runnable> plan = new ArrayList<>();
        moved.clear();
        ItemStack[] sh = Objects.requireNonNull(shadow);
        switch (kind) {
            case "shift" -> {
                List<Integer> room = emptyPlayerSlots();
                int freeHot = 0;
                for (int k = 0; k < 9; k++) if (empty(sh[shadowSize - 9 + k])) freeHot++;
                movedIds.clear();
                for (int s : movableChestSlots(room.size() + freeHot)) { movedIds.add(sh[s].getId()); plan.add(() -> clickShift(s)); }
            }
            case "pickup" -> {
                List<Integer> room = emptyPlayerSlots();
                List<Integer> src = movableChestSlots(room.size());
                for (int i = 0; i < src.size(); i++) {
                    int from = src.get(i), to = room.get(i);
                    moved.add(new int[]{from, to});
                    plan.add(() -> clickLeft(from));
                    plan.add(() -> clickLeft(to));
                }
            }
            case "swap" -> {
                for (int k = 0; k < 9; k++) if (empty(sh[shadowSize - 9 + k])) { hot[0] = k; break; }
                if (hot[0] < 0) { record("  swap: no empty hotbar slot"); return plan; }
                for (int s : movableChestSlots(27)) {
                    moved.add(new int[]{s, hot[0]});
                    plan.add(() -> clickSwap(s, hot[0]));
                }
            }
            default -> { }
        }
        return plan;
    }

    private List<Runnable> planBack(String kind, List<int[]> moved, int[] hot) {
        List<Runnable> plan = new ArrayList<>();
        ItemStack[] sh = Objects.requireNonNull(shadow);
        switch (kind) {
            case "shift" -> {
                // every inventory stack of an item that came out of the chest goes back (the bot never had those)
                for (int i = topSlots(); i < shadowSize; i++) {
                    if (empty(sh[i]) || !movedIds.contains(sh[i].getId())) continue;
                    int s = i;
                    plan.add(() -> clickShift(s));
                }
            }
            case "pickup" -> {
                for (int[] m : moved) {
                    plan.add(() -> clickLeft(m[1]));
                    plan.add(() -> clickLeft(m[0]));
                }
            }
            case "swap" -> {
                for (int i = moved.size() - 1; i >= 0; i--) {
                    int[] m = moved.get(i);
                    plan.add(() -> clickSwap(m[0], m[1]));
                }
            }
            default -> { }
        }
        return plan;
    }

    /** Item ids the last "out" shift run took from the chest. */
    private final Set<Integer> movedIds = new HashSet<>();

    /** The window before the most recent "out" shift run (to tell what came from the chest). */
    private ItemStack @Nullable [] outStart;

    public @Nullable String startRoundTrip(BlockPos pos, String kind, Rate rate) {
        String bad = checkTarget(pos);
        if (bad != null) return bad;
        List<Run> sink = new ArrayList<>();
        List<Step> job = new ArrayList<>();
        job.add(() -> { missed = false; return true; });
        job.addAll(withOutStart(roundTrip(pos, kind, rate, sink)));
        return startJob(kind + " " + rate.label() + " at " + pos, job);
    }

    /** Remember the window before the out run so the back run knows which inventory stacks came from the chest. */
    private List<Step> withOutStart(List<Step> job) {
        List<Step> out = new ArrayList<>();
        out.add(job.get(0));                                   // openAt
        out.add(() -> { snapshot(); outStart = shadow.clone(); return true; });
        out.addAll(job.subList(1, job.size()));
        return out;
    }

    public @Nullable String startSweep(BlockPos pos, List<String> kinds) {
        String bad = checkTarget(pos);
        if (bad != null) return bad;
        String[] ladder = {"e4", "e2", "1", "2", "4", "8", "all"};
        List<Step> job = new ArrayList<>();
        List<Run> sink = new ArrayList<>();
        for (String kind : kinds) {
            boolean[] stopKind = {false};
            job.add(() -> { missed = false; stopKind[0] = false; record(" -- " + kind); return true; });
            for (String r : ladder) {
                Rate rate = Objects.requireNonNull(Rate.parse(r));
                List<Step> trip = withOutStart(roundTrip(pos, kind, rate, sink));
                // skip the rest of this kind once a run missed
                job.add(() -> { if (missed) stopKind[0] = true; return true; });
                for (Step s : trip) job.add(() -> stopKind[0] || s.run());
                job.add(waitTicks(30));
            }
        }
        job.add(note(() -> "  sweep finished, " + sink.size() + " runs"));
        return startJob("sweep at " + pos + " " + kinds, job);
    }

    // ------------------------------------------------------------------ burst (exact click counts)
    /**
     * n hotbar-key swaps of one chest stack with an empty hotbar slot, at a rate (an even n leaves everything where
     * it was). Run after a quiet spell, it shows how many clicks the server takes in a short window before it acts.
     */
    public @Nullable String startBurst(BlockPos pos, int n, Rate rate, int quietTicks) {
        String bad = checkTarget(pos);
        if (bad != null) return bad;
        int clicks = n % 2 == 0 ? n : n + 1;
        List<Step> job = new ArrayList<>();
        Run run = new Run("burst", String.valueOf(clicks), rate);
        List<Run> sink = new ArrayList<>();
        job.add(openAt(pos, null));
        job.add(waitTicks(quietTicks));
        job.add(clickRun(run, () -> {
            List<Runnable> plan = new ArrayList<>();
            int k = -1;
            for (int i = 0; i < 9; i++) if (empty(shadow[shadowSize - 9 + i])) { k = i; break; }
            int src = -1;
            for (int i = 0; i < topSlots(); i++) if (!empty(shadow[i])) { src = i; break; }
            if (k < 0 || src < 0) { record("  burst: needs a stack in the chest and an empty hotbar slot"); return plan; }
            int fk = k, fs = src;
            for (int i = 0; i < clicks; i++) plan.add(() -> clickSwap(fs, fk));
            return plan;
        }));
        job.add(close(4));
        job.add(openAt(pos, null));
        job.add(verify(run, sink));
        job.add(close(2));
        return startJob("burst " + clicks + " @" + rate.label() + " at " + pos, job);
    }

    // ------------------------------------------------------------------ take / put back (test materials)
    /** Item ids taken with {@code take}: put back only these. */
    private final Set<Integer> takenIds = new HashSet<>();

    /** Shift up to {@code stacks} stacks of item from the chest into the inventory, one click every 2 ticks. */
    public @Nullable String startTake(BlockPos pos, String item, int stacks) {
        String bad = checkTarget(pos);
        if (bad != null) return bad;
        ItemData d = ItemRegistry.REGISTRY.get(item.replace("minecraft:", ""));
        if (d == null) return "Unknown item " + item;
        List<Step> job = new ArrayList<>();
        Run run = new Run("take", d.name(), Objects.requireNonNull(Rate.parse("e2")));
        job.add(openAt(pos, null));
        job.add(clickRun(run, () -> {
            List<Runnable> plan = new ArrayList<>();
            int room = emptyPlayerSlots().size();
            for (int i = 0; i < topSlots() && plan.size() < Math.min(stacks, room); i++) {
                if (empty(shadow[i]) || shadow[i].getId() != d.id()) continue;
                int s = i;
                plan.add(() -> clickShift(s));
            }
            takenIds.add(d.id());
            return plan;
        }));
        job.add(note(() -> "  took " + run.clicks + " stacks of " + d.name() + " (" + countInv(d.id()) + " on the bot)"));
        job.add(close(2));
        return startJob("take " + stacks + " " + d.name() + " from " + pos, job);
    }

    /** Shift every stack of the items taken with {@code take} back into the chest. */
    public @Nullable String startPutBack(BlockPos pos, @Nullable String item) {
        String bad = checkTarget(pos);
        if (bad != null) return bad;
        if (item != null) {
            ItemData d = ItemRegistry.REGISTRY.get(item.replace("minecraft:", ""));
            if (d == null) return "Unknown item " + item;
            takenIds.add(d.id());
        }
        if (takenIds.isEmpty()) return "Nothing was taken with invprobe take";
        List<Step> job = new ArrayList<>();
        Run run = new Run("putback", "", Objects.requireNonNull(Rate.parse("e2")));
        job.add(openAt(pos, null));
        job.add(clickRun(run, () -> {
            List<Runnable> plan = new ArrayList<>();
            for (int i = topSlots(); i < shadowSize; i++) {
                if (empty(shadow[i]) || !takenIds.contains(shadow[i].getId())) continue;
                int s = i;
                plan.add(() -> clickShift(s));
            }
            return plan;
        }));
        job.add(note(() -> {
            StringBuilder left = new StringBuilder();
            for (int id : takenIds) { int n = countInv(id); if (n > 0) left.append(" ").append(n).append(" ").append(ItemRegistry.REGISTRY.get(id).name()); }
            if (left.length() == 0) takenIds.clear();
            return "  put back " + run.clicks + " stacks" + (left.length() > 0 ? "; still on the bot:" + left : "");
        }));
        job.add(close(2));
        return startJob("put back into " + pos, job);
    }

    // ------------------------------------------------------------------ crafting table tests
    private static @Nullable BlockPos tableInReach() {
        int bx = (int) Math.floor(CACHE.getPlayerCache().getX()), by = (int) Math.floor(CACHE.getPlayerCache().getY()), bz = (int) Math.floor(CACHE.getPlayerCache().getZ());
        BlockPos best = null;
        for (int dx = -5; dx <= 5; dx++) for (int dy = -3; dy <= 4; dy++) for (int dz = -5; dz <= 5; dz++) {
            BlockPos p = new BlockPos(bx + dx, by + dy, bz + dz);
            if (!World.getBlock(p.x(), p.y(), p.z()).name().equals("crafting_table") || eyeDist(p) > REACH) continue;
            if (best == null || eyeDist(p) < eyeDist(best)) best = p;
        }
        return best;
    }

    private static List<Integer> ingredientIds(RecipeDisplay d) {
        List<SlotDisplay> ing = d instanceof ShapedCraftingRecipeDisplay s ? s.ingredients()
            : d instanceof ShapelessCraftingRecipeDisplay s ? s.ingredients() : List.of();
        List<Integer> out = new ArrayList<>();
        for (SlotDisplay sd : ing) addIds(sd, out);
        return out;
    }

    private static void addIds(SlotDisplay sd, List<Integer> out) {
        if (sd instanceof ItemSlotDisplay(int item)) out.add(item);
        else if (sd instanceof ItemStackSlotDisplay(ItemStack st) && st != null) out.add(st.getId());
        else if (sd instanceof org.geysermc.mcprotocollib.protocol.data.game.recipe.display.slot.CompositeSlotDisplay cs)
            for (SlotDisplay inner : cs.contents()) addIds(inner, out);
    }

    private static int resultId(RecipeDisplay d) {
        SlotDisplay r = d instanceof ShapedCraftingRecipeDisplay s ? s.result() : d instanceof ShapelessCraftingRecipeDisplay s ? s.result() : null;
        if (r instanceof ItemSlotDisplay(int item)) return item;
        if (r instanceof ItemStackSlotDisplay(ItemStack st) && st != null) return st.getId();
        return -1;
    }

    /** Recipe-book display id for output made from input, or -1 if the bot's recipe book doesn't have it. */
    static int recipeId(String output, String input) {
        ItemData o = ItemRegistry.REGISTRY.get(output), in = ItemRegistry.REGISTRY.get(input);
        if (o == null || in == null) return -1;
        for (var e : CACHE.getRecipeCache().getRecipeBookEntries().int2ObjectEntrySet()) {
            RecipeDisplay d = e.getValue().display();
            if (resultId(d) == o.id() && ingredientIds(d).contains(in.id())) return e.getIntKey();
        }
        return -1;
    }

    public String recipesInfo(String filter) {
        var entries = CACHE.getRecipeCache().getRecipeBookEntries();
        StringBuilder sb = new StringBuilder(entries.size() + " recipe book entries");
        int n = 0;
        for (var e : entries.int2ObjectEntrySet()) {
            RecipeDisplayEntry en = e.getValue();
            int rid = resultId(en.display());
            ItemData d = rid < 0 ? null : ItemRegistry.REGISTRY.get(rid);
            String name = d == null ? en.display().getClass().getSimpleName() : d.name();
            if (!filter.isEmpty() && !name.contains(filter)) continue;
            if (n++ < 25) {
                sb.append("\n").append(e.getIntKey()).append(" -> ").append(name);
                if (!filter.isEmpty()) {
                    String d0 = String.valueOf(en.display());
                    sb.append("  ").append(d0, 0, Math.min(d0.length(), 160));
                }
            }
        }
        if (n > 25) sb.append("\n... ").append(n - 25).append(" more");
        return sb.toString();
    }

    /** Count of an item on the bot: the open window's inventory part when a window is open (the plain inventory
     *  cache only catches up after it closes), else the inventory. */
    private int countInv(int itemId) {
        int n = 0;
        Container c = openContainer();
        if (c != null && c.getContainerId() != 0) {
            for (int i = Math.max(0, c.getSize() - 36); i < c.getSize(); i++) {
                ItemStack s = c.getItemStack(i);
                if (!empty(s) && s.getId() == itemId) n += s.getAmount();
            }
            return n;
        }
        for (int i = 9; i <= 44; i++) {
            ItemStack s = CACHE.getPlayerCache().getPlayerInventory().get(i);
            if (!empty(s) && s.getId() == itemId) n += s.getAmount();
        }
        return n;
    }

    /** Window slots (10-45 in a crafting table) holding item, biggest stacks first. */
    private List<Integer> windowSlotsOf(int itemId) {
        ItemStack[] sh = Objects.requireNonNull(shadow);
        List<Integer> out = new ArrayList<>();
        for (int i = 10; i < shadowSize; i++) if (!empty(sh[i]) && sh[i].getId() == itemId) out.add(i);
        out.sort((a, b) -> Integer.compare(sh[b].getAmount(), sh[a].getAmount()));
        return out;
    }

    /** Wait until the server answered a crafting click (a whole-window packet or grid slots), or a timeout. */
    private Step waitAnswer(AtomicInteger counter, int[] base, int timeoutTicks) {
        long[] t = {-1};
        return () -> {
            if (t[0] < 0) t[0] = tick;
            return counter.get() > base[0] && tick - t[0] >= 1 || tick - t[0] >= timeoutTicks;
        };
    }

    /** Shift every grid slot (1-9) that still holds something back into the inventory, predicted. */
    private Step clearGrid() {
        return new Step() {
            long since = -1;
            @Override public boolean run() {
                if (since < 0) {
                    snapshot();
                    for (int g = 1; g <= 9; g++) if (!empty(shadow[g])) clickShift(g);
                    since = tick;
                    return false;
                }
                return tick - since >= 3;
            }
        };
    }

    public @Nullable String startRecipe(String input, boolean up, int n, int gap) {
        BlockPos table = tableInReach();
        if (table == null) return "No crafting table within reach";
        String block = PAIRS.get(input);
        if (block == null) return "Pick an input from: " + PAIRS.keySet();
        String output = up ? block : input;
        String from = up ? input : block;
        int rid = recipeId(output, from);
        if (rid < 0) return "The recipe book has no " + output + " from " + from + " (" + CACHE.getRecipeCache().getRecipeBookEntries().size() + " entries known)";
        ItemData fd = ItemRegistry.REGISTRY.get(from);
        int need = up ? 9 : 1;
        if (countInv(fd.id()) < need * n) return "Need " + need * n + " " + from + " in the inventory for " + n + " clicks";
        String fin = from;
        List<Step> job = new ArrayList<>();
        int[] base = {0};
        int[] ghost0 = {0};
        long[] t0 = {0};
        job.add(openAt(table, null));
        job.add(new Step() {
            int sent;
            long last = -1;
            @Override public boolean run() {
                if (sent == 0 && last < 0) { base[0] = inGrid.get(); ghost0[0] = inGhost.get(); t0[0] = System.nanoTime(); }
                if (last >= 0 && gap > 0 && tick - last < gap) return false;
                int burst = gap == 0 ? n : 1;
                for (int i = 0; i < burst && sent < n; i++) { send(new ServerboundPlaceRecipePacket(cid(), rid, false)); sent++; }
                last = tick;
                return sent >= n;
            }
        });
        job.add(waitTicks(20));
        job.add(() -> {
            Container c = Objects.requireNonNull(openContainer());
            int cell = Integer.MAX_VALUE;
            for (int g = 1; g <= 9; g++) {
                ItemStack s = c.getItemStack(g);
                if (!empty(s)) cell = Math.min(cell, s.getAmount());
            }
            if (cell == Integer.MAX_VALUE) cell = 0;
            record(String.format("  recipe %s from %s: %d clicks %s -> grid holds %d sets (%d taken, %d dropped), ghost answers %d, ping %d",
                output, fin, n, gap == 0 ? "in one tick" : "every " + gap + " ticks", cell, cell, n - cell, inGhost.get() - ghost0[0], ping()));
            return true;
        });
        job.add(clearGrid());
        job.add(close(2));
        return startJob("recipe " + output + " x" + n + " gap " + gap, job);
    }

    /**
     * Reversible craft benchmark at the table: input -> block for {@code rounds} rounds, then every block back. Modes:
     * stack (a full stack into each grid cell by pick-up/put-down), recipe (recipe-book click with max), drag (the cursor
     * spread over the cells, like AutoCrafter). Each round ends with a shift-click on the result.
     */
    public @Nullable String startCraft(String input, String mode, int rounds) {
        String block = PAIRS.get(input);
        if (block == null) return "Pick an input from: " + PAIRS.keySet();
        BlockPos table = tableInReach();
        if (table == null) return "No crafting table within reach";
        ItemData in = ItemRegistry.REGISTRY.get(input), bl = ItemRegistry.REGISTRY.get(block);
        int have = countInv(in.id()), haveBlocks = countInv(bl.id());
        if (have < 9 && haveBlocks == 0) return "Need " + input + " (9+) or " + block + " in the inventory";
        int ridUp = recipeId(block, input), ridDown = recipeId(input, block);
        if (mode.equals("recipe") && (ridUp < 0 || ridDown < 0)) return "The recipe book lacks " + block + " <-> " + input;
        // first the direction the bot holds more of (limited to `rounds`), then everything back, so the bot ends
        // with what it started with
        boolean firstUp = have >= 9 && have >= haveBlocks * 9;
        List<Step> job = new ArrayList<>();
        job.add(openAt(table, null));
        int[] done = {0};
        long[] start = {0};
        int startIn = have, startBlocks = haveBlocks;
        for (int pass = 0; pass < 2; pass++) {
            boolean up = pass == 0 ? firstUp : !firstUp;
            int n = pass == 0 ? rounds : 80;
            int fromId = up ? in.id() : bl.id(), toId = up ? bl.id() : in.id();
            String toName = up ? block : input;
            int[] to0 = {0};
            job.add(() -> { start[0] = System.nanoTime(); outClicks.set(0); outRecipe.set(0); to0[0] = countInv(toId); done[0] = 0; return true; });
            int[] rounds0 = {0};
            for (int r = 0; r < n; r++) job.add(counted(craftRound(up, mode, in.id(), bl.id(), up ? ridUp : ridDown, done), rounds0));
            job.add(note(() -> String.format("  craft %s %s: %d rounds, %d %s made, %.2f s, %d clicks + %d recipe clicks, ping %d",
                up ? "up" : "down", mode, rounds0[0], countInv(toId) - to0[0], toName, (System.nanoTime() - start[0]) / 1e9,
                outClicks.get(), outRecipe.get(), ping())));
        }
        job.add(note(() -> String.format("  craft end: %d %s (started %d), %d %s (started %d)",
            countInv(in.id()), input, startIn, countInv(bl.id()), block, startBlocks)));
        job.add(close(2));
        return startJob("craft " + input + " <-> " + block + " " + mode + " x" + rounds, job);
    }

    /** Counts the rounds that did something (took more than one tick). */
    private Step counted(Step inner, int[] counter) {
        boolean[] first = {true};
        return () -> {
            boolean done = inner.run();
            if (first[0] && !done) counter[0]++;
            first[0] = false;
            return done;
        };
    }

    /** One craft round; a no-op when there is nothing left to craft in that direction. */
    private Step craftRound(boolean up, String mode, int inId, int blId, int rid, int[] done) {
        return new Step() {
            int phase;
            final int[] base = {0};
            long t;
            int made0;
            @Override public boolean run() {
                switch (phase) {
                    case 0 -> {
                        if (openContainerId() == 0) return true;
                        snapshot();
                        int src = up ? inId : blId;
                        List<Integer> slots = windowSlotsOf(src);
                        int total = 0;
                        for (int s : slots) total += shadow[s].getAmount();
                        if (up ? total < 9 : total < 1) return true;
                        made0 = countInv(up ? blId : inId);
                        t = System.nanoTime();
                        base[0] = up || mode.equals("recipe") ? inGrid.get() : inContent.get();
                        switch (mode) {
                            case "recipe" -> send(new ServerboundPlaceRecipePacket(cid(), rid, true));
                            case "stack" -> {
                                if (up) {
                                    if (slots.size() < 9) {           // not 9 stacks: fall back to one drag
                                        clickLeft(slots.get(0));
                                        clickSpread(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9));
                                        if (!empty(shadowCursor)) clickLeft(slots.get(0));
                                    } else {
                                        for (int g = 1; g <= 9; g++) { clickLeft(slots.get(g - 1)); clickLeft(g); }
                                    }
                                } else {
                                    clickLeft(slots.get(0));
                                    clickLeft(1);
                                }
                            }
                            default -> {                              // drag
                                clickLeft(slots.get(0));
                                if (up) clickSpread(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9));
                                else clickLeft(1);
                                if (!empty(shadowCursor)) clickLeft(slots.get(0));
                            }
                        }
                        phase = mode.equals("recipe") ? 1 : 2;
                        return false;
                    }
                    case 1 -> {                                       // wait for the server to fill the grid
                        Container c = openContainer();
                        boolean filled = c != null && !empty(c.getItemStack(0));
                        if (!filled && (System.nanoTime() - t) / 1_000_000L < 2000) return false;
                        phase = 2;
                        return false;
                    }
                    case 2 -> {
                        base[0] = inContent.get();
                        clickShiftUnpredicted(0);
                        t = System.nanoTime();
                        phase = 3;
                        return false;
                    }
                    case 3 -> {
                        if (inContent.get() <= base[0] && (System.nanoTime() - t) / 1_000_000L < 2000) return false;
                        phase = 4;
                        return false;
                    }
                    case 4 -> {
                        // leftovers in the grid go back
                        snapshot();
                        boolean any = false;
                        for (int g = 1; g <= 9; g++) if (!empty(shadow[g])) { clickShift(g); any = true; }
                        done[0] += countInv(up ? blId : inId) - made0;
                        phase = any ? 5 : 6;
                        t = tick;
                        return false;
                    }
                    case 5 -> {
                        if (tick - t < 3) return false;
                        phase = 6;
                        return false;
                    }
                    default -> { return true; }
                }
            }
        };
    }
}
