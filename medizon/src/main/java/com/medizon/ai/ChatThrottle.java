package com.medizon.ai;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Caps how fast one account can use the chat, so a script can't burn the day's Groq and Gemini quota and leave the
 * assistant offline for everyone. Far above what a person types. Kept in memory: a restart clears it.
 */
@Component
public class ChatThrottle {

    static final int MAX_PER_MINUTE = 20;
    static final int MAX_PER_DAY = 300;

    private final RateLimiter limiter;

    public ChatThrottle() { this(Clock.systemUTC()); }

    ChatThrottle(Clock clock) { this.limiter = new RateLimiter(MAX_PER_MINUTE, MAX_PER_DAY, clock); }

    /** Counts this message and says whether it may go through; refused messages don't count. */
    public boolean allow(Long userId) { return limiter.allow(userId); }

    /** Forgets messages older than a day, so the map doesn't grow. */
    @Scheduled(fixedDelay = 3_600_000)
    public void cleanUp() { limiter.cleanUp(); }
}
