package com.aquarius.feature.tasks;

import lombok.Data;
import lombok.EqualsAndHashCode;
import org.jetbrains.annotations.ApiStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;

/**
 * Met once a day at a time of day, in the machine's time zone. A run missed while the proxy was off is skipped.
 */
@Data
@EqualsAndHashCode(of = "time")
@ApiStatus.Experimental
public class DailyCondition implements Condition {
    private final LocalTime time;
    private final Clock clock;
    private Instant next;

    public DailyCondition(LocalTime time) {
        this(time, Clock.systemDefaultZone());
    }

    DailyCondition(LocalTime time, Clock clock) {
        this.time = time;
        this.clock = clock;
        this.next = nextRun();
    }

    private Instant nextRun() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        ZonedDateTime run = now.toLocalDate().atTime(time).atZone(now.getZone());
        if (!run.isAfter(now)) run = now.toLocalDate().plusDays(1).atTime(time).atZone(now.getZone());
        return run.toInstant();
    }

    @Override
    public boolean isMet() {
        if (clock.instant().isBefore(next)) return false;
        next = nextRun();
        return true;
    }
}
