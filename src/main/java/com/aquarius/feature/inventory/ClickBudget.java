package com.aquarius.feature.inventory;

import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;

// 2b2t kicks on the 80th container click or the 20th recipe-book click within 4 s. Limits stay 10% under.
public final class ClickBudget {
    public static final int CLICK_LIMIT = 72;
    public static final int RECIPE_LIMIT = 18;
    public static final long WINDOW_MS = 4500;

    private final ArrayDeque<Long> clicks = new ArrayDeque<>();
    private final ArrayDeque<Long> recipes = new ArrayDeque<>();

    private static void prune(ArrayDeque<Long> q, long now) {
        long cut = now - WINDOW_MS;
        while (!q.isEmpty() && q.peekFirst() <= cut) q.pollFirst();
    }

    public synchronized void record(@Nullable MinecraftPacket p) {
        long now = System.currentTimeMillis();
        if (p instanceof ServerboundContainerClickPacket) { prune(clicks, now); clicks.addLast(now); }
        else if (p instanceof ServerboundPlaceRecipePacket) { prune(recipes, now); recipes.addLast(now); }
    }

    public synchronized boolean allows(@Nullable MinecraftPacket p) {
        long now = System.currentTimeMillis();
        if (p instanceof ServerboundContainerClickPacket) { prune(clicks, now); return clicks.size() < CLICK_LIMIT; }
        if (p instanceof ServerboundPlaceRecipePacket) { prune(recipes, now); return recipes.size() < RECIPE_LIMIT; }
        return true;
    }

    public synchronized int clicksLeft() {
        prune(clicks, System.currentTimeMillis());
        return Math.max(0, CLICK_LIMIT - clicks.size());
    }

    public synchronized int clicksInWindow() {
        prune(clicks, System.currentTimeMillis());
        return clicks.size();
    }
}
