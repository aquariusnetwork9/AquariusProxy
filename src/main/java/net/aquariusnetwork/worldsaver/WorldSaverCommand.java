package net.aquariusnetwork.worldsaver;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.aquarius.Proxy;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.network.client.ClientSession;

import java.util.List;

import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;

public class WorldSaverCommand extends Command {
    private final WorldSaverConfig config;
    private final WorldSaverModule module;

    public WorldSaverCommand(WorldSaverConfig config, WorldSaverModule module) {
        this.config = config;
        this.module = module;
    }

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("worldsaver")
            .category(CommandCategory.MODULE)
            .description("""
                Saves the world the bot loads into a singleplayer world folder.

                Terrain, block entities and the contents of containers the bot opens are written as the bot explores.
                """)
            .usageLines(
                "on/off",
                "status",
                "save",
                "name <name>",
                "name auto",
                "interval <seconds>",
                "containers on/off",
                "skipEmpty on/off",
                "safeRules on/off"
            )
            .aliases(List.of("wsave"))
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("worldsaver")
            .executes(c -> {
                c.getSource().getEmbed().title("World Saver Status");
            })
            .then(argument("toggle", toggle()).executes(c -> {
                config.enabled = getToggle(c, "toggle");
                module.syncEnabledFromConfig();
                c.getSource().getEmbed().title("World Saver " + toggleStrCaps(config.enabled));
            }))
            .then(literal("status").executes(c -> {
                c.getSource().getEmbed().title("World Saver Status");
            }))
            .then(literal("save").executes(c -> {
                if (!module.isEnabled()) {
                    c.getSource().getEmbed().title("World Saver is off");
                    return;
                }
                ClientSession client = Proxy.getInstance().getClient();
                if (client != null) client.executeInEventLoop(module::flushLoaded);
                c.getSource().getEmbed().title("Saving loaded chunks");
            }))
            .then(literal("name")
                .then(literal("auto").executes(c -> {
                    config.worldName = "";
                    module.resetWorldName();
                    c.getSource().getEmbed().title("World name set to automatic");
                }))
                .then(argument("name", StringArgumentType.greedyString()).executes(c -> {
                    config.worldName = WorldSaverModule.sanitize(StringArgumentType.getString(c, "name"));
                    module.resetWorldName();
                    c.getSource().getEmbed().title("World name set");
                })))
            .then(literal("interval").then(argument("seconds", IntegerArgumentType.integer(5, 600)).executes(c -> {
                config.saveIntervalSeconds = IntegerArgumentType.getInteger(c, "seconds");
                c.getSource().getEmbed().title("Save interval set");
            })))
            .then(literal("containers").then(argument("toggle", toggle()).executes(c -> {
                config.saveContainers = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Containers " + toggleStrCaps(config.saveContainers));
            })))
            .then(literal("skipEmpty").then(argument("toggle", toggle()).executes(c -> {
                config.skipEmptyChunks = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Skip empty chunks " + toggleStrCaps(config.skipEmptyChunks));
            })))
            .then(literal("safeRules").then(argument("toggle", toggle()).executes(c -> {
                config.safeGameRules = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Safe game rules " + toggleStrCaps(config.safeGameRules));
            })));
    }

    @Override
    public void defaultEmbed(Embed embed) {
        Saver saver = module.saver();
        embed
            .addField("Saving", toggleStr(config.enabled), false)
            .addField("World", module.worldName(), false)
            .addField("Folder", module.worldPath().toString(), false)
            .addField("Minecraft", module.data().versionName, false)
            .addField("Chunks written", String.valueOf(saver.chunksWritten.get()), true)
            .addField("Waiting", String.valueOf(module.dirtyCount() + saver.pending.get()), true)
            .addField("Containers", config.saveContainers ? String.valueOf(module.containersCaptured.get()) : "off", true)
            .addField("Ender chests", String.valueOf(saver.enderChestsSaved.get()), true)
            .addField("Interval", config.saveIntervalSeconds + "s", true);
        if (saver.chunksFailed.get() > 0) {
            embed.addField("Failed chunks", saver.chunksFailed.get() + " (" + saver.lastError() + ")", false);
        }
        embed.primaryColor();
    }
}
