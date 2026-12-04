package com.medizon.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UsageLimitsTest {

    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-05T10:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void anAccountGetsSoManyGeminiReadsADay() {
        TestClock clock = new TestClock();
        UsageLimits limits = new UsageLimits(clock);
        for (int i = 0; i < 10; i++) limits.use(UsageLimits.Kind.PRESCRIPTION_SCAN, 1L);
        assertThatThrownBy(() -> limits.use(UsageLimits.Kind.PRESCRIPTION_SCAN, 1L)).isInstanceOf(BusinessException.class);
        limits.use(UsageLimits.Kind.PRESCRIPTION_SCAN, 2L);                 // other accounts aren't affected
        limits.use(UsageLimits.Kind.PRESCRIPTION_UPLOAD, 1L);                // nor other kinds

        clock.now = clock.now.plusSeconds(24 * 3600 + 1);
        limits.use(UsageLimits.Kind.PRESCRIPTION_SCAN, 1L);
    }

    @Test
    void severalFilesAtOnceCountAsSeveralAllOrNone() {
        UsageLimits limits = new UsageLimits(new TestClock());
        limits.use(UsageLimits.Kind.PRESCRIPTION_UPLOAD, 1L, 18);
        assertThatThrownBy(() -> limits.use(UsageLimits.Kind.PRESCRIPTION_UPLOAD, 1L, 5)).isInstanceOf(BusinessException.class);
        limits.use(UsageLimits.Kind.PRESCRIPTION_UPLOAD, 1L, 2);             // the refused five weren't counted
    }

    @Test
    void paymentsOpenedAreLimitedPerHour() {
        TestClock clock = new TestClock();
        UsageLimits limits = new UsageLimits(clock);
        for (int i = 0; i < 10; i++) limits.use(UsageLimits.Kind.CHECKOUT_PAYMENT, 1L);
        assertThatThrownBy(() -> limits.use(UsageLimits.Kind.CHECKOUT_PAYMENT, 1L)).isInstanceOf(BusinessException.class);
        clock.now = clock.now.plusSeconds(3601);
        limits.use(UsageLimits.Kind.CHECKOUT_PAYMENT, 1L);
    }

    @Test
    void aSearchIsCutToWhatAShopperTypes() {
        assertThat(MedicineSearch.bounded("dolo 650 dolo 650 tablet")).isEqualTo("dolo 650 tablet");
        String pasted = "abc ".repeat(2000) + String.join(" ", java.util.stream.IntStream.range(0, 50).mapToObj(i -> "w" + i).toList());
        String cut = MedicineSearch.bounded(pasted);
        assertThat(cut.length()).isLessThanOrEqualTo(MedicineSearch.MAX_QUERY);
        assertThat(cut.split(" ")).hasSizeLessThanOrEqualTo(MedicineSearch.MAX_WORDS);
        assertThat(MedicineSearch.bounded(null)).isEmpty();
    }
}
