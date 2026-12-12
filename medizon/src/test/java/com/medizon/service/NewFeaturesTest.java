package com.medizon.service;

import com.medizon.domain.HealthSummarySettings;
import com.medizon.domain.Medicine;
import com.medizon.domain.PriceChange;
import com.medizon.domain.Store;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Price history, prescription expiry reminders and the monthly health summary's schedule. */
class NewFeaturesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 12, 15, 0);

    private static PriceChange master(String price, LocalDateTime at) {
        return new PriceChange(new Medicine(), null, new BigDecimal(price), null, at);
    }

    private static PriceChange store(String price, LocalDateTime at) {
        return new PriceChange(new Medicine(), new Store(), price == null ? null : new BigDecimal(price), null, at);
    }

    // ------------------------------------------------------------------ price history

    @Test
    void aStoresOwnPriceWinsUntilItGoesBackToTheMasterPrice() {
        List<PriceHistoryService.Step> steps = PriceHistoryService.effective(
                List.of(master("100", NOW.minusDays(200)), master("110", NOW.minusDays(50))),
                List.of(store("95", NOW.minusDays(100)), store(null, NOW.minusDays(20))));
        assertThat(steps).extracting(s -> s.price().intValue()).containsExactly(100, 95, 110);
        // The master price changed while the store had its own: the shopper saw no change then
        assertThat(steps.get(2).at()).isEqualTo(NOW.minusDays(20));
    }

    @Test
    void sameSavedPriceIsNotAChange() {
        List<PriceHistoryService.Step> steps = PriceHistoryService.effective(
                List.of(master("100", NOW.minusDays(30)), master("100.00", NOW.minusDays(10))), List.of());
        assertThat(steps).hasSize(1);
    }

    @Test
    void historyCoversTheYearWithChangesNewestFirst() {
        List<PriceHistoryService.Step> steps = List.of(
                new PriceHistoryService.Step(NOW.minusMonths(18), new BigDecimal("120")),
                new PriceHistoryService.Step(NOW.minusMonths(6), new BigDecimal("100")),
                new PriceHistoryService.Step(NOW.minusMonths(2), new BigDecimal("105")));
        PriceHistoryService.History h = PriceHistoryService.build(steps, new BigDecimal("105"), null, NOW);
        assertThat(h.isPartial()).isFalse();
        assertThat(h.changes()).hasSize(2);
        assertThat(h.changes().get(0).to()).isEqualByComparingTo("105");
        assertThat(h.changes().get(1).isDrop()).isTrue();
        assertThat(h.changes().get(1).getPercent()).isEqualByComparingTo("-16.7");
        assertThat(h.lowest()).isEqualByComparingTo("100");
        assertThat(h.highest()).isEqualByComparingTo("120");
        assertThat(h.months()).hasSize(12).allMatch(PriceHistoryService.Month::tracked);
        assertThat(h.isAtLowest()).isFalse();
    }

    @Test
    void historyStartsWhenTrackingStartedAndEndsOnTodaysPrice() {
        List<PriceHistoryService.Step> steps = List.of(new PriceHistoryService.Step(NOW.minusDays(40), new BigDecimal("50")));
        // The product page already shows 45, not recorded yet
        PriceHistoryService.History h = PriceHistoryService.build(steps, new BigDecimal("45"), null, NOW);
        assertThat(h.isPartial()).isTrue();
        assertThat(h.trackedSince()).isEqualTo(NOW.minusDays(40).toLocalDate());
        assertThat(h.current()).isEqualByComparingTo("45");
        assertThat(h.changes()).hasSize(1);
        assertThat(h.isAtLowest()).isTrue();
        assertThat(h.months().stream().filter(PriceHistoryService.Month::tracked).count()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ prescription expiry

    @Test
    void expiryRemindersGoAWeekBeforeTheLastDayAndAfter() {
        LocalDate today = LocalDate.of(2026, 12, 12);
        assertThat(PrescriptionExpiryReminders.stageFor(today.plusDays(7), today)).isEqualTo(1);
        assertThat(PrescriptionExpiryReminders.stageFor(today.plusDays(1), today)).isEqualTo(2);
        assertThat(PrescriptionExpiryReminders.stageFor(today, today)).isEqualTo(2);
        assertThat(PrescriptionExpiryReminders.stageFor(today.minusDays(1), today)).isEqualTo(3);
        assertThat(PrescriptionExpiryReminders.title(today.plusDays(5), today)).isEqualTo("Prescription expires in 5 days");
        assertThat(PrescriptionExpiryReminders.title(today.plusDays(1), today)).isEqualTo("Prescription expires tomorrow");
        assertThat(PrescriptionExpiryReminders.title(today.minusDays(2), today)).isEqualTo("Prescription expired");
        // The pharmacist sends it, not the "used up" noreply address
        assertThat(NotificationService.senderFor(com.medizon.domain.NotificationType.PRESCRIPTION_UPDATE,
                PrescriptionExpiryReminders.title(today.plusDays(5), today))).isEqualTo(EmailService.Sender.PHARMACIST);
    }

    // ------------------------------------------------------------------ health summary

    @Test
    void healthSummaryGoesOutOnTheChosenDayAndTime() {
        HealthSummarySettings s = new HealthSummarySettings();
        s.setDayOfMonth(5);
        s.setSendTime(LocalTime.of(8, 30));
        assertThat(HealthSummaryService.sendAt(s, YearMonth.of(2027, 2))).isEqualTo(LocalDateTime.of(2027, 2, 5, 8, 30));
        s.setDayOfMonth(31);    // never stored, but a 28th at most is used
        assertThat(HealthSummaryService.sendAt(s, YearMonth.of(2027, 2))).isEqualTo(LocalDateTime.of(2027, 2, 28, 8, 30));
    }

    @Test
    void reportVerdictFollowsTheShareOfDosesTaken() {
        HealthSummaryService.Report r = new HealthSummaryService.Report("Asha", "November 2026", List.of(), 27, 1, 2,
                List.of(), BigDecimal.ZERO, List.of());
        assertThat(r.percent()).isEqualTo(90);
        assertThat(r.verdict()).isEqualTo("Excellent");
        assertThat(r.isEmpty()).isTrue();
    }
}
