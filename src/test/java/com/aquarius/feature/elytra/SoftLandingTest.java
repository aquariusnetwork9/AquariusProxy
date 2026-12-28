package com.aquarius.feature.elytra;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SoftLandingTest {
    @Test
    void stopsAboveTheSpotAndSinksOntoItSlowly() {
        var random = new Random(4);
        for (int run = 0; run < 100; run++) {
            double angle = random.nextDouble() * Math.PI * 2, dist = 5 + random.nextDouble() * 60, height = 40 + random.nextDouble() * 80;
            double x = Math.cos(angle) * dist, z = Math.sin(angle) * dist, y = height;
            double[] v = {random.nextDouble() * 3 - 1.5, random.nextDouble() - 0.7, random.nextDouble() * 3 - 1.5};
            int ticks = 0;
            while (y > 0 && ticks++ < 1500) {
                boolean sink = Math.hypot(x, z) < SoftLanding.COLUMN_RADIUS;
                var aim = SoftLanding.steer(v[0], v[1], v[2], -x, -z, sink ? y : 0, sink);
                SoftLanding.glide(v, aim.yaw(), aim.pitch());
                x += v[0]; y += v[1]; z += v[2];
            }
            assertTrue(y <= 0, "never came down in run " + run);
            assertTrue(Math.hypot(x, z) < 0.5, "missed the spot by " + Math.hypot(x, z) + " in run " + run);
            assertTrue(v[1] > -0.3, "came down at " + v[1] + " in run " + run);
        }
    }

    @Test
    void glidesDownALaneWithoutLeavingIt() {
        var random = new Random(5);
        for (int run = 0; run < 400; run++) {
            double angle = random.nextDouble() * Math.PI * 2;
            var lane = new AirLane(0, 0, 0, Math.cos(angle), Math.sin(angle), 0.5 + 0.2 * (run % 3), 15 + random.nextInt(33));
            double x = lane.pointX(lane.length()) + random.nextDouble() * 2 - 1, z = lane.pointZ(lane.length()) + random.nextDouble() * 2 - 1;
            double y = lane.heightAt(lane.length()) + 0.5 + random.nextDouble() * 0.5;
            double[] v = {random.nextDouble() * 0.3 - 0.15, -0.2, random.nextDouble() * 0.3 - 0.15};
            int ticks = 0;
            while (y > 0 && ticks++ < 600) {
                var aim = SoftLanding.follow(lane, x, y, z, v[0], v[1], v[2]);
                SoftLanding.glide(v, aim.yaw(), aim.pitch());
                x += v[0]; y += v[1]; z += v[2];
                double along = lane.along(x, z), off = y - lane.heightAt(along);
                assertTrue(lane.aside(x, z) < 1.7 && along > -1, "drifted sideways in run " + run);
                if (along > 1.2) assertTrue(off < 2 && off > -2.2, "off the lane by " + off + " in run " + run);
            }
            assertTrue(y <= 0, "never came down in run " + run);
            assertTrue(v[1] > -0.3, "came down at " + v[1] + " in run " + run);
        }
    }
}
