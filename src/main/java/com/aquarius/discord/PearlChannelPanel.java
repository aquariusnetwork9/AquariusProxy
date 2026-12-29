package com.aquarius.discord;

import com.aquarius.util.config.Config;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.DefaultValue;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.SelectTarget;
import net.dv8tion.jda.api.entities.ISnowflake;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.EntitySelectInteractionEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static com.aquarius.Globals.*;

public final class PearlChannelPanel extends DiscordPanel {
    private static final String PREFIX = "pearlchannel:";
    private static final String ENABLE = PREFIX + "enable", CHANNEL = PREFIX + "channel", ROLES = PREFIX + "roles";

    private static Config.Discord.PearlChannel cfg() { return CONFIG.discord.pearlChannel; }

    @Override protected String prefix() { return PREFIX; }

    @Override
    protected Embed embed() {
        var cfg = cfg();
        return new Embed().primaryColor().title("Pearl Channel")
            .description("Members link their Minecraft accounts and pull their own pearls with slash commands in this channel. "
                + "Nobody can pull for somebody else here, staff use the commands in the main channel.")
            .addField("Status", cfg.enable ? "ON" : "off", true)
            .addField("Channel", cfg.channelId.isBlank() ? "(unset)" : "<#" + cfg.channelId + ">", true)
            .addField("Roles", roles(cfg), true)
            .addField("Accounts per user", cfg.maxAccounts, true)
            .addField("Cooldown", cfg.cooldownSeconds + " s", true)
            .addField("Linked users", cfg.users.size(), true);
    }

    @Override
    protected List<ActionRow> components() {
        var cfg = cfg();
        var channel = EntitySelectMenu.create(CHANNEL, SelectTarget.CHANNEL).setChannelTypes(ChannelType.TEXT).setPlaceholder("Pearl channel…");
        if (!cfg.channelId.isBlank()) channel.setDefaultValues(DefaultValue.channel(cfg.channelId));
        var roles = EntitySelectMenu.create(ROLES, SelectTarget.ROLE).setRequiredRange(0, 25).setPlaceholder("Roles that can link and pull…");
        if (!cfg.roleIds.isEmpty()) roles.setDefaultValues(cfg.roleIds.stream().limit(25).map(DefaultValue::role).toList());
        return List.of(
            ActionRow.of(cfg.enable ? Button.success(ENABLE, "Pearl channel: ON") : Button.secondary(ENABLE, "Pearl channel: off")),
            ActionRow.of(channel.build()),
            ActionRow.of(roles.build())
        );
    }

    @Override
    protected boolean onButton(ButtonInteractionEvent e) {
        if (!ENABLE.equals(e.getComponentId())) return false;
        String problem = setEnabled(!cfg().enable);
        if (problem != null) { e.reply(problem).setEphemeral(true).queue(); return false; }
        return true;
    }

    @Override
    protected boolean onEntitySelect(EntitySelectInteractionEvent e) {
        var ids = e.getValues().stream().map(ISnowflake::getId).toList();
        if (ROLES.equals(e.getComponentId())) {
            cfg().roleIds = new ArrayList<>(ids);
            saveConfigAsync();
            return true;
        }
        if (!CHANNEL.equals(e.getComponentId()) || ids.isEmpty()) return false;
        String problem = setChannel(ids.getFirst());
        if (problem != null) { e.reply(problem).setEphemeral(true).queue(); return false; }
        return true;
    }

    /** Returns a problem, or null when it was changed. */
    public static String setEnabled(boolean on) {
        var cfg = cfg();
        if (on && cfg.channelId.isBlank()) return "Choose the pearl channel first.";
        if (on && cfg.roleIds.isEmpty()) return "Choose at least one role first.";
        cfg.enable = on;
        return apply();
    }

    public static String setChannel(String id) {
        if (id.equals(CONFIG.discord.channelId) || id.equals(CONFIG.discord.chatRelay.channelId) || id.equals(CONFIG.discord.membersChannel.channelId)) {
            return "The pearl channel must be a channel of its own, not the main, chat relay or members channel.";
        }
        cfg().channelId = id;
        return apply();
    }

    private static String apply() {
        saveConfigAsync();
        return PearlChannelBot.INSTANCE.sync(DISCORD.jda());
    }

    public static String roles(Config.Discord.PearlChannel cfg) {
        return cfg.roleIds.isEmpty() ? "(none)" : cfg.roleIds.stream().map(r -> "<@&" + r + ">").collect(Collectors.joining(" "));
    }
}
