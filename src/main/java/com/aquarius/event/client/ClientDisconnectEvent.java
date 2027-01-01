package com.aquarius.event.client;

import org.jspecify.annotations.Nullable;

import java.time.Duration;

import static com.aquarius.util.DisconnectMessages.MANUAL_DISCONNECT;

public record ClientDisconnectEvent(
    String reason,
    boolean manualDisconnect,
    Duration onlineDuration,
    Duration onlineDurationWithQueueSkip,
    boolean wasInQueue,
    int queuePosition,
    // best guess at the cause, see DisconnectDiagnosis
    @Nullable String probably,
    // times in a row the connection proxy refused us, this one included
    int proxyRefusals
) {
    public ClientDisconnectEvent(String reason, boolean manualDisconnect, Duration onlineDuration, Duration onlineDurationWithQueueSkip, boolean wasInQueue, int queuePosition) {
        this(reason, manualDisconnect, onlineDuration, onlineDurationWithQueueSkip, wasInQueue, queuePosition, null, 0);
    }

    public ClientDisconnectEvent(String reason, final Duration onlineDuration, Duration onlineDurationWithQueueSkip, boolean wasInQueue, int queuePosition) {
        this(reason, (MANUAL_DISCONNECT.equals(reason)), onlineDuration, onlineDurationWithQueueSkip, wasInQueue, queuePosition);
    }

    public ClientDisconnectEvent(String reason) {
        this(reason, Duration.ZERO, Duration.ZERO, false, 0);
    }
}
