package com.aquarius.discord;

import com.aquarius.Proxy;
import com.aquarius.event.chat.WhisperChatEvent;
import com.aquarius.feature.pearlchannel.PearlChannel;
import com.aquarius.feature.pearlchannel.PearlChannel.Reply;
import com.aquarius.module.impl.AutoLoadModule;
import com.aquarius.util.ChatUtil;
import com.github.rfresh2.EventConsumer;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.ISnowflake;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntry;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.aquarius.Globals.*;
import static com.github.rfresh2.EventConsumer.of;

/** Slash commands of the pearl channel. */
public final class PearlChannelBot {
    public static final PearlChannelBot INSTANCE = new PearlChannelBot();
    private static final String BUTTON = "pearlpull:";
    private static final String ACCOUNT = "account";

    private final PearlChannel channel = new PearlChannel(() -> CONFIG.discord.pearlChannel, new Bot(), () -> saveConfigAsync(), System::currentTimeMillis);
    private @Nullable String registeredGuild;

    private PearlChannelBot() {
        EVENT_BUS.subscribe(this, of(WhisperChatEvent.class, this::onWhisper));
    }

    public PearlChannel channel() {
        return channel;
    }

    List<EventConsumer<?>> listeners() {
        return List.of(
            of(SlashCommandInteractionEvent.class, this::onCommand),
            of(ButtonInteractionEvent.class, this::onButton)
        );
    }

    /** Registers the commands where the channel is, or takes them away again. Returns a problem to show. */
    public synchronized @Nullable String sync(@Nullable JDA jda) {
        var cfg = CONFIG.discord.pearlChannel;
        if (jda == null) return null;
        var target = cfg.enable && !cfg.channelId.isBlank() ? jda.getTextChannelById(cfg.channelId) : null;
        String guildId = target == null ? null : target.getGuild().getId();
        if (registeredGuild != null && !registeredGuild.equals(guildId)) {
            var old = jda.getGuildById(registeredGuild);
            if (old != null) old.updateCommands().queue();
            registeredGuild = null;
        }
        if (target == null) return cfg.enable ? "The bot can't see the pearl channel." : null;
        if (registeredGuild != null) return null;
        registeredGuild = guildId;
        target.getGuild().updateCommands().addCommands(commands()).queue(
            ok -> DISCORD_LOG.info("Pearl channel commands registered"),
            error -> {
                registeredGuild = null;
                DISCORD_LOG.error("Could not register the pearl channel commands", error);
                DISCORD.sendEmbedMessage(Embed.builder().title("Pearl Channel").errorColor()
                    .description("Discord refused the slash commands. Invite the bot again with the `applications.commands` scope."));
            });
        return null;
    }

    void stopped() {
        registeredGuild = null;
    }

    static List<CommandData> commands() {
        return List.of(
            Commands.slash("pearl", "Pull your pearl"),
            Commands.slash("pearls", "List your stored pearls"),
            Commands.slash("link", "Link your Minecraft account").addOption(OptionType.STRING, ACCOUNT, "Your Minecraft name", true),
            Commands.slash("accounts", "List your linked accounts"),
            Commands.slash("unlink", "Remove a linked account").addOption(OptionType.STRING, ACCOUNT, "The Minecraft name to remove", true)
        );
    }

    private void onCommand(SlashCommandInteractionEvent e) {
        String denied = channel.denied(e.getChannel().getId(), roles(e.getMember()));
        if (denied != null) { e.reply(denied).setEphemeral(true).queue(); return; }
        var option = e.getOption(ACCOUNT);
        String account = option == null ? "" : option.getAsString();
        String userId = e.getUser().getId(), userName = e.getUser().getName();
        e.deferReply(true).queue();
        run(e.getHook(), () -> switch (e.getName()) {
            case "pearl" -> channel.pull(userId, userName);
            case "pearls" -> channel.pearls(userId);
            case "accounts" -> channel.accounts(userId);
            case "link" -> channel.link(userId, userName, account, CONFIG.authentication.username,
                done -> e.getHook().editOriginal(done).queue(null, error -> DISCORD_LOG.debug("Link reply expired")));
            case "unlink" -> {
                var reply = channel.unlink(userId, account);
                DISCORD_LOG.info("{} ({}) unlink {}: {}", userName, userId, account, reply.text());
                yield reply;
            }
            default -> new Reply("Unknown command.", List.of());
        });
    }

    private void onButton(ButtonInteractionEvent e) {
        if (!e.getComponentId().startsWith(BUTTON)) return;
        String denied = channel.denied(e.getChannel().getId(), roles(e.getMember()));
        if (denied != null) { e.reply(denied).setEphemeral(true).queue(); return; }
        e.deferEdit().queue();
        run(e.getHook(), () -> channel.choose(e.getUser().getId(), e.getUser().getName(), e.getComponentId().substring(BUTTON.length())));
    }

    private void run(InteractionHook hook, java.util.function.Supplier<Reply> action) {
        EXECUTOR.execute(() -> {
            Reply reply;
            try {
                reply = action.get();
            } catch (Exception ex) {
                DISCORD_LOG.error("Pearl channel command failed", ex);
                reply = new Reply("Something went wrong. Tell the staff.", List.of());
            }
            hook.editOriginal(reply.text()).setComponents(rows(reply.choices())).queue();
        });
    }

    private static List<ActionRow> rows(List<PearlChannel.Choice> choices) {
        var rows = new ArrayList<ActionRow>();
        for (int i = 0; i < choices.size(); i += 5) {
            rows.add(ActionRow.of(choices.subList(i, Math.min(i + 5, choices.size())).stream()
                .map(c -> Button.primary(BUTTON + c.id(), c.label().length() > 80 ? c.label().substring(0, 80) : c.label()))
                .toList()));
        }
        return rows;
    }

    private static List<String> roles(@Nullable Member member) {
        return member == null ? List.of() : member.getRoles().stream().map(ISnowflake::getId).toList();
    }

    private void onWhisper(WhisperChatEvent event) {
        if (event.outgoing()) return;
        var linked = channel.whisper(event.sender().getProfileId(), event.sender().getName(), event.message());
        if (linked == null) return;
        Proxy.getInstance().getClient().sendAsync(ChatUtil.getWhisperChatPacket(linked.accountName(), linked.whisper()));
        linked.onLinked().accept("`" + linked.accountName() + "` is now linked to you. Pull your pearl with `/pearl`.");
        var embed = Embed.builder().title("Pearl Channel: Account Linked").primaryColor()
            .addField("Player", DiscordBot.escape(linked.accountName()))
            .addField("Discord", "<@" + linked.userId() + ">");
        if (linked.previousUserId() != null) embed.addField("Moved from", "<@" + linked.previousUserId() + ">");
        DISCORD.sendEmbedMessage(embed);
    }

    private static final class Bot implements PearlChannel.Game {
        @Override
        public @Nullable String unavailable() {
            var proxy = Proxy.getInstance();
            if (!proxy.isConnected() || proxy.isInQueue()) return "The bot is not on the server right now. Try again later.";
            if (proxy.hasActivePlayer()) return "Somebody is playing on the bot right now. Try again later.";
            return null;
        }

        @Override
        public @Nullable String onlineName(UUID uuid) {
            return CACHE.getTabListCache().get(uuid).map(PlayerListEntry::getName).orElse(null);
        }

        @Override
        public List<String> pearls(UUID uuid) {
            var player = CONFIG.client.extra.pearlPlus.players.get(uuid);
            return player == null ? List.of() : List.copyOf(player.pearls.keySet());
        }

        @Override
        public @Nullable String defaultPearl(UUID uuid) {
            return MODULE.get(AutoLoadModule.class).defaultPearlId(uuid);
        }

        @Override
        public AutoLoadModule.PullResult pull(UUID uuid, String name, String pearlId, String discordUser) {
            return MODULE.get(AutoLoadModule.class).requestPull(uuid, name, pearlId, discordUser);
        }
    }
}
