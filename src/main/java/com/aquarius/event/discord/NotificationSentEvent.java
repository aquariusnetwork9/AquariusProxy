package com.aquarius.event.discord;

import com.aquarius.discord.Embed;
import org.jspecify.annotations.Nullable;

/**
 * Notification messages sent by {@link com.aquarius.discord.NotificationEventListener}
 *
 * Other notifications or informational messages are sent by other modules and not covered.
 *
 * For full coverage of main channel messages, see {@link MainChannelMessageSentEvent}
 */
public record NotificationSentEvent(
    @Nullable Embed embed,
    @Nullable String message
) { }
