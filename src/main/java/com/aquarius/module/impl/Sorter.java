package com.aquarius.module.impl;

import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.player.World;
import com.aquarius.feature.sorter.ItemGroups;
import com.aquarius.feature.sorter.SortLabel;
import com.aquarius.feature.sorter.SortLabel.Kind;
import com.aquarius.feature.trader.BookSigns;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.util.config.Config;
import com.github.rfresh2.EventConsumer;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;
import org.geysermc.mcprotocollib.protocol.data.game.entity.object.Direction;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static com.aquarius.Globals.*;
import static com.github.rfresh2.EventConsumer.of;

/** Puts what the bot carries, what lies on the floor and what is in the "to be sorted" chests where it belongs. */
public class Sorter extends AbstractFieldModule implements Job {
    private enum State { IDLE, PICK, COLLECT, SCAN, PUT, FETCH }

    private enum Open { WAIT, YES, NO }

    private static final long REMEMBER_MS = 60 * 60_000L;
    private static final int MAX_WALK_TICKS = 1800;
    private static final int COLLECT_TICKS = 6000;
    private static final int FREE_SLOTS = 1;

    public static final class Chest {
        public final BlockPos pos;
        public final @Nullable SortLabel label;
        /** Slots per kind of item, or null while the bot has not looked inside. */
        private @Nullable Map<String, Integer> inside;
        private boolean unusable, drained, fresh;

        private Chest(BlockPos pos, @Nullable SortLabel label) {
            this.pos = pos;
            this.label = label;
        }

        private boolean is(Kind kind) { return label != null && label.kind() == kind; }
    }

    private record Seen(long at, Map<String, Integer> inside) {}

    private final Map<BlockPos, Seen> memory = new ConcurrentHashMap<>();
    private List<Chest> chests = List.of();
    private final List<ItemStack> kept = new ArrayList<>();
    private final Set<String> full = new HashSet<>();
    private final Map<String, Chest> cameFrom = new HashMap<>();
    private final Set<Integer> unreachableItems = new HashSet<>();
    private final Set<BlockPos> used = new HashSet<>();
    /** Stays in the "to be sorted" chests: there is no place for it. */
    private final Set<String> left = new TreeSet<>();

    private State state = State.IDLE;
    private @Nullable Chest at;
    private int step, timer, attempts, waited, idle;
    private int lastSlot, lastAmount, repeats, before;
    private int collectTicks, itemId;
    private int moved;
    private String result = "idle";
    private @Nullable BlockPos home;

    private static Config.Client.Extra.Sorter cfg() { return CONFIG.client.extra.sorter; }

    @Override
    public String jobName() { return "Sorter"; }

    @Override
    public boolean enabledSetting() { return cfg().enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, e -> onTick()),
            of(ClientBotTick.Starting.class, e -> { if (state != State.IDLE) begin(); })
        );
    }

    @Override
    public void onEnable() {
        kept.clear();
        moved = 0;
        used.clear();
        collectTicks = 0;
        home = null;
        begin();
    }

    /** Also after a reconnect: what the bot keeps for itself was decided at the start. */
    private void begin() {
        chests = List.of();
        full.clear();
        cameFrom.clear();
        unreachableItems.clear();
        left.clear();
        result = "looking at the chests";
        setBreakingAllowed(false);
        setPlacingAllowed(false);
        go(State.PICK);
        timer = 20;
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        restorePlacing();
        state = State.IDLE;
    }

    private void go(State s) {
        state = s;
        step = 0;
        timer = 0;
        attempts = 0;
        waited = 0;
        idle = 0;
        lastSlot = -1;
        repeats = 0;
    }

    private void end(boolean ok, String why) {
        if (openContainerId() != 0) closeContainer();
        result = why;
        if (ok) Jobs.finished(this, why, tally());
        else Jobs.failed(this, why, tally());
        cfg().enabled = false;
        syncEnabledFromConfig();
    }

    private String tally() {
        return moved == 0 ? "" : moved + (moved == 1 ? " item into " : " items into ") + used.size() + (used.size() == 1 ? " chest" : " chests");
    }

    private void onTick() {
        if (state == State.IDLE || notReady()) return;
        if (state == State.COLLECT) collectTicks++;
        if (openContainerId() != 0) {
            if (BARITONE.isActive()) BARITONE.stop();
            if (!standStill()) return;
        }
        if (timer > 0) { timer--; return; }
        if (inventoryBusy()) return;
        switch (state) {
            case PICK -> pick();
            case COLLECT -> collect();
            case SCAN -> scan();
            case PUT -> put();
            case FETCH -> fetch();
            default -> { }
        }
    }

    // ---- the room ----

    /** The chests in range, with what their signs, item frames and the user's own rules say. */
    public List<Chest> room() {
        var cfg = cfg();
        var center = home != null ? home : playerFeet();
        var labels = new HashMap<BlockPos, SortLabel>();
        for (var s : BookSigns.signs(cfg.radius + 24)) {
            var front = SortLabel.parse(s.front());
            var label = front != null && front.kind() != Kind.UNKNOWN ? front : SortLabel.parse(s.back());
            if (label == null) label = front;
            if (label != null) labels.merge(LitematicaSupply.canonical(s.on()), label, Sorter::better);
        }
        for (Entity e : CACHE.getEntityCache().snapshot()) {
            if (e.getEntityType() != EntityType.ITEM_FRAME && e.getEntityType() != EntityType.GLOW_ITEM_FRAME) continue;
            var item = itemName(e.getMetadataValue(8, MetadataTypes.ITEM, ItemStack.class));
            if (item == null || !(e.getObjectData() instanceof Direction d)) continue;
            var on = LitematicaSupply.canonical(behind(floor(e.getX()), floor(e.getY()), floor(e.getZ()), d));
            labels.merge(on, SortLabel.of(item), Sorter::better);
        }
        cfg.chests.forEach((where, text) -> {
            var p = pos(where);
            var label = SortLabel.parse(text);
            if (p != null && label != null) labels.put(LitematicaSupply.canonical(p), label);
        });
        var out = new LinkedHashMap<BlockPos, Chest>();
        int r = cfg.radius;
        for (int x = center.x() - r; x <= center.x() + r; x++) for (int z = center.z() - r; z <= center.z() + r; z++) {
            if (!World.isChunkLoadedBlockPos(x, z)) continue;
            for (int y = center.y() - cfg.bandDown; y <= center.y() + cfg.bandUp; y++) {
                var name = World.getBlock(x, y, z).name();
                boolean shulker = name.endsWith("shulker_box");
                if (!shulker && !isContainerBlockName(name)) continue;
                var p = LitematicaSupply.canonical(new BlockPos(x, y, z));
                var label = labels.get(p);
                if (shulker && label == null || label != null && label.kind() == Kind.PRIVATE) continue;
                out.computeIfAbsent(p, q -> new Chest(q, label));
            }
        }
        return new ArrayList<>(out.values());
    }

    private static SortLabel better(SortLabel a, SortLabel b) {
        if (a.kind() == Kind.PRIVATE || b.kind() == Kind.UNKNOWN) return a;
        if (b.kind() == Kind.PRIVATE || a.kind() == Kind.UNKNOWN) return b;
        if (a.kind() != Kind.ITEMS || b.kind() != Kind.ITEMS) return a.kind() == Kind.ITEMS ? b : a;
        var both = new ArrayList<>(a.wants());
        both.addAll(b.wants());
        return new SortLabel(Kind.ITEMS, both);
    }

    private static int floor(double d) { return (int) Math.floor(d); }

    private static BlockPos behind(int x, int y, int z, Direction facing) {
        return switch (facing) {
            case DOWN -> new BlockPos(x, y + 1, z);
            case UP -> new BlockPos(x, y - 1, z);
            case NORTH -> new BlockPos(x, y, z + 1);
            case SOUTH -> new BlockPos(x, y, z - 1);
            case WEST -> new BlockPos(x + 1, y, z);
            case EAST -> new BlockPos(x - 1, y, z);
        };
    }

    public static @Nullable BlockPos pos(String s) {
        var p = s.trim().split(" ");
        try {
            return p.length == 3 ? new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Both halves of a double chest are one chest. */
    public static BlockPos chestAt(BlockPos p) { return LitematicaSupply.canonical(p); }

    // ---- what goes where ----

    /** The names a label can ask for, the one that says most first. */
    static List<String> names(String item, List<ItemStack> inside, Function<ItemStack, @Nullable String> nameOf) {
        if (!item.endsWith("shulker_box")) return List.of(item);
        var out = new ArrayList<String>();
        var one = only(inside, nameOf);
        out.add(one == null ? ItemGroups.EMPTY_SHULKER : ItemGroups.FULL_SHULKER);
        out.add(item);
        if (one != null && !one.isEmpty()) out.add(one);
        return out;
    }

    /** What is in there: null = nothing, "" = different items. */
    private static @Nullable String only(List<ItemStack> inside, Function<ItemStack, @Nullable String> nameOf) {
        String one = null;
        for (var s : inside) {
            var n = nameOf.apply(s);
            if (n == null) continue;
            if (one != null && !one.equals(n)) return "";
            one = n;
        }
        return one;
    }

    private List<String> names(ItemStack s) { return names(Objects.requireNonNull(itemName(s)), containerContents(s), this::realName); }

    private @Nullable String realName(@Nullable ItemStack s) { return realItem(s) ? itemName(s) : null; }

    /** Things that belong into the same chest have the same key. */
    private String key(ItemStack s) {
        var item = Objects.requireNonNull(itemName(s));
        if (!isShulkerBox(s)) return item;
        var one = only(containerContents(s), this::realName);
        return one == null ? "empty shulker" : one.isEmpty() ? "shulker of different items" : "shulker of " + one;
    }

    private boolean open(Chest c, String key) { return !c.unusable && !full.contains(c.pos + key); }

    private @Nullable Chest labelled(ItemStack s, String key) {
        var names = names(s);
        Chest best = null;
        int bestFit = 0;
        for (var c : chests) {
            if (!c.is(Kind.ITEMS) || !open(c, key)) continue;
            int fit = c.label.fit(names);
            if (fit == 0) continue;
            if (best == null || fit < bestFit || fit == bestFit && distToBot(c.pos) < distToBot(best.pos)) { best = c; bestFit = fit; }
        }
        return best;
    }

    private boolean unlabelled(Chest c) { return c.label == null || c.is(Kind.UNKNOWN); }

    private @Nullable Chest nextToLookInto() {
        if (!cfg().byContents && !cfg().fillEmpty) return null;
        var unknown = nearest(chests.stream().filter(c -> unlabelled(c) && c.inside == null && !c.unusable).toList());
        return unknown != null ? unknown : nearest(chests.stream().filter(c -> unlabelled(c) && !c.fresh && !c.unusable).toList());
    }

    private @Nullable Chest nearest(List<Chest> of) {
        Chest best = null;
        for (var c : of) if (best == null || distToBot(c.pos) < distToBot(best.pos)) best = c;
        return best;
    }

    /** Where this goes, as far as the bot knows. */
    private @Nullable Chest target(ItemStack s) {
        var key = key(s);
        var c = labelled(s, key);
        if (c != null) return c;
        c = holding(key);
        if (c != null) return c;
        c = nearest(chests.stream().filter(o -> o.is(Kind.REST) && open(o, key)).toList());
        if (c != null || !cfg().fillEmpty) return c;
        return nearest(chests.stream().filter(o -> o.label == null && o.inside != null && o.inside.isEmpty() && open(o, key)).toList());
    }

    /** The chest without a sign that holds the largest share of this. */
    private @Nullable Chest holding(String key) {
        if (!cfg().byContents) return null;
        Chest best = null;
        double most = 0;
        for (var o : chests) {
            if (!unlabelled(o) || o.inside == null || !open(o, key) || !o.inside.containsKey(key)) continue;
            double share = o.inside.get(key) / (double) o.inside.values().stream().mapToInt(Integer::intValue).sum();
            if (share > most) { most = share; best = o; }
        }
        return best;
    }

    /** What the bot remembers of a chest is enough to go there, but not to say that there is no place. */
    private boolean mustLookFurther(ItemStack s) {
        var key = key(s);
        if (labelled(s, key) != null) return false;
        var next = nextToLookInto();
        return next != null && (next.inside == null || holding(key) == null);
    }

    // ---- what the bot carries ----

    private List<ItemStack> pockets() {
        Container c = openContainerId() != 0 ? openContainer() : null;
        if (c != null && c.getSize() > 36) {
            var out = new ArrayList<ItemStack>(36);
            for (int i = c.getSize() - 36; i < c.getSize(); i++) out.add(c.getItemStack(i));
            return out;
        }
        return CACHE.getPlayerCache().getPlayerInventory().subList(9, 45);
    }

    private void decideWhatToKeep() {
        kept.clear();
        var cfg = cfg();
        var counts = new HashMap<>(cfg.keep);
        boolean food = false;
        var pockets = pockets();
        for (int k = 0; k < 36; k++) {
            var s = pockets.get((k + 27) % 36);
            if (!realItem(s)) continue;
            var name = Objects.requireNonNull(itemName(s));
            var want = counts.get(name);
            if (want != null) {
                if (want > 0) { kept.add(s); counts.put(name, want - s.getAmount()); }
                continue;
            }
            if (!cfg.keepGear) continue;
            var parts = Objects.requireNonNull(ItemRegistry.REGISTRY.get(s.getId())).components();
            boolean eat = parts.get(DataComponentTypes.FOOD) != null;
            if (parts.get(DataComponentTypes.MAX_DAMAGE) != null || !food && eat || GEAR.contains(name)) kept.add(s);
            food |= eat;
        }
    }

    private static final Set<String> GEAR = Set.of("totem_of_undying", "firework_rocket", "ender_chest");

    /** The slots (0-35, as the window shows them) that hold what is to be put away. */
    private List<Integer> loads() {
        var pockets = pockets();
        var mine = new HashSet<Integer>();
        for (var k : kept) {
            int best = -1, bestScore = 0;
            for (int i = 0; i < 36; i++) {
                var s = pockets.get(i);
                if (!realItem(s) || s.getId() != k.getId() || mine.contains(i)) continue;
                int score = 1 + (Objects.equals(s.getDataComponents(), k.getDataComponents()) ? 2 : 0) + (s.getAmount() == k.getAmount() ? 1 : 0);
                if (score > bestScore) { bestScore = score; best = i; }
            }
            if (best != -1) mine.add(best);
        }
        var out = new ArrayList<Integer>();
        for (int i = 0; i < 36; i++) if (realItem(pockets.get(i)) && !mine.contains(i)) out.add(i);
        return out;
    }

    private int free() {
        int n = 0;
        for (var s : pockets()) if (!realItem(s)) n++;
        return n;
    }

    // ---- the steps ----

    private void pick() {
        if (openContainerId() != 0) { closeContainer(); timer = 5; return; }
        if (chests.isEmpty()) {
            if (home == null) { home = playerFeet(); decideWhatToKeep(); }
            chests = room();
            if (chests.isEmpty()) { end(false, "no chests within " + cfg().radius + " blocks"); return; }
            long now = System.currentTimeMillis();
            for (var c : chests) {
                var seen = memory.get(c.pos);
                if (seen != null && now - seen.at < REMEMBER_MS) c.inside = new HashMap<>(seen.inside);
            }
            info("{} chests in range, {} with a label", chests.size(), chests.stream().filter(c -> c.label != null && !c.is(Kind.UNKNOWN)).count());
        }
        if (free() > 0 && nextItem() != null) { go(State.COLLECT); return; }
        var loads = loads();
        var pockets = pockets();
        var goals = new ArrayList<Chest>();
        for (int i : loads) {
            var s = pockets.get(i);
            if (mustLookFurther(s)) { go(State.SCAN); return; }
            var t = target(s);
            if (t == null) t = back(s);
            if (t != null) goals.add(t);
        }
        if (!goals.isEmpty()) { at = nearest(goals); go(State.PUT); return; }
        var in = nearest(chests.stream().filter(c -> c.is(Kind.INPUT) && !c.drained && !c.unusable).toList());
        if (in != null && free() > FREE_SLOTS) { at = in; go(State.FETCH); return; }
        if (in != null) { end(false, "the inventory is full" + (loads.isEmpty() ? " of things the bot keeps" : ": " + noPlace(loads))); return; }
        if (!loads.isEmpty()) { end(false, noPlace(loads)); return; }
        if (!left.isEmpty()) { end(false, "no place for " + String.join(", ", left)); return; }
        end(true, moved > 0 ? "everything is put away" : "nothing to put away");
    }

    /** From a "to be sorted" chest and without a place: back into it. */
    private @Nullable Chest back(ItemStack s) {
        var key = key(s);
        var c = cameFrom.get(key);
        return c != null && open(c, key) ? c : null;
    }

    private String noPlace(List<Integer> loads) {
        var pockets = pockets();
        var sums = new TreeMap<String, Integer>();
        boolean anyFull = false;
        for (int i : loads) {
            var s = pockets.get(i);
            var key = key(s);
            sums.merge(key.replace('_', ' '), s.getAmount(), Integer::sum);
            for (var c : chests) anyFull |= full.contains(c.pos + key);
        }
        var list = sums.entrySet().stream().limit(6).map(e -> e.getValue() + " " + e.getKey()).toList();
        return (anyFull ? "no room for " : "no chest for ") + String.join(", ", list) + (sums.size() > 6 ? " and " + (sums.size() - 6) + " more" : "");
    }

    private Open opening(Chest c) {
        if (step == 0) {
            if (openContainerId() != 0) { closeContainer(); timer = 5; return Open.WAIT; }
            if (BARITONE.isActive()) BARITONE.stop();
            open(c.pos);
            step = 1;
            idle = 0;
            return Open.WAIT;
        }
        var w = openContainer();
        if (openContainerId() != 0 && w != null && w.getSize() > 36) {
            if (BARITONE.isActive()) BARITONE.stop();
            if (step == 1) { step = 2; timer = Math.max(2, cfg().settleTicks / 2); return Open.WAIT; }
            return Open.YES;
        }
        if (step == 2) { step = 0; return Open.WAIT; }      // closed under our hands
        if (BARITONE.isActive() && ++waited < MAX_WALK_TICKS) { idle = 0; return Open.WAIT; }
        if (++idle < cfg().settleTicks * 3) return Open.WAIT;
        step = 0;
        if (++attempts < 3 && waited < MAX_WALK_TICKS) return Open.WAIT;
        if (BARITONE.isActive()) BARITONE.stop();
        c.unusable = true;
        info("Can't open the chest at {}", c.pos);
        return Open.NO;
    }

    private void remember(Chest c) {
        Container w = openContainer();
        if (w == null) return;
        var inside = new HashMap<String, Integer>();
        for (int i = 0; i < w.getSize() - 36; i++) if (realItem(w.getItemStack(i))) inside.merge(key(w.getItemStack(i)), 1, Integer::sum);
        c.inside = inside;
        c.fresh = true;
        memory.put(c.pos, new Seen(System.currentTimeMillis(), inside));
    }

    private void scan() {
        if (step == 0 && openContainerId() == 0) {
            at = nextToLookInto();
            if (at == null) { go(State.PICK); return; }
            result = "looking into the chests";
        }
        if (at == null) { go(State.PICK); return; }
        switch (opening(at)) {
            case WAIT -> { }
            case NO -> go(State.PICK);
            case YES -> { remember(at); closeContainer(); go(State.PICK); timer = 5; }
        }
    }

    private void put() {
        if (at == null) { go(State.PICK); return; }
        switch (opening(at)) {
            case WAIT -> { return; }
            case NO -> { go(State.PICK); return; }
            case YES -> { }
        }
        Container w = openContainer();
        if (w == null) return;
        if (step == 2) { step = 3; remember(at); before = carried(); result = "putting things away"; }
        for (int i : loads()) {
            var s = pockets().get(i);
            var t = target(s);
            if (t == null) t = back(s);
            if (t != at) continue;
            var key = key(s);
            if (!takes(w, s) || stuck(i, s)) { full.add(at.pos + key); lastSlot = -1; continue; }
            shiftClick(w, w.getSize() - 36 + i);
            timer = cfg().clickDelayTicks;
            step = 3;
            return;
        }
        if (step == 3) { step = 4; timer = cfg().settleTicks; return; }      // the server may still put something back
        int gone = before - carried();
        if (gone > 0 && !at.is(Kind.INPUT)) { moved += gone; used.add(at.pos); }
        remember(at);
        closeContainer();
        go(State.PICK);
        timer = 5;
    }

    private int carried() { return pockets().stream().filter(this::realItem).mapToInt(ItemStack::getAmount).sum(); }

    private boolean stuck(int slot, ItemStack s) {
        if (slot == lastSlot && s.getAmount() == lastAmount) return ++repeats >= 5;
        lastSlot = slot;
        lastAmount = s.getAmount();
        repeats = 0;
        return false;
    }

    private boolean takes(Container w, ItemStack s) {
        int max = Objects.requireNonNull(ItemRegistry.REGISTRY.get(s.getId())).stackSize();
        for (int i = 0; i < w.getSize() - 36; i++) {
            var o = w.getItemStack(i);
            if (!realItem(o)) return !(isShulkerBox(s) && at != null && isShulkerBlockAt(at.pos));
            if (o.getId() == s.getId() && o.getAmount() < max && Objects.equals(o.getDataComponents(), s.getDataComponents())) return true;
        }
        return false;
    }

    private void fetch() {
        if (at == null) { go(State.PICK); return; }
        switch (opening(at)) {
            case WAIT -> { return; }
            case NO -> { go(State.PICK); return; }
            case YES -> { }
        }
        Container w = openContainer();
        if (w == null) return;
        if (step == 2) { step = 3; before = 0; result = "taking out what is to be sorted"; }
        int from = -1;
        boolean more = false;
        for (int i = 0; i < w.getSize() - 36; i++) {
            var s = w.getItemStack(i);
            if (!realItem(s)) continue;
            if (mustLookFurther(s)) { closeContainer(); go(State.SCAN); timer = 5; return; }
            if (target(s) == null) { left.add(key(s).replace('_', ' ')); continue; }
            more = true;
            if (from == -1) from = i;
        }
        if (!more) at.drained = true;
        if (from != -1 && free() > FREE_SLOTS) {
            var s = w.getItemStack(from);
            if (stuck(from, s)) { end(false, "can't take " + itemName(s) + " out of the chest at " + at.pos); return; }
            cameFrom.put(key(s), at);
            take(w, from, s);
            timer = cfg().clickDelayTicks;
            return;
        }
        closeContainer();
        go(State.PICK);
        timer = 5;
    }

    /** Into a slot of its own if it would top up a stack that the bot keeps. */
    private void take(Container w, int from, ItemStack s) {
        boolean mixes = kept.stream().anyMatch(k -> k.getId() == s.getId());
        int to = findEmptyPlayerWindowSlot(w);
        if (!mixes || to == -1) { shiftClick(w, from); return; }
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).priority(ACTION_PRIORITY).actions(
            new ClickItem(w.getContainerId(), from, ClickItemAction.LEFT_CLICK),
            new ClickItem(w.getContainerId(), to, ClickItemAction.LEFT_CLICK)).build());
    }

    private @Nullable Entity nextItem() {
        int r = cfg().collectRadius;
        if (r <= 0 || home == null || collectTicks > COLLECT_TICKS) return null;
        Entity best = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : CACHE.getEntityCache().snapshot()) {
            if (e.getEntityType() != EntityType.ITEM || unreachableItems.contains(e.getEntityId())) continue;
            if (Math.abs(e.getX() - home.x()) > r || Math.abs(e.getZ() - home.z()) > r || e.getY() < home.y() - cfg().bandDown || e.getY() > home.y() + cfg().bandUp) continue;
            double d = distToBot(new BlockPos(floor(e.getX()), floor(e.getY()), floor(e.getZ())));
            if (d < bestD) { bestD = d; best = e; }
        }
        return best;
    }

    private void collect() {
        var e = itemId != 0 && step == 1 ? CACHE.getEntityCache().get(itemId) : null;
        if (step == 1 && e != null) {
            boolean walking = BARITONE.isActive();
            if (!walking) idle++;
            if (++waited < 600 && idle < 40 && free() > 0) return;
            unreachableItems.add(itemId);
        }
        if (BARITONE.isActive()) BARITONE.stop();
        itemId = 0;
        go(State.COLLECT);
        var next = free() > 0 ? nextItem() : null;
        if (next == null) { go(State.PICK); return; }
        result = "picking up items";
        itemId = next.getEntityId();
        BARITONE.pathTo(new GoalNear(floor(next.getX()), floor(next.getY()), floor(next.getZ()), 0));
        step = 1;
    }

    // ---- for the command and the dashboard ----

    public String statusLine() {
        return state == State.IDLE ? result : result + (moved > 0 ? ", " + tally() + " so far" : "");
    }

    public Map<String, Object> statusJson() {
        var m = new LinkedHashMap<String, Object>();
        m.put("running", state != State.IDLE);
        m.put("text", statusLine());
        var list = new ArrayList<Map<String, Object>>();
        try {
            if (CACHE.getPlayerCache().isAlive() && !notReady()) for (var c : room()) {
                var o = new LinkedHashMap<String, Object>();
                o.put("pos", List.of(c.pos.x(), c.pos.y(), c.pos.z()));
                o.put("kind", c.label == null ? "none" : c.label.kind().name().toLowerCase());
                if (c.label != null) o.put("label", c.label.text());
                var rule = cfg().chests.get(c.pos.x() + " " + c.pos.y() + " " + c.pos.z());
                if (rule != null) o.put("rule", rule);
                var seen = memory.get(c.pos);
                if (seen != null) o.put("inside", seen.inside.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(4).map(e -> e.getKey().replace('_', ' ')).toList());
                list.add(o);
            }
        } catch (RuntimeException e) {
            debug("Can't list the chests", e);
        }
        m.put("chests", list);
        m.put("groups", ItemGroups.names());
        return m;
    }
}
