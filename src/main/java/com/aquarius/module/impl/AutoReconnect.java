package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.google.common.collect.Sets;
import com.aquarius.Proxy;
import com.aquarius.event.client.ClientConnectEvent;
import com.aquarius.event.client.ClientDisconnectEvent;
import com.aquarius.event.module.AutoReconnectDecisionEvent;
import com.aquarius.event.module.AutoReconnectEvent;
import com.aquarius.module.api.Module;
import com.aquarius.util.Wait;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;
import static com.aquarius.util.DisconnectDiagnosis.PROXY_REFUSED_DELAY_SECONDS;
import static com.aquarius.util.DisconnectDiagnosis.PROXY_REFUSED_LIMIT;
import static com.aquarius.util.DisconnectMessages.*;

public class AutoReconnect extends Module {
    private @Nullable Future<?> autoReconnectFuture;

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientDisconnectEvent.class, this::handleDisconnectEvent),
            of(ClientConnectEvent.class, this::handleConnectEvent),
            of(AutoReconnectDecisionEvent.class, this::defaultAutoReconnectCancelHandler)
        );
    }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.autoReconnect.enabled;
    }

    public boolean cancelAutoReconnect() {
        if (autoReconnectIsInProgress()) {
            var future = this.autoReconnectFuture;
            this.autoReconnectFuture = null;
            if (future != null) future.cancel(true);
            return true;
        }
        return false;
    }

    public boolean autoReconnectIsInProgress() {
        return this.autoReconnectFuture != null && !this.autoReconnectFuture.isDone();
    }

    @Override
    public void onDisable() {
        cancelAutoReconnect();
    }

    public void handleDisconnectEvent(ClientDisconnectEvent event) {
        var delaySeconds = CONFIG.client.extra.autoReconnect.delaySeconds;
        if (event.proxyRefusals() >= PROXY_REFUSED_LIMIT && delaySeconds < PROXY_REFUSED_DELAY_SECONDS) {
            delaySeconds = PROXY_REFUSED_DELAY_SECONDS;
            info("The connection proxy refused the bot {} times in a row, trying again in {} minutes. A new proxy or `connect` tries right away.", event.proxyRefusals(), delaySeconds / 60);
        }
        var autoReconnectEvent = new AutoReconnectDecisionEvent(event, delaySeconds);
        EVENT_BUS.post(autoReconnectEvent);
        if (!autoReconnectEvent.isCancelled()) {
            scheduleAutoReconnect(autoReconnectEvent.getDelaySeconds());
        } else {
            info("Cancelling AutoReconnect because disconnect reason is not reconnectable");
        }
    }

    public void scheduleAutoReconnect(final int delaySeconds) {
        if (autoReconnectIsInProgress()) {
            info("AutoReconnect already in progress, not starting another");
            return;
        }
        this.autoReconnectFuture = EXECUTOR.submit(() -> autoReconnectRunnable(delaySeconds));
    }

    public void handleConnectEvent(ClientConnectEvent event) {
        cancelAutoReconnect();
    }

    private void autoReconnectRunnable(int delaySeconds) {
        try {
            delayBeforeReconnect(delaySeconds);
            if (Thread.currentThread().isInterrupted()) return;
            EXECUTOR.execute(() -> {
                try {
                    Proxy.getInstance().connect();
                } catch (final Throwable e) {
                    DEFAULT_LOG.error("Error connecting", e);
                }
            });
            this.autoReconnectFuture = null;
        } catch (final Exception e) {
            info("AutoReconnect stopped");
        }
    }

    private void delayBeforeReconnect(int delaySeconds) {
        var proxy = CONFIG.client.connectionProxy.fingerprint();
        EVENT_BUS.postAsync(new AutoReconnectEvent(delaySeconds));
        // random jitter to help prevent multiple clients from logging in at the same time
        Wait.waitRandomMs(1000);
        for (int i = delaySeconds; i > 0; i-=10) {
            if (proxy != CONFIG.client.connectionProxy.fingerprint()) return;
            info("Reconnecting in {}s", i);
            Wait.wait(Math.min(10, i));
        }
    }

    private static final Set<String> NON_RECONNECTABLE_DISCONNECT_REASONS = Sets.newHashSet(
        SYSTEM_DISCONNECT,
        MANUAL_DISCONNECT,
        SERVER_CLOSING_MESSAGE,
        LOGIN_FAILED,
        AUTH_REQUIRED,
        MAX_PT_DISCONNECT,
        // Schedules its own relogin.
        PITSTOP_DISCONNECT
    );

    public void defaultAutoReconnectCancelHandler(AutoReconnectDecisionEvent event) {
        if (NON_RECONNECTABLE_DISCONNECT_REASONS.contains(event.getDisconnectEvent().reason())) {
            event.setCancelled(true);
        }
    }
}
