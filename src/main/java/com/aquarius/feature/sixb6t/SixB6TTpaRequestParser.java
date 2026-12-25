package com.aquarius.feature.sixb6t;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 6b6t sends player chat as system messages, so lines shaped like chat must be rejected or anyone could fake a request.
public final class SixB6TTpaRequestParser {
    private SixB6TTpaRequestParser() {}

    private static final Pattern COLOUR_CODES = Pattern.compile("§[0-9A-Za-z]");

    private static final Pattern REQUEST =
        Pattern.compile("^([A-Za-z0-9_]{3,16}) wants to teleport to you\\b");

    private static final Pattern INSTRUCTION =
        Pattern.compile("\\bType /tpy ([A-Za-z0-9_]{3,16}) to accept\\b");

    private static final Pattern[] PLAYER_CHAT_SHAPES = {
        Pattern.compile("^(?:\\[[^]]*]\\s*)*[A-Za-z0-9_]{3,16}\\s*»"),
        Pattern.compile("^(?:\\[[^]]*]\\s*)*<[A-Za-z0-9_]{3,16}>"),
    };

    public static boolean looksLikePlayerChat(String text) {
        String trimmed = text.trim();
        for (Pattern shape : PLAYER_CHAT_SHAPES) {
            if (shape.matcher(trimmed).find()) return true;
        }
        return false;
    }

    public static String requesterIn(String rawLine) {
        String line = COLOUR_CODES.matcher(rawLine).replaceAll("").trim();
        if (line.isEmpty() || looksLikePlayerChat(line)) return null;

        var request = REQUEST.matcher(line);
        if (request.find()) return request.group(1);

        var instruction = INSTRUCTION.matcher(line);
        if (instruction.find()) return instruction.group(1);

        return null;
    }
}
