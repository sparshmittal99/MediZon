package com.medizon.ai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts uses per key (an account, an address...) over the last minute and the last day, so a script can't burn the
 * AI providers' daily quota. Kept in memory: a restart clears it.
 */
class RateLimiter {

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration DAY = Duration.ofDays(1);

    private final int perMinute;
    private final int perDay;
    private final Clock clock;
    private final Map<Object, Deque<Instant>> used = new ConcurrentHashMap<>();

    RateLimiter(int perMinute, int perDay, Clock clock) {
        this.perMinute = perMinute;
        this.perDay = perDay;
        this.clock = clock;
    }

    /** Counts this use and says whether it may go through; refused uses don't count. */
    boolean allow(Object key) {
        Instant now = clock.instant();
        boolean[] ok = {false};
        used.compute(key, (k, times) -> {
            Deque<Instant> t = times == null ? new ArrayDeque<>() : times;
            prune(t, now);
            long lastMinute = t.stream().filter(i -> i.isAfter(now.minus(MINUTE))).count();
            if (lastMinute < perMinute && t.size() < perDay) {
                t.addLast(now);
                ok[0] = true;
            }
            return t;
        });
        return ok[0];
    }

    /** Forgets uses older than a day, so the map doesn't grow. */
    void cleanUp() {
        Instant now = clock.instant();
        used.replaceAll((k, times) -> { prune(times, now); return times; });
        used.values().removeIf(Deque::isEmpty);
    }

    private static void prune(Deque<Instant> times, Instant now) {
        while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(DAY))) times.pollFirst();
    }
}
