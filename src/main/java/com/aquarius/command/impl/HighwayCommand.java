package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.module.impl.HighwayBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;

public class HighwayCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("highway")
            .category(CommandCategory.MODULE)
            .aliases("hwy", "highwaybuilder")
            .description("""
                Nether highway builder: digs a tunnel and paves an obsidian floor with guardrails along any of the 8 directions, starting one block
                ahead of the bot. Seals lava it uncovers, mines ender chests for obsidian when low, unpacks carried
                shulkers and pulls shulkers from its ender chest. Stand on the highway line facing the build direction.
                """)
            .usageLines(
                "on/off",
                "start [direction]       (begin from here; uses the set direction if omitted)",
                "pause                   (soft-pause)",
                "resume",
                "echest <on/off>         (mine ender chests for obsidian when low)",
                "lava <on/off>           (seal lava the dig exposes)",
                "lavarange <0-4>         (also fill lava sources this far past the walls, default 2)",
                "stop                    (stop and disarm)",
                "status",
                "dir <n/s/e/w/ne/nw/se/sw>",
                "width <blocks>          (floor width, default 5)",
                "rails <on/off>          (obsidian guardrails one block up on both sides, default on)",
                "railclear <on/off>      (also dig out the space above the guardrails)",
                "height <blocks>         (air clearance above the road)",
                "distance <blocks>       (0 = until stopped / world border)",
                "block <item>            (building block, default obsidian)",
                "floor <on/off>",
                "restock chests <on/off>",
                "restock shulkers <on/off>",
                "restock radius <blocks>"
            )
            .build();
    }

    private HighwayBuilder module() {
        return MODULE.get(HighwayBuilder.class);
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("highway")
            .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.enabled = getToggle(c, "toggle");
                module().syncEnabledFromConfig();
                c.getSource().getEmbed().title("Highway Builder " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.enabled));
            }))
            .then(literal("start")
                .executes(c -> { startResult(c, null); })
                .then(argument("direction", word()).executes(c -> { startResult(c, getString(c, "direction")); })))
            .then(literal("resume").executes(c -> {
                String err = module().resume();
                if (err != null) c.getSource().getEmbed().title("Can't resume").addField("Error", err, false).errorColor();
                else c.getSource().getEmbed().title("Highway build resumed").successColor();
            }))
            .then(literal("echest").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.echestFarming = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Ender chest farming " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.echestFarming));
            })))
            .then(literal("lavarange").then(argument("blocks", integer(0, 4)).executes(c -> {
                CONFIG.client.extra.highwayBuilder.lavaSourceRange = getInteger(c, "blocks");
                c.getSource().getEmbed().title("Fill lava sources up to " + CONFIG.client.extra.highwayBuilder.lavaSourceRange + " block(s) past the walls");
            })))
            .then(literal("lava").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.sealLava = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Lava sealing " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.sealLava));
            })))
            .then(literal("pause").executes(c -> {
                module().pause();
                c.getSource().getEmbed().title("Highway build paused");
            }))
            .then(literal("stop").executes(c -> {
                module().stop();
                c.getSource().getEmbed().title("Highway build stopped");
            }))
            .then(literal("status").executes(c -> { statusEmbed(c.getSource().getEmbed()); }))
            .then(literal("dir").then(argument("direction", word()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.direction = getString(c, "direction").toLowerCase();
                c.getSource().getEmbed().title("Highway direction = " + CONFIG.client.extra.highwayBuilder.direction);
            })))
            .then(literal("width").then(argument("blocks", integer(1, 15)).executes(c -> {
                CONFIG.client.extra.highwayBuilder.floorWidth = getInteger(c, "blocks");
                c.getSource().getEmbed().title("Highway floor width = " + CONFIG.client.extra.highwayBuilder.floorWidth);
            })))
            .then(literal("rails").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.guardrails = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Highway guardrails " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.guardrails));
            })))
            .then(literal("railclear").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.clearAboveRails = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Clear above guardrails " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.clearAboveRails));
            })))
            .then(literal("height").then(argument("blocks", integer(1, 16)).executes(c -> {
                CONFIG.client.extra.highwayBuilder.clearHeight = getInteger(c, "blocks");
                c.getSource().getEmbed().title("Highway clearance height = " + CONFIG.client.extra.highwayBuilder.clearHeight);
            })))
            .then(literal("distance").then(argument("blocks", integer(0)).executes(c -> {
                CONFIG.client.extra.highwayBuilder.targetDistance = getInteger(c, "blocks");
                int d = CONFIG.client.extra.highwayBuilder.targetDistance;
                c.getSource().getEmbed().title("Highway target distance = " + (d == 0 ? "unlimited" : d + " blocks"));
            })))
            .then(literal("block").then(argument("item", word()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.block = getString(c, "item").toLowerCase();
                c.getSource().getEmbed().title("Highway building block = " + CONFIG.client.extra.highwayBuilder.block);
            })))
            .then(literal("floor").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.floor = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Highway floor " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.floor));
            })))
            .then(literal("walls").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.highwayBuilder.guardrails = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Highway guardrails " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.guardrails));
            })))
            .then(literal("restock")
                .then(literal("chests").then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.highwayBuilder.restockFromChests = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Restock from chests " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.restockFromChests));
                })))
                .then(literal("shulkers").then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.highwayBuilder.restockFromShulkers = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Restock from shulkers " + toggleStrCaps(CONFIG.client.extra.highwayBuilder.restockFromShulkers));
                })))
                .then(literal("radius").then(argument("blocks", integer(1)).executes(c -> {
                    CONFIG.client.extra.highwayBuilder.restockRadius = getInteger(c, "blocks");
                    c.getSource().getEmbed().title("Restock radius = " + CONFIG.client.extra.highwayBuilder.restockRadius + " blocks");
                }))));
    }

    private void startResult(com.mojang.brigadier.context.CommandContext<CommandContext> c, String dir) {
        String err = module().start(dir);
        if (err != null) c.getSource().getEmbed().title("Can't start").addField("Error", err, false).errorColor();
        else c.getSource().getEmbed().title("Highway build started").successColor();
    }

    private void statusEmbed(Embed embed) {
        var cfg = CONFIG.client.extra.highwayBuilder;
        HighwayBuilder m = module();
        embed.title("Highway Builder").primaryColor()
            .addField("Phase", m.phase().name(), true)
            .addField("Direction", cfg.direction, true)
            .addField("Profile", cfg.floorWidth + "-wide floor, guardrails " + toggleStr(cfg.guardrails) + ", " + cfg.clearHeight + " high", false)
            .addField("Block", cfg.block, true)
            .addField("Target", cfg.targetDistance == 0 ? "unlimited" : cfg.targetDistance + " blocks", true)
            .addField("Built", Math.round(m.distanceBuilt()) + " blocks (" + m.placedCount() + " placed, "
                + m.clearedCount() + " cleared, " + m.skippedCount() + " skipped)", false)
            .addField("Extras", m.sealedCount() + " lava sealed, " + m.farmedCount() + " ender chests mined, echest farming "
                + toggleStr(cfg.echestFarming), false)
            .addField("Restock", "chests " + toggleStr(cfg.restockFromChests) + ", shulkers " + toggleStr(cfg.restockFromShulkers)
                + " (r=" + cfg.restockRadius + ")", false);
    }
}
