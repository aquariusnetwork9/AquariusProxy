package com.aquarius.network.client.handler.incoming.inventory;

import com.aquarius.feature.spectator.SpectatorSync;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket;
import org.jspecify.annotations.NonNull;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CLIENT_LOG;

public class ContainerSetSlotHandler implements ClientEventLoopPacketHandler<ClientboundContainerSetSlotPacket, ClientSession> {
    @Override
    public boolean applyAsync(@NonNull ClientboundContainerSetSlotPacket packet, @NonNull ClientSession session) {
        CACHE.getPlayerCache().setInventorySlot(packet.getContainerId(), packet.getItem(), packet.getSlot());
        if (packet.getContainerId() >= 0) { // negative numbers are special cases
            var container = CACHE.getPlayerCache().getInventoryCache().getContainers().get(packet.getContainerId());
            if (container != null) {
                container.setStateId(packet.getStateId());
            } else {
                CLIENT_LOG.warn("Received container set slot packet for unknown container id {}", packet.getContainerId());
            }
        }
        CACHE.getPlayerCache().getInventoryCache().countServerUpdate();
        SpectatorSync.syncPlayerEquipmentWithSpectatorsFromCache();
        return true;
    }
}
