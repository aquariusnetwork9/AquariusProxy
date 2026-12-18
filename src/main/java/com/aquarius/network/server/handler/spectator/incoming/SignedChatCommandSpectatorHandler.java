package com.aquarius.network.server.handler.spectator.incoming;

import com.aquarius.Proxy;
import com.aquarius.command.api.CommandContext;
import com.aquarius.network.codec.PacketHandler;
import com.aquarius.network.server.ServerSession;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatCommandSignedPacket;

import static com.aquarius.Globals.*;

public class SignedChatCommandSpectatorHandler implements PacketHandler<ServerboundChatCommandSignedPacket, ServerSession> {
    @Override
    public ServerboundChatCommandSignedPacket apply(final ServerboundChatCommandSignedPacket packet, final ServerSession session) {
        final String command = packet.getCommand();
        if (command.isBlank()) return packet;
        if (CONFIG.inGameCommands.slashCommands
            && CONFIG.inGameCommands.enable
            && CONFIG.server.spectator.fullCommandsEnabled
            && CONFIG.server.spectator.fullCommandsAcceptSlashCommands
            && (CONFIG.server.spectator.fullCommandsRequireRegularWhitelist
            ? PLAYER_LISTS.getWhitelist().contains(session.getProfileCache().getProfile().getId())
            : true)
        ) {
            var zenithHandled = IN_GAME_COMMAND.handleInGameCommandSpectator(
                command,
                session,
                CONFIG.server.spectator.fullCommandsPrioritizeServerCommands
            );
            if (zenithHandled) {
                return null;
            }
            if (CONFIG.server.spectator.fullCommandsServerCommands
                && IN_GAME_COMMAND.matchesServerCommand(command, CommandContext.createSpectatorContext(command, session))
            ) {
                Proxy.getInstance().getClient().sendAsync(packet);
                return null;
            } else {
                session.sendAsyncAlert("<red>Unknown command!");
            }
        }
        return null;
    }
}
