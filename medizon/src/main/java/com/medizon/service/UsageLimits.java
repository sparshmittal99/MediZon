package com.medizon.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caps how often one account can do things that cost MediZon money or disk: Gemini reading prescriptions, files kept
 * on the server, and payments opened (each holds stock for ten minutes and creates a Razorpay order). Far above what a
 * customer needs; a script hits them. Kept in memory: a restart clears them.
 */
@Component
public class UsageLimits {

    public enum Kind {
        PRESCRIPTION_UPLOAD(20, Duration.ofDays(1), "You've uploaded a lot of prescriptions today. Please try again tomorrow, or contact support."),
        PRESCRIPTION_SCAN(10, Duration.ofDays(1), "You've asked us to read prescriptions again many times today. Please try again tomorrow."),
        SUPPORT_ATTACHMENT(30, Duration.ofDays(1), "You've attached a lot of photos today. Please describe the problem in words, or try again tomorrow."),
        CHECKOUT_PAYMENT(10, Duration.ofHours(1), "Too many payment attempts. Please wait a while before trying again."),
        WALLET_TOP_UP(10, Duration.ofHours(1), "Too many payment attempts. Please wait a while before trying again.");

        final int max;
        final Duration window;
        final String message;

        Kind(int max, Duration window, String message) {
            this.max = max;
            this.window = window;
            this.message = message;
        }
    }

    private final Clock clock;
    private final Map<String, Deque<Instant>> used = new ConcurrentHashMap<>();

    public UsageLimits() { this(Clock.systemUTC()); }

    UsageLimits(Clock clock) { this.clock = clock; }

    /** One use of {@code kind}; refused (nothing counted) when the account has used it up. */
    public void use(Kind kind, Long userId) {
        use(kind, userId, 1);
    }

    /** {@code n} uses at once (several files in one upload): all or none. */
    public synchronized void use(Kind kind, Long userId, int n) {
        if (n <= 0) return;
        Instant now = clock.instant();
        Deque<Instant> times = used.computeIfAbsent(kind + ":" + userId, k -> new ArrayDeque<>());
        prune(times, now.minus(kind.window));
        if (times.size() + n > kind.max) throw new BusinessException(kind.message);
        for (int i = 0; i < n; i++) times.addLast(now);
    }

    /** Forgets uses older than a day, so the map doesn't grow. */
    @Scheduled(fixedDelay = 3_600_000)
    public synchronized void cleanUp() {
        Instant dayAgo = clock.instant().minus(Duration.ofDays(1));
        used.values().forEach(t -> prune(t, dayAgo));
        used.values().removeIf(Deque::isEmpty);
    }

    private static void prune(Deque<Instant> times, Instant before) {
        while (!times.isEmpty() && !times.peekFirst().isAfter(before)) times.pollFirst();
    }
}
