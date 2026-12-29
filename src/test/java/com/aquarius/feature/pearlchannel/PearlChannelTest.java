package com.aquarius.feature.pearlchannel;

import com.aquarius.feature.pearlchannel.PearlChannel.Reply;
import com.aquarius.module.impl.AutoLoadModule.PullResult;
import com.aquarius.util.config.Config;
import com.google.gson.Gson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PearlChannelTest {
    private static final String ANN = "1", BOB = "2";
    private static final UUID A1 = new UUID(0, 1), A2 = new UUID(0, 2), B1 = new UUID(0, 3);

    private final Config.Discord.PearlChannel cfg = new Config.Discord.PearlChannel();
    private final Map<UUID, String> online = new HashMap<>();
    private final Map<UUID, List<String>> pearls = new HashMap<>();
    private final List<String> pulls = new ArrayList<>();
    private String unavailable;
    private long now = 1_000_000;
    private int saves;
    private String linkedMessage;
    private PearlChannel channel;

    @BeforeEach
    void setUp() {
        cfg.enable = true;
        cfg.channelId = "100";
        cfg.roleIds = List.of("7", "8");
        channel = new PearlChannel(() -> cfg, new PearlChannel.Game() {
            @Override public String unavailable() { return unavailable; }
            @Override public String onlineName(UUID uuid) { return online.get(uuid); }
            @Override public List<String> pearls(UUID uuid) { return pearls.getOrDefault(uuid, List.of()); }
            @Override public String defaultPearl(UUID uuid) { return pearls(uuid).isEmpty() ? null : pearls(uuid).getLast(); }
            @Override public PullResult pull(UUID uuid, String name, String pearlId, String user) {
                pulls.add(name + "/" + pearlId + "/" + user);
                return new PullResult(true, true, "Loading");
            }
        }, () -> saves++, () -> now);
        online.put(A1, "AnnOne");
        online.put(A2, "AnnTwo");
        online.put(B1, "BobOne");
        pearls.put(A1, List.of("Base"));
        pearls.put(A2, List.of("Base", "Farm"));
        pearls.put(B1, List.of("Base"));
    }

    private static String code(Reply reply) {
        var m = Pattern.compile("/w TheBot (\\w{6})\n").matcher(reply.text());
        assertTrue(m.find(), reply.text());
        return m.group(1);
    }

    private String askCode(String user, String name) {
        return code(channel.link(user, "user" + user, name, "TheBot", m -> linkedMessage = m));
    }

    private void link(String user, UUID uuid, String name) {
        var linked = channel.whisper(uuid, name, askCode(user, name));
        assertNotNull(linked);
        assertEquals(user, linked.userId());
    }

    @Test
    void onlyListedRolesInThePearlChannel() {
        assertNull(channel.denied("100", List.of("5", "8")));
        assertNotNull(channel.denied("100", List.of("5")));
        assertNotNull(channel.denied("100", List.of()));
        assertNotNull(channel.denied("200", List.of("7")));
        cfg.roleIds = List.of();
        assertNotNull(channel.denied("100", List.of("7")));
        cfg.roleIds = List.of("7");
        cfg.enable = false;
        assertNotNull(channel.denied("100", List.of("7")));
    }

    @Test
    void linksOnlyWithTheCodeFromThatAccount() {
        String code = askCode(ANN, "annone");
        assertNull(channel.whisper(B1, "BobOne", code));
        assertNull(channel.whisper(A1, "AnnOne", "load"));
        assertNull(channel.whisper(A1, "AnnOne", code + "x"));
        var linked = channel.whisper(A1, "AnnOne", " " + code.toLowerCase() + " ");
        assertNotNull(linked);
        assertEquals("AnnOne", cfg.users.get(ANN).accounts.get(A1));
        assertEquals(1, saves);
        assertNull(channel.whisper(A1, "AnnOne", code), "works once");
    }

    @Test
    void codesExpireAndOnlyTheNewestCounts() {
        String old = askCode(ANN, "AnnOne");
        String newer = askCode(ANN, "AnnOne");
        assertNull(channel.whisper(A1, "AnnOne", old));
        now += PearlChannel.CODE_MILLIS + 1;
        assertNull(channel.whisper(A1, "AnnOne", newer));
        assertTrue(cfg.users.isEmpty());
    }

    @Test
    void limitsAccountsPerUser() {
        cfg.maxAccounts = 1;
        link(ANN, A1, "AnnOne");
        assertTrue(channel.link(ANN, "ann", "AnnTwo", "TheBot", m -> {}).text().contains("1 linked"));
        channel.unlink(ANN, "annone");
        link(ANN, A2, "AnnTwo");
    }

    @Test
    void anAccountBelongsToOneDiscordUser() {
        link(ANN, A1, "AnnOne");
        var moved = channel.whisper(A1, "AnnOne", askCode(BOB, "AnnOne"));
        assertNotNull(moved);
        assertEquals(ANN, moved.previousUserId());
        assertFalse(cfg.users.containsKey(ANN));
        channel.pull(ANN, "ann");
        assertTrue(pulls.isEmpty());
    }

    @Test
    void pullsStraightAwayWithOnePearl() {
        link(ANN, A1, "AnnOne");
        assertTrue(channel.pull(ANN, "ann").choices().isEmpty());
        assertEquals(List.of("AnnOne/Base/<@1> (ann)"), pulls);
    }

    @Test
    void neverPullsWithoutOwnOnlineAccount() {
        channel.pull(ANN, "ann");
        link(BOB, B1, "BobOne");
        channel.pull(ANN, "ann");
        online.remove(B1);
        assertTrue(channel.pull(BOB, "bob").text().contains("online"));
        online.put(B1, "BobOne");
        unavailable = "The bot is not on the server right now.";
        assertEquals(unavailable, channel.pull(BOB, "bob").text());
        assertTrue(pulls.isEmpty());
    }

    @Test
    void offersOnlyOnlineAccountsAndTheDefaultFirst() {
        link(ANN, A1, "AnnOne");
        link(ANN, A2, "AnnTwo");
        assertEquals(List.of("AnnOne · Base", "AnnTwo · Farm", "AnnTwo · Base"), channel.pull(ANN, "ann").choices().stream().map(PearlChannel.Choice::label).toList());
        online.remove(A1);
        assertEquals(List.of("Farm", "Base"), channel.pull(ANN, "ann").choices().stream().map(PearlChannel.Choice::label).toList());
    }

    @Test
    void choicesAreOnlyForTheirOwner() {
        link(ANN, A2, "AnnTwo");
        link(BOB, B1, "BobOne");
        var choices = channel.pull(ANN, "ann").choices();
        channel.choose(BOB, "bob", choices.getFirst().id());
        assertTrue(pulls.isEmpty());
        channel.choose(ANN, "ann", choices.getFirst().id());
        assertEquals(List.of("AnnTwo/Farm/<@1> (ann)"), pulls);
        now += 60_000;
        channel.choose(ANN, "ann", choices.get(1).id());
        assertEquals(1, pulls.size(), "the other button is used up");
    }

    @Test
    void choicesAreCheckedAgain() {
        link(ANN, A2, "AnnTwo");
        var choice = channel.pull(ANN, "ann").choices().getFirst();
        channel.unlink(ANN, "AnnTwo");
        channel.choose(ANN, "ann", choice.id());
        link(ANN, A2, "AnnTwo");
        choice = channel.pull(ANN, "ann").choices().getFirst();
        online.remove(A2);
        channel.choose(ANN, "ann", choice.id());
        online.put(A2, "AnnTwo");
        choice = channel.pull(ANN, "ann").choices().getFirst();
        pearls.put(A2, List.of("Base"));
        channel.choose(ANN, "ann", choice.id());
        now += 6 * 60_000;
        channel.choose(ANN, "ann", choice.id());
        assertTrue(pulls.isEmpty());
    }

    @Test
    void cooldownPerUserAndOnePearlAtATime() {
        link(ANN, A1, "AnnOne");
        link(BOB, B1, "BobOne");
        channel.pull(ANN, "ann");
        assertTrue(channel.pull(BOB, "bob").text().contains("busy"));
        now += 11_000;
        assertTrue(channel.pull(ANN, "ann").text().contains("19 s"), channel.pull(ANN, "ann").text());
        channel.pull(BOB, "bob");
        now += 30_000;
        channel.pull(ANN, "ann");
        assertEquals(3, pulls.size());
    }

    @Test
    void staffCanRemoveLinksButNotPull() {
        link(ANN, A1, "AnnOne");
        assertNull(channel.removeLink("Nobody"));
        assertEquals(ANN, channel.removeLink("annone"));
        link(ANN, A1, "AnnOne");
        link(ANN, A2, "AnnTwo");
        assertEquals(2, channel.removeUser(ANN));
        assertTrue(cfg.users.isEmpty());
    }

    @Test
    void linksSurviveTheConfigFile() {
        link(ANN, A1, "AnnOne");
        var read = new Gson().fromJson(new Gson().toJson(cfg), Config.Discord.PearlChannel.class);
        assertEquals("AnnOne", read.users.get(ANN).accounts.get(A1));
        assertEquals(List.of("7", "8"), read.roleIds);
    }
}
