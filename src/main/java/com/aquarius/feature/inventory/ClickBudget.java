package com.aquarius.feature.inventory;

import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;

import static com.aquarius.Globals.CONFIG;

/**
 * Client-side budget for inventory clicks and recipe-book clicks, so fast modules can burst without tripping a
 * server's packet limiter. Measured on 2b2t (2026-12-24): the 80th container click inside any 4 s window kicks, and
 * so does the 20th recipe-book click inside 4 s; nothing below that is dropped. The defaults (75 clicks and 18 recipe
 * clicks per 4.5 s) keep a margin for network jitter, which can squeeze clicks closer together on arrival.
 *
 * <p>Every click the bot sends is counted (the outbound packet hook calls {@link #record}), whoever sent it - a
 * module, the inventory manager or a player controlling the proxy. Only the {@link InventoryManager} waits on it: it
 * holds the next action back until the window has room again.
 */
public final class ClickBudget {
    private final ArrayDeque<Long> clicks = new ArrayDeque<>();
    private final ArrayDeque<Long> recipes = new ArrayDeque<>();

    private static long windowMs() {
        return Math.max(250, CONFIG.client.inventory.clickBudgetWindowMs);
    }

    private static void prune(ArrayDeque<Long> q, long now) {
        long cut = now - windowMs();
        while (!q.isEmpty() && q.peekFirst() <= cut) q.pollFirst();
    }

    /** Count a packet that was just sent. */
    public synchronized void record(@Nullable MinecraftPacket p) {
        long now = System.currentTimeMillis();
        if (p instanceof ServerboundContainerClickPacket) { prune(clicks, now); clicks.addLast(now); }
        else if (p instanceof ServerboundPlaceRecipePacket) { prune(recipes, now); recipes.addLast(now); }
    }

    /** True if sending this packet now stays inside the budget (always true for other packets or when off). */
    public synchronized boolean allows(@Nullable MinecraftPacket p) {
        long now = System.currentTimeMillis();
        if (p instanceof ServerboundContainerClickPacket) {
            int max = CONFIG.client.inventory.clickBudget;
            if (max <= 0) return true;
            prune(clicks, now);
            return clicks.size() < max;
        }
        if (p instanceof ServerboundPlaceRecipePacket) {
            int max = CONFIG.client.inventory.recipeBudget;
            if (max <= 0) return true;
            prune(recipes, now);
            return recipes.size() < max;
        }
        return true;
    }

    /** Clicks still allowed right now (Integer.MAX_VALUE when the budget is off). */
    public synchronized int clicksLeft() {
        int max = CONFIG.client.inventory.clickBudget;
        if (max <= 0) return Integer.MAX_VALUE;
        prune(clicks, System.currentTimeMillis());
        return Math.max(0, max - clicks.size());
    }

    /** Clicks sent inside the current window. */
    public synchronized int clicksInWindow() {
        prune(clicks, System.currentTimeMillis());
        return clicks.size();
    }
}
