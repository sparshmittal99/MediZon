package com.medizon.ai;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ChatThrottleTest {

    /** A clock the test moves forward by hand. */
    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-04T10:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void tooManyMessagesInAMinuteWaitForTheNextMinute() {
        TestClock clock = new TestClock();
        ChatThrottle t = new ChatThrottle(clock);
        for (int i = 0; i < ChatThrottle.MAX_PER_MINUTE; i++) assertThat(t.allow(1L)).isTrue();
        assertThat(t.allow(1L)).isFalse();
        assertThat(t.allow(2L)).isTrue();                // other accounts aren't affected

        clock.now = clock.now.plusSeconds(61);
        assertThat(t.allow(1L)).isTrue();
    }

    @Test
    void aDayHasALimitToo() {
        TestClock clock = new TestClock();
        ChatThrottle t = new ChatThrottle(clock);
        for (int i = 0; i < ChatThrottle.MAX_PER_DAY; i++) {
            assertThat(t.allow(1L)).isTrue();
            clock.now = clock.now.plusSeconds(10);       // a steady pace, under the per-minute limit
        }
        assertThat(t.allow(1L)).isFalse();

        clock.now = clock.now.plusSeconds(24 * 3600);
        t.cleanUp();
        assertThat(t.allow(1L)).isTrue();
    }
}
