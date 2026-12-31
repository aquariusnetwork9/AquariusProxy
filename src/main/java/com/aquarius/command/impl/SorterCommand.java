package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.player.World;
import com.aquarius.feature.sorter.ItemGroups;
import com.aquarius.feature.sorter.SortLabel;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.impl.Sorter;
import com.aquarius.util.config.Config;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.TreeMap;

import static com.aquarius.Globals.*;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.*;

public class SorterCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("sorter")
            .category(CommandCategory.MODULE)
            .description("""
                Puts what the bot carries into the chests around it, each thing where it belongs.

                What a chest is for comes from a sign on it, an item frame on it, or `chest`:
                - items: `oak logs`, `diamonds, emeralds`, or part of a name such as `spruce`
                - groups: `ores`, `wood`, `food`, `mob drops` and more, see `groups`
                - `everything else`: takes what has no other place
                - `unsorted`: the bot takes these things out and puts them away
                - `private`: the bot stays out of it

                A chest without a sign gets what is already in it. If nothing fits, the bot starts an empty one.
                It keeps its tools, weapons, armor, totems, rockets, ender chests and one stack of food.

                `pack` does the same and also packs loose items into shulkers, one kind to a shulker. It takes them out of \
                the chests, needs empty shulkers in a chest or in its inventory, and puts the full ones away.
                """)
            .usageLines(
                "on/off",
                "pack  (put things away, then pack what is loose into shulkers)",
                "pack always on/off  (pack every time)",
                "pack only <items or groups>  /  pack all  (all = everything that stacks)",
                "pack min <stacks>  (27 = only full shulkers)",
                "pack leave <stacks>  (leave so many of each item loose)",
                "room  (what every chest around the bot is for)",
                "groups",
                "chest here <what>  /  chest <x> <y> <z> <what>  (like a sign)",
                "chest here clear  /  chest <x> <y> <z> clear",
                "keep <item> <count>  (whole stacks. 0 = put it away even if it is gear)",
                "keep <item> clear",
                "gear on/off  (keep tools, armor, food and so on)",
                "contents on/off  (chests without a sign get what is already in them)",
                "empty on/off  (start empty chests for things without a place)",
                "collect <radius>  /  collect off  (also pick up what lies on the floor)",
                "radius <blocks>",
                "band <down> <up>  (how far below and above the bot)"
            )
            .aliases("sort")
            .build();
    }

    private static Config.Client.Extra.Sorter cfg() { return CONFIG.client.extra.sorter; }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("sorter")
            .then(argument("toggle", toggle()).executes(c -> {
                cfg().enabled = getToggle(c, "toggle");
                cfg().packRun = false;
                MODULE.get(Sorter.class).syncEnabledFromConfig();
                c.getSource().getEmbed().title("Sorter " + toggleStrCaps(cfg().enabled));
            }))
            .then(literal("pack")
                .executes(c -> {
                    cfg().packRun = true;
                    cfg().enabled = true;
                    MODULE.get(Sorter.class).syncEnabledFromConfig();
                    c.getSource().getEmbed().title("Packing");
                })
                .then(literal("always").then(argument("toggle", toggle()).executes(c -> {
                    cfg().packAlways = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Pack Every Time " + toggleStrCaps(cfg().packAlways));
                })))
                .then(literal("all").executes(c -> {
                    cfg().packItems.clear();
                    c.getSource().getEmbed().title("Packs Everything That Stacks");
                }))
                .then(literal("only").then(argument("what", greedyString()).executes(c -> {
                    var items = java.util.Arrays.stream(getString(c, "what").split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
                    for (var i : items) {
                        var label = SortLabel.parse(i);
                        if (label != null && label.kind() == SortLabel.Kind.ITEMS) continue;
                        c.getSource().getEmbed().title("Not Done").description("No item or group like `" + i + "`. See `sorter groups`").errorColor();
                        return;
                    }
                    cfg().packItems.clear();
                    cfg().packItems.addAll(items);
                    c.getSource().getEmbed().title("Pack List Set");
                })))
                .then(literal("min").then(argument("stacks", integer(1, 27)).executes(c -> {
                    cfg().packMin = getInteger(c, "stacks");
                    c.getSource().getEmbed().title("Smallest Shulker Set");
                })))
                .then(literal("leave").then(argument("stacks", integer(0, 1000)).executes(c -> {
                    cfg().packLeave = getInteger(c, "stacks");
                    c.getSource().getEmbed().title("Loose Stacks Set");
                }))))
            .then(literal("room").executes(c -> {
                room(c.getSource().getEmbed());
            }))
            .then(literal("groups").executes(c -> {
                c.getSource().getEmbed().title("Groups").description(String.join(", ", ItemGroups.names()));
            }))
            .then(literal("chest")
                .then(literal("here").then(argument("what", greedyString()).executes(c -> {
                    var p = nearestChest();
                    if (p == null) { c.getSource().getEmbed().title("No chest within 5 blocks").errorColor(); return; }
                    chest(c.getSource().getEmbed(), p, getString(c, "what"));
                })))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).then(argument("what", greedyString()).executes(c -> {
                    chest(c.getSource().getEmbed(), new BlockPos(getInteger(c, "x"), getInteger(c, "y"), getInteger(c, "z")), getString(c, "what"));
                }))))))
            .then(literal("keep").then(argument("item", word())
                .then(literal("clear").executes(c -> {
                    boolean had = cfg().keep.remove(item(getString(c, "item"))) != null;
                    c.getSource().getEmbed().title(had ? "No Longer Kept" : "It Wasn't on the List");
                }))
                .then(argument("count", integer(0, 2304)).executes(c -> {
                    var item = item(getString(c, "item"));
                    if (ItemRegistry.REGISTRY.get(item) == null) { c.getSource().getEmbed().title("Unknown Item: " + item).errorColor(); return; }
                    cfg().keep.put(item, getInteger(c, "count"));
                    c.getSource().getEmbed().title("Keep Set");
                }))))
            .then(literal("gear").then(argument("toggle", toggle()).executes(c -> {
                cfg().keepGear = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Keep Gear " + toggleStrCaps(cfg().keepGear));
            })))
            .then(literal("contents").then(argument("toggle", toggle()).executes(c -> {
                cfg().byContents = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Sort by Contents " + toggleStrCaps(cfg().byContents));
            })))
            .then(literal("empty").then(argument("toggle", toggle()).executes(c -> {
                cfg().fillEmpty = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Use Empty Chests " + toggleStrCaps(cfg().fillEmpty));
            })))
            .then(literal("collect")
                .then(literal("off").executes(c -> {
                    cfg().collectRadius = 0;
                    c.getSource().getEmbed().title("Collecting Off");
                }))
                .then(argument("radius", integer(1, 48)).executes(c -> {
                    cfg().collectRadius = getInteger(c, "radius");
                    c.getSource().getEmbed().title("Collecting On");
                })))
            .then(literal("radius").then(argument("blocks", integer(1, 48)).executes(c -> {
                cfg().radius = getInteger(c, "blocks");
                c.getSource().getEmbed().title("Radius Set");
            })))
            .then(literal("band").then(argument("down", integer(0, 32)).then(argument("up", integer(0, 32)).executes(c -> {
                cfg().bandDown = getInteger(c, "down");
                cfg().bandUp = getInteger(c, "up");
                c.getSource().getEmbed().title("Height Set");
            }))));
    }

    private static String item(String s) { return s.toLowerCase(Locale.ROOT).replace("minecraft:", ""); }

    private static void chest(Embed embed, BlockPos at, String what) {
        var p = Sorter.chestAt(at);
        var where = p.x() + " " + p.y() + " " + p.z();
        if (what.equalsIgnoreCase("clear")) {
            embed.title(cfg().chests.remove(where) != null ? "Chest Cleared" : "That Chest Had No Rule");
            return;
        }
        var label = SortLabel.parse(what);
        if (label == null || label.kind() == SortLabel.Kind.UNKNOWN) {
            embed.title("Not Done").description("No item or group like `" + what + "`. See `sorter groups`").errorColor();
            return;
        }
        cfg().chests.put(where, what);
        embed.title("Chest Set").description(where + ": " + label.text());
    }

    private static @Nullable BlockPos nearestChest() {
        int x = (int) Math.floor(CACHE.getPlayerCache().getX()), y = (int) Math.floor(CACHE.getPlayerCache().getY()), z = (int) Math.floor(CACHE.getPlayerCache().getZ());
        BlockPos best = null;
        int bd = Integer.MAX_VALUE;
        for (int dx = -5; dx <= 5; dx++) for (int dy = -2; dy <= 3; dy++) for (int dz = -5; dz <= 5; dz++) {
            var n = World.getBlock(x + dx, y + dy, z + dz).name();
            if (!n.equals("chest") && !n.equals("trapped_chest") && !n.equals("barrel")) continue;
            int d = dx * dx + dy * dy + dz * dz;
            if (d < bd) { bd = d; best = new BlockPos(x + dx, y + dy, z + dz); }
        }
        return best;
    }

    private static void room(Embed embed) {
        var by = new TreeMap<String, Integer>();
        int none = 0, unclear = 0;
        for (var c : MODULE.get(Sorter.class).room()) {
            if (c.label == null) none++;
            else if (c.label.kind() == SortLabel.Kind.UNKNOWN) unclear++;
            else by.merge(c.label.text(), 1, Integer::sum);
        }
        var sb = new StringBuilder();
        by.forEach((k, n) -> sb.append(k).append(n > 1 ? " (" + n + " chests)" : "").append('\n'));
        if (none > 0) sb.append(none).append(none == 1 ? " chest" : " chests").append(" without a sign\n");
        if (unclear > 0) sb.append(unclear).append(unclear == 1 ? " chest" : " chests").append(" with a sign the bot can't read as an item\n");
        embed.title("Chests Around the Bot").description(sb.isEmpty() ? "None within " + cfg().radius + " blocks" : sb.length() > 3900 ? sb.substring(0, 3900) + "…" : sb.toString());
    }

    @Override
    public void defaultEmbed(Embed embed) {
        var keep = new StringBuilder();
        cfg().keep.forEach((k, n) -> keep.append(keep.isEmpty() ? "" : ", ").append(n).append(' ').append(k));
        embed.primaryColor()
            .addField("Sorter", toggleStr(cfg().enabled))
            .addField("State", MODULE.get(Sorter.class).statusLine())
            .addField("Keep Gear", toggleStr(cfg().keepGear))
            .addField("Keeps", keep.isEmpty() ? "nothing else" : keep.toString())
            .addField("By Contents", toggleStr(cfg().byContents))
            .addField("Empty Chests", toggleStr(cfg().fillEmpty))
            .addField("Collect", cfg().collectRadius > 0 ? cfg().collectRadius + " blocks" : "off")
            .addField("Pack", (cfg().packAlways ? "every time, " : "with `sorter pack`, ") + (cfg().packItems.isEmpty() ? "everything" : String.join(", ", cfg().packItems))
                + " from " + cfg().packMin + " stacks" + (cfg().packLeave > 0 ? ", leaves " + cfg().packLeave : ""))
            .addField("Radius", cfg().radius + " blocks, " + cfg().bandDown + " down, " + cfg().bandUp + " up")
            .addField("Chest Rules", String.valueOf(cfg().chests.size()));
    }
}
