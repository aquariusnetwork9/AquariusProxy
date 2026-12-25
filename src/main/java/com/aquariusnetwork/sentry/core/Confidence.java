package com.aquariusnetwork.sentry.core;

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
