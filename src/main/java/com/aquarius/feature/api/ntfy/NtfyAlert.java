package com.aquarius.feature.api.ntfy;

import com.aquarius.util.config.Config.Notifications.Ntfy;
import com.aquarius.util.config.Config.Notifications.Ntfy.NtfyEvent;

import java.util.function.Function;

// the ids are the ones Aquarius Bot Manager lists under My Notifications
public enum NtfyAlert {
    VISUAL_RANGE("visualRange", n -> n.visualRange, 0),
    OFFLINE("offline", n -> n.offline, 600),
    ONLINE("online", n -> n.online, 0),
    PROXY_EVENT("proxyEvent", n -> n.proxyEvent, 600),
    JOB_FINISHED("jobFinished", n -> n.jobFinished, 0),
    JOB_STOPPED("jobStopped", n -> n.jobStopped, 0),
    ATTACKED("attacked", n -> n.combat, 60),
    DEATH("death", n -> n.combat, 0),
    HEALTH_DISCONNECT("healthDisconnect", n -> n.combat, 0),
    TOTEM_POP("totemPop", n -> n.combat, 0),
    NO_TOTEMS("noTotems", n -> n.combat, 21600),
    OUT_OF_FOOD("outOfFood", n -> n.combat, 3600),
    WHITELIST_BLOCKED("whitelistBlocked", n -> n.security, 60),
    BLACKLIST_KICKED("blacklistKicked", n -> n.security, 60),
    CLIENT_ONLINE("clientOnline", n -> n.queue, 0),
    PRIO_STATUS("prioStatus", n -> n.queue, 0),
    QUEUE_WARNING("queueWarning", n -> n.queue, 0),
    MSA_LOGIN("msaLogin", n -> n.accountAlert, 0),
    PROXY_CONNECT("proxyConnect", n -> n.proxyAccess, 0),
    PROXY_DISCONNECT("proxyDisconnect", n -> n.proxyAccess, 0),
    SPECTATOR_CONNECT("spectatorConnect", n -> n.proxyAccess, 0),
    SPECTATOR_DISCONNECT("spectatorDisconnect", n -> n.proxyAccess, 0),
    UPDATE_AVAILABLE("updateAvailable", n -> n.maintenance, 0),
    PLUGIN_FAILURE("pluginFailure", n -> n.maintenance, 0);

    public final String id;
    private final Function<Ntfy, NtfyEvent> settings;
    final int repeatSeconds;

    NtfyAlert(String id, Function<Ntfy, NtfyEvent> settings, int repeatSeconds) {
        this.id = id;
        this.settings = settings;
        this.repeatSeconds = repeatSeconds;
    }

    public NtfyEvent settings(Ntfy ntfy) {
        return settings.apply(ntfy);
    }
}
