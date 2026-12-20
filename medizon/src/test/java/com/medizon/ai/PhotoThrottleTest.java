package com.medizon.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PhotoThrottleTest {

    @Test
    void capsPhotoSearchesPerAccountOrAddress() {
        ChatThrottleTest.TestClock clock = new ChatThrottleTest.TestClock();
        PhotoThrottle t = new PhotoThrottle(clock);
        for (int i = 0; i < PhotoThrottle.MAX_PER_MINUTE; i++) assertThat(t.allow("u:1")).isTrue();
        assertThat(t.allow("u:1")).isFalse();
        assertThat(t.allow("ip:10.0.0.1")).isTrue();     // others aren't affected

        clock.now = clock.now.plusSeconds(61);
        assertThat(t.allow("u:1")).isTrue();
    }
}
