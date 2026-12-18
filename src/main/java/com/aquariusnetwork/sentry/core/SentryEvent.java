package com.aquariusnetwork.sentry.core;

import com.aquariusnetwork.sentry.Category;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One logged event. Written as one JSON line; {@link #msg} is the human sentence used in alerts and commands.
 */
public final class SentryEvent {
    public final long time;
    public final Category category;
    public final String type;
    public String dimension;
    public boolean hasPos;
    public double x, y, z;
    public String player;
    public UUID uuid;
    public Confidence confidence;
    public String reason;
    public boolean self;
    public String msg = "";
    public final Map<String, Object> data = new LinkedHashMap<>();

    private SentryEvent(Category category, String type, long time) {
        this.category = category;
        this.type = type;
        this.time = time;
    }

    public static SentryEvent of(Category category, String type) {
        return new SentryEvent(category, type, System.currentTimeMillis());
    }

    public static SentryEvent of(Category category, String type, long time) {
        return new SentryEvent(category, type, time);
    }

    public SentryEvent at(String dim, double x, double y, double z) {
        this.dimension = dim;
        this.hasPos = true;
        this.x = x;
        this.y = y;
        this.z = z;
        return this;
    }

    public SentryEvent dim(String dim) {
        this.dimension = dim;
        return this;
    }

    public SentryEvent by(Attribution a) {
        if (a == null) return this;
        this.player = a.name();
        this.uuid = a.uuid();
        this.confidence = a.confidence();
        this.reason = a.reason();
        this.self = a.self();
        if (a.distance() >= 0) data.put("distance", Math.round(a.distance() * 10) / 10.0);
        return this;
    }

    public SentryEvent player(String name, UUID uuid, Confidence c, String reason) {
        this.player = name;
        this.uuid = uuid;
        this.confidence = c;
        this.reason = reason;
        return this;
    }

    public SentryEvent put(String k, Object v) {
        if (v != null) data.put(k, v);
        return this;
    }

    public SentryEvent msg(String m) {
        this.msg = m;
        return this;
    }

    public String posString() {
        if (!hasPos) return "";
        return (long) Math.floor(x) + " " + (long) Math.floor(y) + " " + (long) Math.floor(z);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", Instant.ofEpochMilli(time).toString());
        m.put("category", category.name());
        m.put("type", type);
        if (dimension != null) m.put("dimension", dimension);
        if (hasPos) {
            m.put("x", round(x));
            m.put("y", round(y));
            m.put("z", round(z));
        }
        if (player != null) m.put("player", player);
        if (uuid != null) m.put("uuid", uuid.toString());
        if (confidence != null) m.put("confidence", confidence.name());
        if (reason != null) m.put("reason", reason);
        if (self) m.put("self", true);
        m.put("msg", msg);
        if (!data.isEmpty()) m.put("data", data);
        return m;
    }

    private static Object round(double d) {
        if (d == Math.rint(d)) return (long) d;
        return Math.round(d * 100) / 100.0;
    }
}
