package com.aquarius.feature.location;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class PlayerLocations {
    public record Pos(double x, double y, double z, String dimension, long timestampMs) {}

    private static final Map<UUID, Pos> POSITIONS = new ConcurrentHashMap<>();

    private PlayerLocations() {}

    public static void report(UUID uuid, double x, double y, double z, String dimension) {
        if (uuid == null) return;
        String dim = dimension == null ? ""
            : (dimension.contains(":") ? dimension.substring(dimension.indexOf(':') + 1) : dimension).toLowerCase();
        POSITIONS.put(uuid, new Pos(x, y, z, dim, System.currentTimeMillis()));
    }

    public static Optional<Pos> get(UUID uuid, long maxAgeMs) {
        if (uuid == null) return Optional.empty();
        Pos p = POSITIONS.get(uuid);
        if (p == null) return Optional.empty();
        if (maxAgeMs > 0 && System.currentTimeMillis() - p.timestampMs() > maxAgeMs) return Optional.empty();
        return Optional.of(p);
    }

    public static void clear(UUID uuid) { if (uuid != null) POSITIONS.remove(uuid); }
}
