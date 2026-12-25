package com.aquarius.feature.bridge;

import com.aquarius.module.impl.Bridge;
import com.aquarius.network.codec.PacketHandler;
import com.aquarius.network.server.ServerSession;
import net.kyori.adventure.key.Key;
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundCustomPayloadPacket;

import static com.aquarius.Globals.CONFIG;

public class ServerboundBridgePayloadHandler implements PacketHandler<ServerboundCustomPayloadPacket, ServerSession> {
    private final Bridge bridge;

    public ServerboundBridgePayloadHandler(final Bridge bridge) {
        this.bridge = bridge;
    }

    @Override
    public ServerboundCustomPayloadPacket apply(final ServerboundCustomPayloadPacket packet, final ServerSession session) {
        final Key channel = packet.getChannel();

        if (channel.namespace().equals(BridgeProtocol.CHANNEL_NAMESPACE)
            && channel.value().equals(BridgeProtocol.CHANNEL_PATH)) {
            bridge.handleInbound(session, packet.getData());
            return null;
        }

        if (channel.namespace().equals("minecraft") && channel.value().equals("register")) {
            final byte[] data = packet.getData();
            if (BridgeProtocol.registerContainsChannel(data, BridgeProtocol.CHANNEL_ID)) {
                bridge.markModPresent(session);
                if (CONFIG.client.extra.bridge.stripRegisterChannel) {
                    final byte[] stripped = BridgeProtocol.stripChannelFromRegister(data, BridgeProtocol.CHANNEL_ID);
                    if (stripped != null) {
                        if (stripped.length == 0) return null;
                        return new ServerboundCustomPayloadPacket(channel, stripped);
                    }
                }
            }
        }

        return packet;
    }
}
