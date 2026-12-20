package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.feature.autocraft.Specials;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.Locale;

import static com.aquarius.Globals.CONFIG;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

public class FireworkCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("firework")
            .category(CommandCategory.MODULE)
            .aliases("fireworks")
            .description("""
                Saved firework rocket designs for the AutoCrafter: <flight>|<star>;<star>... where a star is
                <shape>:<color+color>[:fade=<color+color>][:trail][:twinkle]. Shapes: small_ball, large_ball, star,
                creeper, burst. Example: 2|large_ball:red+blue:fade=white:trail;small_ball:green
                Craft with .autocraft add firework <name> <count>.
                """)
            .usageLines("save <name> <design>", "list", "show <name>", "del <name>")
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("firework")
            .then(literal("save").then(argument("name", word()).then(argument("design", greedyString()).executes(c -> {
                String name = getString(c, "name").toLowerCase(Locale.ROOT);
                try {
                    Specials.Firework f = Specials.parseFirework(getString(c, "design"));
                    CONFIG.client.extra.autoCrafter.fireworkDesigns.put(name, f.encode());
                    c.getSource().getEmbed().title("Saved firework " + name).description(f.encode());
                } catch (Exception ex) {
                    c.getSource().getEmbed().title("Bad firework design").description(String.valueOf(ex.getMessage())).errorColor();
                }
            }))))
            .then(literal("list").executes(c -> {
                StringBuilder sb = new StringBuilder();
                CONFIG.client.extra.autoCrafter.fireworkDesigns.forEach((k, v) -> sb.append(k).append(": ").append(v).append('\n'));
                c.getSource().getEmbed().title("Firework designs").description(sb.isEmpty() ? "(none)" : sb.toString());
            }))
            .then(literal("show").then(argument("name", word()).executes(c -> {
                String enc = CONFIG.client.extra.autoCrafter.fireworkDesigns.get(getString(c, "name").toLowerCase(Locale.ROOT));
                if (enc == null) { c.getSource().getEmbed().title("No such design").errorColor(); return; }
                Specials.Firework f = Specials.parseFirework(enc);
                StringBuilder sb = new StringBuilder("Flight ").append(f.flight()).append('\n');
                for (Specials.Star s : f.stars()) sb.append("- star: ").append(String.join(" + ", s.starItems())).append(s.fade().isEmpty() ? "" : ", then fade with " + s.fade()).append('\n');
                sb.append("Each craft (3 rockets): paper, ").append(f.flight()).append(" gunpowder, one of each star");
                c.getSource().getEmbed().title("Firework " + getString(c, "name")).description(enc + "\n" + sb);
            })))
            .then(literal("del").then(argument("name", word()).executes(c -> {
                boolean had = CONFIG.client.extra.autoCrafter.fireworkDesigns.remove(getString(c, "name").toLowerCase(Locale.ROOT)) != null;
                c.getSource().getEmbed().title(had ? "Deleted" : "No such design");
            })));
    }
}
