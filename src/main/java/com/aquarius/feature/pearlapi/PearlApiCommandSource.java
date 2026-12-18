package com.aquarius.feature.pearlapi;

import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandOutputHelper;
import com.aquarius.command.api.CommandSource;
import com.aquarius.discord.Embed;

public class PearlApiCommandSource implements CommandSource {
    public static final PearlApiCommandSource INSTANCE = new PearlApiCommandSource();

    @Override
    public String name() {
        return "PearlApi";
    }

    @Override
    public boolean validateAccountOwner(final CommandContext ctx) {
        return true;
    }

    @Override
    public void logEmbed(final CommandContext ctx, final Embed embed) {
        CommandOutputHelper.logEmbedOutputToTerminal(embed);
        CommandOutputHelper.logEmbedOutputToDiscord(embed);
    }
}
