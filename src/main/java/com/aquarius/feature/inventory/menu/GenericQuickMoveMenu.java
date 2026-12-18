package com.aquarius.feature.inventory.menu;

import com.aquarius.cache.data.inventory.Container;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

/**
 * Fallback for windows with no dedicated menu (anvil, furnace, hopper, ...): the item moves between the container's
 * own slots and the 36 player slots. Sending no predicted slots instead makes 2b2t/Grim reject the click.
 */
public class GenericQuickMoveMenu extends QuickMoveMenu {
    private static final int PLAYER_SLOTS = 36;

    public GenericQuickMoveMenu(final int size) {
        super(size);
    }

    @Override
    protected ItemStack quickMoveStack(final int index) {
        final ItemStack stack = slots[index];
        final int playerStart = size() - PLAYER_SLOTS;
        if (stack == Container.EMPTY_STACK || playerStart <= 0) return Container.EMPTY_STACK;
        final int originalAmount = stack.getAmount();
        final boolean moved = index < playerStart
            ? moveItemStackTo(stack, playerStart, size(), false)
            : moveItemStackTo(stack, 0, playerStart, false);
        if (!moved) return Container.EMPTY_STACK;
        return finishQuickMove(index, stack, originalAmount);
    }
}
