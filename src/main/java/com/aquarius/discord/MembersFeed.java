package com.aquarius.discord;

import com.aquarius.feature.permissions.Role;
import com.aquarius.util.config.Config;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.DISCORD;

public final class MembersFeed {
    private MembersFeed() {}

    public enum Notice { ONLINE, OFFLINE, QUEUE, PRIO, PEARL_PULL, VISUAL_RANGE }

    private static final Set<String> COORD_FIELDS = Set.of("coordinates", "position", "our position", "distance");
    private static final Set<String> IP_FIELDS = Set.of("proxy ip", "ip");
    private static final Pattern COORD_TUPLE = Pattern.compile("\\|{0,2}\\[\\s*-?\\d[\\d,\\s.-]*]\\|{0,2}");

    public static void mirror(Notice notice, Embed adminEmbed) {
        final Config.Discord.MembersChannel cfg = CONFIG.discord.membersChannel;
        if (!cfg.enable || cfg.channelId == null || cfg.channelId.isBlank()) return;
        final Role audience = Role.fromString(cfg.audienceRole);
        final Role need = noticeMinRole(notice, cfg);
        if (need == null || !audience.atLeast(need)) return;
        final boolean forceStripCoords = notice == Notice.VISUAL_RANGE && !cfg.visualRangeCoords;
        DISCORD.sendEmbedMessageToChannelIdOrDrop(cfg.channelId, scrub(adminEmbed.copy(), audience, cfg, forceStripCoords));
    }

    private static Role noticeMinRole(Notice n, Config.Discord.MembersChannel cfg) {
        final String s = switch (n) {
            case ONLINE -> cfg.onlineRole;
            case OFFLINE -> cfg.offlineRole;
            case QUEUE -> cfg.queueRole;
            case PRIO -> cfg.prioRole;
            case PEARL_PULL -> cfg.pearlPullRole;
            case VISUAL_RANGE -> cfg.visualRangeRole;
        };
        if (s == null || s.isBlank() || s.equalsIgnoreCase("off")) return null;
        return Role.fromString(s);
    }

    private static Embed scrub(Embed e, Role audience, Config.Discord.MembersChannel cfg, boolean forceStripCoords) {
        final boolean stripCoords = forceStripCoords || !audience.atLeast(Role.fromString(cfg.coordsRole));
        final boolean stripIp = !audience.atLeast(Role.fromString(cfg.proxyIpRole));

        if (stripCoords || stripIp) {
            e.fields().removeIf(f -> {
                final String name = f.name() == null ? "" : f.name().toLowerCase(Locale.ROOT).trim();
                return (stripCoords && COORD_FIELDS.contains(name)) || (stripIp && IP_FIELDS.contains(name));
            });
        }
        if (stripCoords) {
            if (e.description() != null) {
                e.description(COORD_TUPLE.matcher(e.description()).replaceAll("[redacted]"));
            }
            final List<Embed.Field> fs = e.fields();
            for (int i = 0; i < fs.size(); i++) {
                final Embed.Field f = fs.get(i);
                if (f.value() != null && f.value().indexOf('[') >= 0) {
                    final String v = COORD_TUPLE.matcher(f.value()).replaceAll("[redacted]");
                    if (!v.equals(f.value())) fs.set(i, new Embed.Field(f.name(), v, f.inline()));
                }
            }
        }
        return e;
    }
}
