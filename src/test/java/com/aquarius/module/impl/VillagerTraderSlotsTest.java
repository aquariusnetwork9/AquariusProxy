package com.aquarius.module.impl;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class VillagerTraderSlotsTest {
    private static final int SHELF = ItemRegistry.BOOKSHELF.id();
    private static final int EMERALD = ItemRegistry.EMERALD.id();

    private static Map<Integer, ItemStack> slots(ItemStack... stacks) {
        Map<Integer, ItemStack> slots = new LinkedHashMap<>();
        for (int i = 0; i < stacks.length; i++) slots.put(3 + i, stacks[i]);
        return slots;
    }

    private static final ItemStack E = Container.EMPTY_STACK;

    @Test
    public void fillsHeldStackBeforeEmptySlot() {
        assertEquals(8, VillagerTrader.outputSlotFor(new ItemStack(SHELF, 1), slots(E, E, E, E, new ItemStack(EMERALD, 5), new ItemStack(SHELF, 7))));
    }

    @Test
    public void newSlotWhenHeldStackHasNoRoom() {
        assertEquals(4, VillagerTrader.outputSlotFor(new ItemStack(SHELF, 3), slots(new ItemStack(SHELF, 62), E, E, E, E)));
    }

    @Test
    public void keepsReservedSlotsFree() {
        assertEquals(-1, VillagerTrader.outputSlotFor(new ItemStack(SHELF, 1), slots(E, E, E, new ItemStack(SHELF, 64))));
        assertEquals(6, VillagerTrader.outputSlotFor(new ItemStack(SHELF, 1), slots(E, E, E, new ItemStack(SHELF, 63))));
    }

    @Test
    public void unstackableItemsGetTheirOwnSlot() {
        int book = ItemRegistry.ENCHANTED_BOOK.id();
        assertEquals(4, VillagerTrader.outputSlotFor(new ItemStack(book, 1), slots(new ItemStack(book, 1), E, E, E, E)));
    }
}
