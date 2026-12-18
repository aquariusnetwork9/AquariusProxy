package com.aquarius.feature.inventory.menu;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import static com.aquarius.Globals.CACHE;

/**
 * Vanilla anvil quick-move (ItemCombinerMenu.quickMoveStack): slots 0 and 1 are the inputs, 2 is the result,
 * 3..38 the player inventory.
 * <ul>
 *   <li>From the inventory an item only goes into the inputs (left first), never the result. If neither input
 *       takes it, nothing moves.</li>
 *   <li>From an input it goes back to the inventory.</li>
 *   <li>Shift-clicking the result takes it (hotbar first) and the anvil consumes the inputs: the left input is
 *       emptied, and so is the right one when it is empty, the same item or an enchanted book. A material repair
 *       (e.g. diamonds) only uses part of the right input, and the client can't know how much, so that case is
 *       left to the server.</li>
 * </ul>
 */
public class AnvilQuickMoveMenu extends QuickMoveMenu {
    public static final int RESULT_SLOT = 2;
    private static final int INV_START = 3;
    private static final int SIZE = INV_START + 36;
    private static final int ENCHANTED_BOOK_ID = ItemRegistry.ENCHANTED_BOOK.id();

    public AnvilQuickMoveMenu() {
        super(SIZE);
    }

    @Override
    public boolean canSimulate(final int slot) {
        if (!super.canSimulate(slot)) return false;
        if (slot != RESULT_SLOT) return true;
        final ItemStack right = slots[1];
        return right == Container.EMPTY_STACK
            || right.getId() == ENCHANTED_BOOK_ID
            || (slots[0] != Container.EMPTY_STACK && right.getId() == slots[0].getId());
    }

    @Override
    public boolean mayPickup(final int slot) {
        if (slot != RESULT_SLOT) return true;
        // the anvil charges at least one level; the exact cost isn't sent with the window contents
        var player = CACHE.getPlayerCache().getThePlayer();
        return player != null && player.getLevel() >= 1;
    }

    @Override
    protected boolean slotMayPlace(final int slot, final ItemStack stack) {
        return slot != RESULT_SLOT;
    }

    @Override
    protected ItemStack quickMoveStack(final int index) {
        final ItemStack stack = slots[index];
        if (stack == Container.EMPTY_STACK) return Container.EMPTY_STACK;
        final int originalAmount = stack.getAmount();
        final boolean moved;
        if (index == RESULT_SLOT) {
            moved = moveItemStackTo(stack, INV_START, SIZE, true);
        } else if (index < RESULT_SLOT) {
            moved = moveItemStackTo(stack, INV_START, SIZE, false);
        } else {
            moved = moveItemStackTo(stack, 0, RESULT_SLOT, false);
        }
        if (!moved) return Container.EMPTY_STACK;
        final ItemStack result = finishQuickMove(index, stack, originalAmount);
        if (index == RESULT_SLOT && stack.getAmount() < originalAmount) {
            // taking the result consumes the inputs, and the server then recomputes an empty result
            slots[0] = Container.EMPTY_STACK;
            slots[1] = Container.EMPTY_STACK;
            slots[RESULT_SLOT] = Container.EMPTY_STACK;
        }
        return result;
    }
}
