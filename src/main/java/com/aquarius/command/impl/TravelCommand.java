package com.aquarius.command.impl;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.aquarius.Proxy;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.player.World;
import com.aquarius.feature.waypoints.Waypoint;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.module.impl.Travel;
import com.aquarius.util.math.MathHelper;
import org.jspecify.annotations.Nullable;

import static com.aquarius.Globals.*;
import static com.aquarius.command.brigadier.BlockPosArgument.blockPos;
import static com.aquarius.command.brigadier.BlockPosArgument.getBlockPos;
import static com.aquarius.command.brigadier.CustomStringArgumentType.getString;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.aquarius.command.brigadier.Vec2Argument.getVec2;
import static com.aquarius.command.brigadier.Vec2Argument.vec2;

public class TravelCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("travel")
            .category(CommandCategory.MODULE)
            .description("""
            Gets the bot to a place without breaking a block. It walks if there is an open way,
            otherwise it walks outside, flies, lands where it can walk in, and walks the rest.

            Places are waypoints: `waypoints add <place> <x> <y> <z>`.
            A place can have its own landing spot, which needs open sky above it.
            """)
            .usageLines(
                "to <x> <z>",
                "to <x> <y> <z>",
                "to <place>",
                "landing <place> <x> <y> <z>",
                "landing <place> clear",
                "stop"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("travel")
            .then(literal("to")
                .then(argument("xz", vec2()).executes(c -> {
                    var pos = getVec2(c, "xz");
                    return go(c.getSource(), new Travel.Trip(MathHelper.floorI(pos.getX()), null, MathHelper.floorI(pos.getY()), null, null));
                }))
                .then(argument("xyz", blockPos()).executes(c -> {
                    var pos = getBlockPos(c, "xyz");
                    return go(c.getSource(), new Travel.Trip(pos.x(), pos.y(), pos.z(), null, null));
                }))
                .then(argument("place", wordWithChars()).executes(c -> {
                    var place = place(c.getSource().getEmbed(), getString(c, "place"));
                    if (place == null) return ERROR;
                    if (place.dimensionData() != World.getCurrentDimension()) {
                        c.getSource().getEmbed().title("Wrong Dimension")
                            .description(place.id() + " is in " + place.dimension()).errorColor();
                        return ERROR;
                    }
                    return go(c.getSource(), new Travel.Trip(place.x(), place.y(), place.z(), place.id(),
                        CONFIG.client.extra.travel.landings.get(place.id().toLowerCase())));
                })))
            .then(literal("landing").then(argument("place", wordWithChars())
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.travel.landings.remove(getString(c, "place").toLowerCase());
                    c.getSource().getEmbed().title("Landing Spot Cleared").primaryColor();
                    return OK;
                }))
                .then(argument("pos", blockPos()).executes(c -> {
                    var place = place(c.getSource().getEmbed(), getString(c, "place"));
                    if (place == null) return ERROR;
                    CONFIG.client.extra.travel.landings.put(place.id().toLowerCase(), getBlockPos(c, "pos"));
                    c.getSource().getEmbed().title("Landing Spot Saved").addField("Place", place.id()).primaryColor();
                    return OK;
                }))))
            .then(literal("stop").executes(c -> {
                MODULE.get(Travel.class).stop("stopped by command");
                c.getSource().getEmbed().title("Trip Stopped").primaryColor();
                return OK;
            }));
    }

    private static @Nullable Waypoint place(Embed embed, String id) {
        var found = CONFIG.client.extra.waypoints.waypoints.stream().filter(w -> w.id().equalsIgnoreCase(id)).findFirst();
        if (found.isEmpty()) embed.title("Place Not Found").description("Add it with `waypoints add`").errorColor();
        return found.orElse(null);
    }

    private static int go(CommandContext ctx, Travel.Trip trip) {
        if (!Proxy.getInstance().isConnected() || Proxy.getInstance().hasActivePlayer()) {
            ctx.getEmbed().title("Error").description("The bot must be online with nobody controlling it").errorColor();
            return ERROR;
        }
        MODULE.get(Travel.class).go(trip, t -> {
            var embed = Embed.builder();
            if (t.state() == Travel.State.ARRIVED) embed.title("Arrived!").primaryColor();
            else embed.title("Trip Ended").description(t.reason()).errorColor();
            ctx.getSource().logEmbed(ctx, embed);
        });
        ctx.getEmbed()
            .title("Travelling")
            .addField("To", trip.place() != null ? trip.place() : !CONFIG.discord.reportCoords ? "Coords disabled"
                : "||[" + trip.x() + ", " + (trip.y() != null ? trip.y() + ", " : "") + trip.z() + "]||")
            .primaryColor();
        return OK;
    }
}
