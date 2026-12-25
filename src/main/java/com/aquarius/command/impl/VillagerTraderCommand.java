package com.aquarius.command.impl;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.aquarius.Proxy;
import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.command.brigadier.CustomStringArgumentType;
import com.aquarius.discord.Panels;
import com.aquarius.feature.player.World;
import com.aquarius.feature.trader.BookSigns;
import com.aquarius.module.impl.VillagerTrader;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.Trade;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.TradeGroup;

import java.util.List;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.DISCORD;
import static com.aquarius.Globals.MODULE;
import static com.aquarius.command.brigadier.BlockPosArgument.blockPos;
import static com.aquarius.command.brigadier.BlockPosArgument.getBlockPos;
import static com.aquarius.command.brigadier.CustomStringArgumentType.wordWithChars;
import static com.aquarius.command.brigadier.ItemArgument.getItem;
import static com.aquarius.command.brigadier.ItemArgument.item;
import static com.aquarius.command.brigadier.RegistryDataArgument.enchantment;
import static com.aquarius.command.brigadier.RegistryDataArgument.getEnchantment;
import static com.aquarius.command.brigadier.TimeArgument.time;
import static com.aquarius.command.brigadier.ToggleArgumentType.getToggle;
import static com.aquarius.command.brigadier.ToggleArgumentType.toggle;
import static com.aquarius.module.impl.VillagerTrader.VillagerProfession;

public class VillagerTraderCommand extends Command {
    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("trader")
            .category(CommandCategory.MODULE)
            .description("""
              Automatically restocks, trades with villagers, and stores the bought items.

              Multiple trades can be configured, each for different villager professions and items.

              See `set help` for additional commands that modify trade settings, like enchantments, post trade storage modes, and restock amounts.

              `signs` -> label chests with enchantment signs ("Mending", "Feather Falling 4", "Blast Prot 4") and the
              trader puts each book in the chest its sign is on. No level on the sign means the highest level.

              `waitForInteractTimeout` -> timeout for server interactions like opening villager trade window
              """)
            .usageLines(
                "on/off",
                "add <id> <profession> <inputItem1> <outputItem> <inputItem1ChestPos> <outputChestPos>",
                "add <id> <profession> <inputItem1> <inputItem2> <outputItem> <inputItem1ChestPos> <inputItem2ChestPos> <outputChestPos>",
                "del <id>",
                "clear",
                "list",
                "set help",
                "set <id> group <groupId|none>  (share a group's supply profile; none = ungroup)",
                "set <id> cycleCooldown <0-1200s>  (wait after this trade's sweep so its villagers restock; inherited from the group if grouped)",
                "set <id> priceControl on/off  (on by default: buy only at the normal price, and only as many as keep it there; off = buy everything on offer)",
                "group add <id>  /  group del <id>  /  group list",
                "group <id> <field> <value>  (shared supply: chests, restock, carry caps, postTradeStore, overflowChest, minEmeralds, cycleCooldown, on/off)",
                "signs  (list the enchantment signs on chests around the bot, nothing is changed)",
                "signs apply [row]  (use each sign's chest as the output for that book; adds the trades that are missing)",
                "targeting on/off  (only revisit villagers known to offer a configured trade; skip useless ones)",
                "rescan  (forget learned villager offers and re-learn the hall)",
                "villagers  (how many villagers are known / skipped)",
                "cycleCooldown <seconds>  (0-1200; idle this long after a full sweep so villagers can restock; 0 = no wait)",
                "waitForInteractTimeout <ticks>",
                "logTradeStatusToDiscord on/off",
                "panel  (post an interactive trader panel to Discord: toggle trades + timeout modal + run)",
                "price status [id]  (what each villager asks now, its normal price, and how many can be bought without raising it)"
            )
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("trader")
            .then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerTrader.enabled = getToggle(c, "toggle");
                MODULE.get(VillagerTrader.class).syncEnabledFromConfig();
                c.getSource().getEmbed()
                    .title("Villager Trader " + toggleStrCaps(CONFIG.client.extra.villagerTrader.enabled));
            }))
            .then(literal("add").then(argument("id", wordWithChars())
                .then(argument("profession", enumStrings(VillagerProfession.values())).then(argument("inputItem1", item()).then(argument("buyItem", item()).then(argument("inputItem1Pos", blockPos()).then(argument("storeChestPos", blockPos()).executes(c -> {
                    var id = getString(c, "id");
                    var profession = VillagerProfession.valueOf(getString(c, "profession").toUpperCase());
                    var inputItem1 = getItem(c, "inputItem1");
                    var buyItem = getItem(c, "buyItem");
                    var inputItem1Pos = getBlockPos(c, "inputItem1Pos");
                    if (World.isChunkLoadedBlockPos(inputItem1Pos.x(), inputItem1Pos.z())) {
                        var input1ChestBlock = World.getBlock(inputItem1Pos);
                        c.getSource().getEmbed()
                            .addField("Block At Input 1 Pos", input1ChestBlock.name());
                    }
                    var storeChestPos = getBlockPos(c, "storeChestPos");
                    if (World.isChunkLoadedBlockPos(storeChestPos.x(), storeChestPos.z())) {
                        var storeChestBlock = World.getBlock(storeChestPos);
                        c.getSource().getEmbed()
                            .addField("Block At Output Pos", storeChestBlock.name());
                    }
                    var trade = new Trade();
                    trade.villagerProfession = profession;
                    trade.inputItem1 = inputItem1.name();
                    trade.outputItem = buyItem.name();
                    trade.inputItem1Chest = inputItem1Pos;
                    trade.outputChest = storeChestPos;
                    inEventLoop(() -> {
                        CONFIG.client.extra.villagerTrader.trades.put(id, trade);
                        MODULE.get(VillagerTrader.class).onTradeListChange();
                    });
                    c.getSource().getEmbed()
                        .title("Trade Added")
                        .description(printTrade(id, trade));
                }))))))
                .then(argument("profession", enumStrings(VillagerProfession.values())).then(argument("inputItem1", item()).then(argument("inputItem2", item()).then(argument("buyItem", item()).then(argument("inputItem1Pos", blockPos()).then(argument("inputItem2Pos", blockPos()).then(argument("storeChestPos", blockPos()).executes(c -> {
                    var id = getString(c, "id");
                    var profession = VillagerProfession.valueOf(getString(c, "profession").toUpperCase());
                    var inputItem1 = getItem(c, "inputItem1");
                    var inputItem2 = getItem(c, "inputItem2");
                    var buyItem = getItem(c, "buyItem");
                    var inputItem1Pos = getBlockPos(c, "inputItem1Pos");
                    if (World.isChunkLoadedBlockPos(inputItem1Pos.x(), inputItem1Pos.z())) {
                        var input1ChestBlock = World.getBlock(inputItem1Pos);
                        c.getSource().getEmbed()
                            .addField("Block At Input 1 Pos", input1ChestBlock.name());
                    }
                    var inputItem2Pos = getBlockPos(c, "inputItem2Pos");
                    if (World.isChunkLoadedBlockPos(inputItem2Pos.x(), inputItem2Pos.z())) {
                        var input2ChestBlock = World.getBlock(inputItem2Pos);
                        c.getSource().getEmbed()
                            .addField("Block At Input 2 Pos", input2ChestBlock.name());
                    }
                    var storeChestPos = getBlockPos(c, "storeChestPos");
                    if (World.isChunkLoadedBlockPos(storeChestPos.x(), storeChestPos.z())) {
                        var storeChestBlock = World.getBlock(storeChestPos);
                        c.getSource().getEmbed()
                            .addField("Block At Output Pos", storeChestBlock.name());
                    }
                    var trade = new Trade();
                    trade.villagerProfession = profession;
                    trade.inputItem1 = inputItem1.name();
                    trade.inputItem2 = inputItem2.name();
                    trade.outputItem = buyItem.name();
                    trade.inputItem1Chest = inputItem1Pos;
                    trade.inputItem2Chest = inputItem2Pos;
                    trade.outputChest = storeChestPos;
                    inEventLoop(() -> {
                        CONFIG.client.extra.villagerTrader.trades.put(id, trade);
                        MODULE.get(VillagerTrader.class).onTradeListChange();
                    });
                    c.getSource().getEmbed()
                        .title("Trade Added")
                        .description(printTrade(id, trade));
                }))))))))))
            .then(literal("set")
                .then(literal("help").executes(c -> {
                    List<String> setCommands = List.of(
                        "set <id> on/off",
                        "set <id> profession <profession>",
                        "set <id> inputItem1 <item>",
                        "set <id> inputItem2 <item>",
                        "set <id> outputItem <item>",
                        "set <id> inputItem1Chest <x> <y> <z>",
                        "set <id> inputItem2Chest <x> <y> <z>",
                        "set <id> outputChest <x> <y> <z>",
                        "set <id> maxInput1PerTrade <count>",
                        "set <id> maxInput2PerTrade <count>",
                        "set <id> inputItem1RestockStacks <count>",
                        "set <id> inputItem2RestockStacks <count>",
                        "set <id> inputItem1RestockCountThreshold <count>",
                        "set <id> inputItem2RestockCountThreshold <count>",
                        "set <id> outputItemStoreCountThreshold <count>",
                        "set <id> inputItem1MaxCarryStacks <count>  (0 = no cap)",
                        "set <id> inputItem2MaxCarryStacks <count>  (0 = no cap; default 2)",
                        "set <id> group <groupId|none>  (inherit a group's shared supply profile)",
                        "set <id> cycleCooldown <0-1200>  (seconds to idle after this trade's sweep; ignored while grouped)",
                        "set <id> priceControl on/off  (on by default)",
                        "set <id> outputEnchants add <enchantment> <level>",
                        "set <id> outputEnchants del <enchantment>",
                        "set <id> outputEnchants clear",
                        "set <id> outputEnchants list",
                        "set <id> postTradeStore <none/to_restock/to_overflow>",
                        "set <id> overflowChest <x> <y> <z>"
                    );
                    c.getSource().getEmbed()
                        .title("Trade Settings")
                        .description(setCommands.stream().map(a -> "`" + a + "`").reduce((a, b) -> a + "\n" + b).orElse(""));
                    c.getSource().getData().put("list", true);
                }))
                .then(argument("id", wordWithChars())
                    .then(argument("tradeToggle", toggle()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.enabled = getToggle(c, "tradeToggle");
                        c.getSource().getEmbed()
                            .title("Trade " + toggleStrCaps(trade.enabled))
                            .description(printTrade(id, trade));
                        inEventLoop(() -> {
                            MODULE.get(VillagerTrader.class).onTradeListChange();
                        });
                        return OK;
                    }))
                    .then(literal("inputItem1").then(argument("inputItem1", item()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var inputItem1 = getItem(c, "inputItem1");
                        trade.inputItem1 = inputItem1.name();
                        c.getSource().getEmbed()
                            .title("Input Item 1 Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("profession").then(argument("profession", enumStrings(VillagerProfession.values())).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.villagerProfession = VillagerProfession.valueOf(getString(c, "profession").toUpperCase());
                        c.getSource().getEmbed()
                            .title("Profession Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem2").then(argument("inputItem2", item()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var inputItem2 = getItem(c, "inputItem2");
                        trade.inputItem2 = inputItem2.name();
                        c.getSource().getEmbed()
                            .title("Input Item 2 Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("outputItem").then(argument("outputItem", item()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var outputItem = getItem(c, "outputItem");
                        trade.outputItem = outputItem.name();
                        c.getSource().getEmbed()
                            .title("Output Item Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem1Chest").then(argument("inputItem1Chest", blockPos()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var inputItem1Chest = getBlockPos(c, "inputItem1Chest");
                        if (World.isChunkLoadedBlockPos(inputItem1Chest.x(), inputItem1Chest.z())) {
                            var input1ChestBlock = World.getBlock(inputItem1Chest);
                            c.getSource().getEmbed()
                                .addField("Block At Input 1 Pos", input1ChestBlock.name());
                        }
                        trade.inputItem1Chest = inputItem1Chest;
                        c.getSource().getEmbed()
                            .title("Input Item 1 Chest Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem2Chest").then(argument("inputItem2Chest", blockPos()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var inputItem2Chest = getBlockPos(c, "inputItem2Chest");
                        if (World.isChunkLoadedBlockPos(inputItem2Chest.x(), inputItem2Chest.z())) {
                            var input1ChestBlock = World.getBlock(inputItem2Chest);
                            c.getSource().getEmbed()
                                .addField("Block At Input 2 Pos", input1ChestBlock.name());
                        }
                        trade.inputItem2Chest = inputItem2Chest;
                        c.getSource().getEmbed()
                            .title("Input Item 2 Chest Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("outputChest").then(argument("outputChest", blockPos()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var outputChest = getBlockPos(c, "outputChest");
                        if (World.isChunkLoadedBlockPos(outputChest.x(), outputChest.z())) {
                            var storeChestBlock = World.getBlock(outputChest);
                            c.getSource().getEmbed()
                                .addField("Block At Output Pos", storeChestBlock.name());
                        }
                        trade.outputChest = outputChest;
                        c.getSource().getEmbed()
                            .title("Output Chest Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("maxInput1PerTrade").then(argument("maxInput1PerTrade", integer(1)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var maxInput1PerTrade = getInteger(c, "maxInput1PerTrade");
                        trade.maxInput1PerTrade = maxInput1PerTrade;
                        c.getSource().getEmbed()
                            .title("Max Input 1 Trade Set Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("maxInput2PerTrade").then(argument("maxInput2PerTrade", integer(1)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var maxInput2PerTrade = getInteger(c, "maxInput2PerTrade");
                        trade.maxInput2PerTrade = maxInput2PerTrade;
                        c.getSource().getEmbed()
                            .title("Max Input 2 Trade Set Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem1RestockStacks").then(argument("inputItem1RestockStacks", integer(1, 35)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.inputItem1RestockStacks = getInteger(c, "inputItem1RestockStacks");
                        c.getSource().getEmbed()
                            .title("Input Item 1 Restock Stacks Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem2RestockStacks").then(argument("inputItem2RestockStacks", integer(1, 35)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.inputItem2RestockStacks = getInteger(c, "inputItem2RestockStacks");
                        c.getSource().getEmbed()
                            .title("Input Item 2 Restock Stacks Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem1RestockCountThreshold").then(argument("inputItem1RestockCount", integer(1)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.inputItem1RestockCountThreshold = getInteger(c, "inputItem1RestockCount");
                        c.getSource().getEmbed()
                            .title("Input Item 1 Restock Count Threshold Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem2RestockCountThreshold").then(argument("inputItem2RestockCount", integer(1)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.inputItem2RestockCountThreshold = getInteger(c, "inputItem2RestockCount");
                        c.getSource().getEmbed()
                            .title("Input Item 2 Restock Count Threshold Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("outputItemStoreCountThreshold").then(argument("outputItemStoreCount", integer(1)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.outputItemStoreCountThreshold = getInteger(c, "outputItemStoreCount");
                        c.getSource().getEmbed()
                            .title("Output Item Store Count Threshold Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem1MaxCarryStacks").then(argument("inputItem1MaxCarryStacks", integer(0, 35)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.inputItem1MaxCarryStacks = getInteger(c, "inputItem1MaxCarryStacks");
                        c.getSource().getEmbed()
                            .title("Input Item 1 Max Carry Stacks Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("inputItem2MaxCarryStacks").then(argument("inputItem2MaxCarryStacks", integer(0, 35)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.inputItem2MaxCarryStacks = getInteger(c, "inputItem2MaxCarryStacks");
                        c.getSource().getEmbed()
                            .title("Input Item 2 Max Carry Stacks Set")
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("group").then(argument("group", wordWithChars()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var g = CustomStringArgumentType.getString(c, "group");
                        if (g.equalsIgnoreCase("none") || g.equals("-") || g.isEmpty()) {
                            trade.group = "";
                        } else if (!CONFIG.client.extra.villagerTrader.groups.containsKey(g)) {
                            c.getSource().getEmbed()
                                .title("Trade Group Not Found")
                                .addField("Group", g)
                                .description(printAllGroups());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        } else {
                            trade.group = g;
                        }
                        c.getSource().getEmbed()
                            .title("Trade Group Set")
                            .description(printTrade(id, trade));
                        inEventLoop(() -> MODULE.get(VillagerTrader.class).onTradeListChange());
                        return OK;
                    })))
                    .then(literal("cycleCooldown").then(argument("cycleCooldown", integer(0, 1200)).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.cycleCooldownSeconds = getInteger(c, "cycleCooldown");
                        var embed = c.getSource().getEmbed()
                            .title("Trade Cycle Cooldown Set")
                            .addField("Seconds", trade.cycleCooldownSeconds == 0 ? "0 (no wait)" : trade.cycleCooldownSeconds + "s")
                            .description(printTrade(id, trade));
                        if (trade.group != null && !trade.group.isEmpty()) {
                            embed.addField("Note", "This trade is in group `" + trade.group + "`, so it uses the GROUP's cooldown; this per-trade value only applies once ungrouped.");
                        }
                        return OK;
                    })))
                    .then(literal("priceControl").then(argument("priceControlToggle", toggle()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.priceControlEnabled = getToggle(c, "priceControlToggle");
                        c.getSource().getEmbed()
                            .title("Trade Price Control " + toggleStrCaps(trade.priceControlEnabled))
                            .description(printTrade(id, trade));
                        return OK;
                    })))
                    .then(literal("outputEnchants")
                        .then(literal("add").then(argument("enchant", enchantment()).then(argument("level", integer(1)).executes(c -> {
                            var id = CustomStringArgumentType.getString(c, "id");
                            if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                                c.getSource().getEmbed()
                                    .title("Trade ID Not Found")
                                .addField("ID", id)
                                    .description(printAllTrades());
                                c.getSource().getData().put("list", true);
                                return ERROR;
                            }
                            var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                            var enchant = getEnchantment(c, "enchant");
                            var level = getInteger(c, "level");
                            trade.outputItemEnchantments.put(enchant.name(), level);
                            c.getSource().getEmbed()
                                .title("Output Enchantment Added")
                                .description(printTradeEnchantments(trade));
                            c.getSource().getData().put("list", true);
                            return OK;
                        }))))
                        .then(literal("del").then(argument("enchant", enchantment()).executes(c -> {
                            var id = CustomStringArgumentType.getString(c, "id");
                            if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                                c.getSource().getEmbed()
                                    .title("Trade ID Not Found")
                                .addField("ID", id)
                                    .description(printAllTrades());
                                c.getSource().getData().put("list", true);
                                return ERROR;
                            }
                            var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                            var enchant = getEnchantment(c, "enchant");
                            trade.outputItemEnchantments.remove(enchant.name());
                            c.getSource().getEmbed()
                                .title("Output Enchantment Removed")
                                .description(printTradeEnchantments(trade));
                            c.getSource().getData().put("list", true);
                            return OK;
                        })))
                        .then(literal("clear").executes(c -> {
                            var id = CustomStringArgumentType.getString(c, "id");
                            if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                                c.getSource().getEmbed()
                                    .title("Trade ID Not Found")
                                .addField("ID", id)
                                    .description(printAllTrades());
                                c.getSource().getData().put("list", true);
                                return ERROR;
                            }
                            var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                            trade.outputItemEnchantments.clear();
                            c.getSource().getEmbed()
                                .title("Enchantments Cleared")
                                .description(printTradeEnchantments(trade));
                            c.getSource().getData().put("list", true);
                            return OK;
                        }))
                        .then(literal("list").executes(c -> {
                            var id = CustomStringArgumentType.getString(c, "id");
                            if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                                c.getSource().getEmbed()
                                    .title("Trade ID Not Found")
                                .addField("ID", id);
                                return ERROR;
                            }
                            var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                            c.getSource().getEmbed()
                                .title("Enchantment List")
                                .description(printTradeEnchantments(trade));
                            c.getSource().getData().put("list", true);
                            return OK;
                        })))
                    .then(literal("postTradeStore").then(argument("postTradeStoreMode", enumStrings(Trade.PostTradeStoreMode.values())).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var mode = Trade.PostTradeStoreMode.valueOf(getString(c, "postTradeStoreMode").toUpperCase());
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        trade.postTradeStoreMode = mode;
                        c.getSource().getEmbed()
                            .title("Post Trade Store Mode Set");
                        return OK;
                    })))
                    .then(literal("overflowChest").then(argument("overflowChestPos", blockPos()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                            c.getSource().getEmbed()
                                .title("Trade ID Not Found")
                                .addField("ID", id)
                                .description(printAllTrades());
                            c.getSource().getData().put("list", true);
                            return ERROR;
                        }
                        var trade = CONFIG.client.extra.villagerTrader.trades.get(id);
                        var pos = getBlockPos(c, "overflowChestPos");
                        if (World.isChunkLoadedBlockPos(pos.x(), pos.z())) {
                            var storeChestBlock = World.getBlock(pos);
                            c.getSource().getEmbed()
                                .addField("Block At Overflow Pos", storeChestBlock.name());
                        }
                        trade.overflowChestPos = pos;
                        c.getSource().getEmbed()
                            .title("Overflow Chest Set");
                        return OK;
                    })))
                ))
            .then(literal("group")
                .then(literal("add").then(argument("id", wordWithChars()).executes(c -> {
                    var id = CustomStringArgumentType.getString(c, "id");
                    inEventLoop(() -> {
                        CONFIG.client.extra.villagerTrader.groups.putIfAbsent(id, new TradeGroup());
                        MODULE.get(VillagerTrader.class).onTradeListChange();
                    });
                    c.getSource().getEmbed()
                        .title("Trade Group Added")
                        .description(printAllGroups());
                    c.getSource().getData().put("list", true);
                    return OK;
                })))
                .then(literal("del").then(argument("id", wordWithChars()).executes(c -> {
                    var id = CustomStringArgumentType.getString(c, "id");
                    if (!CONFIG.client.extra.villagerTrader.groups.containsKey(id)) {
                        groupNotFound(c, id);
                        return ERROR;
                    }
                    inEventLoop(() -> {
                        CONFIG.client.extra.villagerTrader.groups.remove(id);
                        // detach members so they fall back to their own per-trade resupply
                        for (var t : CONFIG.client.extra.villagerTrader.trades.values()) {
                            if (id.equals(t.group)) t.group = "";
                        }
                        MODULE.get(VillagerTrader.class).onTradeListChange();
                    });
                    c.getSource().getEmbed()
                        .title("Trade Group Removed")
                        .description(printAllGroups());
                    c.getSource().getData().put("list", true);
                    return OK;
                })))
                .then(literal("list").executes(c -> {
                    c.getSource().getEmbed()
                        .title("Trade Groups")
                        .description(printAllGroups());
                    c.getSource().getData().put("list", true);
                }))
                .then(argument("id", wordWithChars())
                    .then(argument("toggle", toggle()).executes(c -> {
                        return withGroup(c, (id, g) -> g.enabled = getToggle(c, "toggle"), "Trade Group Enabled Set"); }))
                    .then(literal("inputItem1Chest").then(argument("pos", blockPos()).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem1Chest = getBlockPos(c, "pos"), "Group Give-1 Chest Set"); })))
                    .then(literal("inputItem2Chest").then(argument("pos", blockPos()).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem2Chest = getBlockPos(c, "pos"), "Group Give-2 Chest Set"); })))
                    .then(literal("overflowChest").then(argument("pos", blockPos()).executes(c -> {
                        return withGroup(c, (id, g) -> g.overflowChestPos = getBlockPos(c, "pos"), "Group Overflow Chest Set"); })))
                    .then(literal("inputItem1RestockStacks").then(argument("v", integer(1, 35)).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem1RestockStacks = getInteger(c, "v"), "Group Restock Stacks (give-1) Set"); })))
                    .then(literal("inputItem2RestockStacks").then(argument("v", integer(1, 35)).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem2RestockStacks = getInteger(c, "v"), "Group Restock Stacks (give-2) Set"); })))
                    .then(literal("inputItem1RestockCountThreshold").then(argument("v", integer(0)).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem1RestockCountThreshold = getInteger(c, "v"), "Group Restock Threshold (give-1) Set"); })))
                    .then(literal("inputItem2RestockCountThreshold").then(argument("v", integer(0)).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem2RestockCountThreshold = getInteger(c, "v"), "Group Restock Threshold (give-2) Set"); })))
                    .then(literal("inputItem1MaxCarryStacks").then(argument("v", integer(0, 35)).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem1MaxCarryStacks = getInteger(c, "v"), "Group Carry Cap (give-1) Set"); })))
                    .then(literal("inputItem2MaxCarryStacks").then(argument("v", integer(0, 35)).executes(c -> {
                        return withGroup(c, (id, g) -> g.inputItem2MaxCarryStacks = getInteger(c, "v"), "Group Carry Cap (give-2) Set"); })))
                    .then(literal("minEmeralds").then(argument("v", integer(0)).executes(c -> {
                        return withGroup(c, (id, g) -> g.minEmeralds = getInteger(c, "v"), "Group Min Emeralds Set"); })))
                    .then(literal("cycleCooldown").then(argument("v", integer(0, 1200)).executes(c -> {
                        return withGroup(c, (id, g) -> g.cycleCooldownSeconds = getInteger(c, "v"), "Group Cycle Cooldown Set"); })))
                    .then(literal("postTradeStore").then(argument("mode", enumStrings(Trade.PostTradeStoreMode.values())).executes(c -> {
                        return withGroup(c, (id, g) -> g.postTradeStoreMode = Trade.PostTradeStoreMode.valueOf(getString(c, "mode").toUpperCase()), "Group Post Trade Store Set"); })))
                ))
            .then(literal("del").then(argument("id", wordWithChars()).executes(c -> {
                var id = CustomStringArgumentType.getString(c, "id");
                if (!CONFIG.client.extra.villagerTrader.trades.containsKey(id)) {
                    c.getSource().getEmbed()
                        .title("Trade ID Not Found")
                        .addField("ID", id)
                        .description(printAllTrades());
                    c.getSource().getData().put("list", true);;
                    return ERROR;
                }
                inEventLoop(() -> {
                    CONFIG.client.extra.villagerTrader.trades.remove(id);
                    MODULE.get(VillagerTrader.class).onTradeListChange();
                });
                c.getSource().getEmbed()
                    .title("Trade Removed")
                    .description(printAllTrades());
                c.getSource().getData().put("list", true);
                return OK;
            })))
            .then(literal("clear").executes(c -> {
                inEventLoop(() -> {
                    CONFIG.client.extra.villagerTrader.trades.clear();
                    MODULE.get(VillagerTrader.class).onTradeListChange();
                });
                c.getSource().getEmbed()
                    .title("Trades Cleared");
            }))
            .then(literal("list").executes(c -> {
                c.getSource().getEmbed()
                    .title("Trade List")
                    .description(printAllTrades());
                c.getSource().getData().put("list", true);
            }))
            .then(literal("signs")
                .executes(c -> {
                    var rows = BookSigns.scan(BookSigns.RADIUS);
                    c.getSource().getEmbed()
                        .title(rows.isEmpty() ? "No Book Signs Found" : "Book Signs")
                        .description(rows.isEmpty() ? NO_SIGNS : printSignRows(rows) + (needsRow(rows)
                            ? "\nThe rows name the same books, so pick one: `trader signs apply <row>`"
                            : "\nUse them with `trader signs apply`"));
                    c.getSource().getData().put("list", true);
                })
                .then(literal("apply")
                    .executes(c -> { return applySigns(c.getSource(), 0); })
                    .then(argument("row", integer(1)).executes(c -> { return applySigns(c.getSource(), getInteger(c, "row")); }))))
            .then(literal("targeting").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerTrader.targetKnownVillagers = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Villager Targeting " + toggleStrCaps(CONFIG.client.extra.villagerTrader.targetKnownVillagers))
                    .description(CONFIG.client.extra.villagerTrader.targetKnownVillagers
                        ? "Only revisits villagers known to offer the current trade and skips villagers that offer none of your trades (each villager is learned by opening it once per session)."
                        : "Legacy mode: opens every villager of the matching profession on every sweep.");
            })))
            .then(literal("rescan").executes(c -> {
                inEventLoop(() -> MODULE.get(VillagerTrader.class).clearVillagerCache());
                c.getSource().getEmbed()
                    .title("Villager Cache Cleared")
                    .description("Forgot all learned villager offers; the next sweep will re-learn the hall.");
            }))
            .then(literal("villagers").executes(c -> {
                c.getSource().getEmbed()
                    .title("Villager Cache")
                    .description(MODULE.get(VillagerTrader.class).villagerCacheSummary());
            }))
            .then(literal("waitForInteractTimeout").then(argument("ticks", time()).executes(c -> {;
                CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks = getInteger(c, "ticks");
                c.getSource().getEmbed()
                    .title("Wait For Interact Timeout Set");
            })))
            .then(literal("logTradeStatusToDiscord").then(argument("toggle", toggle()).executes(c -> {
                CONFIG.client.extra.villagerTrader.logTradeStatusToDiscord = getToggle(c, "toggle");
                c.getSource().getEmbed()
                    .title("Log Trade Status To Discord " + toggleStrCaps(CONFIG.client.extra.villagerTrader.logTradeStatusToDiscord));
            })))
            .then(literal("panel").executes(c -> {
                boolean posted = DISCORD.openPanel(Panels.TRADER);
                c.getSource().getEmbed()
                    .title(posted ? "Trader panel posted to Discord" : "Discord bot not running")
                    .description(posted
                        ? "In Discord: toggle individual trades (dropdown), flip log-to-Discord, set the interact timeout (modal), then Run. Adding/editing trades stays on .trader add / set."
                        : "Enable the Discord bot to use the interactive trader panel.");
            }))
            .then(literal("price")
                .then(literal("status")
                    .executes(c -> {
                        c.getSource().getEmbed()
                            .title("Price Control Status")
                            .description(printPriceStatus(MODULE.get(VillagerTrader.class).snapshotPriceStatus(null)));
                        c.getSource().getData().put("list", true);
                    })
                    .then(argument("id", wordWithChars()).executes(c -> {
                        var id = CustomStringArgumentType.getString(c, "id");
                        c.getSource().getEmbed()
                            .title("Price Control Status: " + id)
                            .description(printPriceStatus(MODULE.get(VillagerTrader.class).snapshotPriceStatus(id)));
                        c.getSource().getData().put("list", true);
                    })))
            );
    }

    @Override
    public void defaultHandler(CommandContext ctx) {
        if (!ctx.getData().containsKey("list")) {
            ctx.getEmbed()
                .addField("Villager Trader", toggleStr(CONFIG.client.extra.villagerTrader.enabled))
                .addField("Wait For Interact Timeout", CONFIG.client.extra.villagerTrader.waitForInteractTimeoutTicks + " ticks")
                .addField("Log Trade Status To Discord", CONFIG.client.extra.villagerTrader.logTradeStatusToDiscord);
        }
        ctx.getEmbed()
            .primaryColor();
    }

    void inEventLoop(Runnable task) {
        try {
            var client = Proxy.getInstance().getClient();
            if (client != null) {
                var eventLoop = client.getClientEventLoop();
                if (eventLoop.inEventLoop() || eventLoop.isShuttingDown()) {
                    task.run();
                    return;
                }
                eventLoop.submit(task).await();
            } else {
                task.run();
            }
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    public String printTrade(String id, Trade trade) {
        StringBuilder sb = new StringBuilder();
        sb
            .append("`")
            .append(id)
            .append("`: [")
            .append(trade.villagerProfession.name().toLowerCase())
            .append("] ")
            .append("`").append(trade.inputItem1).append("`");
        if (trade.has2InputTrade()) {
            sb.append(" + ");
            sb.append("`").append(trade.inputItem2).append("`");
        }
        sb.append(" -> ");
        sb.append("`").append(trade.outputItem).append("`");
        if (!trade.enabled) {
            sb.append(" (disabled)");
        }
        if (!trade.priceControlEnabled) {
            sb.append(", price control off");
        }
        return sb.toString();
    }

    public String printTradeEnchantments(Trade trade) {
        StringBuilder sb = new StringBuilder();
        if (!trade.outputItemEnchantments.isEmpty()) {
            for (var entry : trade.outputItemEnchantments.object2IntEntrySet()) {
                sb.append(entry.getKey());
                sb.append(" -> ");
                sb.append(entry.getIntValue());
                sb.append(", ");
            }
            sb.delete(sb.length() - 2, sb.length());
        }
        return sb.toString();
    }

    public String printAllTrades() {
        StringBuilder sb = new StringBuilder();
        var trades = CONFIG.client.extra.villagerTrader.trades;
        for (var entry : trades.entrySet()) {
            var id = entry.getKey();
            var trade = entry.getValue();
            sb
                .append(printTrade(id, trade))
                .append("\n");
        }
        return sb.toString();
    }

    private static final String NO_SIGNS = "No enchantment signs on chests, barrels or shulker boxes within "
        + BookSigns.RADIUS + " blocks. A sign counts when it stands or hangs on the container.";

    private static boolean needsRow(List<BookSigns.Row> rows) {
        for (int i = 0; i < rows.size(); i++) for (int j = i + 1; j < rows.size(); j++) if (rows.get(i).overlaps(rows.get(j))) return true;
        return false;
    }

    private static String bookName(BookSigns.Label l) {
        return l.match().enchantment().name() + (l.match().enchantment().maxLevel() > 1 ? " " + l.match().level() : "");
    }

    // Like printGroup: no coordinates, only how far away the row is.
    private static String printSignRows(List<BookSigns.Row> rows) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            var r = rows.get(i);
            sb.append("**Row ").append(i + 1).append("**: ").append(r.labels().size()).append(r.labels().size() == 1 ? " sign, " : " signs, ")
                .append(Math.round(r.distance())).append(" blocks away\n")
                .append(String.join(", ", r.labels().stream().map(VillagerTraderCommand::bookName).toList())).append("\n");
        }
        return sb.toString();
    }

    /** @param rowNumber 1-based row from the list, 0 = every row (only if no book is named in two of them) */
    private int applySigns(CommandContext ctx, int rowNumber) {
        ctx.getData().put("list", true);
        var rows = BookSigns.scan(BookSigns.RADIUS);
        if (rows.isEmpty()) {
            ctx.getEmbed().title("No Book Signs Found").description(NO_SIGNS);
            return ERROR;
        }
        if (rowNumber > rows.size() || rowNumber == 0 && needsRow(rows)) {
            ctx.getEmbed().title("Which Row?").description(printSignRows(rows)
                + "\nPick one: `trader signs apply <row>`");
            return ERROR;
        }
        var labels = new java.util.ArrayList<BookSigns.Label>();
        for (int i = 0; i < rows.size(); i++) if (rowNumber == 0 || rowNumber == i + 1) labels.addAll(rows.get(i).labels());
        var results = new java.util.ArrayList<VillagerTrader.SignResult>();
        inEventLoop(() -> results.addAll(MODULE.get(VillagerTrader.class).applyBookSigns(new BookSigns.Row(labels, 0))));
        StringBuilder sb = new StringBuilder();
        int set = 0;
        for (var r : results) {
            sb.append(bookName(r.label())).append(" -> ");
            if (r.tradeId() == null) {
                sb.append("skipped, another sign already names this book\n");
                continue;
            }
            set++;
            sb.append("`").append(r.tradeId()).append("`").append(r.created() ? " (new trade)" : "").append("\n");
        }
        if (VillagerTrader.signGroupNeedsSupply()) {
            sb.append("\nThe new trades need a chest with emeralds and one with books (can be the same chest) before they run:\n")
                .append("`trader group ").append(VillagerTrader.SIGN_GROUP).append(" inputItem1Chest <x> <y> <z>` (emeralds)\n")
                .append("`trader group ").append(VillagerTrader.SIGN_GROUP).append(" inputItem2Chest <x> <y> <z>` (books)");
        }
        ctx.getEmbed().title("Output Chests Set From " + set + " Signs").description(sb.toString());
        return OK;
    }

    /** Look up the group named by the {@code id} argument, mutate it, and print it; ERROR if it doesn't exist. */
    private int withGroup(com.mojang.brigadier.context.CommandContext<CommandContext> c,
                          java.util.function.BiConsumer<String, TradeGroup> mutator, String title) {
        var id = CustomStringArgumentType.getString(c, "id");
        var group = CONFIG.client.extra.villagerTrader.groups.get(id);
        if (group == null) {
            groupNotFound(c, id);
            return ERROR;
        }
        mutator.accept(id, group);
        c.getSource().getEmbed()
            .title(title)
            .description(printGroup(id, group));
        return OK;
    }

    private void groupNotFound(com.mojang.brigadier.context.CommandContext<CommandContext> c, String id) {
        c.getSource().getEmbed()
            .title("Trade Group Not Found")
            .addField("Group", id)
            .description(printAllGroups());
        c.getSource().getData().put("list", true);
    }

    // NOTE: deliberately does NOT echo chest coordinates (see project rule on never logging real coords).
    public String printGroup(String id, TradeGroup g) {
        int members = 0;
        for (var t : CONFIG.client.extra.villagerTrader.trades.values()) {
            if (id.equals(t.group)) members++;
        }
        return "`" + id + "`" + (g.enabled ? "" : " (disabled)")
            + ": " + members + " member" + (members == 1 ? "" : "s")
            + ", restock " + g.inputItem1RestockStacks + "/" + g.inputItem2RestockStacks + " stacks"
            + ", caps " + g.inputItem1MaxCarryStacks + "/" + g.inputItem2MaxCarryStacks
            + ", postTrade " + g.postTradeStoreMode.name().toLowerCase()
            + ", minEmeralds " + g.minEmeralds
            + ", cooldown " + (g.cycleCooldownSeconds == 0 ? "off" : g.cycleCooldownSeconds + "s");
    }

    /** One line per trade: what its villagers ask now. */
    public String printPriceStatus(List<VillagerTrader.PriceStatusEntry> entries) {
        if (entries.isEmpty()) return "No offers seen yet (the trader has to open a villager first).";
        var byTrade = new java.util.LinkedHashMap<String, List<VillagerTrader.PriceStatusEntry>>();
        for (var e : entries) byTrade.computeIfAbsent(e.tradeId(), k -> new java.util.ArrayList<>()).add(e);
        StringBuilder sb = new StringBuilder();
        for (var t : byTrade.entrySet()) {
            var l = t.getValue();
            long dearer = l.stream().filter(e -> e.price() > e.normalPrice()).count();
            sb.append("`").append(t.getKey()).append("`: ").append(l.size()).append(l.size() == 1 ? " villager" : " villagers")
                .append(", price ").append(l.getFirst().price()).append(l.getFirst().price() == l.getLast().price() ? "" : "-" + l.getLast().price())
                .append(", normal ").append(l.stream().mapToInt(VillagerTrader.PriceStatusEntry::normalPrice).min().orElse(0));
            int maxNormal = l.stream().mapToInt(VillagerTrader.PriceStatusEntry::normalPrice).max().orElse(0);
            if (maxNormal != l.stream().mapToInt(VillagerTrader.PriceStatusEntry::normalPrice).min().orElse(0)) sb.append("-").append(maxNormal);
            if (dearer > 0) sb.append(", ").append(dearer).append(" waiting for the price to drop");
            sb.append("\n");
        }
        return sb.toString();
    }

    public String printAllGroups() {
        var groups = CONFIG.client.extra.villagerTrader.groups;
        if (groups.isEmpty()) return "No trade groups configured.";
        StringBuilder sb = new StringBuilder();
        for (var entry : groups.entrySet()) {
            sb.append(printGroup(entry.getKey(), entry.getValue())).append("\n");
        }
        return sb.toString();
    }
}
