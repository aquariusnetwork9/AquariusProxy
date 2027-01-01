package com.aquarius.discord;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class AfkKickTest {

    @ParameterizedTest
    @CsvSource({"1200, true", "1255, true", "1260, true", "1100, false", "1593, false", "28800, false", "0, false"})
    public void afkKick(long seconds, boolean expected) {
        assertEquals(expected, NotificationEventListener.isAfkKick(Duration.ofSeconds(seconds)));
    }
}
