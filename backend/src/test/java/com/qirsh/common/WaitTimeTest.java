package com.qirsh.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WaitTimeTest {

    @ParameterizedTest
    @CsvSource({ "PT1S, 1 minute", "PT60S, 1 minute", "PT61S, 2 minutes", "PT59M, 59 minutes", "PT59M1S, 1 hour",
            "PT60M, 1 hour", "PT60M1S, 2 hours", "PT23H56M, 24 hours", "PT24H, 24 hours" })
    void roundsUpToMinutesAndThenToHours(Duration wait, String words) {
        assertThat(WaitTime.inWords(wait)).isEqualTo(words);
    }

    @ParameterizedTest
    @CsvSource({ "PT0S, 1", "PT0.2S, 1", "PT1S, 1", "PT59.000001S, 60", "PT60S, 60" })
    void roundsUpToWholeSeconds(Duration wait, long seconds) {
        assertThat(WaitTime.seconds(wait)).isEqualTo(seconds);
    }
}
