package com.aquarius.module.impl;

import com.aquarius.mc.block.BlockPos;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.Trade;
import com.aquarius.util.config.Config.Client.Extra.VillagerTrader.TradeGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.aquarius.Globals.CONFIG;
import static org.junit.jupiter.api.Assertions.*;

public class VillagerTraderIdleTest {
    @BeforeEach
    @AfterEach
    public void clear() {
        CONFIG.client.extra.villagerTrader.trades.clear();
        CONFIG.client.extra.villagerTrader.groups.clear();
    }

    private static Trade trade(String id, String group, boolean enabled, boolean chests) {
        var t = new Trade();
        t.group = group;
        t.enabled = enabled;
        t.inputItem1 = "emerald";
        t.inputItem2 = "air";
        t.outputItem = "experience_bottle";
        if (chests) {
            t.inputItem1Chest = new BlockPos(1, 2, 3);
            t.outputChest = new BlockPos(4, 5, 6);
        }
        CONFIG.client.extra.villagerTrader.trades.put(id, t);
        return t;
    }

    private static void group(String id, boolean enabled) {
        var g = new TradeGroup();
        g.enabled = enabled;
        CONFIG.client.extra.villagerTrader.groups.put(id, g);
    }

    @Test
    public void namesTheTradeThatIsOffInAnActiveGroup() {
        group("XP", true);
        group("books", false);
        trade("Xp", "XP", false, true);
        trade("mending", "books", true, true);
        var reason = VillagerTrader.idleReason();
        assertTrue(reason.contains("although the group is on: Xp"), reason);
        assertTrue(reason.contains("groups switched off: books"), reason);
        assertTrue(reason.contains("trader set Xp on"), reason);
        CONFIG.client.extra.villagerTrader.trades.get("Xp").enabled = true;
        assertNull(VillagerTrader.idleReason());
    }

    @Test
    public void missingChestAndEmptyList() {
        assertEquals("no trades are set up", VillagerTrader.idleReason());
        trade("xp", "", true, false);
        assertEquals("no supply or output chest set for xp", VillagerTrader.idleReason());
    }
}
