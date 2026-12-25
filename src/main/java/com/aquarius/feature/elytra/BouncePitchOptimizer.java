// SPDX-License-Identifier: GPL-3.0-or-later
//
// Ported from the Musheor addon (https://github.com/musheck/musheor-addon), copyright (c) musheck,
// licensed GPL-3.0-or-later. Adapted for AquariusProxy: lazy background solve via get().

package com.aquarius.feature.elytra;

public final class BouncePitchOptimizer {
    private static final double DRAG_H     = 0.99F;
    private static final double DRAG_V     = 0.98F;
    private static final double JUMP_BOOST = 0.2;
    private static final double LIFT_KEPT  = 0.9;

    private static final double MAX_Y  = 2.5,  STEP_Y = 0.01;
    private static final double MIN_VY = -1.0, MAX_VY = 0.5, STEP_VY = 0.01;
    private static final int    NY  = (int) Math.round(MAX_Y / STEP_Y) + 1;
    private static final int    NVY = (int) Math.round((MAX_VY - MIN_VY) / STEP_VY) + 1;

    private static final double SOLVE_PITCH_STEP = 2.0;
    private static final double RUN_PITCH_STEP   = 0.5;

    private static volatile BouncePitchOptimizer instance;
    private static volatile boolean solving;

    public static BouncePitchOptimizer get() {
        if (instance == null && !solving) {
            synchronized (BouncePitchOptimizer.class) {
                if (instance == null && !solving) {
                    solving = true;
                    var t = new Thread(() -> instance = solve(0.08, 0.42), "bounce-pitch-solver");
                    t.setDaemon(true);
                    t.start();
                }
            }
        }
        return instance;
    }

    private final double gravity;
    private final double jumpVelocity;
    private final float[] value = new float[NY * NVY];
    private double rate;

    private BouncePitchOptimizer(double gravity, double jumpVelocity) {
        this.gravity      = gravity;
        this.jumpVelocity = jumpVelocity;
    }

    public static BouncePitchOptimizer solve(double gravity, double jumpVelocity) {
        BouncePitchOptimizer opt = new BouncePitchOptimizer(gravity, jumpVelocity);
        opt.rate = opt.hopRate(72.4);
        for (int i = 0; i < 4; i++) {
            opt.valueIterate();
            double next = opt.simulatedRate();
            if (Math.abs(next - opt.rate) < 1e-7) { opt.rate = next; break; }
            opt.rate = next;
        }
        return opt;
    }

    public double gravity()      { return gravity; }
    public double jumpVelocity() { return jumpVelocity; }

    public double steadyStateSpeed() { return rate * DRAG_H / (1 - DRAG_H); }

    public float pitchFor(double heightAboveGround, double vy, boolean onGround) {
        double y = Math.max(0, heightAboveGround);
        if (onGround) { y = 0; vy = Math.max(jumpVelocity, vy); }

        double bestPitch = 90, bestScore = Double.NEGATIVE_INFINITY;
        for (double p = 90; p >= 0; p -= RUN_PITCH_STEP) {
            double score = lookahead(y, vy, cos2(p));
            if (score > bestScore) { bestScore = score; bestPitch = p; }
        }
        return (float) bestPitch;
    }

    private void valueIterate() {
        int actions = (int) Math.round(90 / SOLVE_PITCH_STEP) + 1;
        double[] cos2 = new double[actions];
        for (int a = 0; a < actions; a++) cos2[a] = cos2(90 - a * SOLVE_PITCH_STEP);
        float[] next = new float[value.length];
        for (int iter = 0; iter < 200; iter++) {
            double maxDelta = 0;
            for (int iy = 0; iy < NY; iy++) {
                double y = iy * STEP_Y;
                for (int iv = 0; iv < NVY; iv++) {
                    double vy = MIN_VY + iv * STEP_VY;
                    double best = Double.NEGATIVE_INFINITY;
                    for (int a = 0; a < actions; a++) {
                        double s = lookahead(y, vy, cos2[a]);
                        if (s > best) best = s;
                    }
                    int idx = iy * NVY + iv;
                    next[idx] = (float) best;
                    maxDelta = Math.max(maxDelta, Math.abs(best - value[idx]));
                }
            }
            System.arraycopy(next, 0, value, 0, value.length);
            if (maxDelta < 1e-7) break;
        }
    }

    private double lookahead(double y, double vy, double h) {
        double mid = vy + gravity * (-1.0 + h * 0.75);
        double lift = mid < 0 ? mid * -0.1 * h : 0;
        double vyNext = (mid + lift) * DRAG_V;
        double yNext = y + vyNext;

        double reward = LIFT_KEPT * lift - rate;
        if (yNext <= 0) return reward;
        return reward + valueAt(yNext, vyNext);
    }

    private static double cos2(double pitch) {
        double c = Math.cos((float) pitch * (float) (Math.PI / 180.0));
        return c * c;
    }

    private double valueAt(double y, double vy) {
        double fy = Math.min(Math.max(y / STEP_Y, 0), NY - 1.0001);
        double fv = Math.min(Math.max((vy - MIN_VY) / STEP_VY, 0), NVY - 1.0001);
        int iy = (int) fy, iv = (int) fv;
        double ty = fy - iy, tv = fv - iv;
        int i = iy * NVY + iv;
        double a = value[i]       + (value[i + 1]       - value[i])       * tv;
        double b = value[i + NVY] + (value[i + NVY + 1] - value[i + NVY]) * tv;
        return a + (b - a) * ty;
    }

    private double simulatedRate() {
        double y = 0, vy = 0, boost = JUMP_BOOST;
        boolean ground = true;
        for (int t = 1; t < 400; t++) {
            double p = pitchFor(y, vy, ground);
            if (ground) { vy = Math.max(jumpVelocity, vy); ground = false; }
            double[] s = glide(vy, p);
            vy = s[0];
            boost += LIFT_KEPT * s[1];
            y += vy;
            if (y <= 0) return boost / t;
        }
        return rate;
    }

    private double hopRate(double pitch) {
        double y = 0, vy = jumpVelocity, boost = JUMP_BOOST;
        for (int t = 1; t < 400; t++) {
            double[] s = glide(vy, pitch);
            vy = s[0];
            boost += LIFT_KEPT * s[1];
            y += vy;
            if (y <= 0) return boost / t;
        }
        return 0;
    }

    private double[] glide(double vy, double pitch) {
        double h = cos2(pitch);
        double mid = vy + gravity * (-1.0 + h * 0.75);
        double lift = mid < 0 ? mid * -0.1 * h : 0;
        return new double[] { (mid + lift) * DRAG_V, lift };
    }
}
