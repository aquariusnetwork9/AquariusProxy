package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.ClickItem;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.actions.ShiftClick;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ShiftClickItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INVENTORY;

public class BundleMaker extends AbstractFieldModule implements Job {

    private enum State { IDLE, WORK, RESTOCK, DEPOSIT, RETURN }

    private State state = State.IDLE;
    private int step, timer, attempts, stalls;
    private @Nullable GoalNear pathGoal;
    private final List<ItemStack> own = new ArrayList<>();
    private int crafted, holders, rounds, deposited, startBundles;
    private boolean finalPass, gotSupplies;
    private int restockIdx, startDye;
    private int lastSig;
    private String result = "idle";
    private boolean paused, complete;

    @Override
    public String jobName() { return "Bundle Maker"; }

    @Override
    public boolean enabledSetting() { return CONFIG.client.extra.bundleMaker.enabled; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(of(ClientBotTick.class, this::onTick));
    }

    private static com.aquarius.util.config.Config.Client.Extra.BundleMaker cfg() { return CONFIG.client.extra.bundleMaker; }

    @Override
    public void onEnable() {
        paused = false; complete = false; finalPass = false;
        crafted = 0; holders = 0; rounds = 0; deposited = 0; stalls = 0; lastSig = 0;
        own.clear();
        var cfg = cfg();
        if (cfg.automate && (!cfg.leatherSet || !cfg.stringSet || !cfg.outputSet)) { finish("set the leather, string and output chests first (.bundlemaker leather/string/output here)", false); return; }
        if (cfg.automate && !cfg.dyeColor.isEmpty() && !cfg.dyeSet && countItem(this::isDye) == 0) { finish("dyeing is on: set the dye chest (.bundlemaker dyechest here) or carry dye", false); return; }
        for (int i = 9; i <= 44; i++) {
            ItemStack s = CACHE.getPlayerCache().getPlayerInventory().get(i);
            if (isBundle(s)) own.add(s);
        }
        startBundles = own.size();
        startDye = countItem(this::isDye);
        setBreakingAllowed(false);
        result = "working";
        go(cfg.automate ? State.RESTOCK : State.WORK);
        info("BundleMaker: started ({}).", cfg.automate ? "automated, chests" : "inventory only");
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        state = State.IDLE;
    }

    private void go(State s) { state = s; step = 0; timer = 0; attempts = 0; restockIdx = 0; }

    private void finish(String why) { finish(why, true); }

    private void finish(String why, boolean ok) {
        if (BARITONE.isActive()) BARITONE.stop();
        if (openContainerId() != 0) closeContainer();
        restoreBreaking();
        complete = true;
        state = State.IDLE;
        result = why;
        if (ok) Jobs.finished(this, why, tally());
        else Jobs.failed(this, why, tally());
        cfg().enabled = false;
        syncEnabledFromConfig();
    }

    private void abort(String why) {
        if (BARITONE.isActive()) BARITONE.stop();
        restoreBreaking();
        paused = true;
        state = State.IDLE;
        result = "paused: " + why;
        Jobs.failed(this, why, tally());
    }

    private String tally() {
        return crafted + " bundles crafted, " + holders + " holders filled"
            + (cfg().automate ? ", " + deposited + " stacks deposited in " + rounds + " rounds" : "");
    }

    private void onTick(ClientBotTick event) {
        if (notReady() || state == State.IDLE || paused || complete) return;
        boolean still = state != State.WORK || openContainerId() != 0 || BARITONE.isActive() || standStill();
        if (timer > 0) { timer--; return; }
        if (!still) return;
        switch (state) {
            case WORK -> tickWork();
            case RESTOCK -> tickRestock();
            case DEPOSIT -> tickDeposit();
            case RETURN -> tickReturn();
            default -> { }
        }
    }

    private boolean real(@Nullable ItemStack s) {
        return s != null && s != Container.EMPTY_STACK && s.getAmount() > 0 && s.getId() != ItemRegistry.AIR.id();
    }

    private boolean isString(@Nullable ItemStack s) { return matchesName(s, "string"); }

    private boolean isLeather(@Nullable ItemStack s) { return matchesName(s, "leather"); }

    private boolean isDye(@Nullable ItemStack s) {
        String c = cfg().dyeColor;
        return !c.isEmpty() && matchesName(s, c + "_dye");
    }

    private boolean isOwn(ItemStack s, List<ItemStack> pool) {
        for (int i = 0; i < pool.size(); i++) {
            ItemStack o = pool.get(i);
            if (o.getId() == s.getId() && Objects.equals(o.getDataComponents(), s.getDataComponents())) { pool.remove(i); return true; }
        }
        return false;
    }

    private boolean eligibleColour(ItemStack s) {
        String n = itemName(s);
        if (n == null) return false;
        if (cfg().allowDyed) return true;
        if (!cfg().dyeColor.isEmpty()) return n.equals(cfg().dyeColor + "_bundle");
        return n.equals("bundle");
    }

    private int nested(ItemStack s) { return bundleContents(s).size(); }

    private boolean holdsOnlyBundles(ItemStack s) {
        for (ItemStack in : bundleContents(s)) if (!isBundle(in) || !bundleContents(in).isEmpty()) return false;
        return true;
    }

    private record Slot(int id, ItemStack stack) {}

    private List<Slot> invSlots(Container c) {
        List<Slot> l = new ArrayList<>();
        List<ItemStack> pool = new ArrayList<>(own);
        for (int i = 9; i <= 44; i++) {
            ItemStack s = c.getItemStack(i);
            if (isBundle(s) && isOwn(s, pool)) continue;
            l.add(new Slot(i, s));
        }
        return l;
    }

    private int emptySlots(Container c) {
        int n = 0;
        for (int i = 9; i <= 44; i++) if (!real(c.getItemStack(i))) n++;
        return n;
    }

    private int countIn(Container c, Predicate<ItemStack> p, int from, int to) {
        int n = 0;
        for (int i = from; i <= to; i++) { ItemStack s = c.getItemStack(i); if (real(s) && p.test(s)) n += s.getAmount(); }
        return n;
    }

    private int countItem(Predicate<ItemStack> p) {
        int n = 0;
        for (int i = 9; i <= 44; i++) { ItemStack s = CACHE.getPlayerCache().getPlayerInventory().get(i); if (real(s) && p.test(s)) n += s.getAmount(); }
        return n;
    }

    private int firstSlot(Container c, Predicate<ItemStack> p) {
        for (int i = 9; i <= 44; i++) if (real(c.getItemStack(i)) && p.test(c.getItemStack(i))) return i;
        return -1;
    }

    private String lastAct = "";
    private int rejected;

    private void submit(InventoryAction... actions) {
        var f = INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(actions)
            .actionDelayTicks(cfg().clickDelayTicks).priority(ACTION_PRIORITY).build());
        lastAct = java.util.Arrays.toString(actions);
        if (f == com.aquarius.util.RequestFuture.rejected) rejected++;
    }

    private static InventoryAction left(int slot) { return new ClickItem(0, slot, ClickItemAction.LEFT_CLICK); }

    private static InventoryAction right(int slot) { return new ClickItem(0, slot, ClickItemAction.RIGHT_CLICK); }

    private static InventoryAction shift(int slot) { return new ShiftClick(0, slot, ShiftClickItemAction.LEFT_CLICK); }

    private boolean loose(Slot s) {
        return isBundle(s.stack()) && bundleContents(s.stack()).isEmpty() && eligibleColour(s.stack());
    }

    private boolean holder(Slot s) {
        if (!isBundle(s.stack()) || !eligibleColour(s.stack())) return false;
        int n = nested(s.stack());
        return n > 0 && n < cfg().perHolder && holdsOnlyBundles(s.stack());
    }

    private boolean full(ItemStack s) {
        return isBundle(s) && nested(s) >= cfg().perHolder && holdsOnlyBundles(s);
    }

    private int signature(Container c) {
        int h = 17;
        for (int i = 0; i <= 44; i++) {
            ItemStack s = c.getItemStack(i);
            h = h * 31 + (real(s) ? s.getId() * 97 + s.getAmount() + nested(s) * 7 : 0);
        }
        return h;
    }

    private void tickWork() {
        var cfg = cfg();
        if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
        if (BARITONE.isActive()) BARITONE.stop();
        if (inventoryBusy()) return;
        Container c = openContainer();
        if (c == null) return;

        int sig = signature(c);
        if (sig == lastSig && attempts > 0) {
            if (++stalls >= 4) { abort("the inventory stopped changing after my clicks"); return; }
        } else if (sig != lastSig) stalls = 0;
        lastSig = sig;

        ItemStack cursor = mouseStack();
        if (real(cursor)) {
            int home = -1;
            for (int i = 9; i <= 44; i++) if (!real(c.getItemStack(i))) { home = i; break; }
            if (home == -1) { abort("inventory full with an item on the cursor"); return; }
            submit(left(home)); attempts = 1; timer = cfg.settleTicks; return;
        }

        boolean dyeing = !cfg.dyeColor.isEmpty();
        List<Slot> inv = invSlots(c);
        int empty = emptySlots(c);
        ItemStack res = c.getItemStack(0), g1 = c.getItemStack(1), g2 = c.getItemStack(2), g3 = c.getItemStack(3), g4 = c.getItemStack(4);

        int stringAll = countIn(c, this::isString, 1, 44), leatherAll = countIn(c, this::isLeather, 1, 44);
        boolean canCraft = cfg.craft && stringAll > 0 && leatherAll > 0 && empty > (dyeing ? 2 : 0);

        boolean plainLoose = dyeing && (inv.stream().anyMatch(s -> matchesName(s.stack(), "bundle") && bundleContents(s.stack()).isEmpty())
            || (matchesName(g1, "bundle") && bundleContents(g1).isEmpty()));
        boolean dyeAvail = dyeing && countIn(c, this::isDye, 1, 44) > 0;
        boolean dyeingNow = plainLoose && dyeAvail && !(real(g1) && isString(g1)) && !(real(g3) && isLeather(g3));

        if (canCraft && !dyeingNow) {
            for (int g : new int[]{2, 4}) if (real(c.getItemStack(g))) { submit(shift(g)); attempts = 1; timer = cfg.settleTicks; return; }
            if (real(g1) && !isString(g1)) { submit(shift(1)); attempts = 1; timer = cfg.settleTicks; return; }
            if (real(g3) && !isLeather(g3)) { submit(shift(3)); attempts = 1; timer = cfg.settleTicks; return; }
            if (!real(g1) || !real(g3)) {
                int limit = dyeing ? Math.max(1, Math.min(empty - 2, Math.min(stringAll, leatherAll))) : Integer.MAX_VALUE;
                int gridSlot = !real(g1) ? 1 : 3;
                Predicate<ItemStack> want = gridSlot == 1 ? this::isString : this::isLeather;
                int src = firstSlot(c, want);
                if (src == -1) { finishWork("out of " + (gridSlot == 1 ? "string" : "leather")); return; }
                ItemStack st = c.getItemStack(src);
                if (limit >= st.getAmount()) submit(left(src), left(gridSlot));
                else {
                    List<InventoryAction> acts = new ArrayList<>();
                    acts.add(left(src));
                    for (int i = 0; i < limit; i++) acts.add(right(gridSlot));
                    acts.add(left(src));
                    submit(acts.toArray(new InventoryAction[0]));
                }
                attempts = 1; timer = cfg.settleTicks; return;
            }
            if (real(res) && matchesName(res, "bundle")) {
                submit(shift(0));
                crafted += Math.min(empty, Math.min(g1.getAmount(), g3.getAmount()));
                attempts = 1; timer = cfg.settleTicks; return;
            }
            if (++attempts > 8) { abort("the grid shows no bundle for string + leather"); return; }
            timer = cfg.settleTicks; return;
        }

        if (dyeingNow || (plainLoose && dyeAvail)) {
            if (real(g1) && matchesName(g1, "bundle") && real(g2) && isDye(g2) && real(res) && matchesName(res, cfg.dyeColor + "_bundle")) {
                submit(shift(0)); attempts = 1; timer = cfg.settleTicks; return;
            }
            for (int g = 1; g <= 4; g++) {
                ItemStack st = c.getItemStack(g);
                if (!real(st)) continue;
                if (g == 1 && matchesName(st, "bundle") && bundleContents(st).isEmpty()) continue;
                if (g == 2 && isDye(st)) continue;
                submit(shift(g)); attempts = 1; timer = cfg.settleTicks; return;
            }
            if (!real(g2)) {
                int d = firstSlot(c, this::isDye);
                if (d == -1) { finishWork("out of " + cfg.dyeColor + " dye"); return; }
                submit(left(d), left(2)); attempts = 1; timer = cfg.settleTicks; return;
            }
            if (!real(g1)) {
                Slot b = inv.stream().filter(s -> matchesName(s.stack(), "bundle") && bundleContents(s.stack()).isEmpty()).findFirst().orElse(null);
                if (b != null) { submit(left(b.id()), left(1)); attempts = 1; timer = cfg.settleTicks; return; }
            }
            if (++attempts > 8) { abort("the grid shows no dyed bundle"); return; }
            timer = cfg.settleTicks; return;
        }

        if (cfg.pack) {
            List<Slot> looseL = inv.stream().filter(this::loose)
                .sorted(Comparator.comparing((Slot s) -> s.id() >= 36)).toList();
            Slot h = inv.stream().filter(this::holder)
                .max(Comparator.comparingInt((Slot s) -> nested(s.stack())).thenComparing(s -> s.id() < 36)).orElse(null);
            if (h != null && !looseL.isEmpty()) { pack(h, looseL); return; }
            if (h == null && looseL.size() >= 2) {
                Slot first = looseL.stream().filter(s -> s.id() < 36).findFirst().orElse(looseL.get(0));
                List<Slot> rest = new ArrayList<>(looseL);
                rest.remove(first);
                pack(first, rest);
                return;
            }
        }

        for (int g = 1; g <= 4; g++) if (real(c.getItemStack(g))) {
            if (empty == 0) { abort("inventory is full and the grid still holds items"); return; }
            submit(shift(g)); attempts = 1; timer = cfg.settleTicks; return;
        }
        finishWork(!cfg.craft || stringAll == 0 || leatherAll == 0 ? "out of string or leather" : empty == 0 ? "inventory is full" : "nothing left to do");
    }

    private void pack(Slot holder, List<Slot> loose) {
        var cfg = cfg();
        int room = cfg.perHolder - nested(holder.stack());
        int take = Math.min(room, loose.size());
        List<InventoryAction> acts = new ArrayList<>();
        acts.add(left(holder.id()));
        for (int i = 0; i < take; i++) acts.add(left(loose.get(i).id()));
        acts.add(left(holder.id()));
        submit(acts.toArray(new InventoryAction[0]));
        if (nested(holder.stack()) + take >= cfg.perHolder) holders++;
        attempts = 1;
        timer = cfg.settleTicks;
    }

    private boolean madeAny() { return crafted > 0 || holders > 0 || deposited > 0; }

    private void finishWork(String why) {
        if (!cfg().automate) { finish(why, why.startsWith("out of") ? madeAny() : why.equals("nothing left to do")); return; }
        go(State.DEPOSIT);
    }

    private @Nullable BlockPos leatherPos() { return cfg().leatherSet ? new BlockPos(cfg().leatherX, cfg().leatherY, cfg().leatherZ) : null; }
    private @Nullable BlockPos stringPos() { return cfg().stringSet ? new BlockPos(cfg().stringX, cfg().stringY, cfg().stringZ) : null; }
    private @Nullable BlockPos dyePos() { return cfg().dyeSet ? new BlockPos(cfg().dyeX, cfg().dyeY, cfg().dyeZ) : null; }
    private @Nullable BlockPos outputPos() { return cfg().outputSet ? new BlockPos(cfg().outputX, cfg().outputY, cfg().outputZ) : null; }

    private boolean openAt(BlockPos p) {
        var cfg = cfg();
        if (step == 0) {
            if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return false; }
            if (!arrivedAt(new GoalNear(p, REACH_RANGE_SQ))) { pathGoal = pathToNear(p); timer = cfg.actionDelayTicks; return false; }
            if (BARITONE.isActive()) BARITONE.stop();
            open(p); timer = cfg.settleTicks; step = 1; attempts = 0; return false;
        }
        if (openContainerId() == 0) {
            if (++attempts >= 6) { abort("the chest at " + p + " wouldn't open"); return false; }
            open(p); timer = cfg.settleTicks; return false;
        }
        return !inventoryBusy();
    }

    private void tickRestock() {
        var cfg = cfg();
        List<BlockPos> stops = new ArrayList<>();
        stops.add(leatherPos());
        if (!Objects.equals(stringPos(), leatherPos())) stops.add(stringPos());
        boolean dyeing = !cfg.dyeColor.isEmpty();
        if (dyeing && dyePos() != null && !stops.contains(dyePos())) stops.add(dyePos());
        if (restockIdx == 0 && step == 0 && attempts == 0) gotSupplies = false;
        if (restockIdx >= stops.size()) {
            if (openContainerId() != 0) { closeContainer(); timer = cfg.actionDelayTicks; return; }
            boolean have = countItem(this::isString) > 0 && countItem(this::isLeather) > 0;
            if (!have) {
                if (finalPass) {
                    if (dyePos() != null && countItem(this::isDye) > startDye) { go(State.RETURN); return; }
                    finish("supplies ran out after " + rounds + " rounds", madeAny()); return;
                }
                finalPass = true;
                go(State.DEPOSIT);
                return;
            }
            rounds++;
            go(State.WORK);
            return;
        }
        BlockPos p = stops.get(restockIdx);
        if (!openAt(p)) return;
        Container c = openContainer();
        if (c == null) return;
        int chest = Math.max(0, c.getSize() - 36);
        int size = c.getSize();
        int free = 0;
        for (int i = chest; i < size; i++) if (!real(c.getItemStack(i))) free++;
        int stringHave = 0, leatherHave = 0, dyeHave = 0;
        for (int i = chest; i < size; i++) {
            ItemStack s = c.getItemStack(i);
            if (isString(s)) stringHave++;
            if (isLeather(s)) leatherHave++;
            if (isDye(s)) dyeHave += s.getAmount();
        }
        int trip = Math.max(1, cfg.stacksPerTrip);
        int need = 64 * trip;
        for (int i = 0; i < chest && free > 2; i++) {
            ItemStack s = c.getItemStack(i);
            boolean take = (p.equals(leatherPos()) && isLeather(s) && leatherHave < trip)
                || (p.equals(stringPos()) && isString(s) && stringHave < trip)
                || (dyeing && isDye(s) && dyeHave < need);
            if (!take) continue;
            shiftClick(c, i);
            gotSupplies = true;
            timer = cfg.settleTicks;
            return;
        }
        closeContainer();
        restockIdx++; step = 0; attempts = 0;
        timer = cfg.actionDelayTicks;
    }

    private void tickDeposit() {
        var cfg = cfg();
        BlockPos out = outputPos();
        if (out == null) { finish("no output chest", false); return; }
        if (!openAt(out)) return;
        Container c = openContainer();
        if (c == null) return;
        int chest = Math.max(0, c.getSize() - 36);
        int size = c.getSize();
        List<ItemStack> pool = new ArrayList<>(own);
        for (int i = chest; i < size; i++) {
            ItemStack s = c.getItemStack(i);
            if (!isBundle(s) || isOwn(s, pool)) continue;
            boolean go = full(s) || (finalPass && eligibleColour(s) && (bundleContents(s).isEmpty() || holdsOnlyBundles(s)));
            if (!go) continue;
            boolean room = false;
            for (int j = 0; j < chest; j++) if (!real(c.getItemStack(j))) { room = true; break; }
            if (!room) { closeContainer(); finish("the output chest is full", false); return; }
            shiftClick(c, i);
            deposited++;
            timer = cfg.settleTicks;
            return;
        }
        closeContainer();
        if (finalPass) {
            boolean have = countItem(this::isString) > 0 && countItem(this::isLeather) > 0;
            if (!have) { go(State.RESTOCK); return; }
        }
        go(State.RESTOCK);
    }

    private void tickReturn() {
        BlockPos p = dyePos();
        if (p == null) { finish("supplies ran out after " + rounds + " rounds", madeAny()); return; }
        if (!openAt(p)) return;
        Container c = openContainer();
        if (c == null) return;
        int chest = Math.max(0, c.getSize() - 36);
        if (countIn(c, this::isDye, chest, c.getSize() - 1) > startDye) {
            for (int i = chest; i < c.getSize(); i++) {
                ItemStack s = c.getItemStack(i);
                if (!isDye(s)) continue;
                boolean room = false;
                for (int j = 0; j < chest; j++) { ItemStack w = c.getItemStack(j); if (!real(w) || (isDye(w) && w.getAmount() < 64)) { room = true; break; } }
                if (!room) break;
                shiftClick(c, i);
                timer = cfg().settleTicks;
                return;
            }
        }
        closeContainer();
        finish("supplies ran out after " + rounds + " rounds", madeAny());
    }

    private String gridText() {
        Container c = openContainerId() == 0 ? openContainer() : null;
        if (c == null) return "";
        StringBuilder sb = new StringBuilder(", grid");
        for (int i = 0; i <= 4; i++) { ItemStack st = c.getItemStack(i); sb.append(' ').append(i).append('=').append(real(st) ? itemName(st) + "x" + st.getAmount() + (isBundle(st) ? "/" + nested(st) : "") : "-"); }
        return sb.toString();
    }

    public String statusLine() {
        String base = complete || paused || state == State.IDLE ? result : state.name().toLowerCase();
        String extra = state == State.IDLE ? "" : (inventoryBusy() ? ", waiting on the inventory" : "") + (openContainerId() != 0 ? ", window " + openContainerId() : "")
            + (real(mouseStack()) ? ", cursor " + itemName(mouseStack()) : "") + (stalls > 0 ? ", stalls " + stalls : "") + (rejected > 0 ? ", rejected " + rejected : "") + (cfg().debug ? (lastAct.isEmpty() ? "" : ", last " + lastAct) + gridText() : "");
        return base + " (" + crafted + " crafted, " + holders + " holders" + (cfg().automate ? ", " + deposited + " deposited, round " + rounds : "") + extra + ")";
    }
}
