package com.aquarius.network.client.handler.incoming.inventory;

import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket;
import org.jspecify.annotations.NonNull;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CLIENT_LOG;
import static com.aquarius.feature.spectator.SpectatorSync.syncPlayerEquipmentWithSpectatorsFromCache;


public class ContainerSetContentHandler implements ClientEventLoopPacketHandler<ClientboundContainerSetContentPacket, ClientSession> {
    @Override
    public boolean applyAsync(@NonNull ClientboundContainerSetContentPacket packet, @NonNull ClientSession session) {
        CACHE.getPlayerCache().setInventory(packet.getContainerId(), packet.getItems());
        CACHE.getPlayerCache().getInventoryCache().setMouseStack(packet.getCarriedItem());
        var container = CACHE.getPlayerCache().getInventoryCache().getContainers().get(packet.getContainerId());
        if (container != null) {
            container.setStateId(packet.getStateId());
        } else {
            CLIENT_LOG.warn("Received container set content packet for unknown container id {}", packet.getContainerId());
        }
        CACHE.getPlayerCache().getInventoryCache().countServerUpdate();
        syncPlayerEquipmentWithSpectatorsFromCache();
        return true;
    }
}
