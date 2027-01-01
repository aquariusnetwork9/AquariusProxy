package com.aquarius.network.client;

import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundMoveVehiclePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundMovePlayerPosPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundMovePlayerPosRotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSwingPacket;

import java.util.ArrayDeque;

/**
 * What a session did shortly before it ended, for {@link com.aquarius.util.DisconnectDiagnosis}.
 */
public final class SessionTrace {
    private static final long CLICK_WINDOW_MS = 4000;
    // 2b2t kicks on the 80th click and the 20th recipe click. AP's own pace ends at 72 and 18.
    private static final int CLICKS = 78;
    private static final int RECIPES = 20;
    private static final long RECENT_CLICKS_MS = 5000;
    private static final long SETBACK_WINDOW_MS = 10_000;

    private final ArrayDeque<Long> clicks = new ArrayDeque<>();
    private final ArrayDeque<Long> recipes = new ArrayDeque<>();
    private final ArrayDeque<Long> setbacks = new ArrayDeque<>();
    private long clickedTooFastAt = Long.MIN_VALUE;
    private double x = Double.NaN;
    private double z = Double.NaN;
    private long activeAt;
    private volatile long receivedAt;

    public SessionTrace(long now) {
        activeAt = now;
        receivedAt = now;
    }

    public void received(long now) {
        receivedAt = now;
    }

    public synchronized void inGame(long now) {
        activeAt = now;
    }

    public synchronized void sent(Packet packet, long now) {
        switch (packet) {
            case ServerboundSwingPacket p -> activeAt = now;
            case ServerboundMovePlayerPosPacket p -> moved(p.getX(), p.getZ(), now);
            case ServerboundMovePlayerPosRotPacket p -> moved(p.getX(), p.getZ(), now);
            case ServerboundMoveVehiclePacket p -> moved(p.getX(), p.getZ(), now);
            case ServerboundContainerClickPacket p -> clicked(clicks, CLICKS, now);
            case ServerboundPlaceRecipePacket p -> clicked(recipes, RECIPES, now);
            default -> {}
        }
    }

    public synchronized void setback(long now) {
        prune(setbacks, now - SETBACK_WINDOW_MS);
        setbacks.addLast(now);
    }

    private void moved(double newX, double newZ, long now) {
        if (Math.abs(newX - x) < 0.01 && Math.abs(newZ - z) < 0.01) return;
        x = newX;
        z = newZ;
        activeAt = now;
    }

    private void clicked(ArrayDeque<Long> times, int limit, long now) {
        prune(times, now - CLICK_WINDOW_MS);
        times.addLast(now);
        if (times.size() >= limit) clickedTooFastAt = now;
    }

    private static void prune(ArrayDeque<Long> times, long cut) {
        while (!times.isEmpty() && times.peekFirst() <= cut) times.pollFirst();
    }

    public synchronized long idleSeconds(long now) {
        return (now - activeAt) / 1000;
    }

    public long silentSeconds(long now) {
        return (now - receivedAt) / 1000;
    }

    public synchronized boolean clickedTooFast(long now) {
        return clickedTooFastAt != Long.MIN_VALUE && now - clickedTooFastAt <= RECENT_CLICKS_MS;
    }

    public synchronized int setbacks(long now) {
        prune(setbacks, now - SETBACK_WINDOW_MS);
        return setbacks.size();
    }
}
