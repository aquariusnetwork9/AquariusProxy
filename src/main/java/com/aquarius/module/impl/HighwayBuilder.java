package com.aquarius.module.impl;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.MoveToHotbarSlot;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import com.aquarius.feature.pathfinder.goals.GoalBlock;
import com.aquarius.feature.pathfinder.util.ToolSet;
import com.aquarius.feature.player.ClickTarget;
import com.aquarius.feature.player.Input;
import com.aquarius.feature.player.InputRequest;
import com.aquarius.feature.player.InputRequestFuture;
import com.aquarius.feature.player.World;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.util.config.Config;
import com.github.rfresh2.EventConsumer;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.BLOCK_DATA;
import static com.aquarius.Globals.BOT;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.INPUTS;
import static com.aquarius.Globals.INVENTORY;
import static com.github.rfresh2.EventConsumer.of;

/**
 * Nether highway builder: digs a tunnel along a cardinal direction and paves an obsidian floor, sealing lava the dig
 * exposes. Obsidian comes from the inventory, then from mining ender chests (8 obsidian each), then from carried
 * shulkers, then from shulkers kept in the bot's ender chest. Design follows Meteor's and Musheor's highway builders
 * (GPL-3.0); digging and placing use the Grim-safe click rules learned on the Litematica builder.
 */
public class HighwayBuilder extends AbstractFieldModule {

    public enum Phase { IDLE, BUILD, SUPPLY, PAUSED, COMPLETE }

    private enum Kind { LAVA, CLEAR, FLOOR_DIG, FLOOR_PLACE }

    private enum Sup { NONE, FARM_BOX, FARM_UNBOX, FARM_PLACE, FARM_DIG, FARM_PICKUP, SHULKER_PLACE, SHULKER_OPEN, SHULKER_TAKE, SHULKER_CLOSE,
        SHULKER_BREAK, SHULKER_PICKUP, ECHEST_PLACE, ECHEST_OPEN, ECHEST_TAKE, ECHEST_CLOSE, ECHEST_BREAK, ECHEST_PICKUP }

    private record Job(Kind kind, BlockPos pos) {}

    private record Aim(float yaw, float pitch, @Nullable Direction face, float cx, float cy, float cz, boolean air) {
        Aim(float yaw, float pitch, @Nullable Direction face, float cx, float cy, float cz) { this(yaw, pitch, face, cx, cy, cz, false); }
    }

    private static final double EYE = 1.62;
    private static final int RECONNECT_GRACE_TICKS = 100;
    private static final int WORLD_BORDER = 29_950_000;

    private volatile Phase phase = Phase.IDLE;
    private int dx, dz, perpX, perpZ, floorY, left, right, halfW, kPerp, a0;
    private boolean diag, nesw;
    private long targetLen = Long.MAX_VALUE;
    private long frontier = 0;
    private long placed = 0, cleared = 0, skipped = 0, sealed = 0, farmed = 0;

    private @Nullable Job job;
    private int jobTicks = 0, placeWait = 0;
    private final Map<BlockPos, Integer> failures = new HashMap<>();
    private int walkTicks = 0, stuck = 0;
    private boolean walking = false;
    private int reconnectGrace = 0;
    private boolean gatesPushed = false;

    private Sup sup = Sup.NONE;
    private int supTicks = 0, supShulkers = 0;
    private @Nullable BlockPos supSpot;

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.highwayBuilder.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Starting.class, this::onStarting)
        );
    }

    private int savedFall = -1;
    private boolean recovering = false;

    private void noDrops(boolean on) {
        var pf = CONFIG.client.extra.pathfinder;
        if (on) {
            if (savedFall < 0) savedFall = pf.maxFallHeightNoWater;
            pf.maxFallHeightNoWater = 1;
        } else if (savedFall >= 0) {
            pf.maxFallHeightNoWater = savedFall;
            savedFall = -1;
        }
    }

    @Override
    public void onEnable() {
        setBreakingAllowed(false);
        setPlacingAllowed(false);
        noDrops(true);
        gatesPushed = true;
        clearJob();
        if (phase == Phase.IDLE && CONFIG.client.extra.highwayBuilder.originSet && geometry()) phase = Phase.BUILD;
        reconnectGrace = 0;
    }

    @Override
    public void onDisable() {
        if (BARITONE.isActive()) BARITONE.stop();
        if (gatesPushed) { restoreBreaking(); restorePlacing(); gatesPushed = false; }
        noDrops(false);
        recovering = false;
        clearJob();
        sup = Sup.NONE;
    }

    private void onStarting(ClientBotTick.Starting event) {
        reconnectGrace = RECONNECT_GRACE_TICKS;
        if (BARITONE.isActive()) BARITONE.stop();
        clearJob();
        sup = Sup.NONE;
        if (phase == Phase.SUPPLY) phase = Phase.BUILD;
        frontier = Math.max(0, frontier - 2);
    }

    private void clearJob() {
        job = null;
        jobTicks = 0;
        placeWait = 0;
        walking = false;
        walkTicks = 0;
    }

    // ---------------------------------------------------------------- control

    public synchronized @Nullable String start(@Nullable String dir) {
        var cfg = CONFIG.client.extra.highwayBuilder;
        if (notReady()) return "Not in-game / chunk not loaded yet.";
        if (dir != null) {
            if (resolveDir(dir) == null) return "Unknown direction '" + dir + "' (use n/s/e/w).";
            cfg.direction = canonicalDir(dir);
        }
        int[] d = resolveDir(cfg.direction);
        if (d == null) return "Unknown direction '" + cfg.direction + "'.";
        cfg.originX = (int) Math.floor(CACHE.getPlayerCache().getX()) + d[0];
        cfg.originZ = (int) Math.floor(CACHE.getPlayerCache().getZ()) + d[1];
        cfg.originY = cfg.useCurrentY ? (int) Math.floor(CACHE.getPlayerCache().getY() + 0.01) - 1 : cfg.roadY;
        cfg.originSet = true;
        geometry();
        frontier = 0;
        placed = cleared = skipped = sealed = farmed = 0;
        failures.clear();
        skippedSlices.clear();
        leftovers.clear();
        approaches.clear();
        phase = Phase.BUILD;
        cfg.enabled = true;
        syncEnabledFromConfig();
        clearJob();
        sup = Sup.NONE;
        info("Highway build started: {} from {} {} {}, {}-wide obsidian floor{}, {}-high tunnel{}.", cfg.direction,
            cfg.originX, floorY, cfg.originZ, cfg.floorWidth, cfg.guardrails ? " with guardrails" : "", cfg.clearHeight,
            cfg.targetDistance > 0 ? ", " + cfg.targetDistance + " blocks" : "");
        return null;
    }

    private boolean geometry() {
        var cfg = CONFIG.client.extra.highwayBuilder;
        int[] d = resolveDir(cfg.direction);
        if (d == null) return false;
        dx = d[0]; dz = d[1]; perpX = -dz; perpZ = dx;
        floorY = cfg.originY;
        int w = Math.max(1, cfg.floorWidth);
        left = w / 2;
        right = w % 2 == 0 ? left - 1 : left;
        halfW = (w - 1) / 2;
        diag = dx != 0 && dz != 0;
        nesw = dx == -dz;
        kPerp = nesw ? cfg.originX + cfg.originZ : cfg.originX - cfg.originZ;
        a0 = along(cfg.originX, cfg.originZ);
        targetLen = cfg.targetDistance > 0 ? cfg.targetDistance : Long.MAX_VALUE;
        return true;
    }

    public synchronized void pause() {
        if (phase == Phase.BUILD || phase == Phase.SUPPLY) {
            phase = Phase.PAUSED;
            if (BARITONE.isActive()) BARITONE.stop();
            if (openContainerId() != 0) closeContainer();
            clearJob();
            sup = Sup.NONE;
            info("Highway build paused.");
        }
    }

    public synchronized @Nullable String resume() {
        if (phase != Phase.PAUSED) return start(null);
        phase = Phase.BUILD;
        frontier = Math.max(0, frontier - 2);
        failures.clear();
        info("Highway build resumed.");
        return null;
    }

    public synchronized void stop() {
        CONFIG.client.extra.highwayBuilder.enabled = false;
        phase = Phase.IDLE;
        syncEnabledFromConfig();
        info("Highway build stopped.");
    }

    public Phase phase() { return phase; }
    public long built() { return frontier; }
    public long placedCount() { return placed; }
    public long clearedCount() { return cleared; }
    public long skippedCount() { return skipped; }
    public long sealedCount() { return sealed; }
    public long farmedCount() { return farmed; }
    public double distanceBuilt() { return frontier; }

    // ---------------------------------------------------------------- tick

    private void onTick(ClientBotTick event) {
        var cfg = CONFIG.client.extra.highwayBuilder;
        if (notReady()) return;
        if (reconnectGrace > 0) {
            int cx = (int) Math.floor(CACHE.getPlayerCache().getX()) >> 4;
            int cz = (int) Math.floor(CACHE.getPlayerCache().getZ()) >> 4;
            if (!World.isChunkLoadedChunkPos(cx, cz)) return;
            if (--reconnectGrace > 0) return;
        }
        if (phase != Phase.BUILD && phase != Phase.SUPPLY) return;
        if (cfg.pauseOnPlayer && playerNearby(cfg.playerPauseRange)) {
            if (BARITONE.isActive()) BARITONE.stop();
            return;
        }
        if (inventoryBusy()) return;
        if (phase == Phase.SUPPLY) { supplyTick(cfg); return; }
        buildTick(cfg);
    }

    private void buildTick(Config.Client.Extra.HighwayBuilder cfg) {
        double py = CACHE.getPlayerCache().getY();
        if (py < floorY + 0.5 && job == null) {
            if (!recovering) {
                warn("Fell below the highway at {} {} {}; climbing back up.", (int) Math.floor(CACHE.getPlayerCache().getX()), (int) Math.floor(py),
                    (int) Math.floor(CACHE.getPlayerCache().getZ()));
                recovering = true;
                walking = false;
                setPlacingAllowed(true);
                setBreakingAllowed(true);
                var pf = CONFIG.client.extra.pathfinder.acceptableThrowawayItems;
                if (!pf.contains(cfg.sealBlock)) pf.add(cfg.sealBlock);
            }
            if (!BARITONE.isActive()) {
                int[] st = standCol(Math.max(0, frontier - (diag ? 2 : 1)));
                BARITONE.pathTo(new GoalBlock(st[0], floorY + 1, st[1]));
            }
            return;
        }
        if (recovering) {
            recovering = false;
            if (BARITONE.isActive()) BARITONE.stop();
            setPlacingAllowed(false);
            setBreakingAllowed(false);
            info("Back on the highway.");
        }
        if (job != null) { jobTick(cfg); return; }
        if (walking) { walkTick(cfg); return; }

        for (long f = Math.max(0, frontier - (diag ? 6 : 3)); f < frontier; f++) {
            if (!skippedSlices.contains(f) && !sliceDone(cfg, f)) { frontier = f; break; }
        }
        while (frontier < targetLen && sliceDone(cfg, frontier)) { frontier++; stuck = 0; }
        int[] sc = standCol(frontier);
        if (frontier >= targetLen || Math.abs(sc[0]) >= WORLD_BORDER || Math.abs(sc[1]) >= WORLD_BORDER) {
            complete();
            return;
        }
        if (emptySlots() < 4 && dropJunk(cfg)) return;
        if (count(cfg.block) < cfg.lowObsidian && beginSupply(cfg)) return;

        Job next = pick(cfg);
        if ((next == null || next.kind() != Kind.LAVA) && cfg.sealLava && approachLava(cfg)) return;
        if (next != null) {
            if (next.kind() == Kind.FLOOR_PLACE && count(cfg.block) == 0) {
                if (!beginSupply(cfg)) pauseOut("out of " + cfg.block + " and nothing left to make or fetch it from");
                return;
            }
            job = next;
            jobTicks = 0;
            placeWait = 0;
            return;
        }
        long stand = frontier - (diag ? 2 : 1);
        if (stand < 0 || within(stand)) {
            if (++stuck > 60 && !lavaAhead(cfg)) {
                warn("Can't finish highway slice {} (blocks out of reach or given up); moving past it.", frontier);
                skippedSlices.add(frontier);
                skipped++;
                frontier++;
                stuck = 0;
            }
            return;
        }
        int[] st = standCol(stand);
        if (stuck > 40 && !digWalk) { digWalk = true; setBreakingAllowed(true); warn("Can't walk to the highway front; letting the pathfinder dig its way there."); }
        BARITONE.pathTo(new GoalBlock(st[0], floorY + 1, st[1]));
        walking = true;
        walkTicks = 0;
    }

    private boolean digWalk = false;
    private final java.util.Set<Long> skippedSlices = new java.util.HashSet<>();

    private void walkTick(Config.Client.Extra.HighwayBuilder cfg) {
        walkTicks++;
        if (walkTicks % 10 == 0 && pick(cfg) != null) {
            if (BARITONE.isActive()) BARITONE.stop();
            walking = false;
            return;
        }
        if (BARITONE.isActive() && walkTicks < 20 * 20) return;
        if (BARITONE.isActive()) BARITONE.stop();
        walking = false;
        if (walkTicks >= 20 * 20) stuck += 20;
        else if (walkTicks < 5) stuck += 3;
        if (digWalk && within(frontier - (diag ? 2 : 1))) { digWalk = false; setBreakingAllowed(false); stuck = 0; }
    }

    // ---------------------------------------------------------------- work selection

    private List<BlockPos> floorCells(long i) {
        List<BlockPos> out = new ArrayList<>();
        for (int[] c : floorCols(i)) out.add(new BlockPos(c[0], floorY, c[1]));
        return out;
    }

    private List<BlockPos> railCells(long i) {
        List<BlockPos> out = new ArrayList<>();
        if (!CONFIG.client.extra.highwayBuilder.guardrails) return out;
        for (int[] c : railCols(i)) out.add(new BlockPos(c[0], floorY + 1, c[1]));
        return out;
    }

    private List<BlockPos> clearCells(Config.Client.Extra.HighwayBuilder cfg, long i) {
        List<BlockPos> out = new ArrayList<>();
        for (int h = cfg.clearHeight; h >= 1; h--) {
            for (int[] c : floorCols(i)) out.add(new BlockPos(c[0], floorY + h, c[1]));
            if (cfg.guardrails && cfg.clearAboveRails && h >= 2) for (int[] c : railCols(i)) out.add(new BlockPos(c[0], floorY + h, c[1]));
        }
        return out;
    }

    private List<BlockPos> solidTargets(long i) {
        List<BlockPos> out = floorCells(i);
        out.addAll(railCells(i));
        return out;
    }

    private boolean sliceDone(Config.Client.Extra.HighwayBuilder cfg, long i) {
        for (BlockPos p : solidTargets(i)) if (!isBlock(p.x(), p.y(), p.z(), cfg.block) && !gaveUp(p.x(), p.y(), p.z())) return false;
        for (BlockPos p : clearCells(cfg, i)) if (!passable(p.x(), p.y(), p.z()) && !gaveUp(p.x(), p.y(), p.z())) return false;
        if (cfg.sealLava) {
            for (BlockPos s : shell(cfg, i)) if (isLava(s.x(), s.y(), s.z()) && !gaveUp(s.x(), s.y(), s.z())) return false;
        }
        return true;
    }

    private @Nullable Job pick(Config.Client.Extra.HighwayBuilder cfg) {
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        double reach = cfg.reach;
        int ahead = diag ? 6 : 3;
        leftovers.removeIf(b -> replaceable(b.x(), b.y(), b.z()));
        for (BlockPos b : leftovers) if (digAim(b.x(), b.y(), b.z(), ex, ey, ez, reach) != null) return new Job(Kind.CLEAR, b);
        if (cfg.sealLava) {
            boolean flowing = false;
            for (long i = Math.max(0, frontier - 2); i <= frontier + ahead; i++) {
                List<BlockPos> near = new ArrayList<>(shell(cfg, i));
                near.addAll(profile(cfg, i));
                if (cfg.lavaSourceRange > 0) near.addAll(nearbySources(cfg, i));
                java.util.Set<BlockPos> solid = new java.util.HashSet<>(solidTargets(i));
                for (BlockPos s : near) {
                    if (!isLava(s.x(), s.y(), s.z()) || gaveUp(s.x(), s.y(), s.z()) || solid.contains(s)) continue;
                    if (!isLavaSource(s.x(), s.y(), s.z())) { flowing = true; continue; }
                    if (placeOrAirAim(s, ex, ey, ez, reach) != null) return new Job(Kind.LAVA, s);
                }
            }
            lavaWait = flowing ? lavaWait + 1 : 0;
            if (lavaWait > 60) {
                for (long i = Math.max(0, frontier - 1); i <= frontier + ahead; i++) {
                    List<BlockPos> cells = shell(cfg, i);
                    if (lavaWait > 200) cells.addAll(profile(cfg, i));
                    for (BlockPos s : cells) {
                        if (isLava(s.x(), s.y(), s.z()) && !gaveUp(s.x(), s.y(), s.z()) && placeAim(s, ex, ey, ez, reach) != null) return new Job(Kind.LAVA, s);
                    }
                }
            }
        }
        for (long i = frontier; i <= frontier + ahead; i++) {
            for (BlockPos p : clearCells(cfg, i)) {
                if (passable(p.x(), p.y(), p.z()) || isLava(p.x(), p.y(), p.z()) || gaveUp(p.x(), p.y(), p.z())) continue;
                if (digAim(p.x(), p.y(), p.z(), ex, ey, ez, reach) != null) return new Job(Kind.CLEAR, p);
            }
            for (BlockPos p : solidTargets(i)) {
                if (isBlock(p.x(), p.y(), p.z(), cfg.block) || gaveUp(p.x(), p.y(), p.z())) continue;
                if (replaceable(p.x(), p.y(), p.z())) {
                    if (placeOrAirAim(p, ex, ey, ez, reach) != null) return new Job(Kind.FLOOR_PLACE, p);
                } else if (digAim(p.x(), p.y(), p.z(), ex, ey, ez, reach) != null) {
                    return new Job(Kind.FLOOR_DIG, p);
                }
            }
        }
        return null;
    }

    private boolean gaveUp(int x, int y, int z) {
        return failures.getOrDefault(new BlockPos(x, y, z), 0) > CONFIG.client.extra.highwayBuilder.maxRetries;
    }

    private List<BlockPos> profile(Config.Client.Extra.HighwayBuilder cfg, long i) {
        List<BlockPos> out = solidTargets(i);
        out.addAll(clearCells(cfg, i));
        return out;
    }

    private final Map<BlockPos, Integer> approaches = new HashMap<>();

    private boolean lavaAhead(Config.Client.Extra.HighwayBuilder cfg) {
        for (long i = frontier; i <= frontier + 2; i++) {
            for (BlockPos p : profile(cfg, i)) if (isLava(p.x(), p.y(), p.z())) return true;
        }
        return false;
    }

    private boolean approachLava(Config.Client.Extra.HighwayBuilder cfg) {
        int ahead = diag ? 6 : 3;
        BlockPos src = null;
        double ex = CACHE.getPlayerCache().getX(), ez = CACHE.getPlayerCache().getZ();
        double bd = Double.MAX_VALUE;
        for (long i = Math.max(0, frontier - 2); i <= frontier + ahead; i++) {
            List<BlockPos> near = new ArrayList<>(shell(cfg, i));
            near.addAll(profile(cfg, i));
            if (cfg.lavaSourceRange > 0) near.addAll(nearbySources(cfg, i));
            for (BlockPos s : near) {
                if (!isLavaSource(s.x(), s.y(), s.z()) || gaveUp(s.x(), s.y(), s.z())) continue;
                if (approaches.getOrDefault(s, 0) >= 3) continue;
                double d = sq(s.x() + 0.5 - ex) + sq(s.z() + 0.5 - ez);
                if (d < bd) { bd = d; src = s; }
            }
        }
        if (src == null) return false;
        BlockPos best = null;
        double bb = Double.MAX_VALUE;
        for (long i = Math.max(0, frontier - (diag ? 6 : 3)); i < frontier; i++) {
            for (int[] c : floorCols(i)) {
                if (!isBlock(c[0], floorY, c[1], cfg.block) || !passable(c[0], floorY + 1, c[1]) || !passable(c[0], floorY + 2, c[1])) continue;
                double d = sq(c[0] - src.x()) + sq(floorY + 1 - src.y()) + sq(c[1] - src.z());
                if (d < bb) { bb = d; best = new BlockPos(c[0], floorY + 1, c[1]); }
            }
        }
        if (best == null) return false;
        if ((int) Math.floor(ex) == best.x() && (int) Math.floor(ez) == best.z()) return false;
        double ey = CACHE.getPlayerCache().getY() + EYE;
        if (placeOrAirAim(src, best.x() + 0.5, best.y() + EYE, best.z() + 0.5, cfg.reach) == null) return false;
        approaches.merge(src, 1, Integer::sum);
        BARITONE.pathTo(new GoalBlock(best.x(), best.y(), best.z()));
        walking = true;
        walkTicks = 0;
        return true;
    }

    private static double sq(double v) { return v * v; }

    private List<BlockPos> nearbySources(Config.Client.Extra.HighwayBuilder cfg, long i) {
        List<BlockPos> out = new ArrayList<>();
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        int r = cfg.lavaSourceRange + 1;
        for (BlockPos p : profile(cfg, i)) {
            for (int ox = -r; ox <= r; ox++) for (int oy = -r; oy <= r; oy++) for (int oz = -r; oz <= r; oz++) {
                if (Math.abs(ox) + Math.abs(oy) + Math.abs(oz) > r) continue;
                BlockPos q = new BlockPos(p.x() + ox, p.y() + oy, p.z() + oz);
                if (!seen.add(q)) continue;
                int id = World.getBlockStateId(q.x(), q.y(), q.z());
                Block b = World.getBlock(q.x(), q.y(), q.z());
                if (!b.name().equals("lava")) continue;
                String lvl = com.aquarius.feature.litematica.TargetState.propOf(id, b, "level");
                if (lvl == null || lvl.equals("0")) out.add(q);
            }
        }
        return out;
    }

    private List<BlockPos> shell(Config.Client.Extra.HighwayBuilder cfg, long i) {
        java.util.Set<BlockPos> prof = new java.util.HashSet<>();
        for (long k = i - 2; k <= i + 2; k++) prof.addAll(profile(cfg, k));
        java.util.Set<BlockPos> out = new java.util.LinkedHashSet<>();
        List<BlockPos> open = clearCells(cfg, i);
        open.addAll(floorCells(i));
        for (BlockPos p : open) {
            for (Direction d : Direction.values()) {
                BlockPos n = new BlockPos(p.x() + d.x(), p.y() + d.y(), p.z() + d.z());
                if (!prof.contains(n)) out.add(n);
            }
        }
        return new ArrayList<>(out);
    }

    // ---------------------------------------------------------------- doing a job

    private void jobTick(Config.Client.Extra.HighwayBuilder cfg) {
        Job j = job;
        if (j == null) return;
        BlockPos p = j.pos();
        jobTicks++;
        boolean done = switch (j.kind()) {
            case CLEAR, FLOOR_DIG -> replaceable(p.x(), p.y(), p.z()) && !isLava(p.x(), p.y(), p.z());
            case FLOOR_PLACE -> isBlock(p.x(), p.y(), p.z(), cfg.block);
            case LAVA -> !isLava(p.x(), p.y(), p.z());
        };
        if (done) {
            switch (j.kind()) {
                case CLEAR, FLOOR_DIG -> cleared++;
                case FLOOR_PLACE -> placed++;
                case LAVA -> sealed++;
            }
            failures.remove(p);
            clearJob();
            return;
        }
        if (jobTicks > 20 * 12) { fail(j, "timed out"); return; }
        switch (j.kind()) {
            case CLEAR, FLOOR_DIG -> { if (!dig(p, false)) fail(j, "out of reach"); }
            case FLOOR_PLACE -> placeTick(j, cfg.block);
            case LAVA -> placeTick(j, sealItem(cfg));
        }
    }

    private void fail(Job j, String why) {
        int n = failures.merge(j.pos(), 1, Integer::sum);
        if (n > CONFIG.client.extra.highwayBuilder.maxRetries) {
            warn("Giving up on {} at {} {} {} ({}).", j.kind(), j.pos().x(), j.pos().y(), j.pos().z(), why);
            skipped++;
        }
        clearJob();
    }

    private void placeTick(Job j, String item) {
        ItemData it = ItemRegistry.REGISTRY.get(item);
        if (it == null) { pauseOut("unknown block '" + item + "'"); return; }
        if (count(item) == 0) {
            if (j.kind() == Kind.LAVA) fail(j, "no " + item + " to seal lava with");
            else clearJob();
            return;
        }
        if (!hold(it.id())) return;
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        Aim a = placeOrAirAim(j.pos(), ex, ey, ez, CONFIG.client.extra.highwayBuilder.reach);
        if (a == null || a.face() == null) { fail(j, "no face to place against"); return; }
        if (!look(a.yaw(), a.pitch())) return;
        if (placeWait > 0) { placeWait--; return; }
        if (!aligned(a.yaw(), a.pitch())) return;
        Direction f = a.face();
        if (a.air()) {
            if (!BOT.getInteractions().emitAirPlace(j.pos().x(), j.pos().y(), j.pos().z(), f, a.cx(), a.cy(), a.cz())) return;
        } else {
            BOT.getInteractions().placeAgainst(j.pos().x() - f.x(), j.pos().y() - f.y(), j.pos().z() - f.z(), f, a.cx(), a.cy(), a.cz());
        }
        placeWait = CONFIG.client.extra.highwayBuilder.settleTicks;
    }

    private static @Nullable Aim placeOrAirAim(BlockPos c, double ex, double ey, double ez, double reach) {
        Aim a = placeAim(c, ex, ey, ez, reach);
        if (a != null || !CONFIG.client.extra.highwayBuilder.airplace) return a;
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        if (c.x() + 1 > px - 0.3 && c.x() < px + 0.3 && c.y() + 1 > py && c.y() < py + 1.8 && c.z() + 1 > pz - 0.3 && c.z() < pz + 0.3) return null;
        double tx = c.x() + 0.5, ty = c.y() + 0.5, tz = c.z() + 0.5;
        if (dist(ex, ey, ez, tx, ty, tz) > reach) return null;
        double ddx = ex - tx, ddy = ey - ty, ddz = ez - tz;
        Direction f = Math.abs(ddy) > Math.max(Math.abs(ddx), Math.abs(ddz)) ? (ddy > 0 ? Direction.UP : Direction.DOWN)
            : Math.abs(ddx) > Math.abs(ddz) ? (ddx > 0 ? Direction.EAST : Direction.WEST) : (ddz > 0 ? Direction.SOUTH : Direction.NORTH);
        float cx = (float) (0.5 + f.x() * 0.5), cy = (float) (0.5 + f.y() * 0.5), cz = (float) (0.5 + f.z() * 0.5);
        return new Aim(yaw(tx - ex, tz - ez), pitch(tx - ex, ty - ey, tz - ez), f, cx, cy, cz, true);
    }

    private static @Nullable Aim placeAim(BlockPos c, double ex, double ey, double ez, double reach) {
        for (Direction d : Direction.values()) {
            int nx = c.x() - d.x(), ny = c.y() - d.y(), nz = c.z() - d.z();
            if (!LitematicaBuilder.clickable(nx, ny, nz, d) || LitematicaBuilder.interactive(nx, ny, nz)) continue;
            double fx = c.x() + 0.5 - d.x() * 0.5, fy = c.y() + 0.5 - d.y() * 0.5, fz = c.z() + 0.5 - d.z() * 0.5;
            if ((ex - fx) * d.x() + (ey - fy) * d.y() + (ez - fz) * d.z() < 0.05) continue;
            for (double u : new double[] {0, -0.3, 0.3}) for (double v : new double[] {0, -0.3, 0.3}) {
                double qx = fx, qy = fy, qz = fz;
                if (d.x() != 0) { qy += u; qz += v; } else if (d.y() != 0) { qx += u; qz += v; } else { qx += u; qy += v; }
                if (dist(ex, ey, ez, qx, qy, qz) > reach) continue;
                float yw = yaw(qx - ex, qz - ez), pt = pitch(qx - ex, qy - ey, qz - ez);
                var hit = RaycastHelper.blockRaycastFromPos(ex, ey, ez, yw, pt, reach + 0.5, false);
                if (!hit.hit() || hit.x() != nx || hit.y() != ny || hit.z() != nz || hit.direction() != d) continue;
                return new Aim(yw, pt, d, (float) (qx - nx), (float) (qy - ny), (float) (qz - nz));
            }
        }
        return null;
    }

    private static @Nullable Aim digAim(int x, int y, int z, double ex, double ey, double ez, double reach) {
        double[][] pts = {{0.5, 0.5, 0.5}, {0.5, 0.95, 0.5}, {0.5, 0.05, 0.5}, {0.05, 0.5, 0.5}, {0.95, 0.5, 0.5}, {0.5, 0.5, 0.05}, {0.5, 0.5, 0.95}};
        for (double[] q : pts) {
            double qx = x + q[0], qy = y + q[1], qz = z + q[2];
            if (dist(ex, ey, ez, qx, qy, qz) > reach) continue;
            float yw = yaw(qx - ex, qz - ez), pt = pitch(qx - ex, qy - ey, qz - ez);
            var hit = RaycastHelper.blockRaycastFromPos(ex, ey, ez, yw, pt, reach + 0.5, false);
            if (hit.hit() && hit.x() == x && hit.y() == y && hit.z() == z) return new Aim(yw, pt, null, 0, 0, 0);
        }
        return null;
    }

    /** One tick of mining with the best tool; false when it can't be reached from here. */
    private boolean dig(BlockPos p, boolean noSilk) {
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        Aim a = digAim(p.x(), p.y(), p.z(), ex, ey, ez, CONFIG.client.extra.highwayBuilder.reach);
        if (a == null) return false;
        if (!holdTool(World.getBlock(p.x(), p.y(), p.z()), noSilk)) return true;
        INPUTS.submit(InputRequest.builder().owner(this).priority(ACTION_PRIORITY)
            .input(Input.builder().leftClick(true).clickRequiresRotation(true).hand(Hand.MAIN_HAND)
                .clickTarget(new ClickTarget.BlockPosition(p.x(), p.y(), p.z())).build())
            .yaw(a.yaw()).pitch(a.pitch()).build());
        return true;
    }

    private boolean look(float yaw, float pitch) {
        return INPUTS.submit(InputRequest.builder().owner(this).priority(ACTION_PRIORITY).yaw(yaw).pitch(pitch).build())
            != InputRequestFuture.rejected;
    }

    private static boolean aligned(float yaw, float pitch) {
        return Math.abs(wrap(BOT.getLastYaw() - yaw)) < 1.5f && Math.abs(BOT.getLastPitch() - pitch) < 1.5f;
    }

    // ---------------------------------------------------------------- items

    private int count(String name) {
        int n = 0;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 45; i++) if (matchesName(inv.get(i), name)) n += inv.get(i).getAmount();
        return n;
    }

    private boolean hold(int itemId) {
        var pc = CACHE.getPlayerCache();
        var inv = pc.getPlayerInventory();
        int held = 36 + pc.getHeldItemSlot();
        if (inv.get(held) != Container.EMPTY_STACK && inv.get(held).getId() == itemId) return true;
        if (INVENTORY.hasActiveRequest()) return false;
        for (int s = 36; s <= 44; s++) {
            if (inv.get(s) != Container.EMPTY_STACK && inv.get(s).getId() == itemId) { submit(new SetHeldItem(s - 36)); return false; }
        }
        for (int s = 9; s <= 35; s++) {
            if (inv.get(s) != Container.EMPTY_STACK && inv.get(s).getId() == itemId) {
                int b = hotbarButton();
                submit(new MoveToHotbarSlot(s, MoveToHotbarAction.from(b)), new SetHeldItem(b));
                return false;
            }
        }
        return false;
    }

    private boolean usableTool(ItemStack st, boolean noSilk) {
        return st != Container.EMPTY_STACK && remaining(st) >= CONFIG.client.extra.highwayBuilder.minToolDurability
            && !(noSilk && ToolSet.hasSilkTouch(st));
    }

    private boolean preferSilk = false;

    private boolean holdTool(Block b, boolean noSilk) {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        if (preferSilk) {
            int heldS = 36 + CACHE.getPlayerCache().getHeldItemSlot();
            if (ToolSet.hasSilkTouch(inv.get(heldS)) && usableTool(inv.get(heldS), false)) return true;
            for (int s = 9; s <= 44; s++) {
                ItemStack st = inv.get(s);
                String n = itemName(st);
                if (n == null || !n.endsWith("_pickaxe") || !ToolSet.hasSilkTouch(st) || !usableTool(st, false)) continue;
                if (INVENTORY.hasActiveRequest()) return false;
                if (s >= 36) submit(new SetHeldItem(s - 36));
                else { int bt = hotbarButton(); submit(new MoveToHotbarSlot(s, MoveToHotbarAction.from(bt)), new SetHeldItem(bt)); }
                return false;
            }
        }
        int heldSlot = 36 + CACHE.getPlayerCache().getHeldItemSlot();
        ItemStack held = inv.get(heldSlot);
        double heldSpeed = held == Container.EMPTY_STACK ? 1 : usableTool(held, noSilk) ? BOT.getInteractions().getPlayerDestroySpeed(b, held) : 0;
        int best = -1;
        double bestSpeed = heldSpeed;
        for (int s = 9; s <= 44; s++) {
            ItemStack st = inv.get(s);
            if (s == heldSlot || !usableTool(st, noSilk)) continue;
            double sp = BOT.getInteractions().getPlayerDestroySpeed(b, st);
            if (sp > bestSpeed + 0.01) { bestSpeed = sp; best = s; }
        }
        if (best < 0) {
            if (heldSpeed > 0) return true;
            if (INVENTORY.hasActiveRequest()) return false;
            for (int s = 36; s <= 44; s++) if (inv.get(s) == Container.EMPTY_STACK) { submit(new SetHeldItem(s - 36)); return false; }
            return true;
        }
        if (INVENTORY.hasActiveRequest()) return false;
        if (best >= 36) submit(new SetHeldItem(best - 36));
        else { int bt = hotbarButton(); submit(new MoveToHotbarSlot(best, MoveToHotbarAction.from(bt)), new SetHeldItem(bt)); }
        return false;
    }

    private static int remaining(ItemStack st) {
        ItemData d = ItemRegistry.REGISTRY.get(st.getId());
        if (d == null) return Integer.MAX_VALUE;
        Integer max = d.components().get(DataComponentTypes.MAX_DAMAGE);
        if (max == null) return Integer.MAX_VALUE;
        Integer dmg = st.getDataComponentsOrEmpty().get(DataComponentTypes.DAMAGE);
        return max - (dmg == null ? 0 : dmg);
    }

    private int hotbarButton() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int s = 37; s <= 43; s++) if (inv.get(s) == Container.EMPTY_STACK) return s - 36;
        int held = CACHE.getPlayerCache().getHeldItemSlot();
        return held >= 1 && held <= 7 ? held : 1;
    }

    private void submit(com.aquarius.feature.inventory.actions.InventoryAction... actions) {
        INVENTORY.submit(InventoryActionRequest.builder().owner(this).actions(actions).priority(ACTION_PRIORITY).build());
    }

    private int dropTicks = 0;

    private boolean dropJunk(Config.Client.Extra.HighwayBuilder cfg) {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        int junk = -1, sealStacks = 0;
        for (int i = 9; i <= 44; i++) {
            ItemStack st = inv.get(i);
            String n = itemName(st);
            if (n == null) continue;
            if (n.equals(cfg.sealBlock) && sealStacks++ < 2) continue;
            if (keep(n, cfg)) continue;
            junk = i;
            break;
        }
        if (junk < 0) return false;
        float back = yaw(-dx, -dz);
        look(back, -20);
        if (++dropTicks < 3 || !aligned(back, -20)) return true;
        dropTicks = 0;
        submit(new com.aquarius.feature.inventory.actions.DropItem(junk,
            org.geysermc.mcprotocollib.protocol.data.game.inventory.DropItemAction.DROP_SELECTED_STACK));
        return true;
    }

    private static boolean keep(String n, Config.Client.Extra.HighwayBuilder cfg) {
        return n.equals(cfg.block) || n.equals("ender_chest") || n.endsWith("shulker_box") || n.endsWith("_pickaxe")
            || n.endsWith("_shovel") || n.endsWith("_axe") || n.endsWith("_sword") || n.endsWith("_helmet") || n.endsWith("_chestplate")
            || n.endsWith("_leggings") || n.endsWith("_boots") || n.equals("elytra") || n.equals("totem_of_undying")
            || n.contains("golden_apple") || n.equals("firework_rocket") || n.equals("experience_bottle")
            || n.startsWith("cooked_") || n.equals("bread") || n.equals("golden_carrot") || n.equals("baked_potato");
    }

    // ---------------------------------------------------------------- obsidian supply

    private boolean beginSupply(Config.Client.Extra.HighwayBuilder cfg) {
        BlockPos spot = supplySpot();
        Sup start = Sup.NONE;
        BlockPos farm = null;
        if (cfg.echestFarming && count("ender_chest") > cfg.keepEnderChests && pickaxe(true)) {
            farm = farmCell();
            if (farm != null) start = Sup.FARM_BOX;
            else if (spot != null) start = Sup.FARM_PLACE;
        }
        if (start == Sup.NONE && spot != null) {
            if (carriedShulker() >= 0) start = Sup.SHULKER_PLACE;
            else if (cfg.enderChestShulkers && count("ender_chest") > 0 && emptySlots() >= 2) start = Sup.ECHEST_PLACE;
        }
        if (start == Sup.NONE) return false;
        if (BARITONE.isActive()) BARITONE.stop();
        clearJob();
        supSpot = farm != null ? farm : spot;
        boxWalls.clear();
        boxPlaced.clear();
        if (farm != null) boxWalls.addAll(wallCells(farm));
        sup = start;
        supTicks = 0;
        supShulkers = 0;
        phase = Phase.SUPPLY;
        info("Restocking {}: {}.", cfg.block, switch (start) {
            case FARM_PLACE, FARM_BOX -> "mining ender chests in a harvesting box";
            case SHULKER_PLACE -> "unpacking a carried shulker";
            default -> "taking a shulker from the ender chest";
        });
        return true;
    }

    private final List<BlockPos> boxWalls = new ArrayList<>();
    private final java.util.Set<BlockPos> leftovers = new java.util.LinkedHashSet<>();
    private final java.util.Set<BlockPos> boxPlaced = new java.util.HashSet<>();

    private @Nullable BlockPos farmCell() {
        int bx = (int) Math.floor(CACHE.getPlayerCache().getX()), by = (int) Math.floor(CACHE.getPlayerCache().getY() + 0.01),
            bz = (int) Math.floor(CACHE.getPlayerCache().getZ());
        if (by != floorY + 1) return null;
        List<int[]> dirs = new ArrayList<>();
        if (diag) { dirs.add(new int[] {-dx, 0}); dirs.add(new int[] {0, -dz}); }
        else { dirs.add(new int[] {-dx, -dz}); dirs.add(new int[] {perpX, perpZ}); dirs.add(new int[] {-perpX, -perpZ}); }
        if (diag) { dirs.add(new int[] {dx, 0}); dirs.add(new int[] {0, dz}); }
        else { dirs.add(new int[] {dx, dz}); }
        double px = CACHE.getPlayerCache().getX(), pz = CACHE.getPlayerCache().getZ();
        for (int[] d : dirs) {
            int x = bx + d[0], z = bz + d[1];
            if (x + 1 > px - 0.4 && x < px + 0.4 && z + 1 > pz - 0.4 && z < pz + 0.4) continue;
            if (!LitematicaBuilder.clickable(x, by - 1, z, Direction.UP)) continue;
            if (!World.getBlock(x, by, z).isAir() || !World.getBlock(x, by + 1, z).isAir()) continue;
            return new BlockPos(x, by, z);
        }
        return null;
    }

    private List<BlockPos> wallCells(BlockPos f) {
        int bx = (int) Math.floor(CACHE.getPlayerCache().getX()), bz = (int) Math.floor(CACHE.getPlayerCache().getZ());
        List<BlockPos> out = new ArrayList<>();
        for (int[] h : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            int x = f.x() + h[0], z = f.z() + h[1];
            if (x == bx && z == bz) continue;
            for (int y = f.y(); y <= f.y() + 1; y++) if (replaceable(x, y, z)) out.add(new BlockPos(x, y, z));
        }
        return out;
    }

    private @Nullable BlockPos supplySpot() {
        var cfg = CONFIG.client.extra.highwayBuilder;
        long here = sliceIndex();
        for (long i = here - 1; i >= Math.max(0, here - (diag ? 8 : 4)); i--) {
            for (int[] col : floorCols(i)) {
                int x = col[0], z = col[1];
                double bx = CACHE.getPlayerCache().getX(), bz = CACHE.getPlayerCache().getZ();
                if (x + 1 > bx - 0.6 && x < bx + 0.6 && z + 1 > bz - 0.6 && z < bz + 0.6) continue;
                if (isBlock(x, floorY, z, cfg.block) && World.getBlock(x, floorY + 1, z).isAir() && World.getBlock(x, floorY + 2, z).isAir()) {
                    return new BlockPos(x, floorY + 1, z);
                }
            }
        }
        return null;
    }

    private void supplyTick(Config.Client.Extra.HighwayBuilder cfg) {
        BlockPos sp = supSpot;
        if (sp == null) { endSupply(); return; }
        supTicks++;
        if (supTicks > 20 * 30) {
            double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
            warn("Restock step {} timed out at {} (there: {}, bot {} {} {}, aim {}, held {}).", sup, sp, World.getBlock(sp.x(), sp.y(), sp.z()).name(),
                String.format("%.1f", ex), String.format("%.1f", ey - EYE), String.format("%.1f", ez),
                placeAim(sp, ex, ey, ez, cfg.reach) != null, itemName(CACHE.getPlayerCache().getPlayerInventory().get(36 + CACHE.getPlayerCache().getHeldItemSlot())));
            if (!boxPlaced.isEmpty() && sup != Sup.FARM_UNBOX) { boxWalls.clear(); next(Sup.FARM_UNBOX); return; }
            endSupply();
            return;
        }
        if (sup == Sup.FARM_PLACE && !boxWalls.isEmpty() && supTicks > 60) {
            warn("Ender chest won't place in the harvesting box at {}; taking the box down.", sp);
            boxWalls.clear();
            next(Sup.FARM_UNBOX);
            return;
        }
        String there = World.getBlock(sp.x(), sp.y(), sp.z()).name();
        switch (sup) {
            case FARM_BOX -> {
                BlockPos w = null;
                for (BlockPos b : boxWalls) if (replaceable(b.x(), b.y(), b.z()) && !isLava(b.x(), b.y(), b.z())) { w = b; break; }
                if (w == null) { next(Sup.FARM_PLACE); return; }
                if (supTicks > 20 * 8) { boxWalls.remove(w); supTicks = 0; return; }
                String item = sealItem(cfg);
                if (placeSupply(w, item)) boxPlaced.add(w);
            }
            case FARM_UNBOX -> {
                BlockPos w = null;
                for (BlockPos b : boxPlaced) if (!replaceable(b.x(), b.y(), b.z())) { w = b; break; }
                if (w == null) { boxPlaced.clear(); endSupply(); return; }
                if (supTicks > 20 * 8 || !dig(w, false)) { leftovers.add(w); boxPlaced.remove(w); supTicks = 0; }
            }
            case FARM_PLACE, ECHEST_PLACE -> {
                if (there.equals("ender_chest")) { next(sup == Sup.FARM_PLACE ? Sup.FARM_DIG : Sup.ECHEST_OPEN); return; }
                placeSupply(sp, "ender_chest");
            }
            case FARM_DIG -> {
                if (!there.equals("ender_chest")) {
                    farmed++;
                    if (!boxWalls.isEmpty() && count(cfg.block) < cfg.obsidianTarget && count("ender_chest") > cfg.keepEnderChests && emptySlots() > 1) {
                        next(Sup.FARM_PLACE);
                    } else {
                        next(Sup.FARM_PICKUP);
                    }
                    return;
                }
                if (!dig(sp, true)) {
                    if (boxWalls.isEmpty()) walkNear();
                    else if (supTicks > 40) { boxWalls.clear(); next(Sup.FARM_UNBOX); }
                }
            }
            case FARM_PICKUP, SHULKER_PICKUP, ECHEST_PICKUP -> {
                if (supTicks == 3) BARITONE.pickup();
                if (supTicks < 12 || supTicks < 40 && BARITONE.isActive()) return;
                if (BARITONE.isActive()) BARITONE.stop();
                Sup was = sup;
                if (was == Sup.FARM_PICKUP && !boxWalls.isEmpty()) { next(Sup.FARM_UNBOX); return; }
                if (was == Sup.FARM_PICKUP && count(cfg.block) < cfg.obsidianTarget && count("ender_chest") > cfg.keepEnderChests && emptySlots() > 1) {
                    next(Sup.FARM_PLACE);
                    return;
                }
                if (was == Sup.ECHEST_PICKUP && carriedShulker() >= 0) { next(Sup.SHULKER_PLACE); return; }
                if (was == Sup.SHULKER_PICKUP && cfg.echestFarming && count(cfg.block) < cfg.obsidianTarget
                    && count("ender_chest") > cfg.keepEnderChests && pickaxe(true) && emptySlots() > 1) { next(Sup.FARM_PLACE); return; }
                endSupply();
            }
            case SHULKER_PLACE -> {
                if (there.endsWith("shulker_box")) { next(Sup.SHULKER_OPEN); return; }
                int s = carriedShulker();
                if (s < 0) { endSupply(); return; }
                ItemData d = itemDataAt(s);
                if (d != null) placeSupply(sp, d.name());
            }
            case SHULKER_OPEN, ECHEST_OPEN -> {
                Container c = openContainer();
                if (openContainerId() != 0 && c != null && c.getSize() - 36 == 27) { next(sup == Sup.SHULKER_OPEN ? Sup.SHULKER_TAKE : Sup.ECHEST_TAKE); return; }
                double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
                look(yaw(sp.x() + 0.5 - ex, sp.z() + 0.5 - ez), pitch(sp.x() + 0.5 - ex, sp.y() + 0.5 - ey, sp.z() + 0.5 - ez));
                if (supTicks == 3 || supTicks % 20 == 0) BOT.getInteractions().ghostUseItemOn(sp.x(), sp.y(), sp.z(), Direction.UP, Hand.MAIN_HAND);
                if (supTicks > 100) next(sup == Sup.SHULKER_OPEN ? Sup.SHULKER_BREAK : Sup.ECHEST_BREAK);
            }
            case SHULKER_TAKE -> {
                Container c = openContainer();
                if (openContainerId() == 0 || c == null) { next(Sup.SHULKER_BREAK); return; }
                if (emptyMainSlots() <= 1) { closeContainer(); next(Sup.SHULKER_CLOSE); return; }
                int slot = -1;
                for (int i = 0; i < 27; i++) {
                    if (matchesName(c.getItemStack(i), cfg.block) || matchesName(c.getItemStack(i), "ender_chest")) { slot = i; break; }
                }
                if (slot < 0) { closeContainer(); next(Sup.SHULKER_CLOSE); return; }
                shiftClick(c, slot);
            }
            case ECHEST_TAKE -> {
                Container c = openContainer();
                if (openContainerId() == 0 || c == null) { next(Sup.ECHEST_BREAK); return; }
                if (supShulkers >= 1 || emptyMainSlots() <= 1) { closeContainer(); next(Sup.ECHEST_CLOSE); return; }
                int slot = -1;
                for (int i = 0; i < 27; i++) {
                    ItemStack st = c.getItemStack(i);
                    if (!isShulkerBox(st)) continue;
                    for (ItemStack in : containerContents(st)) if (matchesName(in, cfg.block) || matchesName(in, "ender_chest")) { slot = i; break; }
                    if (slot >= 0) break;
                }
                if (slot < 0) { closeContainer(); next(Sup.ECHEST_CLOSE); return; }
                shiftClick(c, slot);
                supShulkers++;
            }
            case SHULKER_CLOSE, ECHEST_CLOSE -> {
                if (openContainerId() == 0) { next(sup == Sup.SHULKER_CLOSE ? Sup.SHULKER_BREAK : Sup.ECHEST_BREAK); return; }
                if (supTicks % 20 == 1) closeContainer();
            }
            case SHULKER_BREAK, ECHEST_BREAK -> {
                if (World.getBlock(sp.x(), sp.y(), sp.z()).isAir()) { preferSilk = false; next(sup == Sup.SHULKER_BREAK ? Sup.SHULKER_PICKUP : Sup.ECHEST_PICKUP); return; }
                preferSilk = sup == Sup.ECHEST_BREAK;
                if (!dig(sp, false)) walkNear();
            }
            default -> endSupply();
        }
    }

    private void next(Sup s) {
        sup = s;
        supTicks = 0;
        if (s == Sup.FARM_PLACE && !boxWalls.isEmpty()) return;
        if (s == Sup.FARM_PLACE || s == Sup.SHULKER_PLACE || s == Sup.ECHEST_PLACE) {
            BlockPos sp = supplySpot();
            if (sp != null) supSpot = sp;
        }
    }

    private void endSupply() {
        preferSilk = false;
        for (BlockPos b : boxPlaced) if (!replaceable(b.x(), b.y(), b.z())) leftovers.add(b);
        boxPlaced.clear();
        boxWalls.clear();
        if (openContainerId() != 0) closeContainer();
        if (BARITONE.isActive()) BARITONE.stop();
        sup = Sup.NONE;
        supSpot = null;
        phase = Phase.BUILD;
        var cfg = CONFIG.client.extra.highwayBuilder;
        if (count(cfg.block) == 0 && (count("ender_chest") <= cfg.keepEnderChests || !cfg.echestFarming) && carriedShulker() < 0
            && !(cfg.enderChestShulkers && count("ender_chest") > 0)) {
            pauseOut("out of " + cfg.block + " (no ender chests or shulkers left to get more from)");
        }
    }

    private boolean placeSupply(BlockPos sp, String item) {
        ItemData it = ItemRegistry.REGISTRY.get(item);
        if (it == null) { endSupply(); return false; }
        if (!hold(it.id())) return false;
        double ex = CACHE.getPlayerCache().getX(), ey = CACHE.getPlayerCache().getY() + EYE, ez = CACHE.getPlayerCache().getZ();
        if (sp.x() + 1 > ex - 0.35 && sp.x() < ex + 0.35 && sp.z() + 1 > ez - 0.35 && sp.z() < ez + 0.35) {
            if (boxWalls.isEmpty()) {
                BlockPos other = supplySpot();
                if (other != null) supSpot = other;
            }
            return false;
        }
        Aim a = placeOrAirAim(sp, ex, ey, ez, CONFIG.client.extra.highwayBuilder.reach);
        if (a == null || a.face() == null) { if (boxWalls.isEmpty()) walkNear(); return false; }
        if (!look(a.yaw(), a.pitch()) || !aligned(a.yaw(), a.pitch()) || supTicks % 6 != 3) return false;
        Direction f = a.face();
        if (a.air()) return BOT.getInteractions().emitAirPlace(sp.x(), sp.y(), sp.z(), f, a.cx(), a.cy(), a.cz());
        BOT.getInteractions().placeAgainst(sp.x() - f.x(), sp.y() - f.y(), sp.z() - f.z(), f, a.cx(), a.cy(), a.cz());
        return true;
    }

    private void walkNear() {
        if (BARITONE.isActive()) return;
        int[] st = standCol(Math.max(0, sliceIndex()));
        BARITONE.pathTo(new GoalBlock(st[0], floorY + 1, st[1]));
    }

    private int carriedShulker() {
        var cfg = CONFIG.client.extra.highwayBuilder;
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            ItemStack st = inv.get(i);
            if (!isShulkerBox(st)) continue;
            for (ItemStack in : containerContents(st)) if (matchesName(in, cfg.block) || matchesName(in, "ender_chest")) return i;
        }
        return -1;
    }

    private boolean pickaxe(boolean noSilk) {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        for (int i = 9; i <= 44; i++) {
            ItemStack st = inv.get(i);
            String n = itemName(st);
            if (n != null && n.endsWith("_pickaxe") && usableTool(st, noSilk)) return true;
        }
        return false;
    }

    private static int emptySlots() {
        var inv = CACHE.getPlayerCache().getPlayerInventory();
        int n = 0;
        for (int i = 9; i <= 44; i++) if (inv.get(i) == Container.EMPTY_STACK) n++;
        return n;
    }

    // ---------------------------------------------------------------- geometry helpers

    private int along(int x, int z) {
        if (!diag) return 0;
        return nesw ? (dx > 0 ? x - z : z - x) : (dx > 0 ? x + z : -(x + z));
    }

    private @Nullable int[] diagCell(long i, int u) {
        int a = a0 + (int) i;
        int v = nesw ? (dx > 0 ? a : -a) : (dx > 0 ? a : -a);
        if (((v + u + kPerp) & 1) != 0) return null;
        int x = (v + u + kPerp) >> 1;
        int z = nesw ? (u + kPerp - v) >> 1 : (v - u - kPerp) >> 1;
        return new int[] {x, z};
    }

    private List<int[]> floorCols(long i) {
        var cfg = CONFIG.client.extra.highwayBuilder;
        List<int[]> out = new ArrayList<>();
        if (diag) {
            for (int u = -halfW; u <= halfW; u++) { int[] c = diagCell(i, u); if (c != null) out.add(c); }
            return out;
        }
        int bx = cfg.originX + (int) (i * dx), bz = cfg.originZ + (int) (i * dz);
        for (int w = -left; w <= right; w++) out.add(new int[] {bx + w * perpX, bz + w * perpZ});
        return out;
    }

    private List<int[]> railCols(long i) {
        var cfg = CONFIG.client.extra.highwayBuilder;
        List<int[]> out = new ArrayList<>();
        if (diag) {
            for (int u : new int[] {-(halfW + 1), halfW + 1}) { int[] c = diagCell(i, u); if (c != null) out.add(c); }
            return out;
        }
        int bx = cfg.originX + (int) (i * dx), bz = cfg.originZ + (int) (i * dz);
        out.add(new int[] {bx - (left + 1) * perpX, bz - (left + 1) * perpZ});
        out.add(new int[] {bx + (right + 1) * perpX, bz + (right + 1) * perpZ});
        return out;
    }

    private int[] standCol(long i) {
        var cfg = CONFIG.client.extra.highwayBuilder;
        if (diag) {
            int[] c = diagCell(i, 0);
            if (c == null) c = diagCell(i, 1);
            return c == null ? new int[] {cfg.originX, cfg.originZ} : c;
        }
        return new int[] {cfg.originX + (int) (i * dx), cfg.originZ + (int) (i * dz)};
    }

    private long sliceIndex() {
        var cfg = CONFIG.client.extra.highwayBuilder;
        if (diag) {
            return along((int) Math.floor(CACHE.getPlayerCache().getX()), (int) Math.floor(CACHE.getPlayerCache().getZ())) - a0;
        }
        double px = CACHE.getPlayerCache().getX() - cfg.originX - 0.5, pz = CACHE.getPlayerCache().getZ() - cfg.originZ - 0.5;
        return Math.round(px * dx + pz * dz);
    }

    private boolean within(long i) {
        int[] c = standCol(i);
        double px = CACHE.getPlayerCache().getX(), pz = CACHE.getPlayerCache().getZ();
        return Math.abs(px - (c[0] + 0.5)) < 1.2 && Math.abs(pz - (c[1] + 0.5)) < 1.2;
    }

    private static boolean isBlock(int x, int y, int z, String name) { return World.getBlock(x, y, z).name().equals(name); }

    private static boolean isLava(int x, int y, int z) { return World.getBlock(x, y, z).name().equals("lava"); }

    private static boolean isLavaSource(int x, int y, int z) {
        int id = World.getBlockStateId(x, y, z);
        Block b = World.getBlock(x, y, z);
        if (!b.name().equals("lava")) return false;
        String lvl = com.aquarius.feature.litematica.TargetState.propOf(id, b, "level");
        return lvl == null || lvl.equals("0");
    }

    private int lavaWait = 0;

    private String sealItem(Config.Client.Extra.HighwayBuilder cfg) {
        for (String n : new String[] {cfg.sealBlock, "netherrack", "cobblestone", "cobbled_deepslate", "blackstone", "basalt", "stone", "dirt", "end_stone"}) {
            if (count(n) > 0) return n;
        }
        return cfg.block;
    }

    private static boolean passable(int x, int y, int z) {
        Block b = World.getBlock(x, y, z);
        if (b.isAir()) return true;
        if (b.name().equals("lava") || b.name().contains("fire")) return false;
        var boxes = BLOCK_DATA.getCollisionBoxesFromBlockStateId(World.getBlockStateId(x, y, z));
        return boxes == null || boxes.isEmpty();
    }

    private static boolean replaceable(int x, int y, int z) {
        int id = World.getBlockStateId(x, y, z);
        Block b = World.getBlock(x, y, z);
        return b.isAir() || BLOCK_DATA.isReplaceable(id) || World.isFluid(b);
    }

    private void complete() {
        phase = Phase.COMPLETE;
        if (BARITONE.isActive()) BARITONE.stop();
        String msg = "Highway build complete: " + frontier + " blocks, " + placed + " obsidian placed, " + cleared + " dug, "
            + sealed + " lava sealed, " + farmed + " ender chests mined" + (skipped > 0 ? ", " + skipped + " given up" : "") + ".";
        info(msg);
        inGameAlertActivePlayer("<green>" + msg);
    }

    private void pauseOut(String reason) {
        phase = Phase.PAUSED;
        if (BARITONE.isActive()) BARITONE.stop();
        clearJob();
        warn("Highway build paused: {}", reason);
        inGameAlertActivePlayer("<yellow>Highway build paused: " + reason);
    }

    private static @Nullable int[] resolveDir(String s) {
        return switch (s.toLowerCase().trim()) {
            case "n", "north" -> new int[] {0, -1};
            case "s", "south" -> new int[] {0, 1};
            case "e", "east" -> new int[] {1, 0};
            case "w", "west" -> new int[] {-1, 0};
            case "ne", "northeast" -> new int[] {1, -1};
            case "nw", "northwest" -> new int[] {-1, -1};
            case "se", "southeast" -> new int[] {1, 1};
            case "sw", "southwest" -> new int[] {-1, 1};
            default -> null;
        };
    }

    private static String canonicalDir(String s) {
        return switch (s.toLowerCase().trim()) {
            case "n", "north" -> "north";
            case "s", "south" -> "south";
            case "e", "east" -> "east";
            case "w", "west" -> "west";
            case "ne", "northeast" -> "ne";
            case "nw", "northwest" -> "nw";
            case "se", "southeast" -> "se";
            case "sw", "southwest" -> "sw";
            default -> s;
        };
    }

    private static float yaw(double dx, double dz) { return (float) Math.toDegrees(Math.atan2(-dx, dz)); }

    private static float pitch(double dx, double dy, double dz) { return (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))); }

    private static float wrap(float a) {
        a %= 360;
        if (a >= 180) a -= 360;
        if (a < -180) a += 360;
        return a;
    }

    private static double dist(double ax, double ay, double az, double bx, double by, double bz) {
        double x = ax - bx, y = ay - by, z = az - bz;
        return Math.sqrt(x * x + y * y + z * z);
    }
}
