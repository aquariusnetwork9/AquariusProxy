package com.aquarius.module.impl;

import com.aquarius.feature.viewer.ViewerHttpServer;
import com.aquarius.module.api.Module;

import static com.aquarius.Globals.CONFIG;

public class ViewerApiServer extends Module {
    private final ViewerHttpServer server = new ViewerHttpServer();

    @Override
    public boolean enabledSetting() {
        return CONFIG.server.viewer.enabled;
    }

    @Override
    public void onEnable() {
        server.start(CONFIG.server.viewer.bindHost, CONFIG.server.viewer.port);
    }

    @Override
    public void onDisable() {
        server.stop();
    }

    public void rebind() {
        if (!isEnabled()) return;
        server.stop();
        server.start(CONFIG.server.viewer.bindHost, CONFIG.server.viewer.port);
    }
}
