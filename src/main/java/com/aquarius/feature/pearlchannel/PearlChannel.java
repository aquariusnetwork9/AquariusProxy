package com.aquarius.feature.pearlchannel;

import com.aquarius.module.impl.AutoLoadModule.PullResult;
import com.aquarius.util.config.Config;
import org.jspecify.annotations.Nullable;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** The rules of the Discord pearl channel: who may link, and whose pearls a user can pull (only their own). */
public final class PearlChannel {
    public static final long CODE_MILLIS = 10 * 60_000L;
    private static final long CHOICE_MILLIS = 5 * 60_000L;
    private static final long BUSY_MILLIS = 10_000L;
    private static final int MAX_CHOICES = 25;
    private static final int CODE_LENGTH = 6;
    private static final String CODE_CHARS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final Pattern MC_NAME = Pattern.compile("\\.?\\w{1,16}");

    /** The bot as seen from Discord. */
    public interface Game {
        /** Why nobody can be served right now, null when ready. */
        @Nullable String unavailable();

        /** Current name, null when the player is not on the server. */
        @Nullable String onlineName(UUID uuid);

        List<String> pearls(UUID uuid);

        @Nullable String defaultPearl(UUID uuid);

        PullResult pull(UUID uuid, String name, String pearlId, String discordUser);
    }

    public record Choice(String id, String label) {}

    public record Reply(String text, List<Choice> choices) {
        static Reply of(String text) { return new Reply(text, List.of()); }
    }

    public record Linked(String userId, String accountName, String whisper, Consumer<String> onLinked, @Nullable String previousUserId) {}

    private record PendingLink(String userId, String userName, String accountName, String code, long until, Consumer<String> onLinked) {}

    private record PendingPull(String userId, UUID uuid, String pearlId, long until) {}

    private record Option(UUID uuid, String name, String pearlId, boolean isDefault) {}

    private final Supplier<Config.Discord.PearlChannel> config;
    private final Game game;
    private final Runnable save;
    private final LongSupplier clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, PendingLink> pendingLinks = new HashMap<>();
    private final Map<String, PendingPull> pendingPulls = new HashMap<>();
    private final Map<String, Long> lastPulls = new HashMap<>();
    private long busyUntil;

    public PearlChannel(Supplier<Config.Discord.PearlChannel> config, Game game, Runnable save, LongSupplier clock) {
        this.config = config;
        this.game = game;
        this.save = save;
        this.clock = clock;
    }

    /** Null when this user may use the commands here. */
    public @Nullable String denied(String channelId, Collection<String> roleIds) {
        var cfg = config.get();
        if (!cfg.enable || cfg.channelId.isBlank()) return "The pearl channel is off.";
        if (!cfg.channelId.equals(channelId)) return "Use this in <#" + cfg.channelId + ">.";
        if (cfg.roleIds.stream().noneMatch(roleIds::contains)) return "You don't have a role that can use the pearl channel.";
        return null;
    }

    public synchronized Reply link(String userId, String userName, String accountName, String botName, Consumer<String> onLinked) {
        String name = accountName.trim();
        if (!MC_NAME.matcher(name).matches()) return Reply.of("That is not a valid Minecraft name.");
        var accounts = accountsOf(userId);
        if (accounts.values().stream().anyMatch(name::equalsIgnoreCase)) return Reply.of("`" + name + "` is already linked to you.");
        int max = config.get().maxAccounts;
        if (accounts.size() >= max) return Reply.of("You already have " + max + " linked accounts. Remove one with `/unlink` first.");
        String off = game.unavailable();
        if (off != null) return Reply.of(off);
        String code = newCode();
        pendingLinks.put(userId, new PendingLink(userId, userName, name, code, clock.getAsLong() + CODE_MILLIS, onLinked));
        return Reply.of("Join the server as `" + name + "` and whisper this code to the bot:\n```\n/w " + botName + " " + code + "\n```"
            + "The code works once, for 10 minutes. Don't whisper a code somebody else gave you.");
    }

    /** Null when the whisper is not a valid link code from the right account. */
    public synchronized @Nullable Linked whisper(UUID uuid, String name, String message) {
        if (!config.get().enable || pendingLinks.isEmpty()) return null;
        long now = clock.getAsLong();
        pendingLinks.values().removeIf(p -> p.until < now);
        String code = message.trim().toUpperCase(Locale.ROOT);
        var pending = pendingLinks.values().stream()
            .filter(p -> p.code.equals(code) && p.accountName.equalsIgnoreCase(name))
            .findFirst().orElse(null);
        if (pending == null) return null;
        pendingLinks.remove(pending.userId);

        String previous = ownerOf(uuid);
        var users = new LinkedHashMap<>(config.get().users);
        if (previous != null) without(users, previous, uuid);
        var accounts = new LinkedHashMap<>(accountsIn(users, pending.userId));
        if (accounts.size() >= config.get().maxAccounts) return null;
        accounts.put(uuid, name);
        users.put(pending.userId, user(pending.userName, accounts));
        store(users);
        return new Linked(pending.userId, name, "Linked to Discord user " + pending.userName + ". Not you? Tell the staff.",
            pending.onLinked, pending.userId.equals(previous) ? null : previous);
    }

    public synchronized Reply pull(String userId, String userName) {
        var accounts = accountsOf(userId);
        if (accounts.isEmpty()) return Reply.of("You have no linked accounts yet. Start with `/link`.");
        String off = notReady(userId);
        if (off != null) return Reply.of(off);

        var options = new ArrayList<Option>();
        var online = new ArrayList<String>();
        for (var uuid : accounts.keySet()) {
            String name = game.onlineName(uuid);
            if (name == null) continue;
            online.add(name);
            String standard = game.defaultPearl(uuid);
            for (String pearl : game.pearls(uuid)) options.add(new Option(uuid, name, pearl, pearl.equals(standard)));
        }
        if (online.isEmpty()) return Reply.of("None of your linked accounts are online. Your pearl stays where it is.");
        if (options.isEmpty()) return Reply.of("No pearls are stored for " + names(online) + ".");
        if (options.size() == 1) return start(userId, userName, options.getFirst().uuid, options.getFirst().name, options.getFirst().pearlId);

        long until = clock.getAsLong() + CHOICE_MILLIS;
        pendingPulls.values().removeIf(p -> p.until < clock.getAsLong() || p.userId.equals(userId));
        options.sort((a, b) -> Boolean.compare(b.isDefault, a.isDefault));
        var choices = new ArrayList<Choice>();
        for (var o : options.subList(0, Math.min(options.size(), MAX_CHOICES))) {
            String id = UUID.randomUUID().toString();
            pendingPulls.put(id, new PendingPull(userId, o.uuid, o.pearlId, until));
            choices.add(new Choice(id, online.size() > 1 ? o.name + " · " + o.pearlId : o.pearlId));
        }
        return new Reply("Which pearl?", choices);
    }

    public synchronized Reply choose(String userId, String userName, String choiceId) {
        var choice = pendingPulls.get(choiceId);
        if (choice == null || choice.until < clock.getAsLong()) return Reply.of("That choice has expired. Use `/pearl` again.");
        if (!choice.userId.equals(userId)) return Reply.of("That is not your pearl.");
        pendingPulls.values().removeIf(p -> p.userId.equals(userId));
        String off = notReady(userId);
        if (off != null) return Reply.of(off);
        if (!accountsOf(userId).containsKey(choice.uuid)) return Reply.of("That account is not linked to you any more.");
        String name = game.onlineName(choice.uuid);
        if (name == null) return Reply.of("That account is not online any more. Your pearl stays where it is.");
        if (!game.pearls(choice.uuid).contains(choice.pearlId)) return Reply.of("That pearl is gone. Use `/pearl` again.");
        return start(userId, userName, choice.uuid, name, choice.pearlId);
    }

    private @Nullable String notReady(String userId) {
        String off = game.unavailable();
        if (off != null) return off;
        long now = clock.getAsLong();
        long wait = lastPulls.getOrDefault(userId, Long.MIN_VALUE / 2) + config.get().cooldownSeconds * 1000L - now;
        if (wait > 0) return "You just pulled a pearl. Try again in " + (wait + 999) / 1000 + " s.";
        if (busyUntil > now) return "The bot is busy with another pearl. Try again in a few seconds.";
        return null;
    }

    private Reply start(String userId, String userName, UUID uuid, String name, String pearlId) {
        var result = game.pull(uuid, name, pearlId, "<@" + userId + "> (" + userName + ")");
        if (!result.started()) return Reply.of(result.message());
        lastPulls.put(userId, clock.getAsLong());
        busyUntil = clock.getAsLong() + BUSY_MILLIS;
        return Reply.of("`" + name + "`: " + result.message() + "\nStay online until you arrive.");
    }

    public synchronized Reply pearls(String userId) {
        var accounts = accountsOf(userId);
        if (accounts.isEmpty()) return Reply.of("You have no linked accounts yet. Start with `/link`.");
        var text = new StringBuilder();
        accounts.forEach((uuid, name) -> {
            var pearls = game.pearls(uuid);
            text.append("**").append(plain(name)).append("**: ");
            text.append(pearls.isEmpty() ? "no pearls" : names(pearls)).append('\n');
        });
        return Reply.of(shorten(text.toString()));
    }

    public synchronized Reply accounts(String userId) {
        var accounts = accountsOf(userId);
        if (accounts.isEmpty()) return Reply.of("You have no linked accounts yet. Start with `/link`.");
        return Reply.of("Your accounts (" + accounts.size() + " of " + config.get().maxAccounts + "): " + names(accounts.values()));
    }

    public synchronized Reply unlink(String userId, String accountName) {
        var uuid = find(accountsOf(userId), accountName);
        if (uuid == null) return Reply.of("That account is not linked to you. See `/accounts`.");
        remove(userId, uuid);
        return Reply.of("`" + accountName.trim() + "` is no longer linked to you.");
    }

    /** For staff, by Minecraft name. Returns the Discord user it was linked to. */
    public synchronized @Nullable String removeLink(String accountName) {
        for (String userId : config.get().users.keySet()) {
            var uuid = find(accountsOf(userId), accountName);
            if (uuid == null) continue;
            remove(userId, uuid);
            return userId;
        }
        return null;
    }

    public synchronized int removeUser(String userId) {
        int count = accountsOf(userId).size();
        var users = new LinkedHashMap<>(config.get().users);
        users.remove(userId);
        store(users);
        return count;
    }

    private void remove(String userId, UUID uuid) {
        var users = new LinkedHashMap<>(config.get().users);
        without(users, userId, uuid);
        store(users);
    }

    private static void without(Map<String, Config.Discord.LinkedUser> users, String userId, UUID uuid) {
        var accounts = new LinkedHashMap<>(accountsIn(users, userId));
        accounts.remove(uuid);
        if (accounts.isEmpty()) users.remove(userId);
        else users.put(userId, user(users.get(userId).name, accounts));
    }

    /** A new map each time, the config may be saved while this runs. */
    private void store(Map<String, Config.Discord.LinkedUser> users) {
        config.get().users = users;
        save.run();
    }

    private Map<UUID, String> accountsOf(String userId) {
        return accountsIn(config.get().users, userId);
    }

    private static Map<UUID, String> accountsIn(Map<String, Config.Discord.LinkedUser> users, String userId) {
        var user = users.get(userId);
        return user == null ? Map.of() : user.accounts;
    }

    private @Nullable String ownerOf(UUID uuid) {
        for (var e : config.get().users.entrySet()) if (e.getValue().accounts.containsKey(uuid)) return e.getKey();
        return null;
    }

    private static @Nullable UUID find(Map<UUID, String> accounts, String name) {
        for (var e : accounts.entrySet()) if (e.getValue().equalsIgnoreCase(name.trim())) return e.getKey();
        return null;
    }

    private static Config.Discord.LinkedUser user(String name, Map<UUID, String> accounts) {
        var user = new Config.Discord.LinkedUser();
        user.name = name;
        user.accounts = accounts;
        return user;
    }

    private String newCode() {
        var code = new StringBuilder();
        for (int i = 0; i < CODE_LENGTH; i++) code.append(CODE_CHARS.charAt(random.nextInt(CODE_CHARS.length())));
        return code.toString();
    }

    private static String names(Collection<String> names) {
        return shorten(String.join(", ", names.stream().map(n -> "`" + plain(n) + "`").toList()));
    }

    private static String plain(String s) {
        return s.replace("`", "'").replace("*", "");
    }

    private static String shorten(String s) {
        return s.length() <= 1800 ? s : s.substring(0, 1800) + "…";
    }
}
