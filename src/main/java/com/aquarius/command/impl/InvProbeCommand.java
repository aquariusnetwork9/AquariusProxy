package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.module.impl.InvProbe;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.aquarius.Globals.MODULE;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;

public class InvProbeCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("invprobe")
            .category(CommandCategory.MODULE)
            .aliases("ip")
            .description("""
                Measures how fast the server takes inventory clicks, container opens and crafting, and checks each run
                against the server's own copy of the window (close + reopen). Results go to invprobe-results.txt.
                Rates: eN = one click every N ticks, N = N clicks a tick, all = every click in one tick.
                Items it moves are moved back; crafts are reversible (ingots <-> blocks) and undone.
                """)
            .usageLines(
                "scan  (open each chest/barrel in reach once, list contents + open times)",
                "shift <x> <y> <z> <rate>  (chest -> inventory -> chest with shift-clicks)",
                "swap <x> <y> <z> <rate>  (hotbar-key swaps)",
                "pickup <x> <y> <z> <rate>  (pick up + put down pairs)",
                "sweep <x> <y> <z> [shift,swap,pickup]  (each kind at e4 e2 1 2 4 8 all, stops a kind at its first miss)",
                "take <x> <y> <z> <item> <stacks>  (test materials into the inventory)",
                "putback <x> <y> <z> [item]  (everything taken, or every stack of item, goes back into that chest)",
                "burst <x> <y> <z> <clicks> <rate> [quietTicks]  (exact number of swap clicks after a quiet spell, default 100 ticks)",
                "recipes [filter]  (the bot's recipe book)",
                "recipe <input> <up|down> <clicks> <gapTicks>  (recipe-book clicks at the table: how many the server takes)",
                "craft <input> <stack|recipe|drag> <rounds>  (ingots -> blocks for n rounds, then all back)",
                "status / results / stop"
            )
            .build();
    }

    private static InvProbe probe() { return MODULE.get(InvProbe.class); }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("invprobe")
            .executes(c -> { c.getSource().getEmbed().title("Inventory probe").description(probe().status()); })
            .then(argument("args", greedyString()).executes(c -> {
                run(c.getSource().getEmbed(), getString(c, "args"));
            }));
    }

    private static void run(Embed embed, String line) {
        String[] a = line.trim().split("\\s+");
        String sub = a[0].toLowerCase(Locale.ROOT);
        String err;
        switch (sub) {
            case "status" -> { embed.title("Inventory probe").description(probe().status()); return; }
            case "results" -> {
                List<String> r = probe().results();
                List<String> tail = r.subList(Math.max(0, r.size() - 30), r.size());
                embed.title("Inventory probe results").description(tail.isEmpty() ? "none yet" : String.join("\n", tail));
                return;
            }
            case "stop" -> { probe().stop("stopped by command"); embed.title("Inventory probe stopped"); return; }
            case "scan" -> err = probe().startScan();
            case "recipes" -> { embed.title("Recipe book").description(probe().recipesInfo(a.length > 1 ? a[1] : "")); return; }
            case "shift", "swap", "pickup" -> {
                BlockPos p = pos(a, 1);
                InvProbe.Rate r = a.length > 4 ? InvProbe.Rate.parse(a[4]) : null;
                if (p == null || r == null) { usage(embed); return; }
                err = probe().startRoundTrip(p, sub, r);
            }
            case "sweep" -> {
                BlockPos p = pos(a, 1);
                if (p == null) { usage(embed); return; }
                List<String> kinds = a.length > 4 ? new ArrayList<>(Arrays.asList(a[4].toLowerCase(Locale.ROOT).split(","))) : List.of("shift", "swap", "pickup");
                for (String k : kinds) if (!List.of("shift", "swap", "pickup").contains(k)) { usage(embed); return; }
                err = probe().startSweep(p, kinds);
            }
            case "take" -> {
                BlockPos p = pos(a, 1);
                if (p == null || a.length < 6) { usage(embed); return; }
                try { err = probe().startTake(p, a[4].toLowerCase(Locale.ROOT), Integer.parseInt(a[5])); }
                catch (NumberFormatException e) { usage(embed); return; }
            }
            case "putback" -> {
                BlockPos p = pos(a, 1);
                if (p == null) { usage(embed); return; }
                err = probe().startPutBack(p, a.length > 4 ? a[4].toLowerCase(Locale.ROOT) : null);
            }
            case "burst" -> {
                BlockPos p = pos(a, 1);
                if (p == null || a.length < 6) { usage(embed); return; }
                InvProbe.Rate r = InvProbe.Rate.parse(a[5]);
                if (r == null) { usage(embed); return; }
                try { err = probe().startBurst(p, Integer.parseInt(a[4]), r, a.length > 6 ? Integer.parseInt(a[6]) : 100); }
                catch (NumberFormatException e) { usage(embed); return; }
            }
            case "recipe" -> {
                if (a.length < 5) { usage(embed); return; }
                try {
                    err = probe().startRecipe(a[1].toLowerCase(Locale.ROOT), a[2].equalsIgnoreCase("up"), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
                } catch (NumberFormatException e) { usage(embed); return; }
            }
            case "craft" -> {
                if (a.length < 4) { usage(embed); return; }
                String mode = a[2].toLowerCase(Locale.ROOT);
                if (!List.of("stack", "recipe", "drag").contains(mode)) { usage(embed); return; }
                try {
                    err = probe().startCraft(a[1].toLowerCase(Locale.ROOT), mode, Math.max(1, Math.min(64, Integer.parseInt(a[3]))));
                } catch (NumberFormatException e) { usage(embed); return; }
            }
            default -> { usage(embed); return; }
        }
        if (err != null) embed.title("Inventory probe").description(err).errorColor();
        else embed.title("Inventory probe started").description(probe().status() + "\nResults: invprobe results");
    }

    private static @Nullable BlockPos pos(String[] a, int i) {
        if (a.length < i + 3) return null;
        try {
            return new BlockPos(Integer.parseInt(a[i]), Integer.parseInt(a[i + 1]), Integer.parseInt(a[i + 2]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void usage(Embed embed) {
        embed.title("Inventory probe").description("""
            invprobe scan
            invprobe shift|swap|pickup <x> <y> <z> <eN|N|all>
            invprobe sweep <x> <y> <z> [shift,swap,pickup]
            invprobe take <x> <y> <z> <item> <stacks>  /  invprobe putback <x> <y> <z> [item]
            invprobe burst <x> <y> <z> <clicks> <rate> [quietTicks]
            invprobe recipes [filter]
            invprobe recipe <input> <up|down> <clicks> <gapTicks>
            invprobe craft <input> <stack|recipe|drag> <rounds>
            invprobe status|results|stop""").errorColor();
    }
}
