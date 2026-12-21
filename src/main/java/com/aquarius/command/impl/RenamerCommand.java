package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.impl.Renamer;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.Locale;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;

public class RenamerCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("rename")
            .category(CommandCategory.MODULE)
            .aliases("renamer", "namer")
            .description("""
                Names items at an anvil. Takes matching items from nearby chests (or one input chest), renames each
                stack in the anvil, pays the levels itself from a chest of XP bottles, and puts the named items in the
                output chest. A whole stack is renamed for one level.
                """)
            .usageLines(
                "on/off",
                "add <item|shulkers|all> <name>  (shulkers = any colour; all = every item in the input chest)",
                "del <item|all>",
                "list",
                "clear",
                "input here  /  input <x> <y> <z>  /  input clear  (only take from this chest)",
                "output here  /  output <x> <y> <z>  /  output clear  (default: the first empty chest found)",
                "max <items>  (stop after this many, 0 = everything; stacks are never split)",
                "radius <n>",
                "xp on/off  (throw XP bottles from a nearby chest for the levels)",
                "xpreserve <bottles>",
                "reserve <slots>  (inventory slots kept free)",
                "pace <action> <settle> <fill>",
                "status"
            )
            .build();
    }

    private static com.aquarius.util.config.Config.Client.Extra.Renamer cfg() { return CONFIG.client.extra.renamer; }

    private static String key(String item) {
        String k = item.toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (k.equals("shulker") || k.equals("shulkers") || k.equals("shulker_boxes")) return Renamer.SHULKERS;
        return k.equals("all") || k.equals("*") || k.equals("any") ? Renamer.ANY : k;
    }

    private static int[] nearestChest() {
        int x = (int) Math.floor(CACHE.getPlayerCache().getX()), y = (int) Math.floor(CACHE.getPlayerCache().getY()), z = (int) Math.floor(CACHE.getPlayerCache().getZ());
        int[] best = null;
        double bd = 1e9;
        for (int dx = -5; dx <= 5; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -5; dz <= 5; dz++) {
            String n = com.aquarius.feature.player.World.getBlock(x + dx, y + dy, z + dz).name();
            if (!n.equals("chest") && !n.equals("trapped_chest") && !n.equals("barrel")) continue;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bd) { bd = d; best = new int[]{x + dx, y + dy, z + dz}; }
        }
        return best;
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("rename")
            .then(argument("toggle", toggle()).executes(c -> {
                cfg().enabled = getToggle(c, "toggle");
                MODULE.get(Renamer.class).syncEnabledFromConfig();
                c.getSource().getEmbed().title("Renamer " + toggleStrCaps(cfg().enabled));
            }))
            .then(literal("add").then(argument("item", word()).then(argument("name", greedyString()).executes(c -> {
                String k = key(getString(c, "item"));
                String name = getString(c, "name").trim();
                if (!k.equals(Renamer.ANY) && !k.equals(Renamer.SHULKERS) && ItemRegistry.REGISTRY.get(k) == null) {
                    c.getSource().getEmbed().title("Unknown item: " + k).errorColor();
                    return;
                }
                if (name.isEmpty() || name.length() > Renamer.MAX_NAME) {
                    c.getSource().getEmbed().title("Names must be 1-" + Renamer.MAX_NAME + " characters").errorColor();
                    return;
                }
                cfg().rules.put(k, name);
                c.getSource().getEmbed().title("Rename " + label(k) + " to \"" + name + "\"");
            }))))
            .then(literal("del").then(argument("item", word()).executes(c -> {
                String k = key(getString(c, "item"));
                boolean had = cfg().rules.remove(k) != null;
                c.getSource().getEmbed().title(had ? "Removed the rule for " + (k.equals(Renamer.ANY) ? "all items" : k) : "No rule for " + k);
            })))
            .then(literal("list").executes(c -> {
                c.getSource().getEmbed().title("Rename rules").description(rulesText());
            }))
            .then(literal("clear").executes(c -> {
                cfg().rules.clear();
                c.getSource().getEmbed().title("Rename rules cleared");
            }))
            .then(literal("input")
                .then(literal("here").executes(c -> {
                    int[] p = nearestChest();
                    if (p == null) { c.getSource().getEmbed().title("No chest within 5 blocks").errorColor(); return; }
                    cfg().inputX = p[0]; cfg().inputY = p[1]; cfg().inputZ = p[2]; cfg().inputSet = true;
                    c.getSource().getEmbed().title("Input chest: " + p[0] + " " + p[1] + " " + p[2]);
                }))
                .then(literal("clear").executes(c -> {
                    cfg().inputSet = false;
                    c.getSource().getEmbed().title("Input cleared").description("Takes from every chest in range.");
                }))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                    cfg().inputX = getInteger(c, "x"); cfg().inputY = getInteger(c, "y"); cfg().inputZ = getInteger(c, "z"); cfg().inputSet = true;
                    c.getSource().getEmbed().title("Input chest: " + cfg().inputX + " " + cfg().inputY + " " + cfg().inputZ);
                })))))
            .then(literal("output")
                .then(literal("here").executes(c -> {
                    int[] p = nearestChest();
                    if (p == null) { c.getSource().getEmbed().title("No chest within 5 blocks").errorColor(); return; }
                    cfg().outputX = p[0]; cfg().outputY = p[1]; cfg().outputZ = p[2]; cfg().outputSet = true;
                    c.getSource().getEmbed().title("Output chest: " + p[0] + " " + p[1] + " " + p[2]);
                }))
                .then(literal("clear").executes(c -> {
                    cfg().outputSet = false;
                    c.getSource().getEmbed().title("Output cleared").description("Uses the first empty chest it finds.");
                }))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                    cfg().outputX = getInteger(c, "x"); cfg().outputY = getInteger(c, "y"); cfg().outputZ = getInteger(c, "z"); cfg().outputSet = true;
                    c.getSource().getEmbed().title("Output chest: " + cfg().outputX + " " + cfg().outputY + " " + cfg().outputZ);
                })))))
            .then(literal("max").then(argument("n", integer(0)).executes(c -> {
                cfg().maxItems = getInteger(c, "n");
                c.getSource().getEmbed().title(cfg().maxItems == 0 ? "Rename everything" : "Stop after " + cfg().maxItems + " items");
            })))
            .then(literal("radius").then(argument("n", integer(1, 32)).executes(c -> {
                cfg().scanRadius = getInteger(c, "n");
                c.getSource().getEmbed().title("Scan radius " + cfg().scanRadius);
            })))
            .then(literal("xp").then(argument("toggle", toggle()).executes(c -> {
                cfg().throwXp = getToggle(c, "toggle");
                c.getSource().getEmbed().title("XP bottles " + toggleStrCaps(cfg().throwXp));
            })))
            .then(literal("xpreserve").then(argument("n", integer(1, 2304)).executes(c -> {
                cfg().xpBottleReserve = getInteger(c, "n");
                c.getSource().getEmbed().title("Carry up to " + cfg().xpBottleReserve + " XP bottles");
            })))
            .then(literal("reserve").then(argument("n", integer(0, 30)).executes(c -> {
                cfg().reserveSlots = getInteger(c, "n");
                c.getSource().getEmbed().title("Keep " + cfg().reserveSlots + " inventory slots free");
            })))
            .then(literal("pace").then(argument("action", integer(1)).then(argument("settle", integer(1)).then(argument("fill", integer(1)).executes(c -> {
                cfg().actionDelayTicks = getInteger(c, "action");
                cfg().settleTicks = getInteger(c, "settle");
                cfg().fillDelayTicks = getInteger(c, "fill");
                c.getSource().getEmbed().title("Pace: action " + cfg().actionDelayTicks + ", settle " + cfg().settleTicks + ", fill " + cfg().fillDelayTicks);
            })))))
            .then(literal("status").executes(c -> {
                c.getSource().getEmbed().title("Renamer");
            }));
    }

    private static String label(String k) {
        return k.equals(Renamer.ANY) ? "every item" : k.equals(Renamer.SHULKERS) ? "shulker boxes (any colour)" : k;
    }

    private static String rulesText() {
        if (cfg().rules.isEmpty()) return "(none)";
        StringBuilder sb = new StringBuilder();
        cfg().rules.forEach((k, v) -> sb.append(label(k)).append(" -> \"").append(v).append("\"\n"));
        return sb.toString();
    }

    @Override
    public void defaultEmbed(Embed embed) {
        var m = MODULE.get(Renamer.class);
        embed.primaryColor()
            .addField("Enabled", toggleStr(cfg().enabled))
            .addField("State", m.statusLine())
            .addField("Rules", rulesText())
            .addField("Station", m.layoutLine())
            .addField("Input", cfg().inputSet ? cfg().inputX + " " + cfg().inputY + " " + cfg().inputZ : "every chest in range")
            .addField("Output", cfg().outputSet ? cfg().outputX + " " + cfg().outputY + " " + cfg().outputZ : "first empty chest")
            .addField("Max", cfg().maxItems == 0 ? "everything" : String.valueOf(cfg().maxItems))
            .addField("XP", (cfg().throwXp ? "bottles on" : "bottles off") + ", level " + m.levels());
    }
}
