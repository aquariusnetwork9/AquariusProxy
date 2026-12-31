package com.aquarius.feature.routine;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.regex.Pattern;

/** Commands that run one after the other, each when the job the last one started is done. */
public final class Routine {
    public static final class Step {
        public String command = "";
        /** Switch the job off and go on after this long. 0 = when it is done. */
        public int limitSeconds = 0;
        /** Go on with the next step if this one stops early. */
        public boolean skipOnFail = false;

        public Step() {}

        public Step(String command) {
            this.command = command;
        }
    }

    private static final Pattern WAIT = Pattern.compile("(?i)wait (\\d{1,5})([smhd])");

    public ArrayList<Step> steps = new ArrayList<>();
    /** Rounds. 0 = until it is stopped. */
    public int repeat = 1;
    public int pauseSeconds = 0;

    /** The commands of a step: `autocraft add torch 64 && autocraft on` is two. */
    public static String[] parts(String step) {
        return step.trim().split("\\s+&&\\s+");
    }

    /** Seconds of a `wait 10m` step, or null for any other command. */
    public static @Nullable Integer waitSeconds(String command) {
        var m = WAIT.matcher(command.trim());
        return m.matches() ? seconds(m.group(1) + m.group(2)) : null;
    }

    /** "90s", "10m", "2h", "1d" in seconds, or null. */
    public static @Nullable Integer seconds(String time) {
        if (!time.matches("(?i)\\d{1,5}[smhd]")) return null;
        int n = Integer.parseInt(time.substring(0, time.length() - 1));
        return n * switch (Character.toLowerCase(time.charAt(time.length() - 1))) {
            case 's' -> 1;
            case 'm' -> 60;
            case 'h' -> 3600;
            default -> 86400;
        };
    }
}
