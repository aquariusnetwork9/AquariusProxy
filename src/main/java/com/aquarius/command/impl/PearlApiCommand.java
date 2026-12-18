package com.aquarius.command.impl;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.pearlapi.UserTokens;
import com.aquarius.module.impl.PearlApi;


import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.aquarius.command.brigadier.CustomStringArgumentType.getString;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.Globals.MODULE_LOG;

public class PearlApiCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("ppApi")
            .category(CommandCategory.MODULE)
            .description("""
                Manages the PearlPlus web API used by the PearlPlus client mod.
                Per-user tokens only work for that player's own pearls. A new token is shown once,
                in this reply (so the admin Discord log keeps it) and in the console log.
                """)
            .usageLines(
                "on/off",
                "port <port>",
                "bindHost <host>",
                "auth <token>",
                "auth regenerate",
                "masterToken on/off",
                "selfService on/off",
                "selfService cooldown <minutes>",
                "user add <playerName>",
                "user reset <playerName>",
                "user remove <playerName>",
                "user list",
                "rateLimiter on/off",
                "rateLimiter requestsPerMinute <requestCount>"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("ppApi").requires(Command::validateAccountOwner)
            .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pearlPlus.webApi.enabled = getToggle(c, "toggle");
                MODULE.get(PearlApi.class).syncEnabledFromConfig();
                c.getSource().getEmbed()
                    .title("PP API " + toggleStrCaps(CONFIG.client.extra.pearlPlus.webApi.enabled));
            }))
            .then(literal("port").then(argument("portArg", integer(1, 65535)).executes(c -> {
                CONFIG.client.extra.pearlPlus.webApi.port = getInteger(c, "portArg");
                MODULE.get(PearlApi.class).restart();
                c.getSource().getEmbed()
                    .title("PP API Port Set");
            })))
            .then(literal("bindHost").then(argument("host", wordWithChars()).executes(c -> {
                CONFIG.client.extra.pearlPlus.webApi.bindHost = getString(c, "host");
                MODULE.get(PearlApi.class).restart();
                c.getSource().getEmbed()
                    .title("PP API Bind Host Set");
            })))
            .then(literal("auth")
                .then(literal("regenerate").executes(c -> {
                    CONFIG.client.extra.pearlPlus.webApi.authToken = UserTokens.newToken();
                    MODULE_LOG.info("New PP API MASTER token (any player): {}", CONFIG.client.extra.pearlPlus.webApi.authToken);
                    c.getSource().getEmbed()
                        .title("PP API Master Token Regenerated")
                        .description("The new token was written to the console log only. The old one no longer works.");
                }))
                .then(argument("token", wordWithChars()).executes(c -> {
                    CONFIG.client.extra.pearlPlus.webApi.authToken = getString(c, "token");
                    c.getSource().getEmbed()
                        .title("PP API Auth Token Set");
                })))
            .then(literal("selfService")
                .then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.pearlPlus.webApi.selfServiceEnabled = getToggle(c, "toggle");
                    c.getSource().getEmbed()
                        .title("Self-Service Tokens " + toggleStrCaps(CONFIG.client.extra.pearlPlus.webApi.selfServiceEnabled));
                }))
                .then(literal("cooldown").then(argument("minutes", integer(0)).executes(c -> {
                    CONFIG.client.extra.pearlPlus.webApi.selfServiceCooldownMinutes = getInteger(c, "minutes");
                    c.getSource().getEmbed()
                        .title("Self-Service Cooldown Set");
                }))))
            .then(literal("masterToken").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pearlPlus.webApi.masterTokenEnabled = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Master Token " + toggleStrCaps(CONFIG.client.extra.pearlPlus.webApi.masterTokenEnabled));
            })))
            .then(literal("user")
                .then(literal("add").then(argument("player", wordWithChars()).executes(c -> { issueToken(c, false); })))
                .then(literal("reset").then(argument("player", wordWithChars()).executes(c -> { issueToken(c, true); })))
                .then(literal("remove").then(argument("player", wordWithChars()).executes(c -> {
                    var player = getString(c, "player");
                    boolean removed = UserTokens.revoke(player);
                    c.getSource().getEmbed()
                        .title(removed ? "PP API Token Revoked" : "No Token Found")
                        .description(removed ? player + "'s token no longer works." : player + " has no PP API token.");
                })))
                .then(literal("list").executes(c -> {
                    var names = UserTokens.listPlayers();
                    c.getSource().getEmbed()
                        .title("PP API Users (" + names.size() + ")")
                        .description(names.isEmpty() ? "None" : String.join(", ", names));
                })))
            .then(literal("rateLimiter")
                .then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.pearlPlus.webApi.rateLimiter = getToggle(c, "toggle");
                    c.getSource().getEmbed()
                        .title("Rate Limiter " + toggleStrCaps(CONFIG.client.extra.pearlPlus.webApi.rateLimiter));
                }))
                .then(literal("requestsPerMinute").then(argument("requests", integer(1)).executes(c -> {
                    CONFIG.client.extra.pearlPlus.webApi.rateLimitRequestsPerMinute = getInteger(c, "requests");
                    c.getSource().getEmbed()
                        .title("Rate Limiter Requests Per Minute Set");
                }))));
    }

    private void issueToken(com.mojang.brigadier.context.CommandContext<CommandContext> c, boolean mustExist) {
        var player = getString(c, "player");
        if (!UserTokens.MC_NAME.matcher(player).matches()) {
            c.getSource().getEmbed().title("Invalid Player Name").description("Use the exact Minecraft username.").errorColor();
            return;
        }
        boolean existed = UserTokens.listPlayers().stream().anyMatch(n -> n.equalsIgnoreCase(player));
        if (mustExist && !existed) {
            c.getSource().getEmbed().title("No Token Found").description(player + " has no PP API token. Use `ppApi user add " + player + "`.").errorColor();
            return;
        }
        String token = UserTokens.issue(player);
        MODULE_LOG.info("PP API token for {} (only works for {}'s pearls): {}", player, player, token);
        c.getSource().getEmbed()
            .title(existed ? "PP API Token Replaced" : "PP API Token Created")
            .description("Token for **" + player + "** (only works for their own pearls)."
                + (existed ? " Their old token no longer works." : ""))
            // Shown in the reply so the bot's Discord log (admin-only channel) keeps a record of it.
            .addField("Token", "`" + token + "`");
    }

    @Override
    public void defaultEmbed(Embed embed) {
        embed
            .addField("PP API", MODULE.get(PearlApi.class).isRunning() ? "Running" : "Stopped")
            .addField("Bind", CONFIG.client.extra.pearlPlus.webApi.bindHost + ":" + CONFIG.client.extra.pearlPlus.webApi.port)
            .addField("Master Token", CONFIG.client.extra.pearlPlus.webApi.masterTokenEnabled ? "Enabled (hidden)" : "Disabled")
            .addField("Per-User Tokens", UserTokens.listPlayers().size())
            .addField("Self-Service Tokens", CONFIG.client.extra.pearlPlus.webApi.selfServiceEnabled
                ? "On (" + CONFIG.client.extra.pearlPlus.webApi.selfServiceCooldownMinutes + " min cooldown)" : "Off")
            .addField("Rate Limiter", toggleStr(CONFIG.client.extra.pearlPlus.webApi.rateLimiter))
            .addField("Rate Limit Requests Per Minute", CONFIG.client.extra.pearlPlus.webApi.rateLimitRequestsPerMinute)
            .primaryColor();
    }
}
