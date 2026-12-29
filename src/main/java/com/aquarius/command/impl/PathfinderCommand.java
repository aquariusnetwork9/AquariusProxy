package com.aquarius.command.impl;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.aquarius.Proxy;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquarius.cache.data.entity.EntityPlayer;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.inventory.util.InventoryUtil;
import com.aquarius.feature.pathfinder.BlockStateInterface;
import com.aquarius.feature.pathfinder.SafeWalk;
import com.aquarius.feature.pathfinder.goals.GoalNear;
import com.aquarius.feature.pathfinder.goals.GoalSafeWalk;
import com.aquarius.feature.pathfinder.movement.MovementHelper;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.entity.EntityData;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.util.math.MathHelper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import static com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg;
import static com.mojang.brigadier.arguments.DoubleArgumentType.getDouble;
import static com.mojang.brigadier.arguments.FloatArgumentType.floatArg;
import static com.mojang.brigadier.arguments.FloatArgumentType.getFloat;
import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.aquarius.Globals.*;
import static com.aquarius.command.brigadier.BlockArgument.block;
import static com.aquarius.command.brigadier.BlockArgument.getBlock;
import static com.aquarius.command.brigadier.BlockPosArgument.blockPos;
import static com.aquarius.command.brigadier.BlockPosArgument.getBlockPos;
import static com.aquarius.command.brigadier.CustomStringArgumentType.getString;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.aquarius.command.brigadier.ItemArgument.getItem;
import static com.aquarius.command.brigadier.ItemArgument.item;
import static com.aquarius.command.brigadier.RegistryDataArgument.*;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.aquarius.command.brigadier.Vec2Argument.getVec2;
import static com.aquarius.command.brigadier.Vec2Argument.vec2;
import static com.aquarius.discord.DiscordBot.escape;

public class PathfinderCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("pathfinder")
            .category(CommandCategory.MODULE)
            .description("""
            Baritone pathfinder. Routes the bot to goals on foot, and can ride bubble columns
            (soul-sand up / magma down) as first-class moves when one lies on the path.
            """)
            .usageLines(
                "goto <x> <z>",
                "goto <x> <y> <z>",
                "goto <waypointId>",
                "walk <x> <z>  (never breaks or places blocks)",
                "walk <x> <y> <z>",
                "walk outside",
                "elytra <x> <z>",
                "elytra <x> <y> <z>",
                "stop",
                "follow",
                "follow <playerName>",
                "thisway <blocks>",
                "getTo <block>",
                "mine <block>",
                "click <left/right> <x> <y> <z>",
                "click <left/right> <waypointId>",
                "click <left/right> entity <type/id>",
                "break <x> <y> <z>",
                "place <x> <y> <z> <item>",
                "near <x> <y> <z> <rangeSq>",
                "pickup",
                "pickup <item>",
                "clearArea <pos1> <pos2>",
                "status",
                "settings",
                "bubbledebug <x> <y> <z>  (dump the pathfinder's per-block view of a bubble-column shaft)"
            )
            .aliases(
                "path",
                "b"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("pathfinder")
            .then(literal("bubbledebug")
                .then(argument("xyz", blockPos()).executes(c -> {
                    var pos = getBlockPos(c, "xyz");
                    int x = pos.x(), y = pos.y(), z = pos.z();
                    MODULE_LOG.info("[bubbledebug] column base ({}, {}, {}) — flags: wT=canWalkThrough path=isPathfindable bUp=isBubbleColumnUp wOn=canWalkOn(this block as floor)", x, y, z);
                    for (int dy = -1; dy <= 13; dy++) {
                        int yy = y + dy;
                        MODULE_LOG.info("[bubbledebug] y={} C={} | N(z-1)={} | E(x+1)={} | S(z+1)={} | W(x-1)={}",
                            yy, bubbleDesc(x, yy, z), bubbleDesc(x, yy, z - 1), bubbleDesc(x + 1, yy, z),
                            bubbleDesc(x, yy, z + 1), bubbleDesc(x - 1, yy, z));
                    }
                    MODULE_LOG.info("[bubbledebug] --- end ---");
                    c.getSource().getEmbed().title("Bubble debug dumped")
                        .description("Dumped the pathfinder's view of the column @ (" + x + ", " + y + ", " + z + ") to the console log (grep `[bubbledebug]`).");
                    return OK;
                })))
            .then(literal("goto")
                .then(argument("xz", vec2()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var vec2 = getVec2(c, "xz");
                    int x = MathHelper.floorI(vec2.getX());
                    int z = MathHelper.floorI(vec2.getY());
                    BARITONE.pathTo(x, z)
                        .addExecutedListener(f -> {
                            c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                .title("Pathing Completed!")
                                .addField("Pos", CONFIG.discord.reportCoords
                                    ? "||[" + x + ", " + z + "]||"
                                    : "Coords disabled")
                                .primaryColor());
                        });
                    c.getSource().getEmbed()
                        .title("Pathing")
                        .addField("Goal", CONFIG.discord.reportCoords
                            ? "||[" + x + ", " + z + "]||"
                            : "Coords disabled")
                        .primaryColor();
                    return OK;
                }))
                .then(argument("xyz", blockPos()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var pos = getBlockPos(c, "xyz");
                    int x = pos.x();
                    int y = pos.y();
                    int z = pos.z();
                    BARITONE.pathTo(x, y, z)
                        .addExecutedListener(f -> {
                            c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                .title("Pathing Completed!")
                                .addField("Pos", CONFIG.discord.reportCoords
                                    ? "||[" + x + ", " + y + ", " + z + "]||"
                                    : "Coords disabled")
                                .primaryColor());
                        });
                    c.getSource().getEmbed()
                        .title("Pathing")
                        .addField("Goal", CONFIG.discord.reportCoords
                            ? "||[" + x + ", " + y + ", " + z + "]||"
                            : "Coords disabled")
                        .primaryColor();
                    return OK;
                }))
                .then(argument("waypoint", wordWithChars()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    String id = getString(c, "waypoint");
                    var wpOptional = CONFIG.client.extra.waypoints.waypoints.stream()
                        .filter(w -> w.id().equalsIgnoreCase(id))
                        .findFirst();
                    if (wpOptional.isEmpty()) {
                        c.getSource().getEmbed()
                            .title("Waypoint Not Found");
                        return ERROR;
                    }
                    var wp = wpOptional.get();
                    if (wp.dimensionData() != World.getCurrentDimension()) {
                        c.getSource().getEmbed()
                            .title("Waypoint Dimension Mismatch")
                            .addField("Waypoint Dimension", wp.dimension())
                            .addField("Current Dimension", World.getCurrentDimension().name());
                        return ERROR;
                    }
                    int x = wp.x();
                    int y = wp.y();
                    int z = wp.z();
                    BARITONE.pathTo(x, y, z)
                        .addExecutedListener(f -> {
                            c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                .title("Pathing Completed!")
                                .addField("Pos", CONFIG.discord.reportCoords
                                    ? "||[" + x + ", " + y + ", " + z + "]||"
                                    : "Coords disabled")
                                .primaryColor());
                        });
                    c.getSource().getEmbed()
                        .title("Pathing")
                        .addField("Goal", CONFIG.discord.reportCoords
                            ? "||[" + x + ", " + y + ", " + z + "]||"
                            : "Coords disabled")
                        .primaryColor();
                    return OK;
                })))
            .then(literal("walk")
                .then(literal("outside").executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    SafeWalk.outside((goal, arrived) -> logWalkEnd(c.getSource(), goal, arrived));
                    c.getSource().getEmbed()
                        .title("Walking Outside")
                        .description("To the nearest spot with open sky, without breaking blocks")
                        .primaryColor();
                    return OK;
                }))
                .then(argument("xz", vec2()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var pos = getVec2(c, "xz");
                    int x = MathHelper.floorI(pos.getX()), z = MathHelper.floorI(pos.getY());
                    SafeWalk.to(x, z, (goal, arrived) -> logWalkEnd(c.getSource(), goal, arrived));
                    walkEmbed(c.getSource().getEmbed(), x + ", " + z);
                    return OK;
                }))
                .then(argument("xyz", blockPos()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var pos = getBlockPos(c, "xyz");
                    SafeWalk.to(pos.x(), pos.y(), pos.z(), (goal, arrived) -> logWalkEnd(c.getSource(), goal, arrived));
                    walkEmbed(c.getSource().getEmbed(), pos.x() + ", " + pos.y() + ", " + pos.z());
                    return OK;
                })))
            .then(literal("elytra")
                .then(argument("xz", vec2()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var pos = getVec2(c, "xz");
                    BARITONE.elytraTo(MathHelper.floorI(pos.getX()), MathHelper.floorI(pos.getY()));
                    c.getSource().getEmbed()
                        .title("Elytra Pathing")
                        .addField("Goal", CONFIG.discord.reportCoords
                            ? "||[" + pos.getX() + ", " + pos.getY() + "]||"
                            : "Coords disabled")
                        .primaryColor();
                    return OK;
                }))
                .then(argument("xyz", blockPos()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var pos = getBlockPos(c, "xyz");
                    BARITONE.elytraTo(pos.x(), pos.y(), pos.z());
                    c.getSource().getEmbed()
                        .title("Elytra Pathing")
                        .addField("Goal", CONFIG.discord.reportCoords
                            ? "||[" + pos.x() + ", " + pos.y() + ", " + pos.z() + "]||"
                            : "Coords disabled")
                        .primaryColor();
                    return OK;
                })))
            .then(literal("stop").executes(c -> {
                BARITONE.stop();
                c.getSource().getEmbed()
                    .title("Pathing Stopped")
                    .addField("Status", "Stopped")
                    .primaryColor();
                return OK;
            }))
            .then(literal("follow")
                .executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    BARITONE.follow((e) -> e instanceof EntityPlayer);
                    c.getSource().getEmbed()
                        .title("Following")
                        .primaryColor();
                    return OK;
                })
                .then(argument("playerName", wordWithChars()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    String playerName = getString(c, "playerName");
                    CACHE.getEntityCache().getPlayers().values().stream()
                        .filter(e -> CACHE.getTabListCache()
                            .get(e.getUuid())
                            .filter(p -> p.getName().equalsIgnoreCase(playerName))
                            .isPresent())
                        .findFirst()
                        .ifPresentOrElse(player -> {
                                BARITONE.follow(player);
                                c.getSource().getEmbed()
                                    .title("Following")
                                    .addField("Player", escape(playerName))
                                    .primaryColor();
                            },
                            () -> c.getSource().getEmbed()
                                .title("Error")
                                .description("Player not found: " + playerName)
                                .errorColor());
                    return OK;
                }))
                .then(literal("radius").then(argument("radius", integer()).executes(c -> {
                    int radius = getInteger(c, "radius");
                    CONFIG.client.extra.pathfinder.followRadius = radius;
                    c.getSource().getEmbed()
                        .title("Following")
                        .addField("Radius", radius)
                        .primaryColor();
                    return OK;
                }))))
            .then(literal("pickup")
                .executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    BARITONE.pickup()
                        .addExecutedListener(f -> {
                            c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                .title("Items Picked Up!")
                                .primaryColor());
                        });
                    c.getSource().getEmbed()
                        .title("Picking up all items")
                        .primaryColor();
                    return OK;
                })
                .then(argument("item", item()).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var item = getItem(c, "item");
                    if (item == null) {
                        c.getSource().getEmbed()
                            .title("Item Not found");
                        return ERROR;
                    }
                    BARITONE.pickup(item)
                        .addExecutedListener(f -> {
                            c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                .title("Item Picked Up!")
                                .primaryColor());
                        });
                    c.getSource().getEmbed()
                        .title("Picking up item")
                        .addField("Item", escape(item.name()))
                        .primaryColor();
                    return OK;
                })))
            .then(literal("clearArea").then(argument("pos1", blockPos()).then(argument("pos2", blockPos()).executes(c -> {
                if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                var pos1 = getBlockPos(c, "pos1");
                var pos2 = getBlockPos(c, "pos2");
                BARITONE.clearArea(pos1, pos2)
                    .addExecutedListener(f -> {
                        c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                            .title("Area Cleared!")
                            .addField("Area", CONFIG.discord.reportCoords
                                ? "||[" + pos1.x() + ", " + pos1.y() + ", " + pos1.z() + "] <> [" + pos2.x() + ", " + pos2.y() + ", " + pos2.z() + "]||"
                                : "Coords disabled")
                            .primaryColor());
                    });
                c.getSource().getEmbed()
                    .title("Clearing Area")
                    .addField("Area", CONFIG.discord.reportCoords
                        ? "||[" + pos1.x() + ", " + pos1.y() + ", " + pos1.z() + "] <> [" + pos2.x() + ", " + pos2.y() + ", " + pos2.z() + "]||"
                        : "Coords disabled")
                    .primaryColor();
                return OK;
            }))))
            .then(literal("thisway").then(argument("dist", integer()).executes(c -> {
                if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                int dist = getInteger(c, "dist");
                BARITONE.thisWay(dist)
                    .addExecutedListener(f -> {
                        BlockPos pos = CACHE.getPlayerCache().getThePlayer().blockPos();
                        c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                            .title("Pathing Completed!")
                            .addField("Pos", CONFIG.discord.reportCoords
                                ? "||[" + pos.x() + ", " + pos.y() + ", " + pos.z() + "]||"
                                : "Coords disabled")
                            .primaryColor());
                    });
                c.getSource().getEmbed()
                    .title("Pathing")
                    .addField("This Way", dist)
                    .primaryColor();
                return OK;
            })))
            .then(literal("getTo").then(argument("block", block()).executes(c -> {
                if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                Block block = getBlock(c, "block");
                BARITONE.getTo(block)
                    .addExecutedListener(f -> {
                        BlockPos pos = CACHE.getPlayerCache().getThePlayer().blockPos();
                        c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                            .title("At Block!")
                            .addField("Player Pos", CONFIG.discord.reportCoords
                                ? "||[" + pos.x() + ", " + pos.y() + ", " + pos.z() + "]||"
                                : "Coords disabled")
                            .primaryColor());
                    });
                c.getSource().getEmbed()
                    .title("Pathing")
                    .addField("Get To", block.name())
                    .primaryColor();
                return OK;
            })))
            .then(literal("mine").then(argument("block", block()).executes(c -> {
                if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                Block block = getBlock(c, "block");
                BARITONE.mine(block);
                c.getSource().getEmbed()
                    .title("Pathing")
                    .addField("Mine", block.name())
                    .primaryColor();
                return OK;
            })))
            .then(literal("click")
                .then(literal("left")
                    .then(argument("pos", blockPos()).executes(c -> {
                        if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                        var pos = getBlockPos(c, "pos");
                        int x = pos.x();
                        int y = pos.y();
                        int z = pos.z();
                        BARITONE.leftClickBlock(x, y, z)
                            .addExecutedListener(f -> {
                                c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                    .title("Block Left Clicked!")
                                    .addField("Target", CONFIG.discord.reportCoords
                                        ? "||[" + x + ", " + y + ", " + z + "]||"
                                        : "Coords disabled")
                                    .primaryColor());
                            });
                        c.getSource().getEmbed()
                            .title("Pathing")
                            .addField("Left Click", CONFIG.discord.reportCoords
                                ? "||[" + x + ", " + y + ", " + z + "]||"
                                : "Coords disabled")
                            .primaryColor();
                        return OK;
                    }))
                    .then(literal("entity")
                        .then(argument("type", entity()).executes(c -> {
                            if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                            EntityData entityData = getEntity(c, "type");
                            String entityType = entityData.name();
                            var entityOptional = CACHE.getEntityCache().getEntities().values().stream()
                                .filter(e -> e instanceof EntityLiving)
                                .map(e -> (EntityLiving) e)
                                .filter(e -> !(e instanceof EntityPlayer player) || !player.isSelfPlayer())
                                .filter(e -> e.getEntityType() == entityData.mcplType())
                                .min((a, b) -> (int) (a.distanceSqTo(CACHE.getPlayerCache().getThePlayer()) - b.distanceSqTo(CACHE.getPlayerCache().getThePlayer())));
                            if (entityOptional.isEmpty()) {
                                c.getSource().getEmbed()
                                    .title("Error")
                                    .description("Entity not found: " + entityType)
                                    .errorColor();
                                return OK;
                            }
                            BARITONE.leftClickEntity(entityOptional.get())
                                .addExecutedListener(f -> {
                                    c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                        .title("Entity Left Clicked!")
                                        .addField("Target", entityOptional.get().getEntityType()
                                            + (CONFIG.discord.reportCoords
                                            ? " ||[" + entityOptional.get().position() + "]||"
                                            : ""))
                                        .primaryColor());
                                });
                            c.getSource().getEmbed()
                                .title("Pathing")
                                .addField("Left Click", entityOptional.get().getEntityType()
                                    + (CONFIG.discord.reportCoords
                                    ? " ||[" + entityOptional.get().position() + "]||"
                                    : ""))
                                .primaryColor();
                            return OK;
                        })))
                    .then(argument("waypoint", wordWithChars()).executes(c -> {
                        if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                        String id = getString(c, "waypoint");
                        var wpOptional = CONFIG.client.extra.waypoints.waypoints.stream()
                            .filter(w -> w.id().equalsIgnoreCase(id))
                            .findFirst();
                        if (wpOptional.isEmpty()) {
                            c.getSource().getEmbed()
                                .title("Waypoint Not Found");
                            return ERROR;
                        }
                        var wp = wpOptional.get();
                        if (wp.dimensionData() != World.getCurrentDimension()) {
                            c.getSource().getEmbed()
                                .title("Waypoint Dimension Mismatch")
                                .addField("Waypoint Dimension", wp.dimension())
                                .addField("Current Dimension", World.getCurrentDimension().name());
                            return ERROR;
                        }
                        int x = wp.x();
                        int y = wp.y();
                        int z = wp.z();
                        BARITONE.leftClickBlock(x, y, z)
                            .addExecutedListener(f -> {
                                c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                    .title("Pathing Completed!")
                                    .addField("Pos", CONFIG.discord.reportCoords
                                        ? "||[" + x + ", " + y + ", " + z + "]||"
                                        : "Coords disabled")
                                    .primaryColor());
                            });
                        c.getSource().getEmbed()
                            .title("Pathing")
                            .addField("Goal", CONFIG.discord.reportCoords
                                ? "||[" + x + ", " + y + ", " + z + "]||"
                                : "Coords disabled")
                            .primaryColor();
                        return OK;
                    })))
                .then(literal("right")
                    .then(argument("pos", blockPos()).executes(c -> {
                        if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                        var pos = getBlockPos(c, "pos");
                        int x = pos.x();
                        int y = pos.y();
                        int z = pos.z();
                        BARITONE.rightClickBlock(x, y, z)
                            .addExecutedListener(f -> {
                                c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                    .title("Block Right Clicked!")
                                    .addField("Target", CONFIG.discord.reportCoords
                                        ? "||[" + x + ", " + y + ", " + z + "]||"
                                        : "Coords disabled")
                                    .primaryColor());
                            });
                        c.getSource().getEmbed()
                            .title("Pathing")
                            .addField("Right Click", CONFIG.discord.reportCoords
                                ? "||[" + x + ", " + y + ", " + z + "]||"
                                : "Coords disabled")
                            .primaryColor();
                        return OK;
                    }))
                    .then(literal("entity")
                        .then(argument("id", integer()).executes(c -> {
                            if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                            var entity = CACHE.getEntityCache().get(getInteger(c, "id"));
                            if (entity == null || !(entity instanceof EntityLiving)) {
                                c.getSource().getEmbed()
                                    .title("Entity not found!")
                                    .errorColor();
                                return OK;
                            }
                            BARITONE.rightClickEntity((EntityLiving) entity)
                                .addExecutedListener(f -> {
                                    c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                        .title("Entity Right Clicked!")
                                        .addField("Target", entity.getEntityType()
                                            + (CONFIG.discord.reportCoords
                                            ? " ||[" + entity.position() + "]||"
                                            : ""))
                                        .primaryColor());
                                });
                            c.getSource().getEmbed()
                                .title("Pathing")
                                .addField("Right Click", entity.getEntityType()
                                    + (CONFIG.discord.reportCoords
                                    ? " ||[" + entity.position() + "]||"
                                    : ""))
                                .primaryColor();
                            return OK;
                        }))
                        .then(argument("type", entity()).executes(c -> {
                            if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                            EntityData entityData = getEntity(c, "type");
                            String entityType = entityData.name();
                            var entityOptional = CACHE.getEntityCache().getEntities().values().stream()
                                .filter(e -> e instanceof EntityLiving)
                                .map(e -> (EntityLiving) e)
                                .filter(e -> !(e instanceof EntityPlayer player) || !player.isSelfPlayer())
                                .filter(e -> e.getEntityType() == entityData.mcplType())
                                .min((a, b) -> (int) (a.distanceSqTo(CACHE.getPlayerCache().getThePlayer()) - b.distanceSqTo(CACHE.getPlayerCache().getThePlayer())));
                            if (entityOptional.isEmpty()) {
                                c.getSource().getEmbed()
                                    .title("Error")
                                    .description("Entity not found: " + entityType)
                                    .errorColor();
                                return OK;
                            }
                            BARITONE.rightClickEntity(entityOptional.get())
                                .addExecutedListener(f -> {
                                    c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                        .title("Entity Right Clicked!")
                                        .addField("Target", entityOptional.get().getEntityType()
                                            + (CONFIG.discord.reportCoords
                                            ? " ||[" + entityOptional.get().position() + "]||"
                                            : ""))
                                        .primaryColor());
                                });
                            c.getSource().getEmbed()
                                .title("Pathing")
                                .addField("Right Click", entityOptional.get().getEntityType()
                                    + (CONFIG.discord.reportCoords
                                    ? " ||[" + entityOptional.get().position() + "]||"
                                    : ""))
                                .primaryColor();
                            return OK;
                        })))
                    .then(argument("waypoint", wordWithChars()).executes(c -> {
                        if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                        String id = getString(c, "waypoint");
                        var wpOptional = CONFIG.client.extra.waypoints.waypoints.stream()
                            .filter(w -> w.id().equalsIgnoreCase(id))
                            .findFirst();
                        if (wpOptional.isEmpty()) {
                            c.getSource().getEmbed()
                                .title("Waypoint Not Found");
                            return ERROR;
                        }
                        var wp = wpOptional.get();
                        if (wp.dimensionData() != World.getCurrentDimension()) {
                            c.getSource().getEmbed()
                                .title("Waypoint Dimension Mismatch")
                                .addField("Waypoint Dimension", wp.dimension())
                                .addField("Current Dimension", World.getCurrentDimension().name());
                            return ERROR;
                        }
                        int x = wp.x();
                        int y = wp.y();
                        int z = wp.z();
                        BARITONE.rightClickBlock(x, y, z)
                            .addExecutedListener(f -> {
                                c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                    .title("Pathing Completed!")
                                    .addField("Pos", CONFIG.discord.reportCoords
                                        ? "||[" + x + ", " + y + ", " + z + "]||"
                                        : "Coords disabled")
                                    .primaryColor());
                            });
                        c.getSource().getEmbed()
                            .title("Pathing")
                            .addField("Goal", CONFIG.discord.reportCoords
                                ? "||[" + x + ", " + y + ", " + z + "]||"
                                : "Coords disabled")
                            .primaryColor();
                        return OK;
                    }))))
            .then(literal("break").then(argument("pos", blockPos()).executes(c -> {
                if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                BlockPos pos = getBlockPos(c, "pos");
                int x = pos.x();
                int y = pos.y();
                int z = pos.z();
                BARITONE.breakBlock(x, y, z, true)
                    .addExecutedListener(f -> {
                        c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                            .title("Block Broken!")
                            .addField("Target", CONFIG.discord.reportCoords
                                ? "||[" + x + ", " + y + ", " + z + "]||"
                                : "Coords disabled")
                            .primaryColor());
                    });
                c.getSource().getEmbed()
                    .title("Pathing")
                    .addField("Breaking Block", CONFIG.discord.reportCoords
                        ? "||[" + x + ", " + y + ", " + z + "]||"
                        : "Coords disabled")
                    .primaryColor();
                return OK;
            })))
            .then(literal("place").then(argument("pos", blockPos()).then(argument("item", item()).executes(c -> {
                if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                BlockPos pos = getBlockPos(c, "pos");
                ItemData itemData = getItem(c, "item");
                if (InventoryUtil.searchPlayerInventory(i -> i.getId() == itemData.id()) == -1) {
                    c.getSource().getEmbed()
                        .title("No Item Found")
                        .description("Item not found in inventory: " + itemData.name())
                        .errorColor();
                    return ERROR;
                }
                BARITONE.placeBlock(pos.x(), pos.y(), pos.z(), itemData)
                    .addExecutedListener(f -> {
                        c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                            .title("Block Placed!")
                            .addField("Position", CONFIG.discord.reportCoords
                                ? "||[" + pos.x() + ", " + pos.y() + ", " + pos.z() + "]||"
                                : "Coords disabled")
                            .addField("Item", itemData.name())
                            .primaryColor());
                    });
                c.getSource().getEmbed()
                    .title("Placing Block")
                    .addField("Position", CONFIG.discord.reportCoords
                        ? "||[" + pos.x() + ", " + pos.y() + ", " + pos.z() + "]||"
                        : "Coords disabled")
                    .addField("Item", itemData.name())
                    .primaryColor();
                return OK;
            }))))
            .then(literal("near")
                .then(argument("pos", blockPos()).then(argument("rangeSq", integer(1)).executes(c -> {
                    if (!verifyAbleToPathfind(c.getSource().getEmbed())) return ERROR;
                    var pos = getBlockPos(c, "pos");
                    var rangeSq = getInteger(c, "rangeSq");
                    var goal = new GoalNear(pos, rangeSq);
                    BARITONE.getCustomGoalProcess().setGoalAndPath(goal)
                        .addExecutedListener(f -> {
                            c.getSource().getSource().logEmbed(c.getSource(), Embed.builder()
                                .title("Pathing Completed!")
                                .addField("Pos", CONFIG.discord.reportCoords
                                    ? "||[" + pos.x() + ", " + pos.y() + ", " + pos.z() + "]||"
                                    : "Coords disabled")
                                .primaryColor());
                        });
                    c.getSource().getEmbed()
                        .title("Pathing")
                        .primaryColor();
                    return OK;
                }))))
            .then(literal("status").executes(c -> {
                boolean isActive = BARITONE.isActive();
                c.getSource().getEmbed()
                    .title("Pathing Status")
                    .addField("Active", isActive ? "Yes" : "No");
                if (isActive) {
                    c.getSource().getEmbed().primaryColor();
                } else {
                    c.getSource().getEmbed().inQueueColor();
                }
                if (isActive) {
                    BARITONE.getPathingControlManager().mostRecentInControl().ifPresent(
                        process -> c.getSource().getEmbed()
                            .addField("Process", CONFIG.discord.reportCoords
                                ? process.displayName()
                                : "Coords disabled")
                    );
                }
            }))
            .then(literal("settings").executes(c -> {
                var map = getSettingsMap();
                StringBuilder settings = new StringBuilder();
                for (Map.Entry<String, String> entry : map.entrySet()) {
                    settings.append("`").append(entry.getKey()).append("`: ").append(entry.getValue()).append("\n");
                }
                c.getSource().getEmbed()
                    .title("Settings")
                    .description(settings.toString())
                    .primaryColor();
            }))
            .then(literal("allowBreak").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowBreak = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Break", CONFIG.client.extra.pathfinder.allowBreak)
                    .primaryColor();
            })))
            .then(literal("blockBreakAdditionalCost").then(argument("cost", floatArg()).executes(c -> {
                CONFIG.client.extra.pathfinder.blockBreakAdditionalCost = getFloat(c, "cost");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Block Break Additional Cost", CONFIG.client.extra.pathfinder.blockBreakAdditionalCost)
                    .primaryColor();
            })))
            .then(literal("blockPlacementPenalty").then(argument("cost", doubleArg()).executes(c -> {
                CONFIG.client.extra.pathfinder.blockPlacementPenalty = getDouble(c, "cost");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Block Placement Penalty", CONFIG.client.extra.pathfinder.blockPlacementPenalty)
                    .primaryColor();
            })))
            .then(literal("jumpPenalty").then(argument("cost", doubleArg()).executes(c -> {
                CONFIG.client.extra.pathfinder.jumpPenalty = getDouble(c, "cost");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Jump Penalty", CONFIG.client.extra.pathfinder.jumpPenalty)
                    .primaryColor();
            })))
            .then(literal("allowSprint").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowSprint = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Sprint", CONFIG.client.extra.pathfinder.allowSprint)
                    .primaryColor();
            })))
            .then(literal("allowPlace").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowPlace = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Place", CONFIG.client.extra.pathfinder.allowPlace)
                    .primaryColor();
            })))
            .then(literal("allowInventory").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowInventory = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Inventory", CONFIG.client.extra.pathfinder.allowInventory)
                    .primaryColor();
            })))
            .then(literal("allowDownward").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowDownward = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Downward", CONFIG.client.extra.pathfinder.allowDownward)
                    .primaryColor();
            })))
            .then(literal("allowParkour").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowParkour = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Parkour", CONFIG.client.extra.pathfinder.allowParkour)
                    .primaryColor();
            })))
            .then(literal("allowParkourPlace").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowParkourPlace = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Parkour Place", CONFIG.client.extra.pathfinder.allowParkourPlace)
                    .primaryColor();
            })))
            .then(literal("allowParkourAscend").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowParkourAscend = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Parkour Ascend", CONFIG.client.extra.pathfinder.allowParkourAscend)
                    .primaryColor();
            })))
            .then(literal("allowDiagonalDescend").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowDiagonalDescend = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Diagonal Descend", CONFIG.client.extra.pathfinder.allowDiagonalDescend)
                    .primaryColor();
            })))
            .then(literal("allowDiagonalAscend").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowDiagonalAscend = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Diagonal Ascend", CONFIG.client.extra.pathfinder.allowDiagonalAscend)
                    .primaryColor();
            })))
            .then(literal("allowSwim").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowSwim = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder Settings")
                    .addField("Allow Swim", CONFIG.client.extra.pathfinder.allowSwim)
                    .primaryColor();
            })))
            .then(literal("maxDamage").then(argument("health", doubleArg(0, 40)).executes(c -> {
                CONFIG.client.extra.pathfinder.maxDamage = getDouble(c, "health");
                c.getSource().getEmbed()
                    .title("Pathfinder Settings")
                    .addField("Max Damage", CONFIG.client.extra.pathfinder.maxDamage)
                    .primaryColor();
            })))
            .then(literal("minHealth").then(argument("health", doubleArg(0, 40)).executes(c -> {
                CONFIG.client.extra.pathfinder.minHealth = getDouble(c, "health");
                c.getSource().getEmbed()
                    .title("Pathfinder Settings")
                    .addField("Min Health", CONFIG.client.extra.pathfinder.minHealth)
                    .primaryColor();
            })))
            .then(literal("maxFallHeightNoWater").then(argument("fallHeight", integer()).executes(c -> {
                CONFIG.client.extra.pathfinder.maxFallHeightNoWater = getInteger(c, "fallHeight");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Max Fall Height No Water", CONFIG.client.extra.pathfinder.maxFallHeightNoWater)
                    .primaryColor();
            })))
            .then(literal("allowLongFall").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.allowLongFall = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Allow Long Fall", CONFIG.client.extra.pathfinder.allowLongFall)
                    .primaryColor();
            })))
            .then(literal("longFallCostMultiplier").then(argument("multiplier", doubleArg(1.0, 1000.0)).executes(c -> {
                CONFIG.client.extra.pathfinder.longFallCostLogMultiplier = getDouble(c, "multiplier");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Long Fall Cost Log Multiplier", CONFIG.client.extra.pathfinder.longFallCostLogMultiplier)
                    .primaryColor();
            })))
            .then(literal("longFallCostAddCost").then(argument("cost", doubleArg(1.0, 10000.0)).executes(c -> {
                CONFIG.client.extra.pathfinder.longFallCostAddCost = getDouble(c, "cost");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Long Fall Cost Add Cost", CONFIG.client.extra.pathfinder.longFallCostAddCost)
                    .primaryColor();
            })))
            .then(literal("primaryTimeoutMs").then(argument("ms", integer(100, 10000)).executes(c -> {
                CONFIG.client.extra.pathfinder.primaryTimeoutMs = getInteger(c, "ms");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Primary Timeout", CONFIG.client.extra.pathfinder.primaryTimeoutMs)
                    .primaryColor();
            })))
            .then(literal("failureTimeoutMs").then(argument("ms", integer(100, 10000)).executes(c -> {
                CONFIG.client.extra.pathfinder.failureTimeoutMs = getInteger(c, "ms");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Failure Timeout", CONFIG.client.extra.pathfinder.failureTimeoutMs)
                    .primaryColor();
            })))
            .then(literal("planAheadPrimaryTimeoutMs").then(argument("ms", integer(100, 10000)).executes(c -> {
                CONFIG.client.extra.pathfinder.planAheadPrimaryTimeoutMs = getInteger(c, "ms");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Plan Ahead Primary Timeout", CONFIG.client.extra.pathfinder.planAheadPrimaryTimeoutMs)
                    .primaryColor();
            })))
            .then(literal("planAheadFailureTimeoutMs").then(argument("ms", integer(100, 10000)).executes(c -> {
                CONFIG.client.extra.pathfinder.planAheadFailureTimeoutMs = getInteger(c, "ms");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Plan Ahead Failure Timeout", CONFIG.client.extra.pathfinder.planAheadFailureTimeoutMs)
                    .primaryColor();
            })))
            .then(literal("failedPathSearchCooldownMs").then(argument("ms", integer(100, 10000)).executes(c -> {
                CONFIG.client.extra.pathfinder.failedPathSearchCooldownMs = getInteger(c, "ms");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Failed Path Search Cooldown", CONFIG.client.extra.pathfinder.failedPathSearchCooldownMs)
                    .primaryColor();
            })))
            .then(literal("renderPath").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.renderPath = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Render Path", CONFIG.client.extra.pathfinder.renderPath)
                    .primaryColor();
            })))
            .then(literal("renderPathIntervalTicks").then(argument("ticks", integer(1, 20)).executes(c -> {
                CONFIG.client.extra.pathfinder.pathRenderIntervalTicks = getInteger(c, "ticks");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Render Path Interval", CONFIG.client.extra.pathfinder.pathRenderIntervalTicks)
                    .primaryColor();
            })))
            .then(literal("renderPathDetailed").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.renderPathDetailed = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Render Path Detailed", CONFIG.client.extra.pathfinder.renderPathDetailed)
                    .primaryColor();
            })))
            .then(literal("teleportDelay").then(argument("delay", integer(1)).executes(c -> {
                CONFIG.client.extra.pathfinder.teleportDelayMs = getInteger(c, "delay");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Teleport Delay", CONFIG.client.extra.pathfinder.teleportDelayMs)
                    .primaryColor();
            })))
            .then(literal("getToBlockExploreForBlocks").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.getToBlockExploreForBlocks = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Get To Block Explore For Blocks", CONFIG.client.extra.pathfinder.getToBlockExploreForBlocks)
                    .primaryColor();
            })))
            .then(literal("getToBlockBlacklistClosestOnFailure").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.getToBlockBlacklistClosestOnFailure = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Get To Block Blacklist Closest On Failure", CONFIG.client.extra.pathfinder.getToBlockBlacklistClosestOnFailure)
                    .primaryColor();
            })))
            .then(literal("placeBlockVerifyAbleToPlace").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.placeBlockVerifyAbleToPlace = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Place Block Verify Able To Place", CONFIG.client.extra.pathfinder.placeBlockVerifyAbleToPlace)
                    .primaryColor();
            })))
            .then(literal("placeBlockSneak").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.placeBlockSneak = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Place Block Sneak", CONFIG.client.extra.pathfinder.placeBlockSneak)
                    .primaryColor();
            })))
            .then(literal("interactWithProcessMaxPathTries").then(argument("count", integer(1)).executes(c -> {
                CONFIG.client.extra.pathfinder.interactWithProcessMaxPathTries = getInteger(c, "count");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Interact With Process Max Path Tries", CONFIG.client.extra.pathfinder.interactWithProcessMaxPathTries)
                    .primaryColor();
            })))
            .then(literal("avoidUpdatingFallingBlocks").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.avoidUpdatingFallingBlocks = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Avoid Updating Falling Blocks", CONFIG.client.extra.pathfinder.avoidUpdatingFallingBlocks)
                    .primaryColor();
            })))
            .then(literal("pauseMiningForFallingBlocks").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.pauseMiningForFallingBlocks = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Pause Mining For Falling Blocks", CONFIG.client.extra.pathfinder.pauseMiningForFallingBlocks)
                    .primaryColor();
            })))
            .then(literal("acceptableThrowawayItems")
                .then(literal("list").executes(c -> {
                    CONFIG.client.extra.pathfinder.acceptableThrowawayItems.removeIf(itemName -> ItemRegistry.REGISTRY.get(itemName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.acceptableThrowawayItems))
                        .primaryColor();
                }))
                .then(literal("add").then(argument("item", item()).executes(c -> {
                    var item = getItem(c, "item");
                    CONFIG.client.extra.pathfinder.acceptableThrowawayItems.add(item.name());
                    CONFIG.client.extra.pathfinder.acceptableThrowawayItems.removeIf(itemName -> ItemRegistry.REGISTRY.get(itemName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.acceptableThrowawayItems))
                        .primaryColor();
                })))
                .then(literal("del").then(argument("item", item()).executes(c -> {
                    var item = getItem(c, "item");
                    CONFIG.client.extra.pathfinder.acceptableThrowawayItems.remove(item.name());
                    CONFIG.client.extra.pathfinder.acceptableThrowawayItems.removeIf(itemName -> ItemRegistry.REGISTRY.get(itemName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.acceptableThrowawayItems))
                        .primaryColor();
                })))
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.pathfinder.acceptableThrowawayItems.clear();
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description("Acceptable Throwaway Items Cleared")
                        .primaryColor();
                })))
            .then(literal("allowBreakAnyway")
                .then(literal("list").executes(c -> {
                    CONFIG.client.extra.pathfinder.allowBreakAnyway.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.allowBreakAnyway))
                        .primaryColor();
                }))
                .then(literal("add").then(argument("block", block()).executes(c -> {
                    var block = getBlock(c, "block");
                    CONFIG.client.extra.pathfinder.allowBreakAnyway.add(block.name());
                    CONFIG.client.extra.pathfinder.allowBreakAnyway.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.allowBreakAnyway))
                        .primaryColor();
                })))
                .then(literal("del").then(argument("block", block()).executes(c -> {
                    var block = getBlock(c, "block");
                    CONFIG.client.extra.pathfinder.allowBreakAnyway.remove(block.name());
                    CONFIG.client.extra.pathfinder.allowBreakAnyway.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.allowBreakAnyway))
                        .primaryColor();
                })))
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.pathfinder.allowBreakAnyway.clear();
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.allowBreakAnyway))
                        .primaryColor();
                })))
            .then(literal("blocksToDisallowBreaking")
                .then(literal("list").executes(c -> {
                    CONFIG.client.extra.pathfinder.blocksToDisallowBreaking.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToDisallowBreaking))
                        .primaryColor();
                }))
                .then(literal("add").then(argument("block", block()).executes(c -> {
                    var block = getBlock(c, "block");
                    CONFIG.client.extra.pathfinder.blocksToDisallowBreaking.add(block.name());
                    CONFIG.client.extra.pathfinder.blocksToDisallowBreaking.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToDisallowBreaking))
                        .primaryColor();
                })))
                .then(literal("del").then(argument("block", block()).executes(c -> {
                    var block = getBlock(c, "block");
                    CONFIG.client.extra.pathfinder.blocksToDisallowBreaking.remove(block.name());
                    CONFIG.client.extra.pathfinder.blocksToDisallowBreaking.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToDisallowBreaking))
                        .primaryColor();
                })))
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.pathfinder.blocksToDisallowBreaking.clear();
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToDisallowBreaking))
                        .primaryColor();
                })))
            .then(literal("blocksToAvoid")
                .then(literal("list").executes(c -> {
                    CONFIG.client.extra.pathfinder.blocksToAvoid.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToAvoid))
                        .primaryColor();
                }))
                .then(literal("add").then(argument("block", block()).executes(c -> {
                    var block = getBlock(c, "block");
                    CONFIG.client.extra.pathfinder.blocksToAvoid.add(block.name());
                    CONFIG.client.extra.pathfinder.blocksToAvoid.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToAvoid))
                        .primaryColor();
                })))
                .then(literal("del").then(argument("block", block()).executes(c -> {
                    var block = getBlock(c, "block");
                    CONFIG.client.extra.pathfinder.blocksToAvoid.remove(block.name());
                    CONFIG.client.extra.pathfinder.blocksToAvoid.removeIf(blockName -> BlockRegistry.REGISTRY.get(blockName) == null);
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToAvoid))
                        .primaryColor();
                })))
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.pathfinder.blocksToAvoid.clear();
                    c.getSource().getEmbed()
                        .title("Pathfinder")
                        .description(String.join("\n", CONFIG.client.extra.pathfinder.blocksToAvoid))
                        .primaryColor();
                })))
            .then(literal("autoTool").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.autoTool = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Auto Tool", CONFIG.client.extra.pathfinder.autoTool)
                    .primaryColor();
            })))
            .then(literal("assumeExternalAutoTool").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.assumeExternalAutoTool = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Assume External Auto Tool", CONFIG.client.extra.pathfinder.assumeExternalAutoTool)
                    .primaryColor();
            })))
            .then(literal("itemSaver").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.itemSaver = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Item Saver", CONFIG.client.extra.pathfinder.itemSaver)
                    .primaryColor();
            })))
            .then(literal("itemSaverThreshold").then(argument("threshold", integer()).executes(c -> {
                CONFIG.client.extra.pathfinder.itemSaverThreshold = getInteger(c, "threshold");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Item Saver Threshold", CONFIG.client.extra.pathfinder.itemSaverThreshold)
                    .primaryColor();
            })))
            .then(literal("preferSilkTouch").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.preferSilkTouch = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Prefer Silk Touch", CONFIG.client.extra.pathfinder.preferSilkTouch)
                    .primaryColor();
            })))
            .then(literal("lavaWalkCost").then(argument("cost", doubleArg()).executes(c -> {
                CONFIG.client.extra.pathfinder.lavaWalkCost = getDouble(c, "cost");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Lava Walk Cost", CONFIG.client.extra.pathfinder.lavaWalkCost)
                    .primaryColor();
            })))
            .then(literal("mineProcessExitLavaGoal").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.mineProcessExitLavaGoal = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Mine Process Exit Lava Goal", toggleStr(CONFIG.client.extra.pathfinder.mineProcessExitLavaGoal))
                    .primaryColor();
            })))
            .then(literal("mineProcessLimitY").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.pathfinder.mineProcessLimitY = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Mine Process Limit Y", toggleStr(CONFIG.client.extra.pathfinder.mineProcessLimitY))
                    .primaryColor();
            })))
            .then(literal("mineProcessMaxY").then(argument("y", integer()).executes(c -> {
                CONFIG.client.extra.pathfinder.mineProcessMaxY = getInteger(c, "y");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Mine Process Max Y", CONFIG.client.extra.pathfinder.mineProcessMaxY)
                    .primaryColor();
            })))
            .then(literal("mineProcessMinY").then(argument("y", integer()).executes(c -> {
                CONFIG.client.extra.pathfinder.mineProcessMinY = getInteger(c, "y");
                c.getSource().getEmbed()
                    .title("Pathfinder")
                    .addField("Mine Process Min Y", CONFIG.client.extra.pathfinder.mineProcessMinY)
                    .primaryColor();
            })))
            .then(literal("mineProcessAvoidBiomes")
                .executes(c -> {
                    showAvoidBiomes(c);
                })
                .then(literal("list").executes(c -> {
                    showAvoidBiomes(c);
                }))
                .then(literal("add").then(argument("biome", biome()).executes(c -> {
                    CONFIG.client.extra.pathfinder.mineProcessAvoidBiomes.add(getBiome(c, "biome").name());
                    showAvoidBiomes(c);
                })))
                .then(literal("del").then(argument("biome", biome()).executes(c -> {
                    CONFIG.client.extra.pathfinder.mineProcessAvoidBiomes.remove(getBiome(c, "biome").name());
                    showAvoidBiomes(c);
                })))
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.pathfinder.mineProcessAvoidBiomes.clear();
                    showAvoidBiomes(c);
                })));
    }

    private void showAvoidBiomes(final com.mojang.brigadier.context.CommandContext<CommandContext> c) {
        final var avoided = CONFIG.client.extra.pathfinder.mineProcessAvoidBiomes;
        c.getSource().getEmbed()
            .title("Pathfinder")
            .addField("Avoided Biomes", avoided.isEmpty()
                ? "none"
                : avoided.stream().sorted().map(b -> "`" + b + "`").collect(Collectors.joining("\n")))
            .primaryColor();
    }

    private Map<String, String> getSettingsMap() {
        LinkedHashMap<String, String> settingsMap = new LinkedHashMap<>();
        settingsMap.put("allowBreak", toggleStr(CONFIG.client.extra.pathfinder.allowBreak));
        settingsMap.put("blockBreakAdditionalCost", String.valueOf(CONFIG.client.extra.pathfinder.blockBreakAdditionalCost));
        settingsMap.put("blockPlacementPenalty", String.valueOf(CONFIG.client.extra.pathfinder.blockPlacementPenalty));
        settingsMap.put("jumpPenalty", String.valueOf(CONFIG.client.extra.pathfinder.jumpPenalty));
        settingsMap.put("lavaWalkCost", String.valueOf(CONFIG.client.extra.pathfinder.lavaWalkCost));
        settingsMap.put("allowSprint", toggleStr(CONFIG.client.extra.pathfinder.allowSprint));
        settingsMap.put("allowPlace", toggleStr(CONFIG.client.extra.pathfinder.allowPlace));
        settingsMap.put("allowInventory", toggleStr(CONFIG.client.extra.pathfinder.allowInventory));
        settingsMap.put("allowDownward", toggleStr(CONFIG.client.extra.pathfinder.allowDownward));
        settingsMap.put("allowParkour", toggleStr(CONFIG.client.extra.pathfinder.allowParkour));
        settingsMap.put("allowParkourPlace", toggleStr(CONFIG.client.extra.pathfinder.allowParkourPlace));
        settingsMap.put("allowParkourAscend", toggleStr(CONFIG.client.extra.pathfinder.allowParkourAscend));
        settingsMap.put("allowDiagonalDescend", toggleStr(CONFIG.client.extra.pathfinder.allowDiagonalDescend));
        settingsMap.put("allowDiagonalAscend", toggleStr(CONFIG.client.extra.pathfinder.allowDiagonalAscend));
        settingsMap.put("maxFallHeightNoWater", String.valueOf(CONFIG.client.extra.pathfinder.maxFallHeightNoWater));
        settingsMap.put("allowSwim", toggleStr(CONFIG.client.extra.pathfinder.allowSwim));
        settingsMap.put("maxDamage", String.valueOf(CONFIG.client.extra.pathfinder.maxDamage));
        settingsMap.put("minHealth", String.valueOf(CONFIG.client.extra.pathfinder.minHealth));
        settingsMap.put("allowLongFall", toggleStr(CONFIG.client.extra.pathfinder.allowLongFall));
        settingsMap.put("longFallCostMultiplier", String.valueOf(CONFIG.client.extra.pathfinder.longFallCostLogMultiplier));
        settingsMap.put("longFallCostAddCost", String.valueOf(CONFIG.client.extra.pathfinder.longFallCostAddCost));
        settingsMap.put("primaryTimeoutMs", String.valueOf(CONFIG.client.extra.pathfinder.primaryTimeoutMs));
        settingsMap.put("failureTimeoutMs", String.valueOf(CONFIG.client.extra.pathfinder.failureTimeoutMs));
        settingsMap.put("planAheadPrimaryTimeoutMs", String.valueOf(CONFIG.client.extra.pathfinder.planAheadPrimaryTimeoutMs));
        settingsMap.put("planAheadFailureTimeoutMs", String.valueOf(CONFIG.client.extra.pathfinder.planAheadFailureTimeoutMs));
        settingsMap.put("failedPathSearchCooldownMs", String.valueOf(CONFIG.client.extra.pathfinder.failedPathSearchCooldownMs));
        settingsMap.put("renderPath", toggleStr(CONFIG.client.extra.pathfinder.renderPath));
        settingsMap.put("renderPathIntervalTicks", String.valueOf(CONFIG.client.extra.pathfinder.pathRenderIntervalTicks));
        settingsMap.put("renderPathDetailed", toggleStr(CONFIG.client.extra.pathfinder.renderPathDetailed));
        settingsMap.put("interactWithProcessMaxPathTries", String.valueOf(CONFIG.client.extra.pathfinder.interactWithProcessMaxPathTries));
        settingsMap.put("avoidUpdatingFallingBlocks", String.valueOf(CONFIG.client.extra.pathfinder.avoidUpdatingFallingBlocks));
        settingsMap.put("pauseMiningForFallingBlocks", String.valueOf(CONFIG.client.extra.pathfinder.pauseMiningForFallingBlocks));
        settingsMap.put("autoTool", toggleStr(CONFIG.client.extra.pathfinder.autoTool));
        settingsMap.put("assumeExternalAutoTool", toggleStr(CONFIG.client.extra.pathfinder.assumeExternalAutoTool));
        settingsMap.put("itemSaver", toggleStr(CONFIG.client.extra.pathfinder.itemSaver));
        settingsMap.put("itemSaverThreshold", String.valueOf(CONFIG.client.extra.pathfinder.itemSaverThreshold));
        settingsMap.put("placeBlockVerifyAbleToPlace", toggleStr(CONFIG.client.extra.pathfinder.placeBlockVerifyAbleToPlace));
        settingsMap.put("placeBlockSneak", toggleStr(CONFIG.client.extra.pathfinder.placeBlockSneak));
        settingsMap.put("mineProcessExitLavaGoal", toggleStr(CONFIG.client.extra.pathfinder.mineProcessExitLavaGoal));
        settingsMap.put("mineProcessLimitY", toggleStr(CONFIG.client.extra.pathfinder.mineProcessLimitY));
        settingsMap.put("mineProcessMaxY", String.valueOf(CONFIG.client.extra.pathfinder.mineProcessMaxY));
        settingsMap.put("mineProcessMinY", String.valueOf(CONFIG.client.extra.pathfinder.mineProcessMinY));
        settingsMap.put("mineProcessAvoidBiomes", String.join(",", CONFIG.client.extra.pathfinder.mineProcessAvoidBiomes));
        return settingsMap;
    }

    private static void walkEmbed(Embed embed, String goal) {
        embed
            .title("Walking")
            .description("Without breaking or placing blocks")
            .addField("Goal", CONFIG.discord.reportCoords ? "||[" + goal + "]||" : "Coords disabled")
            .primaryColor();
    }

    private static void logWalkEnd(CommandContext ctx, GoalSafeWalk goal, boolean arrived) {
        var embed = Embed.builder();
        if (arrived) {
            embed.title("Walk Completed!").primaryColor();
        } else if (!goal.isNoWay()) {
            embed.title("Walk Failed")
                .description("The bot got stuck or lost the way, so it stopped walking")
                .errorColor();
        } else {
            embed.title("No Way There")
                .description("Can't get there without breaking blocks, so the bot stayed where it was")
                .errorColor();
            var closest = goal.closest();
            if (closest != null && CONFIG.discord.reportCoords) {
                embed.addField("Closest reachable", "||[" + closest.x() + ", " + closest.y() + ", " + closest.z() + "]||");
            }
        }
        ctx.getSource().logEmbed(ctx, embed);
    }

    private boolean verifyAbleToPathfind(final Embed embed) {
        if (Proxy.getInstance().isConnected() && !Proxy.getInstance().hasActivePlayer()) return true;
        embed
            .title("Error")
            .description("Unable to pathfind while not logged in or while a player is controlling");
        return false;
    }

    private static String bubbleDesc(int x, int y, int z) {
        int id = World.getBlockStateId(x, y, z);
        String name = World.getBlock(x, y, z).name();
        return name
            + "[wT=" + (MovementHelper.canWalkThrough(x, y, z) ? 1 : 0)
            + " path=" + (BlockStateInterface.isPathfindable(id) ? 1 : 0)
            + " bUp=" + (MovementHelper.isBubbleColumnUp(id) ? 1 : 0)
            + " wOn=" + (MovementHelper.canWalkOn(x, y, z) ? 1 : 0) + "]";
    }
}
