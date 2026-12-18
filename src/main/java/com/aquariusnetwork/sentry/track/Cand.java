package com.aquariusnetwork.sentry.track;

import java.util.UUID;

/** A player's position and view direction, captured when something happened. */
public record Cand(int id, String name, UUID uuid, boolean self,
                   double ex, double ey, double ez,   // eye position
                   double lx, double ly, double lz,   // unit look vector
                   double feetY) {

    public double distSq(double x, double y, double z) {
        double dx = x - ex, dy = y - ey, dz = z - ez;
        return dx * dx + dy * dy + dz * dz;
    }

    /** Angle in degrees between the look direction and the direction to the point. */
    public double angleTo(double x, double y, double z) {
        double dx = x - ex, dy = y - ey, dz = z - ez;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return 0;
        double dot = (dx * lx + dy * ly + dz * lz) / len;
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, dot))));
    }
}
