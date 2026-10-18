package com.aquarius.feature.pathfinder.process.elytra.network;

import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundForgetLevelChunkPacket;

import static com.aquarius.Globals.BARITONE;

public class BaritoneForgetLevelChunkHandler implements ClientEventLoopPacketHandler<ClientboundForgetLevelChunkPacket, ClientSession> {
    @Override
    public boolean applyAsync(final ClientboundForgetLevelChunkPacket packet, final ClientSession session) {
        BARITONE.getElytraProcess().onChunkUnload(packet.getX(), packet.getZ());
        return true;
    }
}
