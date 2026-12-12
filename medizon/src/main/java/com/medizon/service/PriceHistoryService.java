package com.medizon.service;

import com.medizon.domain.PriceChange;
import com.medizon.dto.Product;
import com.medizon.repository.PriceChangeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * A product's price over the last year, as the shopper's store charges it: its own price for an OTC medicine when it
 * sets one, otherwise the master price (always, for prescription medicines). Worked out from {@link PriceChange}
 * rows, which start when price tracking began; nothing before that is made up.
 */
@Service
@RequiredArgsConstructor
public class PriceHistoryService {

    static final int MONTHS = 12;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final PriceChangeRepository changes;

    /** The price from {@code at} on. */
    public record Step(LocalDateTime at, BigDecimal price) {}

    /** A change of price: from {@code from} to {@code to} on {@code at}. */
    public record Change(LocalDateTime at, BigDecimal from, BigDecimal to) {
        public boolean isDrop() { return to.compareTo(from) < 0; }
        /** Percent change, one decimal, signed. */
        public BigDecimal getPercent() {
            if (from.signum() == 0) return BigDecimal.ZERO;
            return to.subtract(from).multiply(BigDecimal.valueOf(100)).divide(from, 1, RoundingMode.HALF_UP);
        }
        public BigDecimal getDifference() { return to.subtract(from); }
    }

    /** One calendar month: the lowest, highest and average price in effect; {@code tracked} false before tracking began. */
    public record Month(YearMonth month, String label, boolean tracked, BigDecimal low, BigDecimal high, BigDecimal average,
                        int changes) {}

    public record History(BigDecimal current, BigDecimal mrp, LocalDate from, LocalDate to, LocalDate trackedSince,
                          List<Step> steps, List<Change> changes, List<Month> months,
                          BigDecimal lowest, LocalDate lowestOn, BigDecimal highest, LocalDate highestOn, BigDecimal average) {
        public boolean hasChanges() { return !changes.isEmpty(); }
        /** Today's price is the lowest of the year, after at least one change. */
        public boolean isAtLowest() { return hasChanges() && current.compareTo(lowest) <= 0; }
        /** Tracking began within the year shown, so the chart starts later than a year ago. */
        public boolean isPartial() { return trackedSince.isAfter(from); }
        public String getTrackedSinceText() { return trackedSince.format(DAY); }
    }

    @Transactional(readOnly = true)
    public History history(Product product) {
        return history(product, LocalDateTime.now());
    }

    History history(Product product, LocalDateTime now) {
        boolean ownPrice = !product.isPrescriptionRequired() && product.getOffer().store() != null;
        List<PriceChange> master = changes.master(product.getId());
        List<PriceChange> store = ownPrice ? changes.forStore(product.getId(), product.getOffer().store().getId()) : List.of();
        return build(effective(master, store), product.getPrice(), product.getMrp(), now);
    }

    /**
     * The price the shopper's store charged over time: its own price when it had one, otherwise the master price. One
     * step per change of that price, oldest first.
     */
    static List<Step> effective(List<PriceChange> master, List<PriceChange> store) {
        List<PriceChange> all = new ArrayList<>(master);
        all.addAll(store);
        all.sort(Comparator.comparing(PriceChange::getChangedAt).thenComparing(c -> c.getStore() == null ? 0 : 1));
        BigDecimal masterPrice = null, own = null;
        List<Step> steps = new ArrayList<>();
        for (PriceChange c : all) {
            if (c.getStore() == null) masterPrice = c.getPrice();
            else own = c.getPrice();
            BigDecimal price = own != null ? own : masterPrice;
            if (price == null) continue;
            if (!steps.isEmpty() && steps.get(steps.size() - 1).price().compareTo(price) == 0) continue;
            if (!steps.isEmpty() && steps.get(steps.size() - 1).at().equals(c.getChangedAt())) {
                steps.set(steps.size() - 1, new Step(c.getChangedAt(), price));    // saved together: the last one stands
            } else {
                steps.add(new Step(c.getChangedAt(), price));
            }
        }
        return steps;
    }

    static History build(List<Step> recorded, BigDecimal current, BigDecimal mrp, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalDate from = today.minusYears(1);
        List<Step> steps = new ArrayList<>(recorded);
        // The page always ends on the price shown on the product page, even in the seconds before it's recorded
        if (steps.isEmpty() || steps.get(steps.size() - 1).price().compareTo(current) != 0) steps.add(new Step(now, current));

        LocalDate trackedSince = steps.get(0).at().toLocalDate();
        // Within the year: the price on its first day, then every change after it
        List<Step> shown = new ArrayList<>();
        Step before = null;
        for (Step s : steps) {
            if (!s.at().toLocalDate().isAfter(from)) before = s;
            else shown.add(s);
        }
        if (before != null) shown.add(0, new Step(from.atStartOfDay(), before.price()));
        LocalDate start = trackedSince.isAfter(from) ? trackedSince : from;

        List<Change> changeList = new ArrayList<>();
        for (int i = 1; i < shown.size(); i++) {
            changeList.add(new Change(shown.get(i).at(), shown.get(i - 1).price(), shown.get(i).price()));
        }
        changeList.sort(Comparator.comparing(Change::at).reversed());

        // The year's figures, over every day the chart shows: each day's closing price for the average, and every price
        // in effect for the lowest and highest
        BigDecimal lowest = null, highest = null, sum = BigDecimal.ZERO;
        LocalDate lowestOn = null, highestOn = null;
        int days = 0;
        for (LocalDate d = start; !d.isAfter(today); d = d.plusDays(1)) {
            BigDecimal close = priceAt(shown, d.equals(today) ? now : d.atTime(23, 59, 59));
            if (close == null) continue;
            sum = sum.add(close);
            days++;
            for (BigDecimal p : pricesOn(shown, d)) {
                if (lowest == null || p.compareTo(lowest) < 0) { lowest = p; lowestOn = d; }
                if (highest == null || p.compareTo(highest) > 0) { highest = p; highestOn = d; }
            }
        }

        // Each calendar month's lowest, highest and average
        List<Month> months = new ArrayList<>();
        YearMonth first = YearMonth.from(today).minusMonths(MONTHS - 1);
        for (int k = 0; k < MONTHS; k++) {
            YearMonth ym = first.plusMonths(k);
            LocalDate d0 = ym.atDay(1), d1 = ym.atEndOfMonth().isAfter(today) ? today : ym.atEndOfMonth();
            if (d1.isBefore(start)) {
                months.add(new Month(ym, label(ym, today), false, null, null, null, 0));
                continue;
            }
            if (d0.isBefore(start)) d0 = start;
            BigDecimal mLow = null, mHigh = null, mSum = BigDecimal.ZERO;
            int mDays = 0;
            for (LocalDate d = d0; !d.isAfter(d1); d = d.plusDays(1)) {
                BigDecimal close = priceAt(shown, d.equals(today) ? now : d.atTime(23, 59, 59));
                if (close == null) continue;
                mSum = mSum.add(close);
                mDays++;
                for (BigDecimal p : pricesOn(shown, d)) {
                    if (mLow == null || p.compareTo(mLow) < 0) mLow = p;
                    if (mHigh == null || p.compareTo(mHigh) > 0) mHigh = p;
                }
            }
            final YearMonth mon = ym;
            int n = (int) changeList.stream().filter(c -> YearMonth.from(c.at()).equals(mon)).count();
            months.add(mDays == 0 ? new Month(ym, label(ym, today), false, null, null, null, 0)
                    : new Month(ym, label(ym, today), true, mLow, mHigh,
                    mSum.divide(BigDecimal.valueOf(mDays), 2, RoundingMode.HALF_UP), n));
        }
        BigDecimal average = days == 0 ? current : sum.divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP);
        if (lowest == null) { lowest = current; lowestOn = today; highest = current; highestOn = today; }
        return new History(current, mrp, from, today, trackedSince, shown, changeList, months,
                lowest, lowestOn, highest, highestOn, average);
    }

    /** The price in effect at {@code t}; null before the first one. */
    static BigDecimal priceAt(List<Step> steps, LocalDateTime t) {
        BigDecimal p = null;
        for (Step s : steps) {
            if (s.at().isAfter(t)) break;
            p = s.price();
        }
        return p;
    }

    /** Every price in effect at some point on day {@code d}. */
    private static List<BigDecimal> pricesOn(List<Step> steps, LocalDate d) {
        List<BigDecimal> out = new ArrayList<>();
        BigDecimal opening = priceAt(steps, d.atStartOfDay());
        if (opening != null) out.add(opening);
        for (Step s : steps) if (s.at().toLocalDate().equals(d)) out.add(s.price());
        return out;
    }

    /** "Jan", or "Jan 26" for January in a year other than this one. */
    private static String label(YearMonth ym, LocalDate today) {
        String m = ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        return ym.getYear() == today.getYear() ? m : m + " " + String.valueOf(ym.getYear()).substring(2);
    }
}
