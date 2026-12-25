package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.trader.RollerCatalog;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.module.impl.VillagerRoller;
import com.aquarius.util.config.Config.Client.Extra.VillagerRoller.Want;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.Locale;
import java.util.UUID;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.BlockPosArgument.blockPos;
import static com.aquarius.command.brigadier.BlockPosArgument.getBlockPos;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

public class VillagerRollerCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("villagerRoller")
            .category(CommandCategory.MODULE)
            .aliases("roller")
            .description("""
                Re-rolls villager trades: breaks and replaces the workstation of a villager that has never traded until it
                offers something on the wanted list, then goes on to the next villager.

                Villagers that have traded, or that already sell something wanted, are left alone. A found trade is bought
                once if the bot carries the price, so the villager keeps it.
                Carry a spare workstation and an axe, and stand next to the villagers.
                """)
            .usageLines(
                "on/off",
                "want <enchantment or item>  (highest level, any price, one villager)",
                "want <enchantment or item> <level, 0 = highest> <maxPrice> <villagers>",
                "want <enchantment or item> level/price/villagers <n>  (change one of them)",
                "want <enchantment or item> on/off",
                "want del <enchantment or item>",
                "want clear",
                "list  (wanted list and finds)",
                "offers  (everything that can be asked for)",
                "workstation <block>  (lectern = books, fletching_table = sticks, ...)",
                "scan  (which villagers would be rolled; touches nothing)",
                "force <x> <y> <z>  (roll the villager at this workstation even if it sells a good book)",
                "radius <blocks>",
                "station add <x> <y> <z>  (roll only these workstations)",
                "station del <x> <y> <z>",
                "station clear  (back to every workstation in the radius)",
                "found del <villager uuid>  (allow rolling that villager again)",
                "found clear",
                "lock on/off  (buy a found trade once so the villager keeps it)",
                "keepGood on/off  (leave villagers alone that already sell a max-level book)",
                "maxRolls <n>  (per villager, 0 = no limit)",
                "retry <ticks> <tries>  (click again when the server doesn't answer)",
                "jobTimeout <seconds>",
                "pausePlayer on/off",
                "notify on/off  (Discord message for every find)",
                "autoDc on/off  (disconnect when finished)",
                "status"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("villagerRoller")
            .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerRoller.enabled = getToggle(c, "toggle");
                module().syncEnabledFromConfig();
                c.getSource().getEmbed().title("Villager Roller " + toggleStrCaps(CONFIG.client.extra.villagerRoller.enabled));
            }))
            .then(literal("want")
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.villagerRoller.wants.clear();
                    c.getSource().getEmbed().title("Wanted list cleared");
                }))
                .then(literal("del").then(argument("what", word()).executes(c -> {
                    String key = key(getString(c, "what"));
                    boolean had = CONFIG.client.extra.villagerRoller.wants.remove(key) != null;
                    c.getSource().getEmbed().title(had ? "No longer wanted: " + VillagerRoller.pretty(key) : "Not on the wanted list: " + key);
                    if (!had) c.getSource().getEmbed().errorColor();
                })))
                .then(argument("what", word())
                    .executes(c -> { want(c.getSource().getEmbed(), getString(c, "what"), 0, 64, 1); })
                    .then(argument("toggle", toggle()).executes(c -> {
                        var w = CONFIG.client.extra.villagerRoller.wants.get(key(getString(c, "what")));
                        if (w == null) { c.getSource().getEmbed().title("Not on the wanted list: " + getString(c, "what")).errorColor(); return; }
                        w.enabled = getToggle(c, "toggle");
                        c.getSource().getEmbed().title("Wanted " + VillagerRoller.pretty(key(getString(c, "what"))) + " " + toggleStrCaps(w.enabled));
                    }))
                    .then(literal("level").then(argument("n", integer(0, 5)).executes(c -> { change(c, w -> w.level = getInteger(c, "n")); })))
                    .then(literal("price").then(argument("n", integer(1, 64)).executes(c -> { change(c, w -> w.maxPrice = getInteger(c, "n")); })))
                    .then(literal("villagers").then(argument("n", integer(1, 99)).executes(c -> { change(c, w -> w.copies = getInteger(c, "n")); })))
                    .then(argument("minLevel", integer(0, 5)).then(argument("maxPrice", integer(1, 64)).then(argument("villagers", integer(1, 99)).executes(c -> {
                        want(c.getSource().getEmbed(), getString(c, "what"), getInteger(c, "minLevel"), getInteger(c, "maxPrice"), getInteger(c, "villagers"));
                    }))))))
            .then(literal("list").executes(c -> { list(c.getSource().getEmbed().title("Wanted trades")); }))
            .then(literal("offers").executes(c -> {
                var sb = new StringBuilder("**lectern:** ");
                sb.append(String.join(", ", RollerCatalog.books().stream().map(e -> e.name()).toList()));
                RollerCatalog.jobs().forEach((ws, job) -> sb.append("\n**").append(ws).append(":** ")
                    .append(String.join(", ", job.trades().stream().filter(t -> !t.equals("enchanted_book")).toList())));
                c.getSource().getEmbed().title("What a new villager can offer").description(sb.toString());
            }))
            .then(literal("workstation").then(argument("block", word()).executes(c -> {
                String ws = key(getString(c, "block"));
                if (RollerCatalog.job(ws) == null) {
                    c.getSource().getEmbed().title("Not a workstation: " + ws).errorColor()
                        .description("One of: " + String.join(", ", RollerCatalog.jobs().keySet()));
                    return;
                }
                CONFIG.client.extra.villagerRoller.workstation = ws;
                changed();
                c.getSource().getEmbed().title("Rolling with: " + VillagerRoller.pretty(ws));
                if (ws.equals("barrel")) c.getSource().getEmbed().description("Barrels are only broken when added with `villagerRoller station add`.");
            })))
            .then(literal("scan").executes(c -> {
                var st = module().previewStations();
                c.getSource().getEmbed().title(st.isEmpty() ? "No " + VillagerRoller.pretty(CONFIG.client.extra.villagerRoller.workstation) + " found" : "Villagers")
                    .description(String.join("\n", st));
            }))
            .then(literal("force").then(argument("pos", blockPos()).executes(c -> {
                var p = getBlockPos(c, "pos");
                module().force(new BlockPos(p.x(), p.y(), p.z()));
                c.getSource().getEmbed().title("That villager will be rolled whatever it sells");
            })))
            .then(literal("radius").then(argument("blocks", integer(1, 32)).executes(c -> {
                CONFIG.client.extra.villagerRoller.scanRadius = getInteger(c, "blocks");
                changed();
                c.getSource().getEmbed().title("Radius: " + getInteger(c, "blocks") + " blocks");
            })))
            .then(literal("station")
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.villagerRoller.stations.clear();
                    changed();
                    c.getSource().getEmbed().title("Rolling every workstation in the radius");
                }))
                .then(literal("add").then(argument("pos", blockPos()).executes(c -> {
                    var p = getBlockPos(c, "pos");
                    BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
                    var list = CONFIG.client.extra.villagerRoller.stations;
                    if (!list.contains(pos)) list.add(pos);
                    changed();
                    c.getSource().getEmbed().title("Workstation added, " + list.size() + " set by hand");
                })))
                .then(literal("del").then(argument("pos", blockPos()).executes(c -> {
                    var p = getBlockPos(c, "pos");
                    boolean had = CONFIG.client.extra.villagerRoller.stations.remove(new BlockPos(p.x(), p.y(), p.z()));
                    changed();
                    c.getSource().getEmbed().title(had ? "Workstation removed" : "That workstation wasn't on the list");
                }))))
            .then(literal("found")
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.villagerRoller.found.clear();
                    changed();
                    c.getSource().getEmbed().title("Finds forgotten").description("Those villagers can be rolled again. One that still sells something wanted is kept.");
                }))
                .then(literal("del").then(argument("villager", word()).executes(c -> {
                    String id = getString(c, "villager");
                    boolean ok = isUuid(id) && CONFIG.client.extra.villagerRoller.found.remove(id) != null;
                    changed();
                    c.getSource().getEmbed().title(ok ? "Find forgotten" : "No find with that villager");
                    if (!ok) c.getSource().getEmbed().errorColor();
                }))))
            .then(literal("lock").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerRoller.lockTrade = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Buy found trades once " + toggleStrCaps(getToggle(c, "toggle")));
            })))
            .then(literal("keepGood").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerRoller.keepGoodBooks = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Keep max-level books " + toggleStrCaps(getToggle(c, "toggle")));
            })))
            .then(literal("maxRolls").then(argument("n", integer(0)).executes(c -> {
                CONFIG.client.extra.villagerRoller.maxRolls = getInteger(c, "n");
                c.getSource().getEmbed().title("Rolls per villager: " + (getInteger(c, "n") == 0 ? "no limit" : getInteger(c, "n") + ""));
            })))
            .then(literal("retry").then(argument("ticks", integer(5, 200)).then(argument("tries", integer(0, 200)).executes(c -> {
                CONFIG.client.extra.villagerRoller.retryTicks = getInteger(c, "ticks");
                CONFIG.client.extra.villagerRoller.maxRetries = getInteger(c, "tries");
                c.getSource().getEmbed().title("Click again after " + getInteger(c, "ticks") + " ticks, " + getInteger(c, "tries") + " times");
            }))))
            .then(literal("jobTimeout").then(argument("seconds", integer(3, 300)).executes(c -> {
                CONFIG.client.extra.villagerRoller.jobTimeoutSeconds = getInteger(c, "seconds");
                c.getSource().getEmbed().title("Job timeout: " + getInteger(c, "seconds") + " s");
            })))
            .then(literal("pausePlayer").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerRoller.pauseOnPlayer = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Pause near players " + toggleStrCaps(getToggle(c, "toggle")));
            })))
            .then(literal("notify").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerRoller.notifyDiscord = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Discord message for finds " + toggleStrCaps(getToggle(c, "toggle")));
            })))
            .then(literal("autoDc").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerRoller.autoDisconnect = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Disconnect when finished " + toggleStrCaps(getToggle(c, "toggle")));
            })))
            .then(literal("status").executes(c -> { list(c.getSource().getEmbed().title("Villager Roller: " + module().statusLine())); }));
    }

    private static VillagerRoller module() { return MODULE.get(VillagerRoller.class); }

    /** A running roller starts its search over with the new settings. */
    private static void changed() { if (module().isEnabled()) module().restart(); }

    private static String key(String s) {
        s = s.toLowerCase(Locale.ROOT);
        return s.startsWith("minecraft:") ? s.substring(10) : s;
    }

    private static boolean isUuid(String s) {
        try { return UUID.fromString(s).toString().equals(s); } catch (IllegalArgumentException e) { return false; }
    }

    private static void want(Embed embed, String what, int level, int maxPrice, int villagers) {
        String key = key(what);
        boolean known = RollerCatalog.jobs().keySet().stream().anyMatch(ws -> VillagerRoller.fits(key, ws));
        if (!known) {
            embed.title("No new villager offers that: " + key).description("`villagerRoller offers` lists everything they can offer.").errorColor();
            return;
        }
        var e = RollerCatalog.book(key);
        Want w = CONFIG.client.extra.villagerRoller.wants.computeIfAbsent(key, k -> new Want());
        w.enabled = true;
        w.level = e == null ? 0 : Math.min(level, e.maxLevel());
        w.maxPrice = maxPrice;
        w.copies = villagers;
        int need = VillagerRoller.neededLevel(key, w);
        embed.title("Wanted: " + VillagerRoller.name(key, need)).addField("Highest price", maxPrice + "").addField("Villagers", villagers + "");
        if (e != null && maxPrice < RollerCatalog.minPrice(key, need)) {
            embed.description("This book never costs less than " + RollerCatalog.minPrice(key, need) + " emeralds, so it won't be found at this price.");
        } else if (!VillagerRoller.fits(key, CONFIG.client.extra.villagerRoller.workstation)) {
            embed.description("Not offered with a " + VillagerRoller.pretty(CONFIG.client.extra.villagerRoller.workstation) + ": change the workstation to roll for it.");
        }
    }

    /** Changes one field of something on the wanted list and leaves the rest, also whether it is on. */
    private static void change(com.mojang.brigadier.context.CommandContext<CommandContext> c, java.util.function.Consumer<Want> edit) {
        String key = key(getString(c, "what"));
        Want w = CONFIG.client.extra.villagerRoller.wants.get(key);
        if (w == null) {
            c.getSource().getEmbed().title("Not on the wanted list: " + key).errorColor();
            return;
        }
        boolean on = w.enabled;
        edit.accept(w);
        want(c.getSource().getEmbed(), key, w.level, w.maxPrice, w.copies);
        w.enabled = on;
    }

    private static void list(Embed embed) {
        var cfg = CONFIG.client.extra.villagerRoller;
        var sb = new StringBuilder();
        cfg.wants.forEach((k, w) -> sb.append(w.enabled ? "" : "(off) ").append(VillagerRoller.name(k, VillagerRoller.neededLevel(k, w)))
            .append(", up to ").append(w.maxPrice).append(": ").append(VillagerRoller.got(k)).append(" of ").append(w.copies).append(" found\n"));
        if (sb.isEmpty()) sb.append("Nothing wanted yet: `villagerRoller want mending`\n");
        double odds = VillagerRoller.odds();
        if (odds > 0) sb.append(String.format(Locale.ROOT, "One roll in %.0f finds something on average.\n", 1 / odds));
        cfg.found.forEach((id, f) -> sb.append("Found ").append(VillagerRoller.name(f.want, f.level)).append(" for ").append(f.price)
            .append(" at ").append(f.x).append(' ').append(f.y).append(' ').append(f.z).append(f.locked ? ", locked" : ", not locked").append('\n'));
        embed.description(sb.toString());
    }
}
