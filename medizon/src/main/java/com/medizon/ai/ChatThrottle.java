package com.medizon.ai;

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
 * Caps how fast one account can use the chat, so a script can't burn the day's Groq and Gemini quota and leave the
 * assistant offline for everyone. Far above what a person types. Kept in memory: a restart clears it.
 */
@Component
public class ChatThrottle {

    static final int MAX_PER_MINUTE = 20;
    static final int MAX_PER_DAY = 300;
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration DAY = Duration.ofDays(1);

    private final Clock clock;
    private final Map<Long, Deque<Instant>> sent = new ConcurrentHashMap<>();

    public ChatThrottle() { this(Clock.systemUTC()); }

    ChatThrottle(Clock clock) { this.clock = clock; }

    /** Counts this message and says whether it may go through; refused messages don't count. */
    public boolean allow(Long userId) {
        Instant now = clock.instant();
        boolean[] ok = {false};
        sent.compute(userId, (k, times) -> {
            Deque<Instant> t = times == null ? new ArrayDeque<>() : times;
            prune(t, now);
            long lastMinute = t.stream().filter(i -> i.isAfter(now.minus(MINUTE))).count();
            if (lastMinute < MAX_PER_MINUTE && t.size() < MAX_PER_DAY) {
                t.addLast(now);
                ok[0] = true;
            }
            return t;
        });
        return ok[0];
    }

    /** Forgets messages older than a day, so the map doesn't grow. */
    @Scheduled(fixedDelay = 3_600_000)
    public void cleanUp() {
        Instant now = clock.instant();
        sent.replaceAll((k, times) -> { prune(times, now); return times; });
        sent.values().removeIf(Deque::isEmpty);
    }

    private static void prune(Deque<Instant> times, Instant now) {
        while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(DAY))) times.pollFirst();
    }
}
