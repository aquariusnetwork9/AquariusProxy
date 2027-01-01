package com.aquarius.discord;

import com.aquarius.event.client.ClientConnectEvent;
import com.aquarius.event.client.ClientDisconnectEvent;
import com.aquarius.event.client.ClientLoginFailedEvent;
import com.aquarius.event.module.JobEndedEvent;
import com.aquarius.event.module.VisualRangeEnterEvent;
import com.aquarius.event.module.VisualRangeLeaveEvent;
import com.aquarius.event.module.VisualRangeLogoutEvent;
import com.aquarius.feature.api.ntfy.NtfyApi;
import com.aquarius.feature.job.JobReport;
import com.aquarius.util.ChatUtil;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.EVENT_BUS;
import static com.aquarius.util.DisconnectDiagnosis.PROXY_REFUSED_LIMIT;
import static com.github.rfresh2.EventConsumer.of;

public class NtfyNotificationListener {
    public static final NtfyNotificationListener INSTANCE = new NtfyNotificationListener();

    private NtfyNotificationListener() {}

    public void subscribeEvents() {
        EVENT_BUS.subscribe(
            this,
            of(VisualRangeEnterEvent.class, this::handleVisualRangeEnter),
            of(VisualRangeLeaveEvent.class, this::handleVisualRangeLeave),
            of(VisualRangeLogoutEvent.class, this::handleVisualRangeLogout),
            of(ClientConnectEvent.class, this::handleConnect),
            of(ClientDisconnectEvent.class, this::handleDisconnect),
            of(ClientLoginFailedEvent.class, this::handleLoginFailed),
            of(JobEndedEvent.class, this::handleJobEnded)
        );
    }

    private void handleVisualRangeEnter(VisualRangeEnterEvent event) {
        NtfyApi.INSTANCE.notify(CONFIG.notifications.ntfy.visualRange, "Player in visual range",
            event.playerEntry().getName() + " entered visual range" + (event.isFriend() ? " (friend)" : ""));
    }

    private void handleVisualRangeLeave(VisualRangeLeaveEvent event) {
        NtfyApi.INSTANCE.notify(CONFIG.notifications.ntfy.visualRange, "Player left visual range",
            event.playerEntry().getName() + " left visual range" + (event.isFriend() ? " (friend)" : ""));
    }

    private void handleVisualRangeLogout(VisualRangeLogoutEvent event) {
        NtfyApi.INSTANCE.notify(CONFIG.notifications.ntfy.visualRange, "Player logged out in visual range",
            event.playerEntry().getName() + " logged out while in visual range" + (event.isFriend() ? " (friend)" : ""));
    }

    private void handleConnect(ClientConnectEvent event) {
        NtfyApi.INSTANCE.notify(CONFIG.notifications.ntfy.online, "Connected",
            "Connected to " + CONFIG.client.server.address);
    }

    private void handleDisconnect(ClientDisconnectEvent event) {
        var title = event.proxyRefusals() == PROXY_REFUSED_LIMIT ? "Connection proxy refused" : "Disconnected";
        NtfyApi.INSTANCE.notify(CONFIG.notifications.ntfy.offline, title,
            "Disconnected: " + event.reason() + (event.probably() != null ? "\nProbably: " + event.probably() : ""));
    }

    private void handleJobEnded(JobEndedEvent event) {
        var r = event.report();
        NtfyApi.INSTANCE.notify(r.state() == JobReport.State.FINISHED ? CONFIG.notifications.ntfy.jobFinished : CONFIG.notifications.ntfy.jobStopped,
            r.title(), r.notice());
    }

    private void handleLoginFailed(ClientLoginFailedEvent event) {
        var message = event.exception() != null
            ? "Login failed: " + ChatUtil.constrainChatMessageSize(event.exception().getMessage(), true)
            : "Login failed";
        NtfyApi.INSTANCE.notify(CONFIG.notifications.ntfy.proxyEvent, "Login Failed", message);
    }
}
