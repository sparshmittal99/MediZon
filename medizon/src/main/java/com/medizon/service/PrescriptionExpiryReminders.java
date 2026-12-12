package com.medizon.service;

import com.medizon.domain.NotificationType;
import com.medizon.domain.Prescription;
import com.medizon.domain.PrescriptionItem;
import com.medizon.domain.PrescriptionStatus;
import com.medizon.repository.PrescriptionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Tells customers their prescription is about to run out, so they can upload a new one before ordering stops: a week
 * before its last valid day, on the day before (or the day itself), and once it has expired. Each goes to the bell,
 * the phones and by email from the pharmacist (a PRESCRIPTION_UPDATE, see NotificationService). Prescriptions with
 * nothing left to order on them are skipped. {@link Prescription#getExpiryNoticeStage()} keeps each reminder to once,
 * across restarts too.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrescriptionExpiryReminders {

    static final int FIRST_NOTICE_DAYS = 7;
    /** How long after expiring a missed "has expired" notice is still sent (the server was down that day). */
    static final int EXPIRED_GRACE_DAYS = 3;
    static final int STAGE_SOON = 1, STAGE_LAST_DAY = 2, STAGE_EXPIRED = 3;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final PrescriptionRepository prescriptions;
    private final NotificationService notifications;

    /** Hourly through the day: the same day's reminder still goes out after a restart, never at night. */
    @Scheduled(cron = "0 5 9-20 * * *")
    public void sendDue() {
        try {
            int sent = sendDue(LocalDate.now());
            if (sent > 0) log.info("Sent {} prescription expiry reminder(s)", sent);
        } catch (Exception e) {
            log.error("Prescription expiry reminders failed", e);
        }
    }

    @Transactional
    public int sendDue(LocalDate today) {
        int sent = 0;
        for (Prescription p : prescriptions.findByStatusAndRemovedFalseAndValidUntilBetween(PrescriptionStatus.APPROVED,
                today.minusDays(EXPIRED_GRACE_DAYS), today.plusDays(FIRST_NOTICE_DAYS))) {
            int stage = stageFor(p.getValidUntil(), today);
            if (stage <= p.getExpiryNoticeStage()) continue;
            p.setExpiryNoticeStage(stage);      // also when skipped below: there's nothing to remind about later either
            List<String> left = medicinesLeft(p);
            if (left.isEmpty()) continue;
            try {
                notifications.notify(p.getUser(), NotificationType.PRESCRIPTION_UPDATE, title(p.getValidUntil(), today),
                        message(p, left, today), "/prescriptions");
                sent++;
            } catch (Exception e) {
                log.warn("Could not send the expiry reminder for prescription {}: {}", p.getId(), e.getMessage());
            }
        }
        return sent;
    }

    /** Which reminder is due {@code today} for a prescription valid until {@code validUntil}. */
    static int stageFor(LocalDate validUntil, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, validUntil);
        if (days < 0) return STAGE_EXPIRED;
        if (days <= 1) return STAGE_LAST_DAY;
        return STAGE_SOON;
    }

    static String title(LocalDate validUntil, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, validUntil);
        if (days < 0) return "Prescription expired";
        if (days == 0) return "Prescription expires today";
        if (days == 1) return "Prescription expires tomorrow";
        return "Prescription expires in " + days + " days";
    }

    /** Medicines that can still be ordered with it; empty for legacy ones and when everything has been ordered. */
    static List<String> medicinesLeft(Prescription p) {
        if (!p.isLimited() || p.isFullyOrdered()) return List.of();
        return p.getItems().stream().filter(i -> !i.isUsedUp())
                .map(PrescriptionItem::getMedicine).map(m -> m.getName()).distinct().toList();
    }

    static String message(Prescription p, List<String> left, LocalDate today) {
        boolean expired = p.getValidUntil().isBefore(today);
        String which = "Your " + (p.isDigital() ? "digital prescription " : "prescription ") + PrescriptionService.describe(p)
                + (p.getPatientName() == null || p.getPatientName().isBlank() ? "" : " for " + p.getPatientName().trim());
        String medicines = left.size() <= 3 ? String.join(", ", left)
                : String.join(", ", left.subList(0, 3)) + " and " + (left.size() - 3) + " more";
        String when = expired ? " expired on " + p.getValidUntil().format(DAY) + "."
                : " is valid until " + p.getValidUntil().format(DAY) + ".";
        String next = expired
                ? " Upload a new prescription to order " + medicines + " again."
                : " Upload a new one before then to keep ordering " + medicines + " without a break.";
        return which + when + next;
    }
}
