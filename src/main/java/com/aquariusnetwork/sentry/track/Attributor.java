package com.aquariusnetwork.sentry.track;

import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Confidence;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Blames an action at a point on one of the players who were near it.
 *
 * Evidence per candidate:
 *  - reach: eye within {@code reach} blocks of the target centre (required)
 *  - swing: an arm swing between {@code before} ms before and {@code after} ms after the event
 *  - look:  the angle between the view direction and the target is small for the distance
 *    (placing aims at a neighbouring face, so the allowance is about one block wide)
 */
public final class Attributor {
    private Attributor() {}

    public record Scored(Cand cand, double dist, boolean swing, boolean look, double score) {}

    public static Attribution blame(Tracker tracker, List<Cand> cands, double tx, double ty, double tz,
                                    long time, double reach, long before, long after) {
        if (cands == null || cands.isEmpty()) return Attribution.NOBODY;
        List<Scored> scored = new ArrayList<>();
        for (Cand c : cands) {
            double d = Math.sqrt(c.distSq(tx, ty, tz));
            if (d > reach) continue;
            boolean swing = tracker.swung(c.id(), c.self(), time - before, time + after);
            double allowance = Math.toDegrees(Math.atan2(1.0, Math.max(d, 0.5))) + 12.0;
            boolean look = c.angleTo(tx, ty, tz) <= allowance;
            double score = (swing ? 2 : 0) + (look ? 2 : 0) + (1.0 - d / reach);
            scored.add(new Scored(c, d, swing, look, score));
        }
        if (scored.isEmpty()) return Attribution.NOBODY;
        scored.sort(Comparator.comparingDouble(Scored::score).reversed());
        Scored best = scored.get(0);
        Scored second = scored.size() > 1 ? scored.get(1) : null;

        Confidence conf;
        String reason;
        String others = scored.size() > 1 ? ", " + (scored.size() - 1) + " other(s) in reach" : ", only player in reach";
        if (best.swing && best.look && (second == null || second.score < best.score - 1.5)) {
            conf = Confidence.HIGH;
            reason = "swung and was looking at it" + others;
        } else if (best.swing && best.look) {
            conf = Confidence.MEDIUM;
            reason = "swung and was looking at it, but so did another player";
        } else if ((best.swing || best.look) && (second == null || second.score < best.score - 1.0)) {
            conf = Confidence.MEDIUM;
            reason = (best.swing ? "swung" : "was looking at it") + others;
        } else if (second == null) {
            conf = Confidence.LOW;
            reason = "only player in reach, no swing or look seen";
        } else {
            conf = Confidence.LOW;
            reason = "closest of " + scored.size() + " players in reach, no clear evidence";
        }
        Cand c = best.cand;
        return new Attribution(c.name(), c.uuid(), c.id(), c.self(), conf, reason, best.dist);
    }
}
