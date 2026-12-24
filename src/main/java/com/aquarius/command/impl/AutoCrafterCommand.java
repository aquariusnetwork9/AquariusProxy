package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.discord.Embed;
import com.aquarius.feature.autocraft.CraftRecipe;
import com.aquarius.feature.autocraft.RecipeBook;
import com.aquarius.module.impl.AutoCrafter;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.util.List;
import java.util.Locale;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

public class AutoCrafterCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("autocraft")
            .category(CommandCategory.MODULE)
            .aliases("autocrafter", "craft")
            .description("""
                Crafts items up to a target count using every 1.21.4 crafting recipe. Uses the inventory 2x2 grid when it can,
                a crafting table otherwise (finds one nearby, or places a carried one). Crafts missing intermediates
                (logs -> planks -> sticks), pulls ingredients from nearby chests, and sizes every batch so nothing overflows.
                Output to the inventory, a chest, or shulker boxes placed, filled and stored in that chest.
                """)
            .usageLines(
                "on/off",
                "add <item> <count>  (craft until there are <count>)",
                "add banner <design> <count>  /  add shield <design> <count>  (designs: .banner)",
                "del banner <design>  /  del shield <design>  /  del <exact key from list>",
                "add firework <design> <count>  (designs: .firework)",
                "add map <count>  /  add book <count>  /  add tipped <count>  (copies the carried filled map / written book / lingering potion)",
                "add dyed <leather_item> <dye+dye+...> <count>",
                "add pot <back> <left> <right> <front> <count>  (brick or sherd names)",
                "add trim <armor> <pattern> <material> <count>  (smithing table)",
                "add mapzoom  /  add maplock  (one-shot, cartography table, carried map)",
                "add potion <effect> [splash|lingering] <count>  (brewing stand; e.g. add potion strong_harming splash 6)",
                "potions  (brewable effects and their ingredients)",
                "add repair <item|all>  (one-shot: combine damaged unenchanted copies in the grid)",
                "add recolor <color> [count|all]  (one-shot: dye shulker boxes of other colours; contents and names are kept)",
                "stations on/off  (use stonecutter + smithing recipes, e.g. netherite gear, stone slabs)",
                "del <item>",
                "clear",
                "list",
                "keep <item> <count>  (never use an ingredient below this; 0 removes)",
                "output <inventory|chest|shulker>",
                "outputpos <x> <y> <z>",
                "outputpos here  (the chest nearest the bot)",
                "sources on/off  (pull ingredients from containers in range)",
                "radius <n>",
                "reserve <slots>  (inventory slots kept free)",
                "recursive on/off  (craft missing intermediates)",
                "flight <1-3>  (firework rocket duration)",
                "table on/off  (place a carried crafting table if none is nearby)",
                "pace <click> <settle> <action>",
                "fast on/off  (bursts inside the inventory click budget, waits end when the server answers)",
                "recheck <seconds>  (0 = stop when targets are met)",
                "recipes <item>",
                "plan <item> <count>  (dry run from the inventory)",
                "status"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("autocraft")
            .then(argument("toggle", toggle()).executes(c -> {
                cfg().enabled = getToggle(c, "toggle");
                MODULE.get(AutoCrafter.class).syncEnabledFromConfig();
                c.getSource().getEmbed().title("AutoCrafter " + toggleStrCaps(cfg().enabled));
            }))
            .then(literal("add").then(literal("banner").then(argument("name", word()).then(argument("count", integer(1)).executes(c -> { addDesign(c, "banner"); })))))
            .then(literal("add").then(literal("shield").then(argument("name", word()).then(argument("count", integer(1)).executes(c -> { addDesign(c, "shield"); })))))
            .then(literal("add").then(literal("firework").then(argument("name", word()).then(argument("count", integer(1)).executes(c -> {
                String name = getString(c, "name").toLowerCase(Locale.ROOT);
                if (!cfg().fireworkDesigns.containsKey(name)) { c.getSource().getEmbed().title("No firework design " + name).description("Save one with .firework save").errorColor(); return; }
                cfg().targets.put("firework:" + name, getInteger(c, "count"));
                c.getSource().getEmbed().title("Target: firework " + name + " x" + getInteger(c, "count"));
            })))))
            .then(literal("add").then(literal("trim").then(argument("armor", word()).then(argument("pattern", word()).then(argument("material", word()).then(argument("count", integer(1)).executes(c -> {
                String armor = norm(getString(c, "armor"));
                String pat = norm(getString(c, "pattern")).replace("_armor_trim_smithing_template", "");
                String mat = norm(getString(c, "material"));
                for (var e : AutoCrafter.TRIM_MATERIAL_ITEM.entrySet()) if (e.getValue().equals(mat)) mat = e.getKey();
                if (!(armor.endsWith("_helmet") || armor.endsWith("_chestplate") || armor.endsWith("_leggings") || armor.endsWith("_boots"))) { c.getSource().getEmbed().title("Trims go on helmets, chestplates, leggings or boots").errorColor(); return; }
                if (!AutoCrafter.TRIM_PATTERNS.contains(pat)) { c.getSource().getEmbed().title("Unknown trim pattern " + pat).description(String.join(", ", AutoCrafter.TRIM_PATTERNS)).errorColor(); return; }
                if (!AutoCrafter.TRIM_MATERIAL_ITEM.containsKey(mat)) { c.getSource().getEmbed().title("Unknown trim material " + mat).description(String.join(", ", AutoCrafter.TRIM_MATERIAL_ITEM.keySet())).errorColor(); return; }
                String key = "trim:" + armor + ":" + pat + ":" + mat;
                cfg().targets.put(key, getInteger(c, "count"));
                c.getSource().getEmbed().title("Target: " + key + " x" + getInteger(c, "count"));
            })))))))
            .then(literal("add").then(literal("potion").then(argument("effect", word()).then(argument("count", integer(1)).executes(c -> { addPotion(c, "potion"); })))))
            .then(literal("add").then(literal("potion").then(argument("effect", word()).then(argument("form", word()).then(argument("count", integer(1)).executes(c -> { addPotion(c, getString(c, "form").toLowerCase()); }))))))
            .then(literal("potions").executes(c -> {
                StringBuilder sb = new StringBuilder();
                com.aquarius.feature.autocraft.Brewing.brewableList().forEach((k, v) -> sb.append('`').append(k).append("`: ").append(v.replace("_", " ")).append('\n'));
                c.getSource().getEmbed().title("Brewable potions (water bottle first)").description(sb.toString().trim());
            }))
            .then(literal("add").then(literal("repair").then(argument("item", word()).executes(c -> {
                String it = norm(getString(c, "item"));
                var d = com.aquarius.mc.item.ItemRegistry.REGISTRY.get(it);
                if (!it.equals("all") && (d == null || d.components().get(org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes.MAX_DAMAGE) == null)) { c.getSource().getEmbed().title(it + " has no durability").errorColor(); return; }
                cfg().targets.put("repair:" + it, 1);
                c.getSource().getEmbed().title("One-shot: repair " + it).description("Combines damaged, unenchanted copies in the crafting grid (enchanted, trimmed, renamed or dyed items are never used), then puts them back where they came from.");
            }))))
            .then(literal("add").then(literal("recolor")
                .then(argument("color", word()).executes(c -> { addRecolor(c, 100000); })
                    .then(literal("all").executes(c -> { addRecolor(c, 100000); }))
                    .then(argument("count", integer(1)).executes(c -> { addRecolor(c, getInteger(c, "count")); })))))
            .then(literal("add").then(literal("mapzoom").executes(c -> { addOneShot(c, "mapzoom"); })))
            .then(literal("add").then(literal("maplock").executes(c -> { addOneShot(c, "maplock"); })))
            .then(literal("stations").then(argument("toggle", toggle()).executes(c -> {
                cfg().stations = getToggle(c, "toggle");
                com.aquarius.feature.autocraft.CraftPlanner.stations = cfg().stations;
                c.getSource().getEmbed().title("Stonecutter/smithing recipes " + toggleStrCaps(cfg().stations));
            })))
            .then(literal("add").then(literal("map").then(argument("count", integer(1)).executes(c -> { addHeld(c, "map", "a filled map"); }))))
            .then(literal("add").then(literal("book").then(argument("count", integer(1)).executes(c -> { addHeld(c, "book", "a written book"); }))))
            .then(literal("add").then(literal("tipped").then(argument("count", integer(1)).executes(c -> { addHeld(c, "tipped", "a lingering potion"); }))))
            .then(literal("add").then(literal("dyed").then(argument("armor", word()).then(argument("dyes", word()).then(argument("count", integer(1)).executes(c -> {
                String armor = norm(getString(c, "armor"));
                if (!armor.startsWith("leather_") && !armor.equals("wolf_armor")) { c.getSource().getEmbed().title("Only leather armor (and wolf armor) can be dyed").errorColor(); return; }
                try {
                    StringBuilder d = new StringBuilder();
                    for (String x : getString(c, "dyes").split("[,+]")) {
                        if (d.length() > 0) d.append(',');
                        d.append(com.aquarius.feature.autocraft.BannerDesign.COLORS.get(com.aquarius.feature.autocraft.Specials.colorIndex(x)));
                    }
                    String key = "dyed:" + armor + ":" + d;
                    cfg().targets.put(key, getInteger(c, "count"));
                    c.getSource().getEmbed().title("Target: " + key + " x" + getInteger(c, "count"))
                        .description(String.format("color #%06X", com.aquarius.feature.autocraft.Specials.leatherColor(java.util.List.of(d.toString().split(",")))));
                } catch (Exception ex) { c.getSource().getEmbed().title("Bad dyes").description(ex.getMessage()).errorColor(); }
            }))))))
            .then(literal("add").then(literal("pot").then(argument("back", word()).then(argument("left", word()).then(argument("right", word()).then(argument("front", word()).then(argument("count", integer(1)).executes(c -> {
                try {
                    String key = "pot:" + com.aquarius.feature.autocraft.Specials.potItem(getString(c, "back")) + "," + com.aquarius.feature.autocraft.Specials.potItem(getString(c, "left"))
                        + "," + com.aquarius.feature.autocraft.Specials.potItem(getString(c, "right")) + "," + com.aquarius.feature.autocraft.Specials.potItem(getString(c, "front"));
                    cfg().targets.put(key, getInteger(c, "count"));
                    c.getSource().getEmbed().title("Target: " + key + " x" + getInteger(c, "count"));
                } catch (Exception ex) { c.getSource().getEmbed().title("Bad sherd").description(ex.getMessage()).errorColor(); }
            }))))))))
            .then(literal("del").then(argument("key", com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(c -> {
                String k = getString(c, "key").trim();
                boolean had = cfg().targets.remove(k) != null;
                c.getSource().getEmbed().title(had ? "Removed " + k : k + " wasn't a target").description(had ? "" : "Use the exact name from .autocraft list");
            })))
            .then(literal("del").then(literal("banner").then(argument("name", word()).executes(c -> { delDesign(c, "banner"); }))))
            .then(literal("del").then(literal("shield").then(argument("name", word()).executes(c -> { delDesign(c, "shield"); }))))
            .then(literal("add").then(argument("item", word()).then(argument("count", integer(1)).executes(c -> {
                String item = norm(getString(c, "item"));
                if (item.startsWith("banner:") || item.startsWith("shield:")) {
                    String dn = item.substring(item.indexOf(':') + 1);
                    if (!cfg().bannerDesigns.containsKey(dn)) {
                        c.getSource().getEmbed().title("No banner design named " + dn).description("Save one with .banner save " + dn + " <design>").errorColor();
                        return;
                    }
                } else if (!RecipeBook.craftable(item)) {
                    c.getSource().getEmbed().title("No crafting recipe makes " + item).errorColor();
                    return;
                }
                cfg().targets.put(item, getInteger(c, "count"));
                c.getSource().getEmbed().title("Target: " + item + " x" + getInteger(c, "count"));
            }))))
            .then(literal("del").then(argument("item", word()).executes(c -> {
                String item = norm(getString(c, "item"));
                boolean had = cfg().targets.remove(item) != null;
                c.getSource().getEmbed().title(had ? "Removed " + item : item + " wasn't a target");
            })))
            .then(literal("clear").executes(c -> {
                cfg().targets.clear();
                c.getSource().getEmbed().title("Targets cleared");
            }))
            .then(literal("list").executes(c -> {
                StringBuilder sb = new StringBuilder();
                cfg().targets.forEach((k, v) -> sb.append(k).append(" x").append(v).append('\n'));
                c.getSource().getEmbed().title("AutoCrafter targets").description(sb.isEmpty() ? "(none)" : sb.toString());
            }))
            .then(literal("keep").then(argument("item", word()).then(argument("count", integer(0)).executes(c -> {
                String item = norm(getString(c, "item"));
                int n = getInteger(c, "count");
                if (n == 0) cfg().keep.remove(item); else cfg().keep.put(item, n);
                c.getSource().getEmbed().title(n == 0 ? "No floor for " + item : "Keep at least " + n + " " + item);
            }))))
            .then(literal("output").then(argument("mode", word()).executes(c -> {
                String m = getString(c, "mode").toLowerCase(Locale.ROOT);
                if (!List.of("inventory", "chest", "shulker").contains(m)) {
                    c.getSource().getEmbed().title("Output must be inventory, chest or shulker").errorColor();
                    return;
                }
                cfg().output = m;
                c.getSource().getEmbed().title("Output: " + m)
                    .description(m.equals("inventory") || cfg().outputSet ? "" : "Set the chest with .autocraft outputpos");
            })))
            .then(literal("outputpos")
                .then(literal("here").executes(c -> {
                    var pf = new int[]{(int) Math.floor(CACHE.getPlayerCache().getX()), (int) Math.floor(CACHE.getPlayerCache().getY()), (int) Math.floor(CACHE.getPlayerCache().getZ())};
                    int[] best = null;
                    double bd = 1e9;
                    for (int dx = -5; dx <= 5; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -5; dz <= 5; dz++) {
                        String n = com.aquarius.feature.player.World.getBlock(pf[0] + dx, pf[1] + dy, pf[2] + dz).name();
                        if (!n.equals("chest") && !n.equals("trapped_chest") && !n.equals("barrel")) continue;
                        double d = dx * dx + dy * dy + dz * dz;
                        if (d < bd) { bd = d; best = new int[]{pf[0] + dx, pf[1] + dy, pf[2] + dz}; }
                    }
                    if (best == null) { c.getSource().getEmbed().title("No chest within 5 blocks").errorColor(); return; }
                    cfg().outputX = best[0]; cfg().outputY = best[1]; cfg().outputZ = best[2]; cfg().outputSet = true;
                    c.getSource().getEmbed().title("Output chest: " + best[0] + " " + best[1] + " " + best[2]);
                }))
                .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer()).executes(c -> {
                    cfg().outputX = getInteger(c, "x"); cfg().outputY = getInteger(c, "y"); cfg().outputZ = getInteger(c, "z"); cfg().outputSet = true;
                    c.getSource().getEmbed().title("Output chest: " + cfg().outputX + " " + cfg().outputY + " " + cfg().outputZ);
                })))))
            .then(literal("sources").then(argument("toggle", toggle()).executes(c -> {
                cfg().useSources = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Pull from nearby containers " + toggleStrCaps(cfg().useSources));
            })))
            .then(literal("radius").then(argument("n", integer(1, 32)).executes(c -> {
                cfg().scanRadius = getInteger(c, "n");
                c.getSource().getEmbed().title("Scan radius " + cfg().scanRadius);
            })))
            .then(literal("reserve").then(argument("n", integer(0, 30)).executes(c -> {
                cfg().reserveSlots = getInteger(c, "n");
                c.getSource().getEmbed().title("Keep " + cfg().reserveSlots + " inventory slots free");
            })))
            .then(literal("recursive").then(argument("toggle", toggle()).executes(c -> {
                cfg().recursive = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Craft intermediates " + toggleStrCaps(cfg().recursive));
            })))
            .then(literal("flight").then(argument("n", integer(1, 3)).executes(c -> {
                cfg().fireworkFlight = getInteger(c, "n");
                c.getSource().getEmbed().title("Firework flight duration " + cfg().fireworkFlight);
            })))
            .then(literal("table").then(argument("toggle", toggle()).executes(c -> {
                cfg().placeTable = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Place a carried crafting table " + toggleStrCaps(cfg().placeTable));
            })))
            .then(literal("pace").then(argument("click", integer(0)).then(argument("settle", integer(1)).then(argument("action", integer(1)).executes(c -> {
                cfg().clickDelayTicks = getInteger(c, "click");
                cfg().settleTicks = getInteger(c, "settle");
                cfg().actionDelayTicks = getInteger(c, "action");
                c.getSource().getEmbed().title("Pace: click " + cfg().clickDelayTicks + ", settle " + cfg().settleTicks + ", action " + cfg().actionDelayTicks);
            })))))
            .then(literal("fast").then(argument("toggle", toggle()).executes(c -> {
                cfg().fastPace = getToggle(c, "toggle");
                c.getSource().getEmbed().title("Fast pace " + toggleStrCaps(cfg().fastPace))
                    .description(cfg().fastPace ? "Clicks go out in bursts inside the inventory click budget; waits end when the server answers."
                        : "One click every " + cfg().clickDelayTicks + " tick(s), fixed settle waits.");
            })))
            .then(literal("recheck").then(argument("s", integer(0)).executes(c -> {
                cfg().recheckSeconds = getInteger(c, "s");
                c.getSource().getEmbed().title(cfg().recheckSeconds == 0 ? "Stop when targets are met" : "Recheck every " + cfg().recheckSeconds + "s");
            })))
            .then(literal("debug").then(argument("toggle", toggle()).executes(c -> {
                cfg().debug = getToggle(c, "toggle");
                c.getSource().getEmbed().title("AutoCrafter debug " + toggleStrCaps(cfg().debug));
            })))
            .then(literal("recipes").then(argument("item", word()).executes(c -> {
                String item = norm(getString(c, "item"));
                StringBuilder sb = new StringBuilder();
                for (CraftRecipe r : RecipeBook.forOutput(item)) {
                    sb.append(r.id()).append(": ").append(r.count()).append("x, ").append(r.fits2x2() ? "2x2" : "3x3").append(", ");
                    for (int i = 0; i < r.ings().size(); i++) {
                        List<String> o = r.ings().get(i);
                        sb.append(r.uses(i)).append("x ").append(o.size() > 3 ? o.get(0) + " (+" + (o.size() - 1) + ")" : String.join("/", o)).append(i + 1 < r.ings().size() ? ", " : "");
                    }
                    sb.append('\n');
                }
                c.getSource().getEmbed().title("Recipes for " + item).description(sb.isEmpty() ? "(none)" : sb.toString());
            })))
            .then(literal("plan").then(argument("item", word()).then(argument("count", integer(1)).executes(c -> {
                String item = norm(getString(c, "item"));
                c.getSource().getEmbed().title("Plan: " + item + " x" + getInteger(c, "count"))
                    .description(MODULE.get(AutoCrafter.class).dryRun(item, getInteger(c, "count")));
            }))))
            .then(literal("status").executes(c -> {
                c.getSource().getEmbed().title("AutoCrafter").description(MODULE.get(AutoCrafter.class).statusLine()
                    + "\nPace: " + (cfg().fastPace ? "fast (bursts in the click budget)" : "fixed") + ", click " + cfg().clickDelayTicks
                    + ", settle " + cfg().settleTicks + ", action " + cfg().actionDelayTicks);
            }));
    }

    private static com.aquarius.util.config.Config.Client.Extra.AutoCrafter cfg() { return CONFIG.client.extra.autoCrafter; }

    private static void addDesign(com.mojang.brigadier.context.CommandContext<CommandContext> c, String kind) {
        String name = getString(c, "name").toLowerCase(Locale.ROOT);
        if (!cfg().bannerDesigns.containsKey(name)) {
            c.getSource().getEmbed().title("No banner design named " + name).description("Save one with .banner save " + name + " <design>").errorColor();
            return;
        }
        cfg().targets.put(kind + ":" + name, getInteger(c, "count"));
        c.getSource().getEmbed().title("Target: " + kind + " " + name + " x" + getInteger(c, "count"));
    }

    private static void addRecolor(com.mojang.brigadier.context.CommandContext<CommandContext> c, int count) {
        String color = getString(c, "color").toLowerCase(Locale.ROOT);
        if (!com.aquarius.feature.autocraft.BannerDesign.COLORS.contains(color)) {
            c.getSource().getEmbed().title("Unknown colour: " + color).description(String.join(", ", com.aquarius.feature.autocraft.BannerDesign.COLORS)).errorColor();
            return;
        }
        cfg().targets.put("recolor:" + color, count);
        c.getSource().getEmbed().title("One-shot: recolour " + (count >= 100000 ? "every" : String.valueOf(count)) + " shulker box" + (count == 1 ? "" : "es") + " " + color)
            .description("Takes shulker boxes of other colours from the source chests, dyes them " + color + " in the crafting grid (contents and names stay), and puts them in the output chest - or back where they came from when output is inventory.");
    }

    private static void addHeld(com.mojang.brigadier.context.CommandContext<CommandContext> c, String kind, String what) {
        String key = MODULE.get(AutoCrafter.class).heldKey(kind);
        if (key == null) { c.getSource().getEmbed().title("Hold or carry " + what + " to copy").errorColor(); return; }
        cfg().targets.put(key, getInteger(c, "count"));
        c.getSource().getEmbed().title("Target: " + key + " x" + getInteger(c, "count"));
    }

    private static void addOneShot(com.mojang.brigadier.context.CommandContext<CommandContext> c, String kind) {
        String key = MODULE.get(AutoCrafter.class).heldKey("map");
        if (key == null) { c.getSource().getEmbed().title("Carry the filled map first").errorColor(); return; }
        key = kind + ":" + key.substring(4);
        cfg().targets.put(key, 1);
        c.getSource().getEmbed().title("One-shot: " + key).description(kind.equals("mapzoom") ? "Zooms the map out one level (uses 1 paper) at a cartography table." : "Locks the map (uses 1 glass pane) at a cartography table.");
    }

    private static void delDesign(com.mojang.brigadier.context.CommandContext<CommandContext> c, String kind) {
        String name = getString(c, "name").toLowerCase(Locale.ROOT);
        boolean had = cfg().targets.remove(kind + ":" + name) != null;
        c.getSource().getEmbed().title(had ? "Removed " + kind + " " + name : kind + " " + name + " wasn't a target");
    }

    private static String norm(String s) {
        s = s.toLowerCase(Locale.ROOT);
        return s.startsWith("minecraft:") ? s.substring(10) : s;
    }

    @Override
    public void defaultEmbed(Embed embed) {
        var cfg = CONFIG.client.extra.autoCrafter;
        StringBuilder t = new StringBuilder();
        cfg.targets.forEach((k, v) -> t.append(k).append(" x").append(v).append(' '));
        embed.primaryColor()
            .addField("Enabled", toggleStr(cfg.enabled))
            .addField("State", MODULE.get(AutoCrafter.class).statusLine())
            .addField("Targets", t.isEmpty() ? "(none)" : t.toString())
            .addField("Output", cfg.output + (cfg.outputSet ? " @ " + cfg.outputX + " " + cfg.outputY + " " + cfg.outputZ : ""))
            .addField("Sources", toggleStr(cfg.useSources) + " (radius " + cfg.scanRadius + ")")
            .addField("Reserve", cfg.reserveSlots + " slots")
            .addField("Intermediates", toggleStr(cfg.recursive));
    }

    private static void addPotion(com.mojang.brigadier.context.CommandContext<CommandContext> c, String form) {
        if (form.equals("normal") || form.equals("drink") || form.equals("drinkable")) form = "potion";
        String eff = com.aquarius.feature.autocraft.Brewing.normalize(getString(c, "effect"));
        if (!com.aquarius.feature.autocraft.Brewing.FORMS.contains(form)) { c.getSource().getEmbed().title("Form must be splash or lingering (or leave it out)").errorColor(); return; }
        if (!com.aquarius.feature.autocraft.Brewing.brewable(eff)) { c.getSource().getEmbed().title("Can't brew " + eff).description("See `autocraft potions` for the list.").errorColor(); return; }
        String key = "potion:" + form + ":" + eff;
        cfg().targets.put(key, getInteger(c, "count"));
        c.getSource().getEmbed().title("Target: " + key + " x" + getInteger(c, "count"));
    }
}
