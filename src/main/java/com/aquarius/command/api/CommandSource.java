package com.aquarius.command.api;

import com.aquarius.discord.Embed;
import com.aquarius.feature.permissions.Subject;

import java.util.List;

public interface CommandSource {
    String name();
    default String commandPrefix() {
        return "";
    }
    boolean validateAccountOwner(CommandContext ctx);

    default Subject resolveSubject(CommandContext ctx) {
        return Subject.allPermissions(name());
    }

    void logEmbed(CommandContext ctx, Embed embed);
    default void logMultiLine(List<String> multiLine) {}
}
