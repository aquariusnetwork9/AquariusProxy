package com.aquarius.feature.pathfinder.process.elytra.network;

import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockUpdatePacket;

import static com.aquarius.Globals.BARITONE;

public class BaritoneBlockUpdateHandler implements ClientEventLoopPacketHandler<ClientboundBlockUpdatePacket, ClientSession> {
    @Override
    public boolean applyAsync(final ClientboundBlockUpdatePacket packet, final ClientSession session) {
        BARITONE.getElytraProcess().onBlockChange(packet.getEntry().getX(), packet.getEntry().getY(), packet.getEntry().getZ(), packet.getEntry().getBlock());
        return true;
    }
}
