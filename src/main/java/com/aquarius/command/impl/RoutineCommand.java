package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.feature.routine.Routine;
import com.aquarius.feature.tasks.CommandAction;
import com.aquarius.module.impl.Routines;
import com.aquarius.util.math.MathHelper;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;

import static com.aquarius.Globals.*;
import static com.aquarius.command.brigadier.CustomStringArgumentType.getString;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;

public class RoutineCommand extends Command {
    private static final int MAX_STEPS = 50;

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("routine")
            .category(CommandCategory.MODULE)
            .description("""
                Runs commands one after the other. Each step starts when the job of the last one is done:
                crafting, enchanting, kits, trading, mining, building, trips and the others in `jobs`.

                Example:
                `routine add supplies travel to storage`
                `routine add supplies autocraft on`
                `routine add supplies kitmaker on`
                `routine start supplies`

                A step can be any command, `wait 10m`, or commands that belong together, separated by two commas as in `multi`:
                `routine add supplies autocraft clear,,autocraft add torch 64,,autocraft on`
                Jobs use the settings they have at that moment.

                `limit` -> switch the job off after this time and go on
                `onfail next` -> go on when the step stops early. Otherwise the routine stops there
                `repeat` -> number of rounds, `pause` -> time between them

                It goes on where it was after a disconnect or a restart. To start it every day:
                `tasks add daily supplies 08:00 routine start supplies`
                """)
            .usageLines(
                "add <name> <command>",
                "insert <name> <step> <command>",
                "set <name> <step> <command>",
                "remove <name> <step>",
                "move <name> <step> <to>",
                "limit <name> <step> <time/off>",
                "onfail <name> <step> stop/next",
                "repeat <name> <rounds/forever>",
                "pause <name> <time/off>",
                "start <name>",
                "start <name> <step>",
                "stop",
                "skip",
                "list",
                "show <name>",
                "rename <name> <newName>",
                "del <name>"
            )
            .aliases("routines")
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("routine")
            .then(literal("add").then(argument("name", wordWithChars()).then(argument("command", greedyString()).executes(c -> {
                var name = name(getString(c, "name"));
                var r = CONFIG.client.extra.routines.routines.get(name);
                return put(c.getSource(), name, r == null ? 1 : r.steps.size() + 1, getString(c, "command"), true);
            }))))
            .then(literal("insert").then(argument("name", wordWithChars()).then(argument("step", integer(1, MAX_STEPS)).then(argument("command", greedyString()).executes(c -> {
                return put(c.getSource(), name(getString(c, "name")), getInteger(c, "step"), getString(c, "command"), true);
            })))))
            .then(literal("set").then(argument("name", wordWithChars()).then(argument("step", integer(1, MAX_STEPS)).then(argument("command", greedyString()).executes(c -> {
                return put(c.getSource(), name(getString(c, "name")), getInteger(c, "step"), getString(c, "command"), false);
            })))))
            .then(literal("remove").then(argument("name", wordWithChars()).then(argument("step", integer(1, MAX_STEPS)).executes(c -> {
                var r = editable(c.getSource(), getString(c, "name"), getInteger(c, "step"));
                if (r == null) return ERROR;
                r.steps.remove(getInteger(c, "step") - 1);
                return shown(c.getSource(), "Step Removed", getString(c, "name"));
            }))))
            .then(literal("move").then(argument("name", wordWithChars()).then(argument("step", integer(1, MAX_STEPS)).then(argument("to", integer(1, MAX_STEPS)).executes(c -> {
                var r = editable(c.getSource(), getString(c, "name"), getInteger(c, "step"));
                if (r == null) return ERROR;
                var s = r.steps.remove(getInteger(c, "step") - 1);
                r.steps.add(Math.min(getInteger(c, "to") - 1, r.steps.size()), s);
                return shown(c.getSource(), "Step Moved", getString(c, "name"));
            })))))
            .then(literal("limit").then(argument("name", wordWithChars()).then(argument("step", integer(1, MAX_STEPS)).then(argument("time", wordWithChars()).executes(c -> {
                var r = editable(c.getSource(), getString(c, "name"), getInteger(c, "step"));
                if (r == null) return ERROR;
                var t = time(c.getSource(), getString(c, "time"));
                if (t == null) return ERROR;
                r.steps.get(getInteger(c, "step") - 1).limitSeconds = t;
                return shown(c.getSource(), "Time Limit Set", getString(c, "name"));
            })))))
            .then(literal("onfail").then(argument("name", wordWithChars()).then(argument("step", integer(1, MAX_STEPS)).then(argument("what", enumStrings("stop", "next")).executes(c -> {
                var r = editable(c.getSource(), getString(c, "name"), getInteger(c, "step"));
                if (r == null) return ERROR;
                r.steps.get(getInteger(c, "step") - 1).skipOnFail = getString(c, "what").equalsIgnoreCase("next");
                return shown(c.getSource(), "Step Changed", getString(c, "name"));
            })))))
            .then(literal("repeat").then(argument("name", wordWithChars())
                .then(literal("forever").executes(c -> { return repeat(c.getSource(), getString(c, "name"), 0); }))
                .then(argument("rounds", integer(1, 100000)).executes(c -> { return repeat(c.getSource(), getString(c, "name"), getInteger(c, "rounds")); }))))
            .then(literal("pause").then(argument("name", wordWithChars()).then(argument("time", wordWithChars()).executes(c -> {
                var r = editable(c.getSource(), getString(c, "name"), 0);
                if (r == null) return ERROR;
                var t = time(c.getSource(), getString(c, "time"));
                if (t == null) return ERROR;
                r.pauseSeconds = t;
                return shown(c.getSource(), "Pause Set", getString(c, "name"));
            }))))
            .then(literal("start").then(argument("name", wordWithChars())
                .executes(c -> { return start(c.getSource(), getString(c, "name"), 1); })
                .then(argument("step", integer(1, MAX_STEPS)).executes(c -> { return start(c.getSource(), getString(c, "name"), getInteger(c, "step")); }))))
            .then(literal("stop").executes(c -> {
                c.getSource().getEmbed().primaryColor().title(module().stop() ? "Routine Stopped" : "No Routine Is Running");
            }))
            .then(literal("skip").executes(c -> {
                c.getSource().getEmbed().primaryColor().title(module().skip() ? "Step Skipped" : "No Routine Is Running");
            }))
            .then(literal("list").executes(c -> {
                var cfg = CONFIG.client.extra.routines;
                var sb = new StringBuilder();
                cfg.routines.forEach((name, r) -> sb.append("**").append(name).append("**: ").append(r.steps.size()).append(r.steps.size() == 1 ? " step" : " steps")
                    .append(name.equals(cfg.running) ? ", running, at step " + (cfg.step + 1) : "").append('\n'));
                c.getSource().getEmbed().primaryColor().title("Routines").description(sb.isEmpty() ? "None yet" : sb.toString().trim());
            }))
            .then(literal("show").then(argument("name", wordWithChars()).executes(c -> {
                if (CONFIG.client.extra.routines.routines.get(name(getString(c, "name"))) == null) return unknown(c.getSource(), getString(c, "name"));
                return shown(c.getSource(), "Routine", getString(c, "name"));
            })))
            .then(literal("rename").then(argument("name", wordWithChars()).then(argument("newName", wordWithChars()).executes(c -> {
                var r = editable(c.getSource(), getString(c, "name"), 0);
                if (r == null) return ERROR;
                var to = name(getString(c, "newName"));
                var routines = CONFIG.client.extra.routines.routines;
                if (!validName(to)) return no(c.getSource(), NAME_RULE);
                if (routines.containsKey(to)) return no(c.getSource(), "There is already a routine called `" + to + "`");
                routines.remove(name(getString(c, "name")));
                routines.put(to, r);
                return shown(c.getSource(), "Routine Renamed", to);
            }))))
            .then(literal("del").then(argument("name", wordWithChars()).executes(c -> {
                if (editable(c.getSource(), getString(c, "name"), 0) == null) return ERROR;
                CONFIG.client.extra.routines.routines.remove(name(getString(c, "name")));
                c.getSource().getEmbed().primaryColor().title("Routine Deleted");
                return OK;
            })));
    }

    private static final String NAME_RULE = "A name has up to 24 letters, digits, - or _";

    private static Routines module() { return MODULE.get(Routines.class); }

    private static String name(String s) { return s.toLowerCase(Locale.ROOT); }

    private static boolean validName(String s) { return s.matches("[a-z0-9_-]{1,24}"); }

    private static int no(CommandContext ctx, String why) {
        ctx.getEmbed().title("Not Done").description(why).errorColor();
        return ERROR;
    }

    private static int unknown(CommandContext ctx, String name) {
        return no(ctx, "No routine called `" + name(name) + "`");
    }

    /** The routine, if it exists, has this step (0 = any) and is not running. */
    private static @Nullable Routine editable(CommandContext ctx, String name, int step) {
        var cfg = CONFIG.client.extra.routines;
        var r = cfg.routines.get(name(name));
        if (r == null) { unknown(ctx, name); return null; }
        if (cfg.running.equals(name(name))) { no(ctx, "It is running. Stop it first: `routine stop`"); return null; }
        if (step > r.steps.size()) { no(ctx, "It has only " + r.steps.size() + " steps"); return null; }
        return r;
    }

    private static @Nullable Integer time(CommandContext ctx, String s) {
        if (s.equalsIgnoreCase("off")) return 0;
        var t = Routine.seconds(s);
        if (t == null) no(ctx, "A time looks like `90s`, `10m` or `2h`");
        return t;
    }

    private static int repeat(CommandContext ctx, String name, int rounds) {
        var r = editable(ctx, name, 0);
        if (r == null) return ERROR;
        r.repeat = rounds;
        return shown(ctx, "Rounds Set", name);
    }

    private static int start(CommandContext ctx, String name, int step) {
        var error = module().start(name(name), step - 1);
        if (error != null) return no(ctx, error);
        return shown(ctx, "Routine Started", name);
    }

    private static int put(CommandContext ctx, String name, int step, String raw, boolean insert) {
        var cfg = CONFIG.client.extra.routines;
        var parts = Arrays.stream(Routine.parts(raw)).map(p -> p.strip().replaceFirst("^[./!]+", "")).toList();
        var command = String.join(",,", parts);
        if (!validName(name)) return no(ctx, NAME_RULE);
        if (cfg.running.equals(name)) return no(ctx, "It is running. Stop it first: `routine stop`");
        if (Routine.waitSeconds(command) == null) for (var part : parts) {
            if (part.matches("(?i)routines?\\s+(start|stop|skip)\\b.*")) return no(ctx, "A routine can't start or stop routines");
            var parse = COMMAND.parse(CommandContext.create(part, new CommandAction.CommandActionSource()));
            if (!parse.getExceptions().isEmpty() || parse.getReader().canRead() || parse.getContext().getCommand() == null) return no(ctx, "This command doesn't work here: `" + part + "`");
        }
        var r = cfg.routines.get(name);
        int size = r == null ? 0 : r.steps.size();
        if (step > size + (insert ? 1 : 0)) return no(ctx, "It has only " + size + " steps");
        if (insert && size >= MAX_STEPS) return no(ctx, "A routine has up to " + MAX_STEPS + " steps");
        if (r == null) cfg.routines.put(name, r = new Routine());
        if (insert) r.steps.add(step - 1, new Routine.Step(command));
        else r.steps.get(step - 1).command = command;
        return shown(ctx, insert ? "Step Added" : "Step Changed", name);
    }

    private static int shown(CommandContext ctx, String title, String rawName) {
        var name = name(rawName);
        var r = CONFIG.client.extra.routines.routines.get(name);
        var sb = new StringBuilder("**").append(name).append("**");
        if (r.repeat != 1) sb.append(r.repeat == 0 ? ", until it is stopped" : ", " + r.repeat + " rounds");
        if (r.pauseSeconds > 0) sb.append(", ").append(duration(r.pauseSeconds)).append(" between rounds");
        for (int i = 0; i < r.steps.size(); i++) {
            var s = r.steps.get(i);
            sb.append('\n').append(i + 1).append(". `").append(s.command).append('`');
            if (s.limitSeconds > 0) sb.append(", at most ").append(duration(s.limitSeconds));
            if (s.skipOnFail) sb.append(", goes on if it stops early");
        }
        if (r.steps.isEmpty()) sb.append("\nNo steps");
        ctx.getEmbed().primaryColor().title(title).description(sb.length() > 3900 ? sb.substring(0, 3900) + "…" : sb.toString());
        return OK;
    }

    private static String duration(int seconds) { return MathHelper.formatDuration(Duration.ofSeconds(seconds)); }
}
