package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.autocraft.BannerDesign;
import com.aquarius.module.impl.BundleMaker;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.Locale;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;

public class BundleMakerCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("bundlemaker")
            .category(CommandCategory.MODULE)
            .aliases("bundles")
            .description("""
                Crafts bundles from string and leather in the inventory grid and packs empty bundles into holder bundles
                (16 to a holder by default). With automate on, it takes string and leather from supply chests and puts
                full holders in the output chest, round after round, until the supplies run out.
                """)
            .usageLines(
                "on/off",
                "craft on/off  (craft bundles from string + leather)",
                "pack on/off  (pack empty bundles into holders)",
                "perholder <1-16>",
                "dye <color|off>  (dye every crafted bundle before packing, 1 dye each)",
                "dyed on/off  (also pack bundles of any colour)",
                "automate on/off  (supply chests -> craft + pack -> output chest)",
                "leather here | <x> <y> <z>",
                "string here | <x> <y> <z>",
                "dyechest here | <x> <y> <z>",
                "output here | <x> <y> <z>",
                "trip <stacks>  (stacks of string and of leather taken per round)",
                "pace <click> <settle>",
                "status"
            )
            .build();
    }

    private static com.aquarius.util.config.Config.Client.Extra.BundleMaker cfg() { return CONFIG.client.extra.bundleMaker; }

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

    private interface PosSetter { void set(int x, int y, int z); }

    private LiteralArgumentBuilder<CommandContext> chestArg(String lit, String label, PosSetter setter) {
        return literal(lit)
            .then(literal("here").executes(c -> {
                int[] p = nearestChest();
                if (p == null) { c.getSource().getEmbed().title("No chest within 5 blocks").errorColor(); return; }
                setter.set(p[0], p[1], p[2]);
                c.getSource().getEmbed().title(label + " chest: " + p[0] + " " + p[1] + " " + p[2]);
            }))
            .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                setter.set(getInteger(c, "x"), getInteger(c, "y"), getInteger(c, "z"));
                c.getSource().getEmbed().title(label + " chest: " + getInteger(c, "x") + " " + getInteger(c, "y") + " " + getInteger(c, "z"));
            }))));
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("bundlemaker")
            .then(argument("toggle", toggle()).executes(c -> {
                cfg().enabled = getToggle(c, "toggle");
                MODULE.get(BundleMaker.class).syncEnabledFromConfig();
                c.getSource().getEmbed().title("BundleMaker " + toggleStrCaps(cfg().enabled));
            }))
            .then(literal("craft").then(argument("toggle", toggle()).executes(c -> {
                cfg().craft = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Craft bundles " + toggleStrCaps(cfg().craft));
            })))
            .then(literal("pack").then(argument("toggle", toggle()).executes(c -> {
                cfg().pack = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Pack into holders " + toggleStrCaps(cfg().pack));
            })))
            .then(literal("perholder").then(argument("n", integer(1, 16)).executes(c -> {
                cfg().perHolder = getInteger(c, "n");
                c.getSource().getEmbed().title(cfg().perHolder + " empty bundles per holder");
            })))
            .then(literal("dye").then(argument("color", word()).executes(c -> {
                String col = getString(c, "color").toLowerCase(Locale.ROOT);
                if (col.equals("off") || col.equals("none")) { cfg().dyeColor = ""; c.getSource().getEmbed().title("Dyeing off"); return; }
                if (!BannerDesign.COLORS.contains(col)) { c.getSource().getEmbed().title("Unknown colour: " + col).description(String.join(", ", BannerDesign.COLORS)).errorColor(); return; }
                cfg().dyeColor = col;
                c.getSource().getEmbed().title("Dye every bundle " + col);
            })))
            .then(literal("dyed").then(argument("toggle", toggle()).executes(c -> {
                cfg().allowDyed = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Pack bundles of any colour " + toggleStrCaps(cfg().allowDyed));
            })))
            .then(literal("automate").then(argument("toggle", toggle()).executes(c -> {
                cfg().automate = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Automate with chests " + toggleStrCaps(cfg().automate));
            })))
            .then(chestArg("leather", "Leather", (x, y, z) -> { cfg().leatherX = x; cfg().leatherY = y; cfg().leatherZ = z; cfg().leatherSet = true; }))
            .then(chestArg("string", "String", (x, y, z) -> { cfg().stringX = x; cfg().stringY = y; cfg().stringZ = z; cfg().stringSet = true; }))
            .then(chestArg("dyechest", "Dye", (x, y, z) -> { cfg().dyeX = x; cfg().dyeY = y; cfg().dyeZ = z; cfg().dyeSet = true; }))
            .then(chestArg("output", "Output", (x, y, z) -> { cfg().outputX = x; cfg().outputY = y; cfg().outputZ = z; cfg().outputSet = true; }))
            .then(literal("trip").then(argument("n", integer(1, 16)).executes(c -> {
                cfg().stacksPerTrip = getInteger(c, "n");
                c.getSource().getEmbed().title(cfg().stacksPerTrip + " stacks of string and leather per round");
            })))
            .then(literal("pace").then(argument("click", integer(0)).then(argument("settle", integer(1)).executes(c -> {
                cfg().clickDelayTicks = getInteger(c, "click");
                cfg().settleTicks = getInteger(c, "settle");
                c.getSource().getEmbed().title("Pace: click " + cfg().clickDelayTicks + ", settle " + cfg().settleTicks);
            }))))
            .then(literal("debug").then(argument("toggle", toggle()).executes(c -> {
                cfg().debug = getToggle(c, "toggle");
                c.getSource().getEmbed().title("BundleMaker debug " + toggleStrCaps(cfg().debug));
            })))
            .then(literal("status").executes(c -> {
                c.getSource().getEmbed().title("BundleMaker");
            }));
    }

    private static String pos(boolean set, int x, int y, int z) { return set ? x + " " + y + " " + z : "-"; }

    @Override
    public void defaultEmbed(Embed embed) {
        var cfg = cfg();
        embed.primaryColor()
            .addField("Enabled", toggleStr(cfg.enabled))
            .addField("State", MODULE.get(BundleMaker.class).statusLine())
            .addField("Craft / pack", toggleStr(cfg.craft) + " / " + toggleStr(cfg.pack) + ", " + cfg.perHolder + " per holder")
            .addField("Dye", cfg.dyeColor.isEmpty() ? "off" : cfg.dyeColor)
            .addField("Automate", toggleStr(cfg.automate) + ", " + cfg.stacksPerTrip + " stacks per round")
            .addField("Chests", "leather " + pos(cfg.leatherSet, cfg.leatherX, cfg.leatherY, cfg.leatherZ)
                + ", string " + pos(cfg.stringSet, cfg.stringX, cfg.stringY, cfg.stringZ)
                + ", dye " + pos(cfg.dyeSet, cfg.dyeX, cfg.dyeY, cfg.dyeZ)
                + ", output " + pos(cfg.outputSet, cfg.outputX, cfg.outputY, cfg.outputZ));
    }
}
