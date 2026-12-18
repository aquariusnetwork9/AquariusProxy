package com.aquariusnetwork.sentry.watch;

import com.aquarius.cache.data.entity.Entity;
import com.aquarius.feature.player.World;
import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Names;
import com.aquariusnetwork.sentry.core.SentryEvent;
import com.aquariusnetwork.sentry.track.Attributor;
import com.aquariusnetwork.sentry.track.Cand;
import com.aquariusnetwork.sentry.track.Tracker;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundExplodePacket;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.aquarius.Globals.CACHE;

/**
 * Explosions: where, what blew up (the entity or block at the centre when the packet arrived), who placed
 * an end crystal and who probably set it off, and how many blocks it destroyed.
 */
public final class ExplosionWatcher {
    private final Hub hub;
    /** crystal entity id -> who placed it (from the spawn attribution) */
    public final Map<Integer, Attribution> crystalPlacers = new ConcurrentHashMap<>();
    private final List<Boom> recent = new ArrayList<>(); // worker thread only

    static final class Boom {
        double x, y, z;
        long time;
        String dim;
        String cause;
        Attribution placer, trigger;
        int blocks;
        boolean emitted;
    }

    public ExplosionWatcher(Hub hub) {
        this.hub = hub;
    }

    /** Network thread: capture what is at the centre before the cache forgets it. */
    public void onExplode(ClientboundExplodePacket p) {
        long now = System.currentTimeMillis();
        double x = p.getCenterX(), y = p.getCenterY(), z = p.getCenterZ();
        String dim = Names.dimension();
        String cause = null;
        int causeId = -1;
        double cx = x, cy = y, cz = z;
        try {
            double best = 4.0; // within 2 blocks
            for (Entity e : CACHE.getEntityCache().getEntities().values()) {
                String t = Names.entityType(e.getEntityType());
                if (!(t.equals("end_crystal") || t.equals("tnt") || t.equals("tnt_minecart") || t.equals("creeper")
                    || t.equals("fireball") || t.equals("wither_skull") || t.equals("wither") || t.equals("wind_charge")
                    || t.equals("breeze_wind_charge") || t.equals("small_fireball"))) continue;
                double dx = e.getX() - x, dy = e.getY() - y, dz = e.getZ() - z;
                double d = dx * dx + dy * dy + dz * dz;
                if (d < best) {
                    best = d;
                    cause = t;
                    causeId = e.getEntityId();
                    cx = e.getX();
                    cy = e.getY() + 1;
                    cz = e.getZ();
                }
            }
            if (cause == null) {
                int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
                for (int dy = 0; dy >= -1 && cause == null; dy--) {
                    String n = Names.blockName(World.getBlockStateId(bx, by + dy, bz));
                    if (n.endsWith("_bed") || n.equals("respawn_anchor")) cause = n;
                }
            }
        } catch (Throwable ignored) {
        }
        List<Cand> cands = Tracker.near(cx, cy, cz, hub.cfg().reach + 2);
        final String fCause = cause;
        final int fId = causeId;
        final double fx = cx, fy = cy, fz = cz;
        hub.run(() -> {
            Boom b = new Boom();
            b.x = x;
            b.y = y;
            b.z = z;
            b.time = now;
            b.dim = dim;
            b.cause = fCause == null ? "unknown" : fCause;
            if (fCause != null && (fCause.equals("end_crystal") || fCause.endsWith("_bed") || fCause.equals("respawn_anchor") || fCause.equals("tnt_minecart"))) {
                // crystals are set off by a hit; beds/anchors by a click: both swing the arm
                b.trigger = Attributor.blame(hub.tracker, cands, fx, fy, fz, now, hub.cfg().reach, 1000, 150);
            }
            if (fId >= 0) b.placer = crystalPlacers.remove(fId);
            recent.add(b);
            hub.later(1500, () -> emit(b));
        });
    }

    /** Worker thread: if a block vanished near a fresh explosion, count it there instead of blaming a player. */
    public boolean claim(String dim, int x, int y, int z, long time) {
        for (Boom b : recent) {
            if (!b.dim.equals(dim) || time - b.time > 1500 || time < b.time - 100) continue;
            double dx = x + 0.5 - b.x, dy = y + 0.5 - b.y, dz = z + 0.5 - b.z;
            if (dx * dx + dy * dy + dz * dz <= 12 * 12) {
                b.blocks++;
                return true;
            }
        }
        return false;
    }

    private void emit(Boom b) {
        b.emitted = true;
        StringBuilder msg = new StringBuilder("explosion (" + b.cause.replace('_', ' ') + ")");
        if (b.placer != null && b.placer.known()) msg.append(", crystal placed by ").append(b.placer.name());
        if (b.trigger != null && b.trigger.known()) msg.append(", probably set off by ").append(b.trigger.name());
        if (b.blocks > 0) msg.append(", ").append(b.blocks).append(" blocks destroyed");
        SentryEvent e = SentryEvent.of(Category.EXPLOSIONS, "explosion", b.time).at(b.dim, b.x, b.y, b.z)
            .put("cause", b.cause).put("blocks_destroyed", b.blocks);
        if (b.trigger != null && b.trigger.known()) e.by(b.trigger);
        if (b.placer != null && b.placer.known()) e.put("placed_by", b.placer.name()).put("placed_confidence", b.placer.confidence().name());
        hub.emit(e.msg(msg.toString()));
        long now = System.currentTimeMillis();
        for (Iterator<Boom> it = recent.iterator(); it.hasNext(); ) {
            Boom o = it.next();
            if (o.emitted && now - o.time > 3000) it.remove();
        }
    }
}
