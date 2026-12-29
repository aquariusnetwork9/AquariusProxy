package com.aquarius.discord;

import com.github.rfresh2.EventConsumer;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.entities.ISnowflake;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.EntitySelectInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static com.aquarius.Globals.CONFIG;
import static com.github.rfresh2.EventConsumer.of;

public abstract class DiscordPanel {
    protected abstract String prefix();

    protected abstract Embed embed();

    protected abstract List<ActionRow> components();

    protected boolean onButton(ButtonInteractionEvent e) { return false; }

    protected boolean onSelect(StringSelectInteractionEvent e) { return false; }

    protected boolean onEntitySelect(EntitySelectInteractionEvent e) { return false; }

    protected boolean onModal(ModalInteractionEvent e) { return false; }

    public final void open(MessageChannel channel) {
        channel.sendMessageEmbeds(embed().toJDAEmbed()).setComponents(components()).queue();
    }

    protected final void rerender(IMessageEditCallback e) {
        e.editMessageEmbeds(embed().toJDAEmbed()).setComponents(components()).queue();
    }

    protected static boolean owner(@Nullable Member m) {
        return m != null && m.getRoles().stream().map(ISnowflake::getId)
            .anyMatch(DiscordBot::isManagerRole);
    }

    public final List<EventConsumer<?>> listeners() {
        return List.of(
            of(ButtonInteractionEvent.class, this::dispatchButton),
            of(StringSelectInteractionEvent.class, this::dispatchSelect),
            of(EntitySelectInteractionEvent.class, this::dispatchEntitySelect),
            of(ModalInteractionEvent.class, this::dispatchModal)
        );
    }

    private void dispatchButton(ButtonInteractionEvent e) {
        if (e.getComponentId() == null || !e.getComponentId().startsWith(prefix())) return;
        if (!owner(e.getMember())) { e.reply("Not authorized.").setEphemeral(true).queue(); return; }
        if (onButton(e) && !e.isAcknowledged()) rerender(e);
    }

    private void dispatchSelect(StringSelectInteractionEvent e) {
        if (e.getComponentId() == null || !e.getComponentId().startsWith(prefix())) return;
        if (!owner(e.getMember())) { e.reply("Not authorized.").setEphemeral(true).queue(); return; }
        if (onSelect(e) && !e.isAcknowledged()) rerender(e);
    }

    private void dispatchEntitySelect(EntitySelectInteractionEvent e) {
        if (e.getComponentId() == null || !e.getComponentId().startsWith(prefix())) return;
        if (!owner(e.getMember())) { e.reply("Not authorized.").setEphemeral(true).queue(); return; }
        if (onEntitySelect(e) && !e.isAcknowledged()) rerender(e);
    }

    private void dispatchModal(ModalInteractionEvent e) {
        if (e.getModalId() == null || !e.getModalId().startsWith(prefix())) return;
        if (!owner(e.getMember())) { e.reply("Not authorized.").setEphemeral(true).queue(); return; }
        if (onModal(e) && !e.isAcknowledged()) rerender(e);
    }
}
