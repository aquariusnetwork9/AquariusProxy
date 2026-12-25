package com.aquarius.module.impl;

import com.aquarius.feature.permissions.http.CommandHttpServer;
import com.aquarius.module.api.Module;

import static com.aquarius.Globals.CONFIG;

public class RbacApiServer extends Module {
    private final CommandHttpServer server = new CommandHttpServer();

    @Override
    public boolean enabledSetting() {
        return CONFIG.server.permissions.enabled && CONFIG.server.permissions.api.enabled;
    }

    @Override
    public void onEnable() {
        final var api = CONFIG.server.permissions.api;
        server.start(api.bindHost, api.port);
    }

    @Override
    public void onDisable() {
        server.stop();
    }

    public void rebind() {
        if (!isEnabled()) return;
        final var api = CONFIG.server.permissions.api;
        server.stop();
        server.start(api.bindHost, api.port);
    }
}
