package com.aquarius.feature.highways;

import java.util.List;

public record Highway(
    String name,
    String category,
    String surface,
    String dim,
    Integer radius,
    Integer yLevel,
    List<Segment> segments
) {
    public boolean usable() {
        return !"planned".equals(surface);
    }

    public record Segment(int x1, int z1, int x2, int z2) {
        public double[] closestPoint(double px, double pz) {
            double dx = (double) x2 - x1;
            double dz = (double) z2 - z1;
            double len2 = dx * dx + dz * dz;
            if (len2 == 0.0) {
                return new double[] {x1, z1};
            }
            double t = ((px - x1) * dx + (pz - z1) * dz) / len2;
            t = Math.max(0.0, Math.min(1.0, t));
            return new double[] {x1 + t * dx, z1 + t * dz};
        }

        public double distanceTo(double px, double pz) {
            double[] c = closestPoint(px, pz);
            return Math.hypot(px - c[0], pz - c[1]);
        }
    }
}
