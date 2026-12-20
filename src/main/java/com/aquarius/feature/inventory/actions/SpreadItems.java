package com.aquarius.feature.inventory.actions;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.mc.item.ItemRegistry;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerActionType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.SpreadItemAction;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;

import java.util.List;
import java.util.Objects;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;

public final class SpreadItems implements InventoryAction {
    private enum Phase { BEGIN, ADD, END }

    private final int containerId;
    private final Phase phase;
    private final int slot;
    private final List<Integer> slots;

    private SpreadItems(int containerId, Phase phase, int slot, List<Integer> slots) {
        this.containerId = containerId;
        this.phase = phase;
        this.slot = slot;
        this.slots = slots;
    }

    public static InventoryAction[] evenly(int containerId, List<Integer> slots) {
        InventoryAction[] out = new InventoryAction[slots.size() + 2];
        out[0] = new SpreadItems(containerId, Phase.BEGIN, -999, slots);
        for (int i = 0; i < slots.size(); i++) out[i + 1] = new SpreadItems(containerId, Phase.ADD, slots.get(i), slots);
        out[out.length - 1] = new SpreadItems(containerId, Phase.END, -999, slots);
        return out;
    }

    @Override
    public int containerId() { return containerId; }

    @Override
    public MinecraftPacket packet() {
        var inv = CACHE.getPlayerCache().getInventoryCache();
        Container container = inv.getOpenContainer();
        ItemStack cursor = inv.getMouseStack();
        if (cursor == Container.EMPTY_STACK || cursor.getAmount() <= 0) return null;
        Int2ObjectMap<ItemStack> changed = new Int2ObjectArrayMap<>();
        ItemStack carried = cursor;
        SpreadItemAction act = switch (phase) {
            case BEGIN -> SpreadItemAction.LEFT_MOUSE_BEGIN_DRAG;
            case ADD -> SpreadItemAction.LEFT_MOUSE_ADD_SLOT;
            case END -> SpreadItemAction.LEFT_MOUSE_END_DRAG;
        };
        if (phase == Phase.END) {
            int max = ItemRegistry.REGISTRY.get(cursor.getId()).stackSize();
            int k = slots.size();
            int per = cursor.getAmount() / Math.max(1, k);
            int used = 0;
            for (int s : slots) {
                ItemStack cur = container.getItemStack(s);
                int have = cur == Container.EMPTY_STACK ? 0 : cur.getAmount();
                if (cur != Container.EMPTY_STACK && (cur.getId() != cursor.getId()
                    || !Objects.equals(cur.getDataComponents(), cursor.getDataComponents()))) continue;
                int now = Math.min(max, have + per);
                used += now - have;
                changed.put(s, new ItemStack(cursor.getId(), now, cursor.getDataComponents()));
            }
            int left = cursor.getAmount() - used;
            carried = left <= 0 ? Container.EMPTY_STACK : new ItemStack(cursor.getId(), left, cursor.getDataComponents());
        }
        return new ServerboundContainerClickPacket(
            containerId,
            CONFIG.debug.inventoryRequestServerSyncOnAction ? container.incrementStateId() : container.getStateId(),
            slot,
            ContainerActionType.SPREAD_ITEM,
            act,
            carried,
            changed);
    }

    @Override
    public String toString() { return "SpreadItems[" + phase + " " + slot + " " + slots + "]"; }
}
