package com.aquarius.feature.elytra;

/** Steers a glide so it stops above a spot and sinks onto it, slow enough to take no fall damage. */
public final class SoftLanding {
    public static final double COLUMN_RADIUS = 1.2;
    private static final int[] PITCHES = {-40, -25, -12, 0, 10, 20, 30, 40, 50, 60, 70};
    private static final int YAW_STEP = 15;
    private static final double MAX_SPEED = 1.6;
    private static final double LANE_SPEED = 0.5;

    private SoftLanding() {}

    public record Aim(float yaw, float pitch) {}

    /**
     * @param dx     offset to the spot
     * @param room   height left to lose here
     * @param sink   straight above the spot, so go down
     */
    public static Aim steer(double vx, double vy, double vz, double dx, double dz, double room, boolean sink) {
        double dist = Math.hypot(dx, dz);
        double speed = Math.min(MAX_SPEED, dist * 0.13);
        double wantX = dist < 1e-6 ? 0 : dx / dist * speed;
        double wantZ = dist < 1e-6 ? 0 : dz / dist * speed;
        double wantY = sink || room > 6 ? -Math.min(1.5, Math.max(0.12, (room - 2) * 0.06)) : 0.05;
        return closest(vx, vy, vz, wantX, wantY, wantZ);
    }

    /** Glides down a lane to its floor. */
    public static Aim follow(AirLane lane, double x, double y, double z, double vx, double vy, double vz) {
        double left = Math.hypot(lane.pointX(0) - x, lane.pointZ(0) - z);
        if (left < COLUMN_RADIUS) return steer(vx, vy, vz, lane.pointX(0) - x, lane.pointZ(0) - z, y - lane.y(), true);
        double along = lane.along(x, z), next = Math.max(0, along - 4);
        double dx = lane.pointX(next) - x, dz = lane.pointZ(next) - z, n = Math.max(1e-6, Math.hypot(dx, dz));
        double speed = Math.min(LANE_SPEED, left * 0.13);
        double wantY = (left > 2 ? -lane.slope() * speed : 0) + (lane.heightAt(along) - y) * 0.12;
        return closest(vx, vy, vz, dx / n * speed, wantY, dz / n * speed);
    }

    private static Aim closest(double vx, double vy, double vz, double wantX, double wantY, double wantZ) {
        double best = Double.MAX_VALUE;
        int bestYaw = 0, bestPitch = 0;
        double[] m = new double[3];
        for (int pitch : PITCHES) {
            for (int yaw = -180; yaw < 180; yaw += YAW_STEP) {
                m[0] = vx; m[1] = vy; m[2] = vz;
                glide(m, yaw, pitch);
                double ex = m[0] - wantX, ey = m[1] - wantY, ez = m[2] - wantZ;
                double cost = ex * ex + ez * ez + 0.35 * ey * ey;
                if (cost < best) { best = cost; bestYaw = yaw; bestPitch = pitch; }
            }
        }
        return new Aim(bestYaw, bestPitch);
    }

    /** One tick of vanilla elytra movement without a rocket. */
    public static void glide(double[] m, double yaw, double pitch) {
        double p = Math.toRadians(pitch), w = Math.toRadians(yaw);
        double cos = Math.cos(p), lift = cos * cos;
        double lx = -Math.sin(w), lz = Math.cos(w);
        double flat = Math.hypot(m[0], m[2]);
        m[1] += 0.08 * (-1.0 + lift * 0.75);
        if (m[1] < 0) {
            double k = m[1] * -0.1 * lift;
            m[1] += k; m[0] += lx * k; m[2] += lz * k;
        }
        if (p < 0) {
            double k = flat * -Math.sin(p) * 0.04;
            m[1] += k * 3.2; m[0] -= lx * k; m[2] -= lz * k;
        }
        m[0] += (lx * flat - m[0]) * 0.1;
        m[2] += (lz * flat - m[2]) * 0.1;
        m[0] *= 0.99; m[1] *= 0.98; m[2] *= 0.99;
    }
}
