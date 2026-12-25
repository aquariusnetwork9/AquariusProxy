package com.aquarius.module.impl;

import com.aquarius.feature.pearlapi.PearlApiServer;
import com.aquarius.module.api.Module;

import static com.aquarius.Globals.CONFIG;

public class PearlApi extends Module {
    private final PearlApiServer server = new PearlApiServer();

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.pearlPlus.webApi.enabled;
    }

    @Override
    public void onEnable() {
        server.start();
    }

    @Override
    public void onDisable() {
        server.stop();
    }

    public void restart() {
        if (isEnabled()) server.start();
    }

    public boolean isRunning() {
        return server.isRunning();
    }
}
