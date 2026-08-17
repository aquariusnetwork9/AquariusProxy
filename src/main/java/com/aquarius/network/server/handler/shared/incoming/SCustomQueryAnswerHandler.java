package com.aquarius.network.server.handler.shared.incoming;

import com.aquarius.network.codec.PacketHandler;
import com.aquarius.network.server.ServerSession;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundCustomQueryAnswerPacket;

import static com.aquarius.Globals.CONFIG;

public class SCustomQueryAnswerHandler implements PacketHandler<ServerboundCustomQueryAnswerPacket, ServerSession> {
    @Override
    public ServerboundCustomQueryAnswerPacket apply(final ServerboundCustomQueryAnswerPacket packet, final ServerSession session) {
        if (CONFIG.server.strictLoginPacketSequence) {
            session.disconnect("Unexpected custom query answer packet");
        }
        return null;
    }
}
