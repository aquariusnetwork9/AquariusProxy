package com.aquariusnetwork.sentry.core;

import com.aquarius.discord.Embed;
import com.aquariusnetwork.sentry.SentryConfig;
import com.aquariusnetwork.sentry.SentryPlugin;
import com.google.gson.Gson;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.aquarius.Globals.DISCORD;

/**
 * Collects alert lines and sends them as one Discord embed every few seconds, so a griefer breaking
 * 200 blocks is one message, not 200. Only used from the sentry worker thread.
 */
public final class Alerts {
    private static final int MAX_LINES = 25;
    private static final int MAX_CHARS = 3800;

    /** Identical messages (same player doing the same thing to the same block type) are merged with a count. */
    private static final class Agg {
        final String line;
        int count = 1;

        Agg(String line) {
            this.line = line;
        }
    }

    private final Map<String, Agg> pending = new LinkedHashMap<>();
    private int total;
    private int dropped;
    private boolean urgent;
    private long lastSend;
    private long sent;
    private HttpClient http;

    public void offer(SentryEvent e) {
        total++;
        String key = e.category.name() + "|" + e.msg;
        Agg a = pending.get(key);
        if (a != null) {
            a.count++;
        } else if (pending.size() >= 200) {
            dropped++;
        } else {
            pending.put(key, new Agg(line(e)));
        }
        if (e.category.name().equals("AWAY") || e.category.name().equals("WORLD_EVENTS") || e.type.startsWith("unseen_")) urgent = true;
    }

    public static String line(SentryEvent e) {
        StringBuilder sb = new StringBuilder();
        sb.append("`").append(e.category.name()).append("` ").append(e.msg);
        if (e.hasPos) sb.append(" @ ").append(e.posString());
        if (e.data.get("zone") != null) sb.append(" [").append(e.data.get("zone")).append(']');
        if (e.confidence != null && e.player != null) sb.append(" *(").append(e.confidence.name().toLowerCase()).append(")*");
        return sb.toString();
    }

    /** Called on the worker thread every second. */
    public void tick() {
        SentryConfig cfg = SentryPlugin.CONFIG;
        if (pending.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (!urgent && now - lastSend < cfg.alerts.intervalSeconds * 1000L) return;
        if (urgent && now - lastSend < 3000) return;
        List<String> lines = new ArrayList<>();
        for (Agg a : pending.values()) lines.add(a.count > 1 ? a.line + " **×" + a.count + "** (first spot shown)" : a.line);
        int extra = dropped;
        int count = total;
        pending.clear();
        dropped = 0;
        total = 0;
        urgent = false;
        lastSend = now;

        StringBuilder desc = new StringBuilder();
        int shown = 0;
        for (String l : lines) {
            if (shown >= MAX_LINES || desc.length() + l.length() + 1 > MAX_CHARS) break;
            desc.append(l).append('\n');
            shown++;
        }
        int more = lines.size() - shown + extra;
        if (more > 0) desc.append("…and ").append(more).append(" more lines (see `sentry recent` or the log file)");
        String title = "AquariusSentry: " + count + (count == 1 ? " event" : " events");
        send(title, desc.toString());
    }

    public void send(String title, String description) {
        SentryConfig cfg = SentryPlugin.CONFIG;
        sent++;
        if (cfg.alerts.proxyDiscord) {
            try {
                if (DISCORD != null && DISCORD.isRunning()) {
                    Embed embed = Embed.builder().title(title).description(description).errorColor();
                    TextChannel channel = sentryChannel(cfg.alerts.channelId);
                    if (channel != null) DISCORD.sendEmbedMessageTo(channel, null, embed);
                    else DISCORD.sendEmbedMessage(embed);
                }
            } catch (Throwable t) {
                Log.warn("Discord alert failed: " + t.getMessage());
            }
        }
        String url = cfg.alerts.webhookUrl;
        if (url != null && url.startsWith("https://")) {
            try {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                Map<String, Object> embed = new LinkedHashMap<>();
                embed.put("title", title);
                embed.put("description", description);
                embed.put("color", 0xE0533D);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("username", "AquariusSentry");
                body.put("embeds", List.of(embed));
                body.put("allowed_mentions", Map.of("parse", List.of()));
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new Gson().toJson(body)))
                    .build();
                http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).whenComplete((r, t) -> {
                    if (t != null) Log.warn("Webhook alert failed: " + t.getMessage());
                    else if (r.statusCode() >= 300) Log.warn("Webhook alert failed: HTTP " + r.statusCode());
                });
            } catch (Exception ex) {
                Log.warn("Webhook alert failed: " + ex.getMessage());
            }
        }
    }

    private long lastChannelWarning;

    /**
     * The separate sentry channel, or null to use the proxy's main channel (no channel set, or the proxy's Discord
     * bot cannot see the channel: then alerts fall back to the main channel so none are lost).
     */
    private TextChannel sentryChannel(String id) {
        if (id == null || id.isBlank()) return null;
        TextChannel ch = null;
        try {
            ch = DISCORD.jda().getTextChannelById(id.trim());
        } catch (Throwable ignored) {
        }
        if (ch == null && System.currentTimeMillis() - lastChannelWarning > 600_000) {
            lastChannelWarning = System.currentTimeMillis();
            Log.warn("Sentry channel " + id + " not found or not visible to the proxy's Discord bot; using the main channel");
        }
        return ch;
    }

    /** Name of the configured sentry channel as Discord shows it, or a reason it cannot be used. */
    public static String describeChannel(String id) {
        if (id == null || id.isBlank()) return "proxy's main channel";
        try {
            if (DISCORD == null || !DISCORD.isRunning()) return "#" + id + " (proxy Discord bot not running)";
            TextChannel ch = DISCORD.jda().getTextChannelById(id.trim());
            return ch == null ? id + " (not found: is the proxy's bot in that server and allowed to see it?)" : "#" + ch.getName();
        } catch (Throwable t) {
            return id;
        }
    }

    public long sentCount() {
        return sent;
    }

    public int pendingCount() {
        return pending.size();
    }
}
