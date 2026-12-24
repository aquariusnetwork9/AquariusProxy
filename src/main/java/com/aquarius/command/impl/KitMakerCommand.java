package com.aquarius.command.impl;

import com.aquarius.module.impl.KitMaker;
import com.aquarius.util.config.Config.Client.Extra.KitMaker.MatchMode;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.aquarius.Globals.DISCORD;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.aquarius.Globals.CONFIG;
import com.aquarius.discord.Panels;

public class KitMakerCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("kitmaker")
            .category(CommandCategory.MODULE)
            .aliases("km")
            .description("""
                Mass-produce kit shulkers from a template chest + a floor-level chest layout. Reads the
                example kit, auto-classifies nearby ground containers, then fills + deposits kits. Alias: .km
                """)
            .usageLines(
                "on/off",
                "template <x> <y> <z>  (a PLACED shulker box read in place, OR a chest holding an example shulker)",
                "template auto  (no coords: auto-detect the nearest placed shulker box near the bot as the template)",
                "scanradius <n>  (container discovery radius, default 20)",
                "floorband <down> <up>  (accept containers feetY-down .. feetY+up; under-floor excluded)",
                "match loose/smart/exact",
                "enchantlevels on/off  (smart match: ignore enchant levels)",
                "maxkits <n>  (0 = until shulkers/materials run out)",
                "fillmode shulker/bundle  (set the ACTIVE kit's container: place-a-shulker vs fill-a-bundle in-inventory)",
                "partial on/off  (build a kit even if sources can't fully fill it; missing slots left empty)",
                "pauseplayer on/off",
                "autodc on/off  (disconnect when done)",
                "fast on/off  (bursts of clicks inside the inventory click budget, waits end when the server answers)",
                "pace <settle> <action> <fill> <placeVerify>  (ticks: wait after opening, between steps, between clicks, after placing)",
                "status  (print the discovered layout)",
                "panel  (post an interactive kit-maker panel to Discord: match dropdown + toggles + template/scan modals + run)",
                "bundle <slot> add <item> <count>  (active kit: put items in the bundle at that shulker slot)",
                "bundle <slot> clear  /  bundle <slot> list"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("kitmaker")
            .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.kitMaker.enabled = getToggle(c, "toggle");
                MODULE.get(KitMaker.class).syncEnabledFromConfig();
                c.getSource().getEmbed().title("Kit Maker " + toggleStrCaps(CONFIG.client.extra.kitMaker.enabled));
            }))
            .then(literal("bundle").then(argument("slot", integer(0, 26))
                .then(literal("add").then(argument("item", com.mojang.brigadier.arguments.StringArgumentType.word()).then(argument("count", integer(1, 64)).executes(c -> {
                    var ts = activeSlot(c, getInteger(c, "slot"));
                    if (ts == null) return;
                    String it = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "item").toLowerCase().replace("minecraft:", "");
                    if (com.aquarius.mc.item.ItemRegistry.REGISTRY.get(it) == null) { c.getSource().getEmbed().title("Unknown item: " + it).errorColor(); return; }
                    var b = new com.aquarius.util.config.Config.Client.Extra.KitMaker.TemplateSlot();
                    b.item = it; b.count = getInteger(c, "count");
                    ts.bundle.add(b);
                    c.getSource().getEmbed().title("Slot " + getInteger(c, "slot") + " bundle: " + bundleText(ts));
                }))))
                .then(literal("clear").executes(c -> {
                    var ts = activeSlot(c, getInteger(c, "slot"));
                    if (ts == null) return;
                    ts.bundle.clear();
                    c.getSource().getEmbed().title("Slot " + getInteger(c, "slot") + " bundle emptied");
                }))
                .then(literal("list").executes(c -> {
                    var ts = activeSlot(c, getInteger(c, "slot"));
                    if (ts == null) return;
                    c.getSource().getEmbed().title("Slot " + getInteger(c, "slot") + " bundle").description(bundleText(ts));
                }))))
            .then(literal("template")
                .then(literal("auto").executes(c -> {
                    CONFIG.client.extra.kitMaker.templateChestX = 0;
                    CONFIG.client.extra.kitMaker.templateChestY = 0;
                    CONFIG.client.extra.kitMaker.templateChestZ = 0;
                    c.getSource().getEmbed().title("Template: auto-detect")
                        .description("On run, the nearest placed shulker box near the bot is read in place as the kit template.");
                }))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                    CONFIG.client.extra.kitMaker.templateChestX = getInteger(c, "x");
                    CONFIG.client.extra.kitMaker.templateChestY = getInteger(c, "y");
                    CONFIG.client.extra.kitMaker.templateChestZ = getInteger(c, "z");
                    c.getSource().getEmbed().title("Template chest set")
                        .description("(" + getInteger(c, "x") + ", " + getInteger(c, "y") + ", " + getInteger(c, "z") + ")");
                })))))
            .then(literal("scanradius").then(argument("n", integer(1)).executes(c -> {
                CONFIG.client.extra.kitMaker.scanRadius = getInteger(c, "n");
                c.getSource().getEmbed().title("Scan radius: " + getInteger(c, "n") + " blocks");
            })))
            .then(literal("floorband")
                .then(argument("down", integer(0)).then(argument("up", integer(0)).executes(c -> {
                    CONFIG.client.extra.kitMaker.floorBandDown = getInteger(c, "down");
                    CONFIG.client.extra.kitMaker.floorBandUp = getInteger(c, "up");
                    c.getSource().getEmbed().title("Floor band: feetY -" + getInteger(c, "down") + " .. +" + getInteger(c, "up"))
                        .description("Containers below this band (under the floor) are not counted.");
                }))))
            .then(literal("match")
                .then(literal("loose").executes(c -> { CONFIG.client.extra.kitMaker.matchMode = MatchMode.Loose;
                    c.getSource().getEmbed().title("Match mode: Loose (same item type only)"); }))
                .then(literal("smart").executes(c -> { CONFIG.client.extra.kitMaker.matchMode = MatchMode.Smart;
                    c.getSource().getEmbed().title("Match mode: Smart (ignore cosmetic name/lore/durability)"); }))
                .then(literal("exact").executes(c -> { CONFIG.client.extra.kitMaker.matchMode = MatchMode.Exact;
                    c.getSource().getEmbed().title("Match mode: Exact (all components must match)"); })))
            .then(literal("enchantlevels").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.kitMaker.ignoreEnchantLevels = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Ignore enchant levels " + toggleStrCaps(CONFIG.client.extra.kitMaker.ignoreEnchantLevels));
            })))
            .then(literal("maxkits").then(argument("n", integer(0)).executes(c -> {
                CONFIG.client.extra.kitMaker.maxKits = getInteger(c, "n");
                c.getSource().getEmbed().title("Max kits: " + (getInteger(c, "n") == 0 ? "unlimited" : getInteger(c, "n")));
            })))
            .then(literal("fillmode")
                .then(literal("shulker").executes(c -> { setFillMode(c, "shulker"); }))
                .then(literal("bundle").executes(c -> { setFillMode(c, "bundle"); })))
            .then(literal("partial").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.kitMaker.allowPartial = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Partial kits " + toggleStrCaps(CONFIG.client.extra.kitMaker.allowPartial))
                    .description(CONFIG.client.extra.kitMaker.allowPartial
                        ? "Under-stocked sources still build a kit with whatever items are available (missing slots left empty)."
                        : "A kit must be fully filled or the run aborts.");
            })))
            .then(literal("pauseplayer").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.kitMaker.pauseOnPlayer = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Pause on player " + toggleStrCaps(CONFIG.client.extra.kitMaker.pauseOnPlayer));
            })))
            .then(literal("autodc").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.kitMaker.autoDisconnect = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Auto-disconnect when done " + toggleStrCaps(CONFIG.client.extra.kitMaker.autoDisconnect));
            })))
            .then(literal("fast").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.kitMaker.fastPace = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Kit Maker fast pace " + toggleStrCaps(CONFIG.client.extra.kitMaker.fastPace))
                    .description(CONFIG.client.extra.kitMaker.fastPace
                        ? "Gathers and fills in bursts inside the inventory click budget; waits end when the server answers."
                        : "One click every " + CONFIG.client.extra.kitMaker.fillDelayTicks + " ticks, fixed settle waits.");
            })))
            .then(literal("pace").then(argument("settle", integer(1, 100)).then(argument("action", integer(1, 100))
                .then(argument("fill", integer(0, 100)).then(argument("verify", integer(1, 100)).executes(c -> {
                    var k = CONFIG.client.extra.kitMaker;
                    k.settleTicks = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "settle");
                    k.actionDelayTicks = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "action");
                    k.fillDelayTicks = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "fill");
                    k.placeVerifyTicks = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "verify");
                    c.getSource().getEmbed().title("Kit Maker pace: settle " + k.settleTicks + ", action " + k.actionDelayTicks
                        + ", fill " + k.fillDelayTicks + ", place verify " + k.placeVerifyTicks);
                }))))))
            .then(literal("status").executes(c -> {
                c.getSource().getEmbed().title("Kit Maker status")
                    .description(MODULE.get(KitMaker.class).statusLine() + "\n" + MODULE.get(KitMaker.class).setupLine());
            }))
            .then(literal("panel").executes(c -> {
                boolean posted = DISCORD.openPanel(Panels.KITMAKER);
                c.getSource().getEmbed()
                    .title(posted ? "Kit Maker panel posted to Discord" : "Discord bot not running")
                    .description(posted
                        ? "In Discord: pick the match mode (dropdown), toggle the options, set the template chest + scan settings (modals), then Run."
                        : "Enable the Discord bot to use the interactive kit-maker panel.");
            }));
    }

    /** Set the ACTIVE saved kit's fillMode (per-kit); bundles need a named kit. */
    private static void setFillMode(com.mojang.brigadier.context.CommandContext<CommandContext> c, String mode) {
        var cfg = CONFIG.client.extra.kitMaker;
        String ak = cfg.activeKit == null ? "" : cfg.activeKit.trim();
        if (ak.isEmpty() || ak.equals("__auto") || !cfg.kits.containsKey(ak)) {
            c.getSource().getEmbed().title("No active saved kit")
                .description("Fill mode is per-kit — select or create a saved kit in the dashboard first (a bundle kit needs a named kit).");
            return;
        }
        cfg.kits.get(ak).fillMode = mode;
        com.aquarius.Globals.saveConfigAsync();
        c.getSource().getEmbed().title("Kit '" + ak + "' container: " + (mode.equals("bundle") ? "🎒 bundle" : "shulker"))
            .description(mode.equals("bundle")
                ? "The bot fills an empty bundle in-inventory (no place/break). Keep the kit within one bundle's capacity (≤100%)."
                : "The bot places, fills and breaks a shulker box.");
    }

    private static com.aquarius.util.config.Config.Client.Extra.KitMaker.TemplateSlot activeSlot(com.mojang.brigadier.context.CommandContext<CommandContext> c, int slot) {
        var cfg = CONFIG.client.extra.kitMaker;
        String ak = cfg.activeKit == null ? "" : cfg.activeKit.trim();
        var kd = ak.isEmpty() ? null : cfg.kits.get(ak);
        if (kd == null) { c.getSource().getEmbed().title("Select a saved kit first").description("Bundle contents are stored on a named kit (build one in the dashboard).").errorColor(); return null; }
        var ts = kd.slots.get(String.valueOf(slot));
        if (ts == null || ts.item == null || !(ts.item.replace("minecraft:", "").equals("bundle") || ts.item.endsWith("_bundle"))) {
            c.getSource().getEmbed().title("Slot " + slot + " of kit '" + ak + "' isn't a bundle").description("Put a bundle in that slot in the kit first.").errorColor();
            return null;
        }
        if (ts.bundle == null) ts.bundle = new java.util.ArrayList<>();
        return ts;
    }

    private static String bundleText(com.aquarius.util.config.Config.Client.Extra.KitMaker.TemplateSlot ts) {
        if (ts.bundle.isEmpty()) return "(empty)";
        StringBuilder sb = new StringBuilder();
        for (var b : ts.bundle) sb.append(b.count).append("x ").append(b.item).append('\n');
        return sb.toString();
    }

    /** The container the active kit packages into: "bundle" for a bundle kit, else "shulker". */
    private static String activeContainer() {
        var cfg = CONFIG.client.extra.kitMaker;
        String ak = cfg.activeKit == null ? "" : cfg.activeKit.trim();
        if (!ak.isEmpty() && !ak.equals("__auto")) {
            var kd = cfg.kits.get(ak);
            if (kd != null && "bundle".equalsIgnoreCase(kd.fillMode)) return "bundle";
        }
        return "shulker";
    }

    @Override
    public void defaultEmbed(Embed embed) {
        var cfg = CONFIG.client.extra.kitMaker;
        var module = MODULE.get(KitMaker.class);
        embed
            .primaryColor()
            .addField("Enabled", toggleStr(cfg.enabled))
            .addField("State", module.statusLine())
            .addField("Container", activeContainer().equals("bundle") ? "🎒 bundle (in-inventory fill)" : "shulker (place + fill + break)")
            .addField("Template", (cfg.templateChestX == 0 && cfg.templateChestY == 0 && cfg.templateChestZ == 0)
                ? "auto-detect nearest placed shulker"
                : "(" + cfg.templateChestX + ", " + cfg.templateChestY + ", " + cfg.templateChestZ + ")")
            .addField("Scan", "radius " + cfg.scanRadius + ", floor -" + cfg.floorBandDown + "/+" + cfg.floorBandUp)
            .addField("Match", cfg.matchMode + (cfg.matchMode == MatchMode.Smart && cfg.ignoreEnchantLevels ? " (ignore enchant levels)" : ""))
            .addField("Max kits", cfg.maxKits == 0 ? "unlimited" : String.valueOf(cfg.maxKits))
            .addField("Partial kits", toggleStr(cfg.allowPartial))
            .addField("Safety", "player-pause " + toggleStr(cfg.pauseOnPlayer) + " (" + (int) cfg.playerPauseRange + "b)")
            .addField("Auto-dc", toggleStr(cfg.autoDisconnect))
            .addField("Pace", (cfg.fastPace ? "fast (bursts in the click budget)" : "fixed") + ": settle " + cfg.settleTicks
                + ", action " + cfg.actionDelayTicks + ", fill " + cfg.fillDelayTicks + ", place verify " + cfg.placeVerifyTicks);
    }
}
