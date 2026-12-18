package com.aquariusnetwork.sentry.core;

/**
 * How sure we are about who did something.
 *
 * CONFIRMED: the server named the player in the packet (crack animation, pickup, damage source, projectile owner...).
 * HIGH:      one player in reach who swung and was looking at the spot.
 * MEDIUM:    the best of several players who swung and looked, or one player with only one of the two signs.
 * LOW:       the only player in reach, with no swing or look evidence.
 * UNKNOWN:   nobody we can see was close enough.
 */
public enum Confidence {
    CONFIRMED, HIGH, MEDIUM, LOW, UNKNOWN;

    public boolean atLeast(Confidence other) {
        return ordinal() <= other.ordinal();
    }

    public static Confidence parse(String s, Confidence dflt) {
        for (Confidence c : values()) if (c.name().equalsIgnoreCase(s)) return c;
        return dflt;
    }
}
