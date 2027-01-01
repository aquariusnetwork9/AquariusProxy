package com.aquarius.discord;

import com.aquarius.event.client.ClientConnectEvent;
import com.aquarius.event.client.ClientDeathEvent;
import com.aquarius.event.client.ClientDisconnectEvent;
import com.aquarius.event.client.ClientLoginFailedEvent;
import com.aquarius.event.client.ClientOnlineEvent;
import com.aquarius.event.client.MsaDeviceCodeLoginEvent;
import com.aquarius.event.client.PrioStatusUpdateEvent;
import com.aquarius.event.module.AutoEatOutOfFoodEvent;
import com.aquarius.event.module.HealthAutoDisconnectEvent;
import com.aquarius.event.module.JobEndedEvent;
import com.aquarius.event.module.NoTotemsEvent;
import com.aquarius.event.module.PlayerTotemPopAlertEvent;
import com.aquarius.event.module.QueueWarningEvent;
import com.aquarius.event.module.ServerPlayerAttackedUsEvent;
import com.aquarius.event.module.VisualRangeEnterEvent;
import com.aquarius.event.module.VisualRangeLeaveEvent;
import com.aquarius.event.module.VisualRangeLogoutEvent;
import com.aquarius.event.player.BlacklistedPlayerConnectedEvent;
import com.aquarius.event.player.NonWhitelistedPlayerConnectedEvent;
import com.aquarius.event.player.PlayerConnectedEvent;
import com.aquarius.event.player.PlayerDisconnectedEvent;
import com.aquarius.event.player.SpectatorConnectedEvent;
import com.aquarius.event.player.SpectatorDisconnectedEvent;
import com.aquarius.event.plugin.PluginLoadFailureEvent;
import com.aquarius.event.update.UpdateAvailableEvent;
import com.aquarius.feature.api.ntfy.NtfyAlert;
import com.aquarius.feature.api.ntfy.NtfyApi;
import com.aquarius.feature.job.JobReport;
import com.aquarius.util.ChatUtil;
import org.geysermc.mcprotocollib.auth.GameProfile;
import org.jspecify.annotations.Nullable;

import static com.aquarius.Globals.CACHE;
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
            of(VisualRangeEnterEvent.class, e -> send(NtfyAlert.VISUAL_RANGE, "Player in visual range",
                e.playerEntry().getName() + " entered visual range" + friend(e.isFriend()))),
            of(VisualRangeLeaveEvent.class, e -> send(NtfyAlert.VISUAL_RANGE, "Player left visual range",
                e.playerEntry().getName() + " left visual range" + friend(e.isFriend()))),
            of(VisualRangeLogoutEvent.class, e -> send(NtfyAlert.VISUAL_RANGE, "Player logged out in visual range",
                e.playerEntry().getName() + " logged out while in visual range" + friend(e.isFriend()))),
            of(ClientConnectEvent.class, e -> send(NtfyAlert.ONLINE, "Connected", "Connected to " + CONFIG.client.server.address)),
            of(ClientDisconnectEvent.class, this::handleDisconnect),
            of(ClientLoginFailedEvent.class, this::handleLoginFailed),
            of(JobEndedEvent.class, this::handleJobEnded),
            of(ServerPlayerAttackedUsEvent.class, e -> send(NtfyAlert.ATTACKED, "Attacked", attacker(e) + " hit the bot")),
            of(ClientDeathEvent.class, e -> send(NtfyAlert.DEATH, "Died", "The bot died")),
            of(HealthAutoDisconnectEvent.class, e -> send(NtfyAlert.HEALTH_DISCONNECT, "Logged out: low health",
                "Health was " + CACHE.getPlayerCache().getThePlayer().getHealth())),
            of(PlayerTotemPopAlertEvent.class, e -> send(NtfyAlert.TOTEM_POP, "Totem popped", e.totemsRemaining() + " left")),
            of(NoTotemsEvent.class, e -> send(NtfyAlert.NO_TOTEMS, "Out of totems", "The bot has no totems left")),
            of(AutoEatOutOfFoodEvent.class, e -> send(NtfyAlert.OUT_OF_FOOD, "Out of food", "The bot is hungry and has nothing to eat")),
            of(NonWhitelistedPlayerConnectedEvent.class, e -> send(NtfyAlert.WHITELIST_BLOCKED, "Login blocked",
                name(e.gameProfile()) + " is not on the whitelist")),
            of(BlacklistedPlayerConnectedEvent.class, e -> send(NtfyAlert.BLACKLIST_KICKED, "Login blocked",
                name(e.gameProfile()) + " is on the blacklist")),
            of(ClientOnlineEvent.class, e -> send(NtfyAlert.CLIENT_ONLINE, "In game", "The bot is in the game")),
            of(PrioStatusUpdateEvent.class, e -> send(NtfyAlert.PRIO_STATUS, e.prio() ? "Priority queue" : "Priority queue lost",
                e.prio() ? "The account has priority queue" : "The account no longer has priority queue")),
            of(QueueWarningEvent.class, e -> send(NtfyAlert.QUEUE_WARNING, "Queue: " + e.position(), "Position in the queue: " + e.position())),
            // no code in here: a topic can be read by anyone who knows its name
            of(MsaDeviceCodeLoginEvent.class, e -> send(NtfyAlert.MSA_LOGIN, "Sign-in needed",
                "Microsoft wants you to approve the bot's login. The link and code are in its console.")),
            of(PlayerConnectedEvent.class, e -> send(NtfyAlert.PROXY_CONNECT, "Player joined the bot", name(e.clientGameProfile()) + " took control")),
            of(PlayerDisconnectedEvent.class, e -> {
                if (e.clientGameProfile() != null)
                    send(NtfyAlert.PROXY_DISCONNECT, "Player left the bot", name(e.clientGameProfile()) + " disconnected");
            }),
            of(SpectatorConnectedEvent.class, e -> send(NtfyAlert.SPECTATOR_CONNECT, "Spectator joined", name(e.clientGameProfile()) + " is watching")),
            of(SpectatorDisconnectedEvent.class, e -> send(NtfyAlert.SPECTATOR_DISCONNECT, "Spectator left", name(e.clientGameProfile()) + " stopped watching")),
            of(UpdateAvailableEvent.class, e -> send(NtfyAlert.UPDATE_AVAILABLE, "Update available",
                e.getVersion().map(v -> "Version " + v + " is ready").orElse("A new version is ready"))),
            of(PluginLoadFailureEvent.class, e -> send(NtfyAlert.PLUGIN_FAILURE, "Plugin failed to load",
                e.jarPath().getFileName() + ": " + e.message()))
        );
    }

    private static void send(NtfyAlert alert, String title, String message) {
        NtfyApi.INSTANCE.notify(alert, title, message);
    }

    private static String friend(boolean friend) {
        return friend ? " (friend)" : "";
    }

    private static String name(@Nullable GameProfile profile) {
        return profile == null || profile.getName() == null ? "Someone" : profile.getName();
    }

    private static String attacker(ServerPlayerAttackedUsEvent event) {
        return CACHE.getTabListCache().get(event.attacker().getUuid()).map(p -> p.getName()).orElse("A player");
    }

    private void handleDisconnect(ClientDisconnectEvent event) {
        var title = event.proxyRefusals() == PROXY_REFUSED_LIMIT ? "Connection proxy refused" : "Disconnected";
        send(NtfyAlert.OFFLINE, title,
            "Disconnected: " + event.reason() + (event.probably() != null ? "\nProbably: " + event.probably() : ""));
    }

    private void handleJobEnded(JobEndedEvent event) {
        var r = event.report();
        send(r.state() == JobReport.State.FINISHED ? NtfyAlert.JOB_FINISHED : NtfyAlert.JOB_STOPPED, r.title(), r.notice());
    }

    private void handleLoginFailed(ClientLoginFailedEvent event) {
        send(NtfyAlert.PROXY_EVENT, "Login Failed", event.exception() != null
            ? "Login failed: " + ChatUtil.constrainChatMessageSize(event.exception().getMessage(), true)
            : "Login failed");
    }
}
