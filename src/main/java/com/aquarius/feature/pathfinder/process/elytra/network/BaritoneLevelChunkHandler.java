package com.aquarius.feature.pathfinder.process.elytra.network;

import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelChunkWithLightPacket;

import static com.aquarius.Globals.BARITONE;
import static com.aquarius.Globals.CACHE;

public class BaritoneLevelChunkHandler implements ClientEventLoopPacketHandler<ClientboundLevelChunkWithLightPacket, ClientSession> {
    @Override
    public boolean applyAsync(final ClientboundLevelChunkWithLightPacket packet, final ClientSession session) {
        var chunk = CACHE.getChunkCache().get(packet.getX(), packet.getZ());
        if (chunk != null) {
            BARITONE.getElytraProcess().onChunkEvent(chunk);
        }
        return true;
    }
}
