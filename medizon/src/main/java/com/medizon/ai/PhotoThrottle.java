package com.medizon.ai;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Caps photo searches (each one is a Gemini vision call) per account, or per address for visitors. A shopper
 * photographs a few strips at most; a script hammering it would use up the quota prescriptions need.
 */
@Component
public class PhotoThrottle {

    static final int MAX_PER_MINUTE = 6;
    static final int MAX_PER_DAY = 60;

    private final RateLimiter limiter;

    public PhotoThrottle() { this(Clock.systemUTC()); }

    PhotoThrottle(Clock clock) { this.limiter = new RateLimiter(MAX_PER_MINUTE, MAX_PER_DAY, clock); }

    /** {@code key}: "u:" + user id, or "ip:" + address for visitors. */
    public boolean allow(String key) { return limiter.allow(key); }

    @Scheduled(fixedDelay = 3_600_000)
    public void cleanUp() { limiter.cleanUp(); }
}
