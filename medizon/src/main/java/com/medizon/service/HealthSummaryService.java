package com.medizon.service;

import com.medizon.domain.DoseLog;
import com.medizon.domain.DoseStatus;
import com.medizon.domain.HealthSummarySettings;
import com.medizon.domain.MedicationPlan;
import com.medizon.domain.Member;
import com.medizon.domain.OrderItem;
import com.medizon.domain.OrderStatus;
import com.medizon.domain.User;
import com.medizon.repository.DoseLogRepository;
import com.medizon.repository.HealthSummarySettingsRepository;
import com.medizon.repository.MedicationPlanRepository;
import com.medizon.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The monthly health summary email. On the day and time the customer picks, each family member they chose gets a
 * report of their own, sent to the account's email: last month's doses taken, skipped and missed per medicine, how
 * long each medicine at home will last, and what was ordered for them. A member with nothing to report that month is
 * left out.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HealthSummaryService {

    public static final int MAX_DAY = 28;
    static final long SAMPLE_COOLDOWN_SECONDS = 120;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE, d MMM yyyy 'at' h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter MADE = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH);

    private final HealthSummarySettingsRepository settingsRepo;
    private final MemberService members;
    private final MedicationPlanRepository plans;
    private final DoseLogRepository doses;
    private final OrderRepository orders;
    private final EmailService email;
    private final HealthSummaryPdfService pdf;
    private final Map<Long, LocalDateTime> lastSample = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemDefaultZone();

    @Value("${medizon.base-url:http://localhost:8080}")
    private String baseUrl;

    void setClock(Clock clock) { this.clock = clock; }

    // ------------------------------------------------------------------ settings

    /** What the page shows: the saved settings, or new ones (off, every person picked) when there are none yet. */
    @Transactional
    public HealthSummarySettings settings(User user) {
        return settingsRepo.findByUser(user).orElseGet(() -> {
            HealthSummarySettings s = new HealthSummarySettings(user);
            members.people(user).forEach(m -> s.getMemberIds().add(m.getId()));
            return s;
        });
    }

    @Transactional
    public HealthSummarySettings save(User user, boolean enabled, Integer day, LocalTime time, Collection<Long> memberIds) {
        if (day == null || day < 1 || day > MAX_DAY) throw new BusinessException("Choose a day from 1 to " + MAX_DAY + ".");
        if (time == null) throw new BusinessException("Choose a time.");
        Set<Long> mine = new LinkedHashSet<>();
        members.people(user).forEach(m -> mine.add(m.getId()));
        Set<Long> chosen = new LinkedHashSet<>();
        if (memberIds != null) memberIds.stream().filter(mine::contains).forEach(chosen::add);
        if (enabled && chosen.isEmpty()) throw new BusinessException("Pick at least one person to send a summary for.");

        HealthSummarySettings s = settingsRepo.findByUser(user).orElseGet(() -> new HealthSummarySettings(user));
        boolean wasOn = s.isEnabled();
        s.setEnabled(enabled);
        s.setDayOfMonth(day);
        s.setSendTime(time.withSecond(0).withNano(0));
        s.getMemberIds().clear();
        s.getMemberIds().addAll(chosen);
        // Turned on (or moved) after this month's moment has passed: the first email comes next month, not right away
        LocalDateTime now = LocalDateTime.now(clock);
        YearMonth thisMonth = YearMonth.from(now);
        if (enabled && !thisMonth.toString().equals(s.getLastSentMonth()) && !now.isBefore(sendAt(s, thisMonth))) {
            s.setLastSentMonth(thisMonth.toString());
        }
        if (!wasOn && enabled) log.info("Monthly health summary turned on for account {}", user.getId());
        return settingsRepo.save(s);
    }

    static LocalDateTime sendAt(HealthSummarySettings s, YearMonth month) {
        return month.atDay(Math.min(Math.max(1, s.getDayOfMonth()), MAX_DAY)).atTime(s.getSendTime());
    }

    /** When the next email goes out; null when it's off. */
    public LocalDateTime nextSend(HealthSummarySettings s) {
        if (!s.isEnabled()) return null;
        LocalDateTime now = LocalDateTime.now(clock);
        YearMonth month = YearMonth.from(now);
        if (month.toString().equals(s.getLastSentMonth()) || now.isAfter(sendAt(s, month))) month = month.plusMonths(1);
        return sendAt(s, month);
    }

    public String nextSendText(HealthSummarySettings s) {
        LocalDateTime next = nextSend(s);
        return next == null ? null : next.format(WHEN);
    }

    // ------------------------------------------------------------------ sending

    /** Every minute: send the accounts whose day and time have come this month. */
    @Scheduled(cron = "30 * * * * *")
    public void sendDue() {
        try {
            for (Long id : dueIds()) {
                try {
                    sendForSettings(id);
                } catch (Exception e) {
                    log.warn("Monthly health summary failed for settings {}: {}", id, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.error("Monthly health summary run failed", e);
        }
    }

    @Transactional(readOnly = true)
    public List<Long> dueIds() {
        LocalDateTime now = LocalDateTime.now(clock);
        YearMonth month = YearMonth.from(now);
        return settingsRepo.findByEnabledTrue().stream()
                .filter(s -> !month.toString().equals(s.getLastSentMonth()) && !now.isBefore(sendAt(s, month)))
                .map(HealthSummarySettings::getId).toList();
    }

    @Transactional
    public int sendForSettings(Long settingsId) {
        HealthSummarySettings s = settingsRepo.findById(settingsId).orElse(null);
        if (s == null || !s.isEnabled()) return 0;
        YearMonth month = YearMonth.from(LocalDateTime.now(clock));
        s.setLastSentMonth(month.toString());     // first: a failing email never repeats every minute
        User user = s.getUser();
        if (!user.isCustomer() || user.isDeleted()) return 0;
        int sent = 0;
        for (Member m : chosen(user, s.getMemberIds())) {
            Report r = report(m, month.minusMonths(1));
            if (r.isEmpty()) continue;
            send(user, r);
            sent++;
        }
        log.info("Monthly health summary: {} report(s) sent for account {}", sent, user.getId());
        return sent;
    }

    /**
     * "Email me a sample now": last month's report for each person ticked, empty ones included, so the customer sees
     * what it looks like. Once every couple of minutes at most.
     */
    @Transactional(readOnly = true)
    public int sendSample(User user, Collection<Long> memberIds) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime before = lastSample.get(user.getId());
        if (before != null && before.plusSeconds(SAMPLE_COOLDOWN_SECONDS).isAfter(now)) {
            throw new BusinessException("A sample was just sent. Check your inbox, or try again in a couple of minutes.");
        }
        List<Member> who = chosen(user, memberIds);
        if (who.isEmpty()) throw new BusinessException("Pick at least one person to send a sample for.");
        lastSample.put(user.getId(), now);
        YearMonth month = YearMonth.from(now).minusMonths(1);
        who.forEach(m -> send(user, report(m, month)));
        return who.size();
    }

    private List<Member> chosen(User user, Collection<Long> ids) {
        if (ids == null) return List.of();
        return members.people(user).stream().filter(m -> ids.contains(m.getId())).toList();
    }

    /**
     * The email, with the full report as a PDF attached (the same numbers plus every dose, day by day) so it can be
     * forwarded or shown to a doctor. Both are made here; only the sending is asynchronous. If the PDF can't be made,
     * the email still goes, without it.
     */
    private void send(User user, Report r) {
        String base = baseUrl.replaceAll("/+$", "");
        Map<String, Object> vars = Map.of("r", r, "firstName", user.getFirstName() == null ? "there" : user.getFirstName(),
                "baseUrl", base, "plansUrl", base + "/plans", "settingsUrl", base + "/health-summary");
        String subject = "MediZon: " + r.person() + "'s health summary for " + r.monthLabel();
        byte[] file;
        try {
            file = pdf.render(r);
        } catch (Exception e) {
            log.warn("Health summary PDF failed for {} ({}): {}", r.person(), r.monthKey(), e.getMessage());
            email.sendTemplate(user.getEmail(), subject, "emails/health-summary", vars, r.toText(base));
            return;
        }
        Map<String, Object> withPdf = new HashMap<>(vars);
        withPdf.put("pdfAttached", true);
        email.sendHtmlWithAttachment(user.getEmail(), subject, email.render("emails/health-summary", withPdf),
                r.toText(base) + "\n\nThe full report, with every dose day by day, is attached as a PDF.",
                HealthSummaryPdfService.fileName(r), file, "application/pdf");
    }

    // ------------------------------------------------------------------ the report

    /** One medicine's month: doses and how long what's at home will last. */
    public record MedLine(String name, String dose, String schedule, int taken, int skipped, int missed, String supply,
                          boolean runningLow) {
        public int total() { return taken + skipped + missed; }
        /** Percent of doses taken; null when none were due. */
        public Integer percent() { return total() == 0 ? null : Math.round(taken * 100f / total()); }
    }

    /** Something ordered for them. */
    public record Bought(String date, String name, int packs, BigDecimal amount) {}

    /**
     * One dose, as the dose history page shows it: the reminder time, the medicine, whether it was marked
     * ({@code status} is taken, skipped or missed, i.e. never marked) and when.
     */
    public record DoseRow(String time, String medicine, String dose, String status, String markedAt) {
        public String statusLabel() {
            return switch (status) {
                case "taken" -> "Taken";
                case "skipped" -> "Skipped";
                default -> "Not marked";
            };
        }
    }

    /** One day's doses, oldest first. */
    public record Day(String weekday, String date, List<DoseRow> doses) {
        public long count(String status) { return doses.stream().filter(d -> d.status().equals(status)).count(); }
    }

    /**
     * One person's month. {@code monthKey} is "2026-11"; {@code days} holds every dose of the month for the PDF;
     * {@code madeAt} is when the report was put together.
     */
    public record Report(String person, String monthLabel, String monthKey, List<MedLine> medicines, int taken,
                         int skipped, int missed, List<Bought> bought, BigDecimal spent, List<String> lowSupply,
                         List<Day> days, String madeAt) {
        /** A report without the day-by-day record. */
        public Report(String person, String monthLabel, List<MedLine> medicines, int taken, int skipped, int missed,
                      List<Bought> bought, BigDecimal spent, List<String> lowSupply) {
            this(person, monthLabel, "", medicines, taken, skipped, missed, bought, spent, lowSupply, List.of(), "");
        }
        public int total() { return taken + skipped + missed; }
        public Integer percent() { return total() == 0 ? null : Math.round(taken * 100f / total()); }
        public boolean isEmpty() { return medicines.isEmpty() && bought.isEmpty(); }
        /** A word for the month's doses, for the headline. */
        public String verdict() {
            Integer p = percent();
            if (p == null) return null;
            if (p >= 90) return "Excellent";
            if (p >= 75) return "Good";
            if (p >= 50) return "Could be better";
            return "Needs attention";
        }

        /** The plain-text version of the email. */
        String toText(String base) {
            StringBuilder sb = new StringBuilder();
            sb.append(person).append("'s health summary for ").append(monthLabel).append("\n\n");
            if (percent() != null) {
                sb.append("Doses: ").append(taken).append(" taken, ").append(skipped).append(" skipped, ").append(missed)
                        .append(" missed (").append(percent()).append("% taken)\n\n");
            }
            for (MedLine m : medicines) {
                sb.append("- ").append(m.name()).append(": ");
                if (m.total() > 0) sb.append(m.taken()).append("/").append(m.total()).append(" doses taken. ");
                if (m.supply() != null) sb.append(m.supply());
                sb.append("\n");
            }
            if (!bought.isEmpty()) {
                sb.append("\nOrdered for ").append(person).append(":\n");
                for (Bought b : bought) sb.append("- ").append(b.date()).append(": ").append(b.name()).append(" x").append(b.packs())
                        .append(" (Rs ").append(b.amount()).append(")\n");
                sb.append("Total: Rs ").append(spent).append("\n");
            }
            sb.append("\nMy medicines: ").append(base).append("/plans\n- MediZon");
            return sb.toString();
        }
    }

    @Transactional(readOnly = true)
    public Report report(Member member, YearMonth month) {
        LocalDateTime from = month.atDay(1).atStartOfDay(), to = month.plusMonths(1).atDay(1).atStartOfDay();
        LocalDateTime toIncl = to.minusNanos(1);
        LocalDate today = LocalDate.now(clock);

        List<MedLine> lines = new ArrayList<>();
        List<String> low = new ArrayList<>();
        List<MedicationPlan> listed = new ArrayList<>();
        int taken = 0, skipped = 0, missed = 0;
        for (MedicationPlan p : plans.findByMember(member)) {
            int t = (int) doses.countByPlanAndStatusAndScheduledAtBetween(p, DoseStatus.TAKEN, from, toIncl);
            int s = (int) doses.countByPlanAndStatusAndScheduledAtBetween(p, DoseStatus.SKIPPED, from, toIncl);
            int m = (int) doses.countByPlanAndStatusAndScheduledAtBetween(p, DoseStatus.PENDING, from, toIncl);
            if (t + s + m == 0 && !p.isActive()) continue;
            String supply = null;
            boolean runningLow = false;
            if (p.isActive()) {
                if (p.isSupplyEnough()) supply = "Enough at home for the course";
                else if (p.getDailyUnits() > 0) {
                    int days = p.getDaysLeftRounded();
                    LocalDate out = p.getRunOutDate();
                    supply = days <= 0 ? "None left at home"
                            : days + (days == 1 ? " day" : " days") + " left at home" + (out != null ? ", until " + out.format(DAY) : "");
                    runningLow = p.isRunningLow();
                    if (runningLow) low.add(p.getMedicineName());
                }
            }
            lines.add(new MedLine(p.getMedicineName(), p.getDoseLabel(), p.getScheduleLabel(), t, s, m, supply, runningLow));
            listed.add(p);
            taken += t;
            skipped += s;
            missed += m;
        }

        List<Bought> bought = new ArrayList<>();
        BigDecimal spent = BigDecimal.ZERO;
        for (OrderItem i : orders.itemsForMember(member, OrderStatus.CANCELLED, from, to)) {
            int packs;
            BigDecimal share;
            int all = i.getPacks().values().stream().mapToInt(Integer::intValue).sum();
            if (!i.getPacks().isEmpty() && all > 0) {
                packs = i.getPacks().getOrDefault(member.getId(), 0);
                share = BigDecimal.valueOf(packs).divide(BigDecimal.valueOf(all), 6, RoundingMode.HALF_UP);
            } else {
                int n = Math.max(1, i.getMembers().size());
                packs = Math.max(1, Math.round(i.getQuantity() / (float) n));
                share = BigDecimal.ONE.divide(BigDecimal.valueOf(n), 6, RoundingMode.HALF_UP);
            }
            if (packs <= 0) continue;
            BigDecimal net = i.getNetTotal() == null ? BigDecimal.ZERO : i.getNetTotal();
            BigDecimal amount = net.multiply(share).setScale(2, RoundingMode.HALF_UP);
            bought.add(new Bought(i.getOrder().getCreatedAt().format(DAY), i.getMedicineName(), packs, amount));
            spent = spent.add(amount);
        }
        return new Report(member.getName(), month.format(MONTH), month.toString(), lines, taken, skipped, missed, bought,
                spent, low, days(listed, from, toIncl), LocalDateTime.now(clock).format(MADE));
    }

    /** Every dose of the month, grouped by day, oldest first; same wording as the dose history page. */
    private List<Day> days(List<MedicationPlan> listed, LocalDateTime from, LocalDateTime to) {
        if (listed.isEmpty()) return List.of();
        Map<Long, MedicationPlan> byId = new HashMap<>();
        listed.forEach(p -> byId.put(p.getId(), p));
        List<Day> days = new ArrayList<>();
        LocalDate current = null;
        List<DoseRow> rows = null;
        for (DoseLog l : doses.findByPlanInAndScheduledAtBetweenOrderByScheduledAtAsc(listed, from, to)) {
            LocalDate day = l.getScheduledAt().toLocalDate();
            if (!day.equals(current)) {
                current = day;
                rows = new ArrayList<>();
                days.add(new Day(day.format(WEEKDAY), day.format(DATE), rows));
            }
            MedicationPlan p = byId.getOrDefault(l.getPlan().getId(), l.getPlan());
            String status = switch (l.getStatus()) {
                case TAKEN -> "taken";
                case SKIPPED -> "skipped";
                default -> "missed";
            };
            String markedAt = null;
            LocalDateTime at = l.getRespondedAt();
            if (at != null && !status.equals("missed")) {
                markedAt = at.format(TIME) + (at.toLocalDate().equals(day) ? "" : ", " + at.format(DAY));
            }
            rows.add(new DoseRow(l.getScheduledAt().format(TIME), p.getMedicineName(), p.getDoseLabel(), status, markedAt));
        }
        return days;
    }
}
