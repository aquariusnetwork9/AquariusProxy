package com.aquarius.feature.inventory;

import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;

/**
 * Keeps the bot's inventory clicks and recipe-book clicks under 2b2t's packet limiter, so modules can send clicks in
 * bursts without getting kicked. Measured on 2b2t (2026-12-24): the 80th container click inside any 4 s kicks, and so
 * does the 20th recipe-book click; nothing below that is dropped. The bot stays 10% under both (72 and 18), counted
 * over 4.5 s rather than 4 s so ping jitter can't squeeze two bursts into one of the server's windows. Fixed, no
 * settings.
 *
 * <p>Every click the bot sends is counted (the outbound packet hook calls {@link #record}), whoever sent it - a
 * module, the inventory manager or a player controlling the proxy. Only the {@link InventoryManager} waits on it: it
 * holds the next action back until the window has room again.
 */
public final class ClickBudget {
    /** Container clicks allowed per window: 10% under the 80 that kick on 2b2t. */
    public static final int CLICK_LIMIT = 72;
    /** Recipe-book clicks allowed per window: 10% under the 20 that kick on 2b2t. */
    public static final int RECIPE_LIMIT = 18;
    /** 2b2t counts over 4 s; the extra half second absorbs ping jitter. */
    public static final long WINDOW_MS = 4500;

    private final ArrayDeque<Long> clicks = new ArrayDeque<>();
    private final ArrayDeque<Long> recipes = new ArrayDeque<>();

    private static void prune(ArrayDeque<Long> q, long now) {
        long cut = now - WINDOW_MS;
        while (!q.isEmpty() && q.peekFirst() <= cut) q.pollFirst();
    }

    /** Count a packet that was just sent. */
    public synchronized void record(@Nullable MinecraftPacket p) {
        long now = System.currentTimeMillis();
        if (p instanceof ServerboundContainerClickPacket) { prune(clicks, now); clicks.addLast(now); }
        else if (p instanceof ServerboundPlaceRecipePacket) { prune(recipes, now); recipes.addLast(now); }
    }

    /** True if sending this packet now stays under the limit (always true for other packets). */
    public synchronized boolean allows(@Nullable MinecraftPacket p) {
        long now = System.currentTimeMillis();
        if (p instanceof ServerboundContainerClickPacket) { prune(clicks, now); return clicks.size() < CLICK_LIMIT; }
        if (p instanceof ServerboundPlaceRecipePacket) { prune(recipes, now); return recipes.size() < RECIPE_LIMIT; }
        return true;
    }

    /** Clicks still allowed right now. */
    public synchronized int clicksLeft() {
        prune(clicks, System.currentTimeMillis());
        return Math.max(0, CLICK_LIMIT - clicks.size());
    }

    /** Clicks sent inside the current window. */
    public synchronized int clicksInWindow() {
        prune(clicks, System.currentTimeMillis());
        return clicks.size();
    }
}
