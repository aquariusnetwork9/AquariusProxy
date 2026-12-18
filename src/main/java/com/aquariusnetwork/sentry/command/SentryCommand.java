package com.aquariusnetwork.sentry.command;

import com.aquarius.Proxy;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquariusnetwork.sentry.BuildConstants;
import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.SentryConfig;
import com.aquariusnetwork.sentry.SentryPlugin;
import com.aquariusnetwork.sentry.core.Alerts;
import com.aquariusnetwork.sentry.core.Confidence;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Names;
import com.aquariusnetwork.sentry.core.SentryEvent;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.saveConfigAsync;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;

public class SentryCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("sentry")
            .category(CommandCategory.MODULE)
            .description("""
                AquariusSentry: logs what players do around the bot and alerts on it.
                Logs go to plugins/AquariusSentry/logs (one JSON line per event).
                Zones are areas you care about (a base): alerts are limited to zones by default,
                and the bot reports blocks that changed inside zones while it was away.
                """)
            .usageLines(
                "on/off",
                "status",
                "recent [count]",
                "player <name> [count]",
                "zone add <name> <radius>",
                "zone add <name> <x1> <z1> <x2> <z2>",
                "zone del <name>",
                "zone list",
                "alerts on/off",
                "alerts zonesOnly on/off",
                "alerts category <category> on/off",
                "alerts minConfidence <confirmed/high/medium/low/unknown>",
                "alerts channel <channel id>",
                "alerts channel off",
                "alerts webhook <url>",
                "alerts webhook off",
                "alerts test",
                "log <category> on/off",
                "categories",
                "ignore add <player>",
                "ignore del <player>",
                "ignore list",
                "reach <blocks>",
                "self on/off",
                "unattributed on/off",
                "joinLeave on/off",
                "deathMessages <off/nearby/all>",
                "maps on/off"
            )
            .aliases("aquariussentry")
            .build();
    }

    private static SentryConfig cfg() {
        return SentryPlugin.CONFIG;
    }

    private static Hub hub() {
        return SentryPlugin.MODULE == null ? null : SentryPlugin.MODULE.hub();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("sentry")
            .then(literal("status").executes(c -> {
                status(c.getSource().getEmbed().title("AquariusSentry status"));
            }))
            .then(argument("toggle", toggle()).executes(c -> {
                cfg().enabled = getToggle(c, "toggle");
                SentryPlugin.MODULE.syncEnabledFromConfig();
                c.getSource().getEmbed().title("AquariusSentry " + toggleStrCaps(cfg().enabled));
            }))
            .then(literal("recent")
                .executes(c -> { recent(c.getSource(), 15, e -> e.category != Category.CHUNKS, "Recent events"); })
                .then(argument("count", IntegerArgumentType.integer(1, 50)).executes(c -> {
                    recent(c.getSource(), IntegerArgumentType.getInteger(c, "count"), e -> e.category != Category.CHUNKS, "Recent events"); })))
            .then(literal("player").then(argument("name", StringArgumentType.word())
                .executes(c -> {
                    String n = StringArgumentType.getString(c, "name");
                    recent(c.getSource(), 15, e -> n.equalsIgnoreCase(e.player), "Recent events: " + n);
                })
                .then(argument("count", IntegerArgumentType.integer(1, 50)).executes(c -> {
                    String n = StringArgumentType.getString(c, "name");
                    recent(c.getSource(), IntegerArgumentType.getInteger(c, "count"), e -> n.equalsIgnoreCase(e.player), "Recent events: " + n);
                }))))
            .then(literal("zone")
                .then(literal("add").then(argument("name", StringArgumentType.word())
                    .then(argument("radius", IntegerArgumentType.integer(1, 2000)).executes(c -> {
                        String name = StringArgumentType.getString(c, "name");
                        int r = IntegerArgumentType.getInteger(c, "radius");
                        if (!Proxy.getInstance().isConnected() || Proxy.getInstance().isInQueue()) {
                            c.getSource().getEmbed().title("The bot must be in game to add a zone around itself")
                                .description("Use `sentry zone add <name> <x1> <z1> <x2> <z2>` instead (it uses the bot's current dimension, "
                                    + "so check it with `sentry zone list` afterwards).");
                            return;
                        }
                        int x = (int) Math.floor(CACHE.getPlayerCache().getX()), z = (int) Math.floor(CACHE.getPlayerCache().getZ());
                        addZone(c.getSource(), name, x - r, z - r, x + r, z + r);
                    }))
                    .then(argument("x1", IntegerArgumentType.integer()).then(argument("z1", IntegerArgumentType.integer())
                        .then(argument("x2", IntegerArgumentType.integer()).then(argument("z2", IntegerArgumentType.integer()).executes(c -> {
                            addZone(c.getSource(), StringArgumentType.getString(c, "name"),
                                IntegerArgumentType.getInteger(c, "x1"), IntegerArgumentType.getInteger(c, "z1"),
                                IntegerArgumentType.getInteger(c, "x2"), IntegerArgumentType.getInteger(c, "z2"));
                        })))))))
                .then(literal("del").then(argument("name", StringArgumentType.word()).executes(c -> {
                    String name = StringArgumentType.getString(c, "name");
                    boolean removed = cfg().zones.removeIf(z -> z.name.equalsIgnoreCase(name));
                    saveConfigAsync();
                    c.getSource().getEmbed().title(removed ? "Zone removed: " + name : "No zone named " + name);
                })))
                .then(literal("list").executes(c -> {
                    Embed e = c.getSource().getEmbed().title("Zones");
                    e.description(zoneList());
                })))
            .then(literal("alerts")
                .then(argument("toggle", toggle()).executes(c -> {
                    cfg().alerts.enabled = getToggle(c, "toggle");
                    saveConfigAsync();
                    c.getSource().getEmbed().title("Alerts " + toggleStrCaps(cfg().alerts.enabled));
                }))
                .then(literal("zonesOnly").then(argument("toggle", toggle()).executes(c -> {
                    cfg().alerts.zonesOnly = getToggle(c, "toggle");
                    saveConfigAsync();
                    c.getSource().getEmbed().title("Alerts only inside zones " + toggleStrCaps(cfg().alerts.zonesOnly));
                })))
                .then(literal("category").then(argument("category", StringArgumentType.word())
                    .then(argument("toggle", toggle()).executes(c -> {
                        Category cat = Category.parse(StringArgumentType.getString(c, "category"));
                        if (cat == null) {
                            c.getSource().getEmbed().title("Unknown category").description(categoryNames());
                            return;
                        }
                        cfg().alerts.categories.put(cat.name(), getToggle(c, "toggle"));
                        saveConfigAsync();
                        c.getSource().getEmbed().title("Alerts for " + cat.name() + " " + toggleStrCaps(getToggle(c, "toggle")));
                    }))))
                .then(literal("minConfidence").then(argument("level", StringArgumentType.word()).executes(c -> {
                    Confidence conf = Confidence.parse(StringArgumentType.getString(c, "level"), null);
                    if (conf == null) {
                        c.getSource().getEmbed().title("Use confirmed, high, medium, low or unknown");
                        return;
                    }
                    cfg().alerts.minConfidence = conf.name();
                    saveConfigAsync();
                    c.getSource().getEmbed().title("Minimum alert confidence: " + conf.name().toLowerCase(Locale.ROOT));
                })))
                .then(literal("channel")
                    .then(literal("off").executes(c -> {
                        cfg().alerts.channelId = "";
                        saveConfigAsync();
                        c.getSource().getEmbed().title("Sentry alerts go to the proxy's main Discord channel");
                    }))
                    .then(argument("channelId", StringArgumentType.word()).executes(c -> {
                        String id = StringArgumentType.getString(c, "channelId").replaceAll("[<#>]", "");
                        if (!id.matches("\\d{15,22}")) {
                            c.getSource().getEmbed().title("That is not a Discord channel id")
                                .description("In Discord: Settings > Advanced > Developer Mode on, then right-click the channel > Copy Channel ID.");
                            return;
                        }
                        cfg().alerts.channelId = id;
                        saveConfigAsync();
                        c.getSource().getEmbed().title("Sentry alerts channel set")
                            .description(Alerts.describeChannel(id) + "\nRun `sentry alerts test` to check.");
                    })))
                .then(literal("webhook")
                    .then(literal("off").executes(c -> {
                        cfg().alerts.webhookUrl = "";
                        saveConfigAsync();
                        c.getSource().getEmbed().title("Webhook removed");
                    }))
                    .then(argument("url", StringArgumentType.greedyString()).executes(c -> {
                        c.getSource().setSensitiveInput(true);
                        String url = StringArgumentType.getString(c, "url").trim();
                        if (!url.startsWith("https://")) {
                            c.getSource().getEmbed().title("The webhook URL must start with https://");
                            return;
                        }
                        cfg().alerts.webhookUrl = url;
                        saveConfigAsync();
                        c.getSource().getEmbed().title("Webhook set");
                    })))
                .then(literal("test").executes(c -> {
                    Hub h = hub();
                    if (h == null) {
                        c.getSource().getEmbed().title("AquariusSentry is off");
                        return;
                    }
                    h.run(() -> h.alerts.send("AquariusSentry test", "If you can read this, alerts reach this channel."));
                    c.getSource().getEmbed().title("Test alert sent");
                })))
            .then(literal("log").then(argument("category", StringArgumentType.word())
                .then(argument("toggle", toggle()).executes(c -> {
                    Category cat = Category.parse(StringArgumentType.getString(c, "category"));
                    if (cat == null) {
                        c.getSource().getEmbed().title("Unknown category").description(categoryNames());
                        return;
                    }
                    cfg().log.put(cat.name(), getToggle(c, "toggle"));
                    saveConfigAsync();
                    c.getSource().getEmbed().title("Logging of " + cat.name() + " " + toggleStrCaps(getToggle(c, "toggle")));
                }))))
            .then(literal("categories").executes(c -> {
                StringBuilder sb = new StringBuilder();
                for (Category cat : Category.values()) {
                    sb.append("**").append(cat.name()).append("** log ").append(cfg().logs(cat) ? "on" : "off")
                        .append(", alert ").append(cfg().alerts(cat) ? "on" : "off").append(": ").append(cat.description).append('\n');
                }
                c.getSource().getEmbed().title("Categories").description(sb.toString());
            }))
            .then(literal("ignore")
                .then(literal("add").then(argument("player", StringArgumentType.word()).executes(c -> {
                    String p = StringArgumentType.getString(c, "player").toLowerCase(Locale.ROOT);
                    if (!cfg().ignorePlayers.contains(p)) cfg().ignorePlayers.add(p);
                    saveConfigAsync();
                    c.getSource().getEmbed().title("No alerts for " + p + " (still logged)");
                })))
                .then(literal("del").then(argument("player", StringArgumentType.word()).executes(c -> {
                    String p = StringArgumentType.getString(c, "player").toLowerCase(Locale.ROOT);
                    cfg().ignorePlayers.remove(p);
                    saveConfigAsync();
                    c.getSource().getEmbed().title("Alerts back on for " + p);
                })))
                .then(literal("list").executes(c -> { c.getSource().getEmbed().title("Ignored players")
                    .description(cfg().ignorePlayers.isEmpty() ? "none" : String.join(", ", cfg().ignorePlayers)); })))
            .then(literal("reach").then(argument("blocks", IntegerArgumentType.integer(3, 12)).executes(c -> {
                cfg().reach = IntegerArgumentType.getInteger(c, "blocks");
                saveConfigAsync();
                c.getSource().getEmbed().title("Reach set to " + (int) cfg().reach + " blocks");
            })))
            .then(literal("self").then(argument("toggle", toggle()).executes(c -> {
                cfg().logSelf = getToggle(c, "toggle");
                saveConfigAsync();
                c.getSource().getEmbed().title("Logging the bot's own actions " + toggleStrCaps(cfg().logSelf));
            })))
            .then(literal("unattributed").then(argument("toggle", toggle()).executes(c -> {
                cfg().logUnattributedOutsideZones = getToggle(c, "toggle");
                saveConfigAsync();
                c.getSource().getEmbed().title("Unattributed block changes outside zones " + toggleStrCaps(cfg().logUnattributedOutsideZones));
            })))
            .then(literal("joinLeave").then(argument("toggle", toggle()).executes(c -> {
                cfg().tablistJoinLeave = getToggle(c, "toggle");
                saveConfigAsync();
                c.getSource().getEmbed().title("Tab list joins and leaves " + toggleStrCaps(cfg().tablistJoinLeave));
            })))
            .then(literal("deathMessages").then(argument("mode", StringArgumentType.word()).executes(c -> {
                String m = StringArgumentType.getString(c, "mode").toLowerCase(Locale.ROOT);
                if (!Arrays.asList("off", "nearby", "all").contains(m)) {
                    c.getSource().getEmbed().title("Use off, nearby or all");
                    return;
                }
                cfg().deathMessages = m;
                saveConfigAsync();
                c.getSource().getEmbed().title("Death messages: " + m);
            })))
            .then(literal("maps").then(argument("toggle", toggle()).executes(c -> {
                cfg().saveMaps = getToggle(c, "toggle");
                saveConfigAsync();
                c.getSource().getEmbed().title("Saving map art " + toggleStrCaps(cfg().saveMaps));
            })));
    }

    private static void addZone(CommandContext ctx, String name, int x1, int z1, int x2, int z2) {
        SentryConfig.Zone z = new SentryConfig.Zone();
        z.name = name;
        z.dimension = Names.dimension();
        z.minX = Math.min(x1, x2);
        z.maxX = Math.max(x1, x2);
        z.minZ = Math.min(z1, z2);
        z.maxZ = Math.max(z1, z2);
        cfg().zones.removeIf(o -> o.name.equalsIgnoreCase(name));
        cfg().zones.add(z);
        saveConfigAsync();
        ctx.getEmbed().title("Zone saved").description(z.describe()
            + "\nSnapshots for away-reports start the next time each chunk of the zone loads.");
    }

    private static String zoneList() {
        if (cfg().zones.isEmpty()) return "No zones. Add one with `sentry zone add <name> <radius>` while the bot stands in it.";
        List<String> l = new ArrayList<>();
        for (SentryConfig.Zone z : cfg().zones) l.add(z.describe());
        return String.join("\n", l);
    }

    private static String categoryNames() {
        List<String> l = new ArrayList<>();
        for (Category c : Category.values()) l.add(c.name().toLowerCase(Locale.ROOT));
        return String.join(", ", l);
    }

    private static void recent(CommandContext ctx, int count, Predicate<SentryEvent> filter, String title) {
        Hub h = hub();
        if (h == null) {
            ctx.getEmbed().title("AquariusSentry is off");
            return;
        }
        List<SentryEvent> events = h.log.recentOldestFirst(count, filter);
        StringBuilder sb = new StringBuilder();
        for (SentryEvent e : events) {
            String line = "<t:" + e.time / 1000 + ":T> " + Alerts.line(e);
            if (sb.length() + line.length() > 3800) break;
            sb.append(line).append('\n');
        }
        ctx.getEmbed().title(title).description(sb.length() == 0 ? "Nothing yet." : sb.toString());
    }

    /** Shown under every sentry command: kept short. */
    @Override
    public void defaultEmbed(Embed embed) {
        embed.primaryColor()
            .addField("Sentry", toggleStr(cfg().enabled), true)
            .addField("Alerts", toggleStr(cfg().alerts.enabled) + (cfg().alerts.zonesOnly ? ", zones only" : ", everywhere"), true)
            .addField("Zones", cfg().zones.isEmpty() ? "none" : String.valueOf(cfg().zones.size()), true);
    }

    private static void status(Embed embed) {
        Hub h = hub();
        embed.primaryColor()
            .addField("Version", BuildConstants.VERSION + " (" + BuildConstants.BRAND + ")", true)
            .addField("Reach", (int) cfg().reach + " blocks", true)
            .addField("Alert channel", Alerts.describeChannel(cfg().alerts.channelId), true)
            .addField("Webhook", cfg().alerts.webhookUrl == null || cfg().alerts.webhookUrl.isEmpty() ? "not set" : "set", true);
        if (h != null) {
            embed.addField("Events logged", h.eventCount() + "", true)
                .addField("Alerts sent", h.alerts.sentCount() + "", true)
                .addField("Players in view", SentryPlugin.MODULE.entities() == null ? "0" : SentryPlugin.MODULE.entities().playersInView() + "", true)
                .addField("Maps seen", SentryPlugin.MODULE.world() == null ? "0" : SentryPlugin.MODULE.world().mapCount() + "", true)
                .addField("Catalog entries", SentryPlugin.MODULE.chunks() == null ? "0" : SentryPlugin.MODULE.chunks().catalog.size() + "", true)
                .addField("Errors", h.errorCount() + "", true);
        }
    }
}
