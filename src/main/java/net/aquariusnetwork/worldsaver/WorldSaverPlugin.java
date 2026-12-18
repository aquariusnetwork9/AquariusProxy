package net.aquariusnetwork.worldsaver;

import com.aquarius.plugin.api.PluginAPI;
import com.aquarius.plugin.api.AquariusProxyPlugin;

public class WorldSaverPlugin implements AquariusProxyPlugin {
    @Override
    public void onLoad(PluginAPI api) {
        GameData data;
        try {
            data = GameData.load();
        } catch (Exception e) {
            api.getLogger().error("World Saver could not load its block tables", e);
            return;
        }
        WorldSaverConfig config = api.registerConfig("world-saver", WorldSaverConfig.class);
        WorldSaverModule module = new WorldSaverModule(config, data, api.getLogger());
        api.registerModule(module);
        api.registerCommand(new WorldSaverCommand(config, module));
        api.getLogger().info("World Saver ready for Minecraft {}", data.versionName);
    }
}
