package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandSources;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.DiscordBot;
import com.aquarius.discord.Panels;
import com.aquarius.discord.PearlChannelBot;
import com.aquarius.discord.PearlChannelPanel;
import com.aquarius.util.config.Config;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.ArrayList;
import java.util.stream.Collectors;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.DISCORD;
import static com.aquarius.command.brigadier.CustomStringArgumentType.getString;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static java.util.Arrays.asList;

public class PearlChannelCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("pearlchannel")
            .category(CommandCategory.MANAGE)
            .description("""
            A Discord channel where members pull their own pearls with slash commands.

            Members link a Minecraft account with `/link` and whisper the code to the bot in game. `/pearl` then
            pulls their pearl while that account is online. Everybody with one of the listed roles can link and
            pull, but only their own pearls. To pull for somebody else, use `pearlplus load <name> <id>` here.
            """)
            .usageLines(
                "on/off",
                "channel <channelId>",
                "role add/del <roleId>",
                "maxAccounts <1-25>",
                "cooldown <seconds>",
                "links",
                "unlink <minecraftName>",
                "unlinkUser <discordUserId>",
                "panel"
            )
            .build();
    }

    private static Config.Discord.PearlChannel cfg() { return CONFIG.discord.pearlChannel; }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("pearlchannel")
            .requires(Command::validateAccountOwner)
            .requires(c -> Command.validateCommandSource(c, asList(CommandSources.DISCORD, CommandSources.TERMINAL)))
            .then(argument("toggle", toggle()).executes(c -> {
                boolean on = getToggle(c, "toggle");
                return done(c, "Pearl Channel " + toggleStrCaps(on), PearlChannelPanel.setEnabled(on));
            }))
            .then(literal("channel").then(argument("channelId", wordWithChars()).executes(c -> {
                String id = id(getString(c, "channelId"));
                return done(c, "Pearl channel set", id == null ? "That is not a channel id." : PearlChannelPanel.setChannel(id));
            })))
            .then(literal("role")
                .then(literal("add").then(argument("roleId", wordWithChars()).executes(c -> { return role(c, true); })))
                .then(literal("del").then(argument("roleId", wordWithChars()).executes(c -> { return role(c, false); }))))
            .then(literal("maxAccounts").then(argument("count", integer(1, 25)).executes(c -> {
                cfg().maxAccounts = getInteger(c, "count");
                return done(c, "Accounts per user set", null);
            })))
            .then(literal("cooldown").then(argument("seconds", integer(0, 3600)).executes(c -> {
                cfg().cooldownSeconds = getInteger(c, "seconds");
                return done(c, "Cooldown set", null);
            })))
            .then(literal("links").executes(c -> {
                c.getSource().getData().put("noDefaultEmbed", true);
                String text = cfg().users.entrySet().stream()
                    .map(e -> "<@" + e.getKey() + ">: " + e.getValue().accounts.values().stream().map(DiscordBot::escape).collect(Collectors.joining(", ")))
                    .collect(Collectors.joining("\n"));
                c.getSource().getEmbed().title("Linked Accounts")
                    .description(text.isEmpty() ? "Nobody has linked an account yet." : text.length() > 4000 ? text.substring(0, 4000) + "…" : text);
                return OK;
            }))
            .then(literal("unlink").then(argument("name", wordWithChars()).executes(c -> {
                String user = PearlChannelBot.INSTANCE.channel().removeLink(getString(c, "name"));
                return done(c, "Link removed", user == null ? "No Discord user has linked that account." : null);
            })))
            .then(literal("unlinkUser").then(argument("userId", wordWithChars()).executes(c -> {
                String id = id(getString(c, "userId"));
                int count = id == null ? 0 : PearlChannelBot.INSTANCE.channel().removeUser(id);
                return done(c, count + " link(s) removed", count == 0 ? "That Discord user has no linked accounts." : null);
            })))
            .then(literal("panel").executes(c -> {
                c.getSource().getData().put("noDefaultEmbed", true);
                if (!DISCORD.openPanel(Panels.PEARLCHANNEL)) c.getSource().getEmbed().title("Discord bot not running").errorColor();
                return OK;
            }));
    }

    private int role(com.mojang.brigadier.context.CommandContext<CommandContext> c, boolean add) {
        String id = id(getString(c, "roleId"));
        if (id == null) return done(c, "", "That is not a role id.");
        var roles = new ArrayList<>(cfg().roleIds);
        roles.remove(id);
        if (add) roles.add(id);
        cfg().roleIds = roles;
        return done(c, add ? "Role added" : "Role removed", null);
    }

    private static String id(String text) {
        String id = text.replaceAll("[<#@&!>]", "");
        try {
            Long.parseUnsignedLong(id);
            return id;
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private int done(com.mojang.brigadier.context.CommandContext<CommandContext> c, String title, String problem) {
        if (problem == null) {
            c.getSource().getEmbed().title(title);
            return OK;
        }
        c.getSource().getData().put("noDefaultEmbed", true);
        c.getSource().getEmbed().title("Pearl Channel").description(problem).errorColor();
        return ERROR;
    }

    @Override
    public void defaultHandler(final CommandContext c) {
        if (c.getData().containsKey("noDefaultEmbed")) return;
        var cfg = cfg();
        c.getEmbed().primaryColor()
            .addField("Pearl Channel", toggleStr(cfg.enable), true)
            .addField("Channel", cfg.channelId.isBlank() ? "(unset)" : "<#" + cfg.channelId + ">", true)
            .addField("Roles", PearlChannelPanel.roles(cfg), true)
            .addField("Accounts per user", cfg.maxAccounts, true)
            .addField("Cooldown", cfg.cooldownSeconds + " s", true)
            .addField("Linked users", cfg.users.size(), true);
    }
}
