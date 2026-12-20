package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.feature.autocraft.BannerDesign;
import com.aquarius.module.impl.AutoCrafter;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.Locale;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

public class BannerCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("banner")
            .category(CommandCategory.MODULE)
            .aliases("banners")
            .description("""
                Saved banner designs for the AutoCrafter. A design is <base>|<color>:<pattern>,... (up to 6 layers),
                e.g. white|red:stripe_bottom,blue:cross. Heraldic names work too (chief, saltire, bordure...), and so
                does a /give command with banner_patterns. Craft them with .autocraft add banner:<name> <count> or
                shield:<name> <count>.
                """)
            .usageLines(
                "save <name> <design or /give string>",
                "copy <name>  (from the banner or shield the bot holds/carries)",
                "list",
                "show <name>",
                "del <name>",
                "patterns"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("banner")
            .then(literal("save").then(argument("name", word()).then(argument("design", greedyString()).executes(c -> {
                String name = getString(c, "name").toLowerCase(Locale.ROOT);
                try {
                    BannerDesign d = BannerDesign.parse(getString(c, "design"));
                    CONFIG.client.extra.autoCrafter.bannerDesigns.put(name, d.encode());
                    c.getSource().getEmbed().title("Saved banner " + name).description(d.encode() + "\n" + d.describe());
                } catch (Exception ex) {
                    c.getSource().getEmbed().title("Bad design").description(ex.getMessage()).errorColor();
                }
            }))))
            .then(literal("copy").then(argument("name", word()).executes(c -> {
                String name = getString(c, "name").toLowerCase(Locale.ROOT);
                String enc = MODULE.get(AutoCrafter.class).copyDesign();
                if (enc == null) {
                    c.getSource().getEmbed().title("No patterned banner or shield in the inventory").errorColor();
                    return;
                }
                CONFIG.client.extra.autoCrafter.bannerDesigns.put(name, enc);
                c.getSource().getEmbed().title("Copied banner " + name).description(enc);
            })))
            .then(literal("list").executes(c -> {
                StringBuilder sb = new StringBuilder();
                CONFIG.client.extra.autoCrafter.bannerDesigns.forEach((k, v) -> sb.append(k).append(": ").append(v).append('\n'));
                c.getSource().getEmbed().title("Banner designs").description(sb.isEmpty() ? "(none)" : sb.toString());
            }))
            .then(literal("show").then(argument("name", word()).executes(c -> {
                String name = getString(c, "name").toLowerCase(Locale.ROOT);
                String enc = CONFIG.client.extra.autoCrafter.bannerDesigns.get(name);
                if (enc == null) { c.getSource().getEmbed().title("No design " + name).errorColor(); return; }
                BannerDesign d = BannerDesign.parse(enc);
                StringBuilder mats = new StringBuilder("\nMaterials per first banner: 6 ").append(d.base()).append("_wool, 1 stick");
                d.dyes().forEach((k, v) -> mats.append(", ").append(v).append(' ').append(k));
                for (String pi : d.patternItems()) mats.append(", ").append(pi).append(" (kept)");
                mats.append("\nEach copy: 1 blank ").append(d.bannerItem());
                c.getSource().getEmbed().title("Banner " + name).description(enc + "\n" + d.describe() + mats);
            })))
            .then(literal("del").then(argument("name", word()).executes(c -> {
                String name = getString(c, "name").toLowerCase(Locale.ROOT);
                boolean had = CONFIG.client.extra.autoCrafter.bannerDesigns.remove(name) != null;
                c.getSource().getEmbed().title(had ? "Deleted " + name : "No design " + name);
            })))
            .then(literal("patterns").executes(c -> {
                c.getSource().getEmbed().title("Banner patterns")
                    .description("No item: " + String.join(", ", BannerDesign.NO_ITEM)
                        + "\nNeeds an item: " + String.join(", ", BannerDesign.PATTERN_ITEM.keySet()));
            }));
    }
}
