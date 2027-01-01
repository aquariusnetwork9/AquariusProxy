package com.aquarius.feature.api.ntfy;

import com.aquarius.feature.api.Api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.DEFAULT_LOG;
import static com.aquarius.Globals.OBJECT_MAPPER;
import static com.aquarius.Globals.VERSION;

public class NtfyApi extends Api {
    public static final NtfyApi INSTANCE = new NtfyApi();
    private final Map<String, Long> quietUntil = new HashMap<>();
    // one thread keeps the order, and a slow server can't hold up the event bus
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(100),
        r -> Thread.ofPlatform().daemon().name("ntfy").unstarted(r), new ThreadPoolExecutor.DiscardPolicy());

    public NtfyApi() {
        super("");
        sender.allowCoreThreadTimeOut(true);
    }

    public boolean wanted(NtfyAlert alert) {
        var ntfy = CONFIG.notifications.ntfy;
        return !ntfy.relay.isBlank() || ntfy.enabled && alert.settings(ntfy).enabled;
    }

    public void notify(NtfyAlert alert, String title, String message) {
        var ntfy = CONFIG.notifications.ntfy;
        var event = alert.settings(ntfy);
        var server = ntfy.server.trim();
        var topic = ntfy.topic.trim();
        var relay = ntfy.relay.trim();
        boolean own = ntfy.enabled && event.enabled && !server.isEmpty() && !topic.isEmpty();
        if (!own && relay.isEmpty()) return;
        if (isRepeat(alert, title + "\n" + message, System.nanoTime())) return;
        var body = new LinkedHashMap<String, Object>();
        body.put("title", title);
        body.put("message", message);
        body.put("priority", event.priority);
        if (event.tags != null && !event.tags.isBlank()) {
            body.put("tags", event.tags.split(","));
        }
        if (own) {
            var b = new LinkedHashMap<String, Object>(body);
            b.put("topic", topic);
            sender.execute(() -> post(server, b));
        }
        if (!relay.isEmpty()) {
            var b = new LinkedHashMap<String, Object>(body);
            b.put("event", alert.id);
            sender.execute(() -> post(relay, b));
        }
    }

    synchronized boolean isRepeat(NtfyAlert alert, String text, long now) {
        if (alert == NtfyAlert.CLIENT_ONLINE) forget(NtfyAlert.OFFLINE);
        if (alert == NtfyAlert.TOTEM_POP) forget(NtfyAlert.NO_TOTEMS);
        if (alert.repeatSeconds == 0) return false;
        quietUntil.values().removeIf(t -> now - t >= 0);
        return quietUntil.putIfAbsent(alert.id + "\n" + text, now + TimeUnit.SECONDS.toNanos(alert.repeatSeconds)) != null;
    }

    private void forget(NtfyAlert alert) {
        quietUntil.keySet().removeIf(k -> k.startsWith(alert.id + "\n"));
    }

    private void post(String server, Map<String, Object> body) {
        try {
            var request = HttpRequest.newBuilder()
                .uri(URI.create(server.endsWith("/") ? server : server + "/"))
                .headers("User-Agent", "AquariusProxy/" + VERSION, "Content-Type", "application/json")
                .timeout(Duration.ofSeconds(8))
                .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
            try (HttpClient client = buildHttpClient()) {
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 400) {
                    DEFAULT_LOG.warn("ntfy publish failed: {} - {}", response.statusCode(), response.body());
                }
            }
        } catch (Exception e) {
            DEFAULT_LOG.warn("ntfy publish failed", e);
        }
    }
}
