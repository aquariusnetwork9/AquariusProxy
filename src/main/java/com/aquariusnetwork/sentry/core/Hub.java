package com.aquariusnetwork.sentry.core;

import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.SentryConfig;
import com.aquariusnetwork.sentry.SentryPlugin;
import com.aquariusnetwork.sentry.track.Tracker;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Shared state for one run of the module: the worker thread, the event log, alerts and the evidence
 * tracker. Packet handlers capture what they need on the network thread and hand work to {@link #run}.
 */
public final class Hub {
    public static final Path DATA_DIR = Path.of("plugins", "AquariusSentry");

    public final Tracker tracker = new Tracker();
    public final EventLog log = new EventLog(DATA_DIR.resolve("logs"));
    public final Alerts alerts = new Alerts();
    public final ScheduledExecutorService worker;
    private final Map<String, Long> rateLimits = new ConcurrentHashMap<>();
    private volatile long events;
    private volatile long errors;

    public Hub() {
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "AquariusSentry");
            t.setDaemon(true);
            return t;
        });
    }

    public SentryConfig cfg() {
        return SentryPlugin.CONFIG;
    }

    /** Run on the worker thread; exceptions are logged, never thrown into the proxy. */
    public void run(Runnable r) {
        try {
            worker.execute(() -> {
                try {
                    r.run();
                } catch (Throwable t) {
                    error(t);
                }
            });
        } catch (Exception ignored) {
            // worker shut down
        }
    }

    public void later(long delayMs, Runnable r) {
        try {
            worker.schedule(() -> {
                try {
                    r.run();
                } catch (Throwable t) {
                    error(t);
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    public void every(long periodMs, Runnable r) {
        worker.scheduleWithFixedDelay(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                error(t);
            }
        }, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    public void error(Throwable t) {
        errors++;
        if (errors <= 20 || errors % 1000 == 0) Log.error("AquariusSentry internal error (#" + errors + ")", t);
    }

    /** True at most once per {@code ms} for this key. */
    public boolean rateLimit(String key, long ms) {
        long now = System.currentTimeMillis();
        Long last = rateLimits.get(key);
        if (last != null && now - last < ms) return false;
        rateLimits.put(key, now);
        if (rateLimits.size() > 20_000) rateLimits.values().removeIf(t -> now - t > 600_000);
        return true;
    }

    public SentryConfig.Zone zoneAt(String dim, double x, double y, double z) {
        for (SentryConfig.Zone zn : cfg().zones) if (zn.contains(dim, x, y, z)) return zn;
        return null;
    }

    /** Log an event and, if it passes the alert filters, queue an alert. Worker thread only. */
    public void emit(SentryEvent e) {
        SentryConfig cfg = cfg();
        if (!cfg.logs(e.category)) return;
        if (e.self && !cfg.logSelf) return;
        SentryConfig.Zone zone = e.hasPos && e.dimension != null ? zoneAt(e.dimension, e.x, e.y, e.z) : null;
        if (zone != null) e.data.put("zone", zone.name);
        events++;
        log.write(e);
        if (!cfg.alerts.enabled || !cfg.alerts(e.category) || e.self) return;
        if (Boolean.TRUE.equals(e.data.get("noAlert"))) return;
        if (e.player != null && cfg.ignored(e.player)) return;
        if (e.confidence != null && e.player != null
            && !e.confidence.atLeast(Confidence.parse(cfg.alerts.minConfidence, Confidence.LOW))) return;
        if (cfg.alerts.zonesOnly && !e.category.alertsIgnoreZones && (zone == null || !zone.alerts)) return;
        alerts.offer(e);
    }

    public long eventCount() {
        return events;
    }

    public long errorCount() {
        return errors;
    }

    public static String serverKey() {
        try {
            String a = com.aquarius.Globals.CONFIG.client.server.address;
            return a == null ? "server" : a.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9.-]", "_");
        } catch (Throwable t) {
            return "server";
        }
    }

    public void shutdown() {
        worker.shutdown();
        try {
            worker.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        log.flush();
        log.close();
    }

    public boolean is(Category c) {
        return cfg().logs(c);
    }
}
