package com.aquarius.event.discord;

import lombok.Data;
import lombok.Getter;
import lombok.experimental.Accessors;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;

import static com.aquarius.util.ChatUtil.sanitizeChatMessage;

/**
 * Messages received in the relay channel, typically to be transformed to outgoing ingame chat messages
 */
@Data
@Accessors(fluent = true)
public class DiscordRelayChannelMessageReceivedEvent {
    private final MessageReceivedEvent event;
    @Getter(lazy = true) private final String message = processMessage();

    public String processMessage() {
        return sanitizeChatMessage(event.getMessage().getContentRaw());
    }
}
