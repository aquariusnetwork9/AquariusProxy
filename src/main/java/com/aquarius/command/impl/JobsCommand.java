package com.aquarius.command.impl;

import com.aquarius.command.api.Command;
import com.aquarius.command.api.CommandCategory;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandUsage;
import com.aquarius.feature.job.JobReport;
import com.aquarius.feature.job.Jobs;
import com.aquarius.util.math.MathHelper;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import java.time.Duration;

public class JobsCommand extends Command {
    private static final int MAX_LINES = 20;

    @Override
    public CommandUsage commandUsage() {
        return CommandUsage.builder()
            .name("jobs")
            .category(CommandCategory.INFO)
            .description("""
                Shows what the bot is working on, and how its last jobs ended: finished, or stopped early and why.

                Covers crafting, enchanting, renaming, kits, bundles, trading, rolling villagers, building, highways,
                mining, stash scans, orders, regears, pearl drops and trips.

                Discord messages about it: `discordNotifications jobs on/off`
                """)
            .build();
    }

    @Override
    public LiteralArgumentBuilder<CommandContext> register() {
        return command("jobs").executes(c -> {
            var embed = c.getSource().getEmbed().title("Jobs").primaryColor();
            var reports = Jobs.all();
            if (reports.isEmpty()) {
                embed.description("No jobs since the bot started");
                return;
            }
            var sb = new StringBuilder();
            reports.stream().limit(MAX_LINES).forEach(r -> sb.append(line(r)).append('\n'));
            embed.description(sb.toString().trim());
        });
    }

    private static String line(JobReport r) {
        var sb = new StringBuilder("**").append(r.title()).append("**");
        if (r.partOf() != null) sb.append(" for ").append(r.partOf());
        if (r.active()) sb.append(", for ").append(MathHelper.formatDuration(r.took())).append(" now");
        else sb.append(", ").append(MathHelper.formatDuration(Duration.ofMillis(System.currentTimeMillis() - r.endedAt()))).append(" ago");
        if (!r.text().isEmpty()) sb.append(": ").append(r.notice());
        return sb.toString();
    }
}
