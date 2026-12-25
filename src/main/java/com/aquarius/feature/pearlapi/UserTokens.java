package com.aquarius.feature.pearlapi;

import com.aquarius.util.config.Config.Client.Extra.PearlPlus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE_LOG;

public final class UserTokens {
    public static final Pattern MC_NAME = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    private UserTokens() { }

    public record Identity(String playerName) {
        public boolean isMaster() { return playerName == null; }
        public String rateLimitKey() { return isMaster() ? "master" : "user:" + playerName.toLowerCase(Locale.ROOT); }
        public boolean mayAccess(String requestedPlayer) {
            return isMaster() || playerName.equalsIgnoreCase(requestedPlayer);
        }
    }

    public static Identity authenticate(String header) {
        if (header == null) return null;
        String token = header.trim();
        if (token.regionMatches(true, 0, "Bearer ", 0, 7)) token = token.substring(7).trim();
        if (token.isEmpty()) return null;

        String master = CONFIG.client.extra.pearlPlus.webApi.authToken;
        if (CONFIG.client.extra.pearlPlus.webApi.masterTokenEnabled && master != null && !master.isEmpty()
            && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), master.getBytes(StandardCharsets.UTF_8))) {
            return new Identity(null);
        }

        byte[] hash = sha256(token);
        synchronized (LOCK) {
            for (PearlPlus.WebApi.ApiUser user : CONFIG.client.extra.pearlPlus.webApi.users.values()) {
                if (user == null || user.tokenHash == null || user.playerName == null) continue;
                byte[] stored;
                try {
                    stored = HexFormat.of().parseHex(user.tokenHash);
                } catch (IllegalArgumentException e) {
                    continue;
                }
                if (MessageDigest.isEqual(hash, stored)) {
                    return new Identity(user.playerName);
                }
            }
        }
        return null;
    }

    public static String issue(String playerName) {
        String token = newToken();
        var user = new PearlPlus.WebApi.ApiUser();
        user.playerName = playerName;
        user.tokenHash = HexFormat.of().formatHex(sha256(token));
        user.createdAt = System.currentTimeMillis();
        synchronized (LOCK) {
            CONFIG.client.extra.pearlPlus.webApi.users.put(playerName.toLowerCase(Locale.ROOT), user);
        }
        return token;
    }

    public static final int TOKEN_LENGTH = 7;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    public static String newToken() {
        while (true) {
            StringBuilder sb = new StringBuilder(TOKEN_LENGTH);
            for (int i = 0; i < TOKEN_LENGTH; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            String token = sb.toString();
            if (token.equals(CONFIG.client.extra.pearlPlus.webApi.authToken)) continue;
            String hash = HexFormat.of().formatHex(sha256(token));
            boolean clash;
            synchronized (LOCK) {
                clash = CONFIG.client.extra.pearlPlus.webApi.users.values().stream().anyMatch(u -> u != null && hash.equalsIgnoreCase(u.tokenHash));
            }
            if (!clash) return token;
        }
    }

    public static boolean revoke(String playerName) {
        synchronized (LOCK) {
            return CONFIG.client.extra.pearlPlus.webApi.users.remove(playerName.toLowerCase(Locale.ROOT)) != null;
        }
    }

    public static long issuedAt(String playerName) {
        synchronized (LOCK) {
            PearlPlus.WebApi.ApiUser user = CONFIG.client.extra.pearlPlus.webApi.users.get(playerName.toLowerCase(Locale.ROOT));
            return user == null ? 0 : user.createdAt;
        }
    }

    public static List<String> listPlayers() {
        synchronized (LOCK) {
            List<String> names = new ArrayList<>();
            for (PearlPlus.WebApi.ApiUser user : CONFIG.client.extra.pearlPlus.webApi.users.values()) {
                if (user != null && user.playerName != null) names.add(user.playerName);
            }
            names.sort(String.CASE_INSENSITIVE_ORDER);
            return names;
        }
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
