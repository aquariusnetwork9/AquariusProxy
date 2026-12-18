package com.aquariusnetwork.sentry.track;

import com.aquarius.cache.data.PlayerCache;
import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquariusnetwork.sentry.core.Names;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.Pose;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.aquarius.Globals.CACHE;

/**
 * Short-lived evidence used to blame actions on players: arm swings, the bot's own actions, crack
 * animations, break particles. Written from the network thread, read from the worker thread.
 */
public final class Tracker {
    private static final int SWINGS_KEPT = 8;

    /** entity id -> recent swing times (ring buffer) */
    private final Map<Integer, long[]> swings = new ConcurrentHashMap<>();
    /** packed block pos -> [breakerEntityId, time] from ClientboundBlockDestruction */
    private final Map<Long, long[]> cracking = new ConcurrentHashMap<>();
    /** packed block pos -> time of break particles (level event 2001) */
    private final Map<Long, Long> breakParticles = new ConcurrentHashMap<>();
    /** packed block pos -> time the bot itself dug or used that block */
    private final Map<Long, Long> selfDig = new ConcurrentHashMap<>();
    private final Map<Long, Long> selfUse = new ConcurrentHashMap<>();
    public volatile long selfSwing;

    public static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    public void swing(int entityId, long t) {
        long[] ring = swings.computeIfAbsent(entityId, k -> new long[SWINGS_KEPT]);
        synchronized (ring) {
            System.arraycopy(ring, 0, ring, 1, SWINGS_KEPT - 1);
            ring[0] = t;
        }
    }

    /** Whether the entity swung between from and to (ms). */
    public boolean swung(int entityId, boolean self, long from, long to) {
        if (self) return selfSwing >= from && selfSwing <= to;
        long[] ring = swings.get(entityId);
        if (ring == null) return false;
        synchronized (ring) {
            for (long t : ring) if (t >= from && t <= to) return true;
        }
        return false;
    }

    public void cracking(int x, int y, int z, int breaker, long t) {
        cracking.put(pack(x, y, z), new long[]{breaker, t});
    }

    /** Entity id that was cracking this block within the window, or -1. */
    public int cracker(int x, int y, int z, long now, long windowMs) {
        long[] v = cracking.get(pack(x, y, z));
        if (v == null || now - v[1] > windowMs) return -1;
        return (int) v[0];
    }

    public void breakParticles(int x, int y, int z, long t) {
        breakParticles.put(pack(x, y, z), t);
    }

    public boolean hadBreakParticles(int x, int y, int z, long now, long windowMs) {
        Long t = breakParticles.get(pack(x, y, z));
        return t != null && Math.abs(now - t) <= windowMs;
    }

    public void selfDig(int x, int y, int z, long t) {
        selfDig.put(pack(x, y, z), t);
    }

    public void selfUse(int x, int y, int z, long t) {
        selfUse.put(pack(x, y, z), t);
    }

    /** The bot dug this exact block, or used this block or a neighbour (placing goes against a face). */
    public boolean selfActed(int x, int y, int z, long now, long windowMs) {
        Long t = selfDig.get(pack(x, y, z));
        if (t != null && now - t <= windowMs) return true;
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++) {
                    if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 1) continue;
                    Long u = selfUse.get(pack(x + dx, y + dy, z + dz));
                    if (u != null && now - u <= windowMs) return true;
                }
        return false;
    }

    public void forget(int entityId) {
        swings.remove(entityId);
    }

    /** Drop old evidence. Called once a second. */
    public void expire(long now) {
        cracking.values().removeIf(v -> now - v[1] > 60_000);
        breakParticles.values().removeIf(t -> now - t > 10_000);
        selfDig.values().removeIf(t -> now - t > 10_000);
        selfUse.values().removeIf(t -> now - t > 10_000);
    }

    public void reset() {
        swings.clear();
        cracking.clear();
        breakParticles.clear();
        selfDig.clear();
        selfUse.clear();
        selfSwing = 0;
    }

    // ---- snapshots -------------------------------------------------------------------------

    /** Players (and the bot) whose eyes are within radius of the point, right now. */
    public static List<Cand> near(double x, double y, double z, double radius) {
        List<Cand> out = new ArrayList<>(4);
        double r2 = radius * radius;
        try {
            int selfId = CACHE.getPlayerCache().getEntityId();
            for (EntityPlayer p : CACHE.getEntityCache().getPlayers().values()) {
                if (p.getEntityId() == selfId || p.isSelfPlayer()) continue;
                Cand c = cand(p);
                if (c.distSq(x, y, z) <= r2) out.add(c);
            }
            Cand s = self();
            if (s != null && s.distSq(x, y, z) <= r2) out.add(s);
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static Cand cand(EntityPlayer p) {
        double eye = eyeHeight(p);
        UUID uuid = p.getUuid();
        String name = Names.playerNameOrUuid(uuid);
        double[] l = look(p.getYaw(), p.getPitch());
        return new Cand(p.getEntityId(), name, uuid, false, p.getX(), p.getY() + eye, p.getZ(), l[0], l[1], l[2], p.getY());
    }

    public static Cand self() {
        try {
            PlayerCache pc = CACHE.getPlayerCache();
            double[] l = look(pc.getYaw(), pc.getPitch());
            UUID uuid = null;
            try {
                uuid = CACHE.getProfileCache().getProfile().getId();
            } catch (Throwable ignored) {
            }
            return new Cand(pc.getEntityId(), Names.selfName(), uuid, true, pc.getX(), pc.getEyeY(), pc.getZ(), l[0], l[1], l[2], pc.getY());
        } catch (Throwable t) {
            return null;
        }
    }

    public static double eyeHeight(Entity e) {
        try {
            Pose pose = e.getPose();
            if (pose == null) return 1.62;
            return switch (pose) {
                case SNEAKING -> 1.27;
                case SWIMMING, FALL_FLYING, SPIN_ATTACK -> 0.4;
                case SLEEPING -> 0.2;
                default -> 1.62;
            };
        } catch (Throwable t) {
            return 1.62;
        }
    }

    public static double[] look(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        double cp = Math.cos(pitch);
        return new double[]{-Math.sin(yaw) * cp, -Math.sin(pitch), Math.cos(yaw) * cp};
    }
}
