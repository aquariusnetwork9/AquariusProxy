package com.aquariusnetwork.sentry.core;

import java.util.UUID;

/** Who an event is blamed on, and why. */
public record Attribution(String name, UUID uuid, int entityId, boolean self, Confidence confidence, String reason, double distance) {

    public static final Attribution NOBODY = new Attribution(null, null, -1, false, Confidence.UNKNOWN, "nobody in reach", -1);

    public static Attribution confirmed(String name, UUID uuid, int entityId, boolean self, String reason) {
        return new Attribution(name, uuid, entityId, self, Confidence.CONFIRMED, reason, -1);
    }

    public boolean known() {
        return name != null;
    }

    /** "Steve" or "someone" */
    public String who() {
        return name != null ? name : "someone";
    }
}
