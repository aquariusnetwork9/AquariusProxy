package com.aquariusnetwork.sentry;

import com.aquarius.plugin.api.AquariusProxyPlugin;
import com.aquarius.plugin.api.Plugin;
import com.aquarius.plugin.api.PluginAPI;
import com.aquariusnetwork.sentry.command.SentryCommand;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

@Plugin(
    id = BuildConstants.PLUGIN_ID,
    version = BuildConstants.VERSION,
    description = "Logs and alerts on what players do around the bot: blocks, containers, items, "
        + "combat, entities, signs, maps, explosions, chunk history and changes made while the bot was away.",
    url = "https://github.com/aquariusnetwork9/AquariusSentry",
    authors = {"aquariusnetwork9"},
    mcVersions = {BuildConstants.MC_VERSION}
)
public class SentryPlugin implements AquariusProxyPlugin {

    public static SentryConfig CONFIG;
    public static ComponentLogger LOG;
    public static SentryModule MODULE;

    @Override
    public void onLoad(PluginAPI api) {
        LOG = api.getLogger();
        CONFIG = api.registerConfig(BuildConstants.PLUGIN_ID, SentryConfig.class);
        CONFIG.normalize();
        MODULE = new SentryModule();
        api.registerModule(MODULE);
        api.registerCommand(new SentryCommand());
        LOG.info("AquariusSentry {} loaded ({} build)", BuildConstants.VERSION, BuildConstants.BRAND);
    }
}
