package com.aquarius.feature.combat;

import org.jspecify.annotations.Nullable;

public final class BowBallistics {
    private BowBallistics() {}

    public static final double DRAG = 0.99;
    public static final double GRAVITY = 0.05;
    public static final double BOW_SPEED = 3.0;
    public static final double CROSSBOW_SPEED = 3.15;

    public record Solution(float yaw, float pitch, int flightTicks) {}

    public static @Nullable Solution solve(double lx, double ly, double lz,
                                           double tx, double ty, double tz,
                                           double v0, int maxTicks) {
        double dx = tx - lx, dz = tz - lz;
        double distH = Math.sqrt(dx * dx + dz * dz);
        double dy = ty - ly;
        float yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)));

        Solution best = null;
        double bestErr = Double.MAX_VALUE;
        double prevErr = Double.NaN;
        for (double pitch = 30.0; pitch >= -89.0; pitch -= 0.5) {
            double[] r = heightAtDistance(v0, Math.toRadians(pitch), distH, maxTicks);
            if (r == null) continue;
            double err = r[0] - dy;
            if (!Double.isNaN(prevErr) && (prevErr <= 0) != (err <= 0)) {
                double refinedPitch = refine(v0, distH, dy, pitch + 0.5, pitch, maxTicks);
                double[] rr = heightAtDistance(v0, Math.toRadians(refinedPitch), distH, maxTicks);
                int ticks = rr != null ? (int) rr[1] : maxTicks;
                return new Solution(yaw, (float) refinedPitch, ticks);
            }
            prevErr = err;
            double aerr = Math.abs(err);
            if (aerr < bestErr) { bestErr = aerr; best = new Solution(yaw, (float) pitch, (int) r[1]); }
        }
        return bestErr <= 1.5 ? best : null;
    }

    private static double refine(double v0, double distH, double dy, double hi, double lo, int maxTicks) {
        for (int i = 0; i < 18; i++) {
            double mid = (hi + lo) / 2.0;
            double[] r = heightAtDistance(v0, Math.toRadians(mid), distH, maxTicks);
            double err = (r == null ? -1e9 : r[0] - dy);
            double[] rHi = heightAtDistance(v0, Math.toRadians(hi), distH, maxTicks);
            double errHi = (rHi == null ? -1e9 : rHi[0] - dy);
            if ((errHi <= 0) != (err <= 0)) lo = mid; else hi = mid;
        }
        return (hi + lo) / 2.0;
    }

    private static @Nullable double[] heightAtDistance(double v0, double pitchRad, double distH, int maxTicks) {
        double cos = Math.cos(pitchRad);
        double vH = v0 * cos;
        double vy = v0 * -Math.sin(pitchRad);
        double h = 0, y = 0;
        double prevH = 0, prevY = 0;
        for (int t = 0; t < maxTicks; t++) {
            prevH = h; prevY = y;
            h += vH; y += vy;
            vH *= DRAG; vy *= DRAG;
            vy -= GRAVITY;
            if (h >= distH) {
                double frac = (distH - prevH) / (h - prevH);
                return new double[]{ prevY + (y - prevY) * frac, t + frac };
            }
        }
        return null;
    }
}
