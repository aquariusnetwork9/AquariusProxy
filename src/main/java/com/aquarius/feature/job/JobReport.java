package com.aquarius.feature.job;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import static com.aquarius.Globals.CONFIG;

/** How a job stands or ended. partOf names the job it runs for, if another one started it; repeat: failed again on its own retry. */
public record JobReport(String job, State state, String reason, String summary, String detail, @Nullable String partOf,
                        long startedAt, long endedAt, boolean repeat) {
    public enum State { RUNNING, WAITING, FINISHED, FAILED, STOPPED }

    private static final Pattern COORDS = Pattern.compile("\\[-?\\d+, -?\\d+]|\\[?(?<![\\w.])-?\\d+(, | )-?\\d+\\1-?\\d+(?![\\w.])]?");

    public boolean active() {
        return state == State.RUNNING || state == State.WAITING;
    }

    public String title() {
        return job + switch (state) {
            case RUNNING -> " is working";
            case WAITING -> " is waiting";
            case FINISHED -> " finished";
            case FAILED -> " stopped early";
            case STOPPED -> " was stopped";
        };
    }

    public String text() {
        return summary.isEmpty() ? reason : reason.isEmpty() ? summary : reason + " (" + summary + ")";
    }

    /** The text for messages that leave the bot: no coordinates if the user keeps them out of Discord. */
    public String notice() {
        return shareable(text());
    }

    public static String shareable(String text) {
        return CONFIG.discord.reportCoords ? text : COORDS.matcher(text).replaceAll("[coords hidden]");
    }

    public Duration took() {
        return Duration.ofMillis(Math.max(0, (endedAt > 0 ? endedAt : System.currentTimeMillis()) - startedAt));
    }

    public Map<String, Object> toMap() {
        var m = new LinkedHashMap<String, Object>();
        m.put("job", job);
        m.put("state", state.name().toLowerCase());
        m.put("title", title());
        m.put("reason", reason);
        m.put("summary", summary);
        if (!detail.isEmpty()) m.put("detail", detail);
        if (partOf != null) m.put("partOf", partOf);
        if (repeat) m.put("repeat", true);
        m.put("notice", notice());
        m.put("startedAt", startedAt);
        if (endedAt > 0) m.put("endedAt", endedAt);
        return m;
    }
}
