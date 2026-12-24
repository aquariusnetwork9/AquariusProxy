package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.discord.Panels;
import com.aquarius.feature.litematica.BuildPlan;
import com.aquarius.feature.litematica.Schematic;
import com.aquarius.module.impl.LitematicaBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.List;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg;
import static com.mojang.brigadier.arguments.DoubleArgumentType.getDouble;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.DISCORD;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;

public class LitematicaCommand extends Command {

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("litematica")
            .category(CommandCategory.MODULE)
            .aliases("lite", "schematic")
            .description("""
                Auto-build a structure from a .litematic, .schem (WorldEdit), old .schematic (MCEdit) or vanilla .nbt schematic, layer by layer from one
                corner, in the exact block states (stairs, slabs, logs, doors, ...). Blocks are airplaced; out-of-reach
                parts are reached by walking on the build and pillaring / bridging with the scaffold block, which is
                removed at the end. Out of a material with no stock: pauses and alerts (or keeps going, see `missing`).
                """)
            .usageLines(
                "on/off",
                "load <file>             (parse a schematic from the schematics dir)",
                "list                    (list available schematic files)",
                "origin <x> <y> <z>      (where the schematic's min corner is built)",
                "origin here             (use the bot's current position)",
                "start                   (begin building)",
                "pause                   (soft-pause; resume with start)",
                "skip <n>                (paused for materials: skip the next n missing blocks and keep going)",
                "skip all                (skip every missing block and keep going)",
                "missing <pause/continue> (what to do when a material runs out)",
                "scaffold <item>         (block used to climb; removed at the end)",
                "reach <blocks>          (max place distance, default 4.5)",
                "settle <ticks>          (wait after each place before checking it, default 8; lower on low ping)",
                "fast <on/off>           (pipelined plain blocks: several a tick, no turn/settle each; 2b2t-safe budget)",
                "fast burst <n>          (places sent at once after a pause, default 4)",
                "elytra <on/off>         (fly with elytra + rockets to high / far spots instead of pillaring)",
                "elytra rise <n> | distance <n> | swapback <on/off> (when to fly; chestplate back after)",
                "probe reach <item>      (place at rising distances: what reach the server accepts)",
                "probe rate <ticks> <item> [jump] (a wall, one place every n ticks: how fast it accepts)",
                "probe rot <degrees> <item> (place looking beside the block: rotation check)",
                "probe face <item>       (click the face pointing away: position check)",
                "probe multi <perTick> <item> (several places in one tick, one look: how many per tick it takes)",
                "probe status|stop",
                "stop                    (stop and disarm)",
                "status                  (schematic, progress, missing materials)",
                "restock chests <on/off>",
                "restock shulkers <on/off>",
                "restock radius <blocks>",
                "storage <x1 y1 z1 x2 y2 z2> | storage clear (only use chests in this area)",
                "empties <x y z> | empties clear (where empty shulkers go)",
                "carry <n>               (shulkers carried per trip, 0 = as many as fit)",
                "kit <on/off>            (only a little needed from a shulker: open it at the storage, take that, put it back)",
                "handback <on/off>       (each trip: put back carried shulkers it needs less than half of, after taking its share)",
                "craft <on/off>          (craft what runs out from what it carries: planks from logs, stairs, doors...)",
                "echest <on/off> | echest shulkers <n> (extra shulkers kept in its ender chest; needs silk touch)",
                "check                   (material check: what is left to build against storage and what the fleet holds)",
                "convert <file> --to=<litematic|nbt|schem>  (write the schematic in another format)",
                "split <file> [--blocks=N] [--size=N] [--terrain] [--exclude=a,b] [--area=x0,z0,x1,z1] [--out=folder]",
                "                        (cut a huge schematic into parts in <name>-parts/)",
                "series <folder>         (build a split schematic part by part; several bots can share one)",
                "series status / off / reset / materials",
                "fleet name <name>       (name this bot claims series parts under)",
                "folder <path|default>   (schematics folder; share one between fleet bots)",
                "tools                   (split / convert progress)",
                "panel                   (open the Discord control panel)"
            )
            .build();
    }

    private LitematicaBuilder module() {
        return MODULE.get(LitematicaBuilder.class);
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("litematica")
            .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.litematica.enabled = getToggle(c, "toggle");
                module().syncEnabledFromConfig();
                c.getSource().getEmbed().title("Litematica " + toggleStrCaps(CONFIG.client.extra.litematica.enabled));
            }))
            .then(literal("load").then(argument("file", greedyString()).executes(c -> {
                String file = getString(c, "file").trim();
                String err = module().load(file);
                if (err != null) {
                    c.getSource().getEmbed().title("Load failed").addField("Error", err, false).errorColor();
                } else {
                    Schematic s = module().schematic();
                    c.getSource().getEmbed()
                        .title("Loaded " + (s != null ? s.name() : file))
                        .addField("Size", s == null ? "?" : s.sizeX() + " × " + s.sizeY() + " × " + s.sizeZ(), true)
                        .addField("Blocks", s == null ? "?" : String.valueOf(s.totalBlocks()), true)
                        .addField("Skipped", s == null ? "?" : String.valueOf(s.skipped()), true)
                        .successColor();
                }
            })))
            .then(literal("list").executes(c -> {
                List<String> files = module().listSchematics();
                c.getSource().getEmbed()
                    .title("Schematics (" + files.size() + ")")
                    .description(files.isEmpty()
                        ? "No schematics in `" + CONFIG.client.extra.litematica.schematicsDir + "`. Upload a `.litematic` / `.nbt` file to Discord, or drop one in that folder."
                        : String.join("\n", files))
                    .primaryColor();
            }))
            .then(literal("origin")
                .then(literal("here").executes(c -> {
                    var cfg = CONFIG.client.extra.litematica;
                    cfg.originX = (int) Math.floor(CACHE.getPlayerCache().getX());
                    cfg.originY = (int) Math.floor(CACHE.getPlayerCache().getY());
                    cfg.originZ = (int) Math.floor(CACHE.getPlayerCache().getZ());
                    cfg.originSet = true;
                    if (module().seriesActive()) module().seriesOrigin(cfg.originX, cfg.originY, cfg.originZ);
                    c.getSource().getEmbed().title((module().seriesActive() ? "Series origin set to " : "Origin set to ") + cfg.originX + " " + cfg.originY + " " + cfg.originZ);
                }))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                    var cfg = CONFIG.client.extra.litematica;
                    cfg.originX = getInteger(c, "x");
                    cfg.originY = getInteger(c, "y");
                    cfg.originZ = getInteger(c, "z");
                    cfg.originSet = true;
                    if (module().seriesActive()) module().seriesOrigin(cfg.originX, cfg.originY, cfg.originZ);
                    c.getSource().getEmbed().title((module().seriesActive() ? "Series origin set to " : "Origin set to ") + cfg.originX + " " + cfg.originY + " " + cfg.originZ);
                })))))
            .then(literal("start").executes(c -> {
                String err = module().start();
                if (err != null) c.getSource().getEmbed().title("Can't start").addField("Error", err, false).errorColor();
                else c.getSource().getEmbed().title("Build started").successColor();
            }))
            .then(literal("pause").executes(c -> {
                module().pause();
                c.getSource().getEmbed().title("Build paused");
            }))
            .then(literal("skip")
                .then(literal("all").executes(c -> {
                    int n = module().skipMissing(Integer.MAX_VALUE);
                    c.getSource().getEmbed().title("Skipping " + n + " missing block(s)").description("The build continues; skipped cells are listed when it finishes.");
                }))
                .then(argument("n", integer(1)).executes(c -> {
                    int n = module().skipMissing(getInteger(c, "n"));
                    c.getSource().getEmbed().title("Skipping " + n + " missing block(s)").description("The build continues.");
                })))
            .then(literal("debug").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.litematica.debug = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Litematica debug " + toggleStrCaps(CONFIG.client.extra.litematica.debug));
            })))
            .then(literal("missing").then(argument("mode", wordWithChars()).executes(c -> {
                String m = getString(c, "mode").toLowerCase();
                if (!m.equals("pause") && !m.equals("continue")) { c.getSource().getEmbed().title("Use pause or continue").errorColor(); return; }
                CONFIG.client.extra.litematica.onMissing = m;
                c.getSource().getEmbed().title("Out of materials: " + m);
            })))
            .then(literal("scaffold").then(argument("item", wordWithChars()).executes(c -> {
                CONFIG.client.extra.litematica.scaffoldItem = getString(c, "item").replace("minecraft:", "");
                c.getSource().getEmbed().title("Scaffold block: " + CONFIG.client.extra.litematica.scaffoldItem);
            })))
            .then(literal("reach").then(argument("blocks", doubleArg(2, 6)).executes(c -> {
                CONFIG.client.extra.litematica.reach = getDouble(c, "blocks");
                c.getSource().getEmbed().title("Reach: " + CONFIG.client.extra.litematica.reach);
            })))
            .then(literal("probe")
                .then(literal("reach").then(argument("item", wordWithChars()).executes(c -> { probe(c, "reach", 0, ""); })))
                .then(literal("face").then(argument("item", wordWithChars()).executes(c -> { probe(c, "face", 0, ""); })))
                .then(literal("rot").then(argument("degrees", integer(-180, 180)).then(argument("item", wordWithChars())
                    .executes(c -> { probe(c, "rot", getInteger(c, "degrees"), ""); }))))
                .then(literal("multi").then(argument("perTick", integer(1, 16)).then(argument("item", wordWithChars())
                    .executes(c -> { probe(c, "multi", getInteger(c, "perTick"), ""); }))))
                .then(literal("rate").then(argument("ticks", integer(1, 20)).then(argument("item", wordWithChars())
                    .executes(c -> { probe(c, "rate", getInteger(c, "ticks"), ""); })
                    .then(literal("jump").executes(c -> { probe(c, "rate", getInteger(c, "ticks"), "jump"); })))))
                .then(literal("stop").executes(c -> { module().probeStop(); c.getSource().getEmbed().title("Probe stopped"); }))
                .then(literal("status").executes(c -> {
                    var r = module().probeResults();
                    c.getSource().getEmbed().title("Probe").description(module().probeSummary()
                        + (r.isEmpty() ? "" : "\n```\n" + String.join("\n", r.subList(Math.max(0, r.size() - 27), r.size())) + "\n```"));
                })))
            .then(literal("settle").then(argument("ticks", integer(1, 40)).executes(c -> {
                CONFIG.client.extra.litematica.settleTicks = getInteger(c, "ticks");
                c.getSource().getEmbed().title("Settle: " + CONFIG.client.extra.litematica.settleTicks + " ticks");
            })))
            .then(literal("fast")
                .then(literal("burst").then(argument("n", integer(1, 16)).executes(c -> {
                    CONFIG.client.extra.litematica.fastBurst = getInteger(c, "n");
                    c.getSource().getEmbed().title("Pipelined burst: " + CONFIG.client.extra.litematica.fastBurst);
                })))
                .then(literal("hand").then(argument("ticks", integer(0, 100)).executes(c -> {
                    CONFIG.client.extra.litematica.fastHandTicks = getInteger(c, "ticks");
                    c.getSource().getEmbed().title("Pipelined: hand settle " + CONFIG.client.extra.litematica.fastHandTicks + " ticks");
                })))
                .then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.litematica.fastPlace = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Pipelined placing " + toggleStrCaps(CONFIG.client.extra.litematica.fastPlace))
                        .description("burst " + CONFIG.client.extra.litematica.fastBurst + ", then "
                            + CONFIG.client.extra.litematica.fastRefill + " a tick");
                })))
            .then(literal("elytra")
                .then(literal("rise").then(argument("n", integer(2, 64)).executes(c -> {
                    CONFIG.client.extra.litematica.elytraMinRise = getInteger(c, "n");
                    c.getSource().getEmbed().title("Elytra travel: fly when " + CONFIG.client.extra.litematica.elytraMinRise + "+ blocks up");
                })))
                .then(literal("distance").then(argument("n", integer(4, 512)).executes(c -> {
                    CONFIG.client.extra.litematica.elytraMinDistance = getInteger(c, "n");
                    c.getSource().getEmbed().title("Elytra travel: fly when " + CONFIG.client.extra.litematica.elytraMinDistance + "+ blocks away");
                })))
                .then(literal("swapback").then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.litematica.elytraSwapBack = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Elytra travel: chestplate back after landing " + toggleStrCaps(CONFIG.client.extra.litematica.elytraSwapBack));
                })))
                .then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.litematica.elytraTravel = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Elytra travel " + toggleStrCaps(CONFIG.client.extra.litematica.elytraTravel))
                        .description("needs an elytra and rockets; flies when the spot is " + CONFIG.client.extra.litematica.elytraMinRise
                            + "+ up or " + CONFIG.client.extra.litematica.elytraMinDistance + "+ away");
                })))
            .then(literal("stop").executes(c -> {
                module().stop();
                c.getSource().getEmbed().title("Build stopped");
            }))
            .then(literal("status").executes(c -> { statusEmbed(c.getSource().getEmbed()); }))
            .then(literal("restock")
                .then(literal("chests").then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.litematica.restockFromChests = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Restock from chests " + toggleStrCaps(CONFIG.client.extra.litematica.restockFromChests));
                })))
                .then(literal("shulkers").then(argument("toggle", toggle()).executes(c -> {
                    CONFIG.client.extra.litematica.restockFromShulkers = getToggle(c, "toggle");
                    c.getSource().getEmbed().title("Restock from shulkers " + toggleStrCaps(CONFIG.client.extra.litematica.restockFromShulkers));
                })))
                .then(literal("radius").then(argument("blocks", integer(1)).executes(c -> {
                    CONFIG.client.extra.litematica.restockRadius = getInteger(c, "blocks");
                    c.getSource().getEmbed().title("Restock radius = " + CONFIG.client.extra.litematica.restockRadius + " blocks");
                }))))
            .then(literal("storage")
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.litematica.storageSet = false;
                    c.getSource().getEmbed().title("Storage area cleared")
                        .description("Using every chest within " + CONFIG.client.extra.litematica.restockRadius + " blocks of the origin.");
                }))
                .then(argument("x1", integer()).then(argument("y1", integer()).then(argument("z1", integer())
                    .then(argument("x2", integer()).then(argument("y2", integer()).then(argument("z2", integer()).executes(c -> {
                        var cfg = CONFIG.client.extra.litematica;
                        cfg.storageX1 = getInteger(c, "x1"); cfg.storageY1 = getInteger(c, "y1"); cfg.storageZ1 = getInteger(c, "z1");
                        cfg.storageX2 = getInteger(c, "x2"); cfg.storageY2 = getInteger(c, "y2"); cfg.storageZ2 = getInteger(c, "z2");
                        cfg.storageSet = true;
                        c.getSource().getEmbed().title("Storage area set")
                            .description(cfg.storageX1 + " " + cfg.storageY1 + " " + cfg.storageZ1 + " to "
                                + cfg.storageX2 + " " + cfg.storageY2 + " " + cfg.storageZ2);
                    }))))))))
            .then(literal("empties")
                .then(literal("clear").executes(c -> {
                    CONFIG.client.extra.litematica.emptiesSet = false;
                    c.getSource().getEmbed().title("Empties chest cleared").description("Empty shulkers go into the chest the bot takes from.");
                }))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                    var cfg = CONFIG.client.extra.litematica;
                    cfg.emptiesX = getInteger(c, "x"); cfg.emptiesY = getInteger(c, "y"); cfg.emptiesZ = getInteger(c, "z");
                    cfg.emptiesSet = true;
                    c.getSource().getEmbed().title("Empties chest set to " + cfg.emptiesX + " " + cfg.emptiesY + " " + cfg.emptiesZ);
                })))))
            .then(literal("carry").then(argument("shulkers", integer(0, 30)).executes(c -> {
                CONFIG.client.extra.litematica.carryShulkers = getInteger(c, "shulkers");
                c.getSource().getEmbed().title("Shulkers carried per trip: "
                    + (CONFIG.client.extra.litematica.carryShulkers == 0 ? "as many as fit" : CONFIG.client.extra.litematica.carryShulkers));
            })))
            .then(literal("craft").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.litematica.craftMissing = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Craft missing blocks " + toggleStrCaps(CONFIG.client.extra.litematica.craftMissing))
                    .description("On: something it's out of that it can craft from what it carries (logs, planks, stone, ...) is crafted on the spot with AutoCrafter. Carry a crafting table (and a stonecutter for stone stairs/slabs/walls).");
            })))
            .then(literal("handback").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.litematica.handBack = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Hand back half-used shulkers " + toggleStrCaps(CONFIG.client.extra.litematica.handBack));
            })))
            .then(literal("kit").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.litematica.kitShulkers = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Take from shulkers at the storage " + toggleStrCaps(CONFIG.client.extra.litematica.kitShulkers))
                    .description("On: a shulker only a little is needed from is opened at the storage and put back; off: whole shulkers are carried.");
            })))
            .then(literal("echest")
                .then(literal("shulkers").then(argument("n", integer(1, 27)).executes(c -> {
                    CONFIG.client.extra.litematica.enderChestShulkers = getInteger(c, "n");
                    c.getSource().getEmbed().title("Ender chest: up to " + CONFIG.client.extra.litematica.enderChestShulkers + " extra shulker(s) per trip");
                })))
                .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.litematica.useEnderChest = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Ender chest overflow " + toggleStrCaps(CONFIG.client.extra.litematica.useEnderChest))
                    .description("On: storage trips bring extra whole shulkers and keep them in the bot's ender chest (needs an ender chest and a silk-touch pickaxe).");
            })))
            .then(literal("convert").then(argument("args", greedyString()).executes(c -> {
                String err = module().convert(getString(c, "args"));
                if (err != null) c.getSource().getEmbed().title("Can't convert").description(err).errorColor();
                else c.getSource().getEmbed().title("Converting…").description("You'll get a message when it's written (see `tools`).").primaryColor();
            })))
            .then(literal("split").then(argument("args", greedyString()).executes(c -> {
                String err = module().split(getString(c, "args"));
                if (err != null) c.getSource().getEmbed().title("Can't split").description(err).errorColor();
                else c.getSource().getEmbed().title("Splitting…").description("Big schematics take a while; you'll get a message when the parts are written (see `tools`).").primaryColor();
            })))
            .then(literal("folder").then(argument("path", greedyString()).executes(c -> {
                String p = getString(c, "path").trim();
                if (p.equalsIgnoreCase("default")) p = "run/schematics";
                CONFIG.client.extra.litematica.schematicsDir = p;
                c.getSource().getEmbed().title("Schematics folder: " + p).description("Point every bot of a fleet at the same folder so they share one series.");
            })))
            .then(literal("tools").executes(c -> {
                c.getSource().getEmbed().title("Split / convert").description(module().toolStatus().isBlank() ? "Nothing run yet." : module().toolStatus()).primaryColor();
            }))
            .then(literal("fleet").then(literal("name").then(argument("name", wordWithChars()).executes(c -> {
                CONFIG.client.extra.litematica.fleetName = getString(c, "name");
                c.getSource().getEmbed().title("Fleet name: " + CONFIG.client.extra.litematica.fleetName);
            }))))
            .then(literal("check").executes(c -> {
                c.getSource().getEmbed().title("Material check").description(module().checkMaterials()).primaryColor();
            }))
            .then(literal("series")
                .then(literal("materials").executes(c -> {
                    String err = module().seriesMaterials();
                    c.getSource().getEmbed().title(err == null ? "Counting materials…" : "Can't count").description(err == null ? "Writes materials.txt in the series folder (see `tools`)." : err);
                }))
                .then(literal("status").executes(c -> {
                    c.getSource().getEmbed().title("Series").description(module().seriesStatus()).primaryColor();
                }))
                .then(literal("off").executes(c -> {
                    module().seriesOff();
                    c.getSource().getEmbed().title("Series off");
                }))
                .then(literal("reset").executes(c -> {
                    String err = module().seriesResetClaims();
                    c.getSource().getEmbed().title(err == null ? "Series progress cleared" : "Reset failed").description(err == null ? "Every part is unclaimed again." : err);
                }))
                .then(argument("folder", greedyString()).executes(c -> {
                    String err = module().seriesSelect(getString(c, "folder"));
                    if (err != null) c.getSource().getEmbed().title("Can't use that series").description(err).errorColor();
                    else c.getSource().getEmbed().title("Series selected").description(module().seriesStatus() + "\nSet the shared `origin`, then `start`.").successColor();
                })))
            .then(literal("panel").executes(c -> {
                boolean posted = DISCORD.openPanel(Panels.LITEMATICA);
                c.getSource().getEmbed().title(posted ? "Litematica panel posted" : "Discord not connected");
            }));
    }

    private void probe(com.mojang.brigadier.context.CommandContext<CommandContext> c, String kind, int arg, String flag) {
        String err = module().probeStart(kind, getString(c, "item"), arg, flag);
        if (err != null) c.getSource().getEmbed().title("Can't probe").addField("Error", err, false).errorColor();
        else c.getSource().getEmbed().title("Probe started").description(module().probeSummary());
    }

    private void statusEmbed(Embed embed) {
        var cfg = CONFIG.client.extra.litematica;
        LitematicaBuilder m = module();
        Schematic s = m.schematic();
        BuildPlan p = m.plan();
        embed.title("Litematica Builder").primaryColor()
            .addField("Phase", m.phase().name() + (m.phase() == LitematicaBuilder.Phase.MISSING ? " (out of materials)" : ""), true)
            .addField("Schematic", s != null ? s.name() : (cfg.schematicFile.isBlank() ? "none" : cfg.schematicFile), true)
            .addField("Origin", cfg.originSet ? cfg.originX + " " + cfg.originY + " " + cfg.originZ : "not set", true)
            .addField("Storage", (cfg.storageSet ? cfg.storageX1 + " " + cfg.storageY1 + " " + cfg.storageZ1 + " to "
                + cfg.storageX2 + " " + cfg.storageY2 + " " + cfg.storageZ2 : "chests within " + cfg.restockRadius + " of origin")
                + (cfg.emptiesSet ? ", empties " + cfg.emptiesX + " " + cfg.emptiesY + " " + cfg.emptiesZ : "")
                + " — " + m.indexedShulkers() + " shulker(s) indexed; " + m.supplyStatus(), false)
            .addField("Restock", "chests " + toggleStr(cfg.restockFromChests) + ", shulkers " + toggleStr(cfg.restockFromShulkers)
                + " (r=" + cfg.restockRadius + ")", false);
        if (m.seriesActive()) embed.addField("Series", m.seriesStatus(), false);
        if (cfg.fastPlace) embed.addField("Pipelined", m.fastStats(), false);
        if (cfg.debug) embed.addField("Movement", com.aquarius.Globals.BOT.movementDebugState(), false);
        if (p != null) {
            embed.addField("Progress", p.doneCount() + " / " + p.total()
                + (p.skippedCount() > 0 ? " (" + p.skippedCount() + " skipped)" : ""), true);
            if (!m.missing().isEmpty()) {
                StringBuilder ms = new StringBuilder();
                m.missing().forEach((k, v) -> ms.append(k).append("  ×").append(v).append('\n'));
                embed.addField("Out of (paused)", ms + "`skip <n>` / `skip all` / `start` after a refill", false);
            }
            List<Schematic.MaterialEntry> missing = p.remainingMaterials();
            if (!missing.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(8, missing.size()); i++) {
                    sb.append(missing.get(i).item()).append("  ×").append(missing.get(i).count()).append('\n');
                }
                embed.addField("Missing materials", sb.toString(), false);
            }
        }
    }
}
