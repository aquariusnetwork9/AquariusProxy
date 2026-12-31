package com.aquarius.feature.tasks;

import org.junit.jupiter.api.Test;

import java.time.*;

import static org.junit.jupiter.api.Assertions.*;

public class TaskTimingTest {
    private static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");

    private static class TestClock extends Clock {
        Instant now;
        TestClock(String local) { set(local); }
        void set(String local) { now = LocalDateTime.parse(local).atZone(ZONE).toInstant(); }
        @Override public ZoneId getZone() { return ZONE; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    public void dailyRunsOnceADayAtItsTime() {
        var clock = new TestClock("2026-12-30T03:59:59");
        var c = new DailyCondition(LocalTime.of(4, 0), clock);
        assertFalse(c.isMet());
        clock.set("2026-12-30T04:00:00");
        assertTrue(c.isMet());
        assertFalse(c.isMet());
        clock.set("2026-12-31T03:59:59");
        assertFalse(c.isMet());
        clock.set("2026-12-31T04:00:01");
        assertTrue(c.isMet());
    }

    @Test
    public void dailyDoesNotCatchUpAfterARestart() {
        var clock = new TestClock("2026-12-30T15:00:00");
        var c = new DailyCondition(LocalTime.of(4, 0), clock);
        assertFalse(c.isMet());
        clock.set("2026-12-31T04:00:00");
        assertTrue(c.isMet());
    }

    @Test
    public void dailyKeepsItsTimeWhenTheClocksChange() {
        var clock = new TestClock("2027-03-13T05:00:00");
        var c = new DailyCondition(LocalTime.of(4, 0), clock);
        clock.set("2027-03-14T03:59:00");
        assertFalse(c.isMet());
        clock.set("2027-03-14T04:00:00");
        assertTrue(c.isMet());
        clock.set("2027-11-06T12:00:00");
        assertTrue(c.isMet());
        clock.set("2027-11-07T03:59:00");
        assertFalse(c.isMet());
        clock.set("2027-11-07T04:00:00");
        assertTrue(c.isMet());
    }

    @Test
    public void intervalStaysOnItsSchedule() {
        var start = Instant.now().minus(Duration.ofMinutes(150));
        var c = new IntervalCondition(start, Duration.ofHours(1));
        assertTrue(c.isMet());
        assertEquals(start.plus(Duration.ofHours(2)), c.getLastT());
        assertFalse(c.isMet());
    }

    @Test
    public void intervalSkipsRunsMissedWhileOff() {
        var start = Instant.now().minus(Duration.ofMinutes(150));
        var c = new IntervalCondition(start, Duration.ofHours(1));
        c.skipMissed();
        assertFalse(c.isMet());
        assertEquals(start.plus(Duration.ofHours(2)), c.getLastT());
    }

    @Test
    public void intervalWaitsForAStartInTheFuture() {
        var c = new IntervalCondition(Instant.now().plus(Duration.ofMinutes(5)), Duration.ofSeconds(1));
        c.skipMissed();
        assertFalse(c.isMet());
    }
}
