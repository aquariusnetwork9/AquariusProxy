package com.aquarius.feature.inventory.menu;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

public class AnvilQuickMoveMenuTest {
    private static final int SWORD = ItemRegistry.DIAMOND_SWORD.id();
    private static final int BOOK = ItemRegistry.ENCHANTED_BOOK.id();
    private static final int DIAMOND = ItemRegistry.DIAMOND.id();

    private static void assertEmptied(final it.unimi.dsi.fastutil.ints.Int2ObjectMap<ItemStack> changed, final int slot) {
        assertTrue(changed.containsKey(slot), "slot " + slot + " should be reported");
        assertSame(Container.EMPTY_STACK, changed.get(slot));
    }

    private static AnvilQuickMoveMenu menu() {
        var m = new AnvilQuickMoveMenu();
        Arrays.fill(m.slots, Container.EMPTY_STACK);
        return m;
    }

    // snapshot the current slots as the window's real contents (what QuickMoveMenu.load does), then quick-move
    private static it.unimi.dsi.fastutil.ints.Int2ObjectMap<ItemStack> move(final AnvilQuickMoveMenu m, final int slot) {
        try {
            var f = QuickMoveMenu.class.getDeclaredField("original");
            f.setAccessible(true);
            var orig = (ItemStack[]) f.get(m);
            for (int i = 0; i < orig.length; i++) orig[i] = m.slots[i] == Container.EMPTY_STACK ? Container.EMPTY_STACK : m.slots[i].clone();
            for (int i = 0; i < orig.length; i++) m.slots[i] = orig[i] == Container.EMPTY_STACK ? Container.EMPTY_STACK : orig[i].clone();
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
        return m.quickMove(slot);
    }

    @Test
    public void inventoryItemGoesToLeftInputFirst() {
        var m = menu();
        m.slots[10] = new ItemStack(SWORD, 1);
        var changed = move(m, 10);
        assertEquals(SWORD, changed.get(0).getId());
        assertEmptied(changed, 10);
        assertFalse(changed.containsKey(1));
        assertFalse(changed.containsKey(2));
    }

    @Test
    public void secondItemGoesToRightInput() {
        var m = menu();
        m.slots[0] = new ItemStack(SWORD, 1);
        m.slots[20] = new ItemStack(BOOK, 1);
        var changed = move(m, 20);
        assertEquals(BOOK, changed.get(1).getId());
        assertFalse(changed.containsKey(2));
    }

    @Test
    public void neverPlacesIntoResult() {
        var m = menu();
        m.slots[0] = new ItemStack(SWORD, 1);
        m.slots[1] = new ItemStack(BOOK, 1);
        m.slots[30] = new ItemStack(SWORD, 1);
        assertTrue(move(m, 30).isEmpty(), "both inputs full: nothing moves");
    }

    @Test
    public void inputGoesBackToInventory() {
        var m = menu();
        m.slots[1] = new ItemStack(BOOK, 1);
        var changed = move(m, 1);
        assertEmptied(changed, 1);
        assertEquals(BOOK, changed.get(3).getId(), "first inventory slot, top-down");
    }

    @Test
    public void takingResultConsumesInputsAndFillsHotbarFirst() {
        var m = menu();
        m.slots[0] = new ItemStack(SWORD, 1);
        m.slots[1] = new ItemStack(BOOK, 1);
        m.slots[2] = new ItemStack(SWORD, 1);
        assertTrue(m.canSimulate(2));
        var changed = move(m, 2);
        assertEmptied(changed, 0);
        assertEmptied(changed, 1);
        assertEmptied(changed, 2);
        assertEquals(SWORD, changed.get(38).getId(), "last hotbar slot first (reverse fill)");
        assertEquals(4, changed.size());
    }

    @Test
    public void materialRepairIsLeftToTheServer() {
        var m = menu();
        m.slots[0] = new ItemStack(SWORD, 1);
        m.slots[1] = new ItemStack(DIAMOND, 5);
        m.slots[2] = new ItemStack(SWORD, 1);
        assertFalse(m.canSimulate(2));
        assertTrue(m.canSimulate(1));
    }
}
