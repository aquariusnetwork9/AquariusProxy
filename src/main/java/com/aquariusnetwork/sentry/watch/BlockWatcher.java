package com.aquariusnetwork.sentry.watch;

import com.aquarius.cache.data.entity.Entity;
import com.aquarius.feature.player.World;
import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.SentryConfig;
import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Confidence;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Names;
import com.aquariusnetwork.sentry.core.SentryEvent;
import com.aquariusnetwork.sentry.track.Attributor;
import com.aquariusnetwork.sentry.track.Cand;
import com.aquariusnetwork.sentry.track.Tracker;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockChangeEntry;
import org.geysermc.mcprotocollib.protocol.data.game.level.event.BreakBlockEventData;
import org.geysermc.mcprotocollib.protocol.data.game.level.event.LevelEventData;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockDestructionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelEventPacket;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.aquarius.Globals.CACHE;

/**
 * Block changes, crack animations, break particles, block events (containers, pistons, note blocks, bells)
 * and level events (bone meal, anvils, eyes of ender, server-wide events).
 */
public final class BlockWatcher {
    /** How long after a change we wait for late swing packets before blaming someone. */
    private static final long SETTLE_MS = 150;
    private static final double SNAPSHOT_RADIUS = 24;

    private final Hub hub;
    private final ExplosionWatcher explosions;
    private final ChunkWatcher chunks;
    private final Map<Long, Integer> viewers = new HashMap<>(); // worker thread only

    record Change(int x, int y, int z, int oldState, int newState, long time, String dim, List<Cand> cands) {}

    public BlockWatcher(Hub hub, ExplosionWatcher explosions, ChunkWatcher chunks) {
        this.hub = hub;
        this.explosions = explosions;
        this.chunks = chunks;
    }

    // ---------------------------------------------------------------- network thread

    public void onBlockChanges(BlockChangeEntry[] entries) {
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        Change[] changes = new Change[entries.length];
        int n = 0;
        List<Cand> shared = null;
        for (BlockChangeEntry e : entries) {
            int x = e.getX(), y = e.getY(), z = e.getZ();
            if (!World.isChunkLoadedBlockPos(x, z)) continue;
            int old = World.getBlockStateId(x, y, z);
            if (old == e.getBlock()) continue;
            if (shared == null) shared = Tracker.near(x + 0.5, y + 0.5, z + 0.5, SNAPSHOT_RADIUS);
            changes[n++] = new Change(x, y, z, old, e.getBlock(), now, dim, shared);
        }
        if (n == 0) return;
        final int count = n;
        hub.later(SETTLE_MS, () -> {
            for (int i = 0; i < count; i++) resolve(changes[i]);
        });
    }

    public void onDestruction(ClientboundBlockDestructionPacket p) {
        hub.tracker.cracking(p.getX(), p.getY(), p.getZ(), p.getBreakerEntityId(), System.currentTimeMillis());
    }

    public void onBlockEvent(ClientboundBlockEventPacket p) {
        String name = Names.blockNameById(p.getBlockId());
        int x = p.getX(), y = p.getY(), z = p.getZ();
        int type = p.getRawType(), value = p.getRawValue();
        boolean container = BlockRules.containerBlockEvent(name);
        if (!container && !name.equals("piston") && !name.equals("sticky_piston") && !name.equals("note_block") && !name.equals("bell")) return;
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        List<Cand> cands = Tracker.near(x + 0.5, y + 0.5, z + 0.5, SNAPSHOT_RADIUS);
        hub.later(SETTLE_MS, () -> blockEvent(name, x, y, z, type, value, now, dim, cands));
    }

    public void onLevelEvent(ClientboundLevelEventPacket p) {
        int id = p.getEvent().getId();
        int x = p.getX(), y = p.getY(), z = p.getZ();
        long now = System.currentTimeMillis();
        if (id == 2001) { // block break particles: someone (or something) destroyed this block
            hub.tracker.breakParticles(x, y, z, now);
            return;
        }
        String phrase = switch (id) {
            case 1505 -> "used bone meal on " + Names.blockName(World.getBlockStateId(x, y, z));
            case 1500 -> "filled a composter";
            case 1503 -> "placed an eye of ender in an end portal frame";
            case 1030 -> "used an anvil";
            case 1029 -> "wore out an anvil";
            case 1042 -> "used a grindstone";
            case 1044 -> "used a smithing table";
            case 1010 -> "started a record in a jukebox";
            case 1011 -> "stopped a jukebox";
            case 3003 -> "waxed copper";
            case 3004 -> "scraped wax off copper";
            case 3005 -> "scraped copper";
            case 1009 -> "put out a fire";
            case 3008 -> "finished brushing a block";
            case 1023 -> "WORLD:a wither was spawned";
            case 1028 -> "WORLD:the ender dragon died";
            case 1038 -> "WORLD:an end portal was opened";
            case 3000 -> "WORLD:an end gateway appeared";
            default -> null;
        };
        if (phrase == null) return;
        boolean broadcast = p.isBroadcast();
        String dim = Names.dimension();
        LevelEventData data = p.getData();
        List<Cand> cands = phrase.startsWith("WORLD:") ? List.of() : Tracker.near(x + 0.5, y + 0.5, z + 0.5, SNAPSHOT_RADIUS);
        hub.later(SETTLE_MS, () -> {
            if (phrase.startsWith("WORLD:")) {
                hub.emit(SentryEvent.of(Category.WORLD_EVENTS, "world_event", now).at(dim, x, y, z)
                    .put("level_event", id).put("broadcast", broadcast)
                    .msg(phrase.substring(6) + (broadcast ? " (server-wide event, exact coordinates)" : "")));
                return;
            }
            Attribution a = blame(cands, x, y, z, now);
            SentryEvent e = SentryEvent.of(Category.INTERACTIONS, "interaction", now).at(dim, x, y, z).by(a)
                .put("level_event", id).msg(a.who() + " " + phrase);
            if (data instanceof BreakBlockEventData b) e.put("block", Names.blockName(b.getBlockState()));
            hub.emit(e);
        });
    }

    // ---------------------------------------------------------------- worker thread

    private Attribution blame(List<Cand> cands, int x, int y, int z, long time) {
        return Attributor.blame(hub.tracker, cands, x + 0.5, y + 0.5, z + 0.5, time, hub.cfg().reach, 1500, 300);
    }

    private static boolean strong(Attribution a) {
        return a.confidence() == Confidence.CONFIRMED || a.confidence() == Confidence.HIGH || a.confidence() == Confidence.MEDIUM;
    }

    private Attribution entityAttribution(int entityId, String reason) {
        try {
            Entity e = CACHE.getEntityCache().get(entityId);
            if (e != null) {
                UUID u = e.getUuid();
                return Attribution.confirmed(Names.playerNameOrUuid(u), u, entityId, false, reason);
            }
        } catch (Throwable ignored) {
        }
        return Attribution.confirmed("entity#" + entityId, null, entityId, false, reason + " (player left view)");
    }

    void resolve(Change c) {
        String on = Names.blockName(c.oldState), nn = Names.blockName(c.newState);
        int x = c.x, y = c.y, z = c.z;
        boolean oAir = Names.isAir(on), nAir = Names.isAir(nn);
        boolean oFluid = BlockRules.fluid(on), nFluid = BlockRules.fluid(nn);

        if (nFluid && Names.stateOffset(c.newState) != 0) chunks.liveFlow(c.dim, x >> 4, z >> 4);
        if ((nAir || nFluid) && explosions.claim(c.dim, x, y, z, c.time)) return;

        Attribution a;
        int cracker = (nAir || nFluid) ? hub.tracker.cracker(x, y, z, c.time, 30_000) : -1;
        if (hub.tracker.selfActed(x, y, z, c.time, 2000)) {
            a = Attribution.confirmed(Names.selfName(), null, -1, true, "the bot dug or used this block");
        } else if (cracker >= 0) {
            a = entityAttribution(cracker, "crack animation named the breaker");
        } else {
            a = blame(c.cands, x, y, z, c.time);
        }
        boolean particles = (nAir || nFluid) && hub.tracker.hadBreakParticles(x, y, z, c.time, 1500);
        boolean evidence = strong(a) || particles;
        SentryConfig.Zone zone = hub.zoneAt(c.dim, x + 0.5, y, z + 0.5);

        if (on.equals(nn)) {
            stateChange(c, nn, a, evidence, zone);
            return;
        }

        // ---- fluids and fire (buckets, flint and steel) ----
        if (oAir && nFluid) {
            if (Names.stateOffset(c.newState) == 0 && strong(a)) emit(c, a, "bucket_pour", a.who() + " poured " + nn, on, nn, particles);
            return;
        }
        if (oFluid && nAir) {
            if (Names.stateOffset(c.oldState) == 0 && strong(a)) emit(c, a, "bucket_fill", a.who() + " scooped up " + on + " with a bucket", on, nn, particles);
            return;
        }
        if ((oAir || oFluid) && (nn.equals("fire") || nn.equals("soul_fire"))) {
            if (strong(a)) emit(c, a, "fire_lit", a.who() + " set a fire", on, nn, particles);
            return;
        }
        if (on.equals("fire") || on.equals("soul_fire")) return;

        // blocks broken into a waterlogged spot become water; blocks placed into water replace it
        boolean broke = nAir || nFluid;
        boolean placed = (oAir || oFluid) && !broke;

        if (!evidence) {
            if (BlockRules.noise(on) || BlockRules.noise(nn)) return;
            if (broke && BlockRules.falling(on) || placed && BlockRules.falling(nn)) return;
            if (BlockRules.maybeNatural(on) || BlockRules.maybeNatural(nn)) {
                if (!(broke && zone != null)) return;
            }
            if (zone == null && !hub.cfg().logUnattributedOutsideZones) return;
        } else if (oFluid && nFluid) {
            return;
        }

        if (broke) {
            emit(c, a, "block_break", a.who() + " broke " + on, on, nn, particles);
        } else if (placed) {
            if (BlockRules.plant(nn)) emit(c, a, "planted", a.who() + " planted " + nn, on, nn, particles);
            else emit(c, a, "block_place", a.who() + " placed " + nn, on, nn, particles);
        } else {
            String type = "block_replace";
            String msg = a.who() + " turned " + on + " into " + nn;
            if (nn.equals("farmland")) {
                type = "tilled";
                msg = a.who() + " tilled " + on;
            } else if (nn.equals("dirt_path")) {
                type = "path";
                msg = a.who() + " made a path from " + on;
            } else if (nn.startsWith("stripped_") && BlockRules.log(on)) {
                type = "stripped";
                msg = a.who() + " stripped " + on;
            } else if (nn.startsWith("waxed_") && nn.endsWith(on)) {
                type = "waxed";
                msg = a.who() + " waxed " + on;
            }
            emit(c, a, type, msg, on, nn, particles);
        }
    }

    private void emit(Change c, Attribution a, String type, String msg, String on, String nn, boolean particles) {
        SentryEvent e = SentryEvent.of(Category.BLOCKS, type, c.time).at(c.dim, c.x, c.y, c.z).by(a)
            .put("old", on).put("new", nn);
        if (particles) e.put("break_particles", true);
        hub.emit(e.msg(msg));
    }

    private void stateChange(Change c, String name, Attribution a, boolean evidence, SentryConfig.Zone zone) {
        if (!BlockRules.sensor(name)) return;
        Map<String, String[]> ch = Names.stateChanges(c.oldState, c.newState);
        if (ch.isEmpty()) return;
        String phrase = phrase(name, ch);
        if (phrase == null) return; // a deactivation (unpowered, cooled down): not interesting
        String diff = Names.stateDiff(c.oldState, c.newState);

        if (evidence && a.known()) {
            Category cat = name.equals("barrel") ? Category.CONTAINERS : Category.INTERACTIONS;
            hub.emit(SentryEvent.of(cat, name.equals("barrel") ? "container_open" : "interaction", c.time)
                .at(c.dim, c.x, c.y, c.z).by(a).put("block", name).put("change", diff)
                .msg(a.who() + " " + phrase));
            return;
        }
        if (!BlockRules.presenceSensor(name)) return;
        if (!hub.rateLimit("sensor|" + c.dim + "|" + c.x + "|" + c.y + "|" + c.z, 10_000)) return;
        Cand nearest = null;
        double best = 16 * 16;
        for (Cand k : c.cands) {
            double d = k.distSq(c.x + 0.5, c.y + 0.5, c.z + 0.5);
            if (d < best) {
                best = d;
                nearest = k;
            }
        }
        if (nearest != null) {
            hub.emit(SentryEvent.of(Category.SENSORS, "sensor_seen", c.time).at(c.dim, c.x, c.y, c.z)
                .put("block", name).put("change", diff).put("nearest_player", nearest.name())
                .put("nearest_distance", Math.round(Math.sqrt(best) * 10) / 10.0).put("noAlert", true)
                .msg(name + " " + diff + " (nearest player " + nearest.name() + ", " + Math.round(Math.sqrt(best)) + " m)"));
        } else {
            hub.emit(SentryEvent.of(Category.SENSORS, "unseen_activity", c.time).at(c.dim, c.x, c.y, c.z)
                .put("block", name).put("change", diff)
                .msg(name + " changed (" + diff + ") with no player in sight: a player, mob or item is there"));
        }
    }

    /** A readable phrase for an activation, or null for deactivations. */
    static String phrase(String name, Map<String, String[]> ch) {
        String[] v;
        if ((v = ch.get("open")) != null) return (v[1].equals("true") ? "opened " : "closed ") + name;
        if ((v = ch.get("powered")) != null) {
            if (!v[1].equals("true")) return null;
            if (name.endsWith("_button")) return "pressed " + name;
            if (name.endsWith("_pressure_plate")) return "stepped on " + name;
            if (name.equals("lever")) return "switched a lever";
            if (name.startsWith("tripwire")) return "tripped a tripwire";
            return "powered " + name;
        }
        if ((v = ch.get("power")) != null) {
            if (v[1].equals("0")) return null;
            if (v[0].equals("0")) return name.endsWith("_pressure_plate") ? "stepped on " + name : "activated " + name;
            return null;
        }
        if ((v = ch.get("sculk_sensor_phase")) != null) return v[1].equals("active") ? "set off " + name : null;
        if ((v = ch.get("shrieking")) != null) return v[1].equals("true") ? "set off " + name : null;
        if ((v = ch.get("note")) != null) return "tuned a note block to note " + v[1];
        if ((v = ch.get("delay")) != null) return "set a repeater to delay " + v[1];
        if ((v = ch.get("mode")) != null) return "set a comparator to " + v[1];
        if ((v = ch.get("bites")) != null) return "ate a slice of cake";
        if ((v = ch.get("lit")) != null) return (v[1].equals("true") ? "lit " : "put out ") + name;
        if ((v = ch.get("charges")) != null) return (Integer.parseInt(v[1]) > Integer.parseInt(v[0]) ? "charged a respawn anchor to " + v[1] : "used a respawn anchor");
        if ((v = ch.get("has_book")) != null) return v[1].equals("true") ? "put a book on a lectern" : "took the book from a lectern";
        if ((v = ch.get("has_record")) != null) return v[1].equals("true") ? "put a record in a jukebox" : "took the record out of a jukebox";
        if ((v = ch.get("occupied")) != null) return v[1].equals("true") ? "got into a bed" : null;
        if ((v = ch.get("eye")) != null) return v[1].equals("true") ? "placed an eye of ender in an end portal frame" : null;
        if ((v = ch.get("level")) != null && name.equals("composter")) return "used a composter";
        if ((v = ch.get("honey_level")) != null) return Integer.parseInt(v[1]) < Integer.parseInt(v[0]) ? "harvested honey from " + name : null;
        if ((v = ch.get("triggered")) != null) return v[1].equals("true") ? "triggered " + name : null;
        if ((v = ch.get("disarmed")) != null) return v[1].equals("true") ? "cut a tripwire" : null;
        for (String k : ch.keySet()) if (k.startsWith("slot_")) return "moved a book in a chiseled bookshelf";
        return null;
    }

    void blockEvent(String name, int x, int y, int z, int type, int value, long time, String dim, List<Cand> cands) {
        long key = Tracker.pack(x, y, z);
        if (BlockRules.containerBlockEvent(name)) {
            if (type != 1) return;
            int prev = viewers.getOrDefault(key, 0);
            if (value == 0) viewers.remove(key);
            else viewers.put(key, value);
            if (viewers.size() > 5000) viewers.clear();
            if (value > prev) {
                Attribution a = blame(cands, x, y, z, time);
                hub.emit(SentryEvent.of(Category.CONTAINERS, "container_open", time).at(dim, x, y, z).by(a)
                    .put("block", name).put("viewers", value)
                    .msg(a.who() + " opened " + name + (value > 1 ? " (" + value + " people looking in)" : "")));
            } else if (value == 0 && prev > 0) {
                hub.emit(SentryEvent.of(Category.CONTAINERS, "container_close", time).at(dim, x, y, z)
                    .put("block", name).put("noAlert", true).msg(name + " closed"));
            }
            return;
        }
        if (name.equals("bell")) {
            Attribution a = blame(cands, x, y, z, time);
            hub.emit(SentryEvent.of(Category.INTERACTIONS, "interaction", time).at(dim, x, y, z).by(a).put("block", name)
                .msg(a.who() + " rang a bell"));
            return;
        }
        if (!hub.rateLimit("redstone|" + dim + "|" + key, 30_000)) return;
        String msg = name.equals("note_block") ? "note block played" : name + (type == 0 ? " extended" : " retracted");
        hub.emit(SentryEvent.of(Category.REDSTONE, name.equals("note_block") ? "note_block" : "piston", time)
            .at(dim, x, y, z).put("block", name).put("noAlert", true).msg(msg + " (repeats at this spot hidden for 30 s)"));
    }
}
