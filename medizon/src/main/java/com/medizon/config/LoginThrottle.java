package com.medizon.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slows down password guessing: after {@value #MAX_PER_ACCOUNT} wrong passwords for one email, or
 * {@value #MAX_PER_IP} from one address, sign-in is refused for that email or address until the oldest failure is
 * {@link #WINDOW} old. Emails that have no account are counted the same way, so a lock says nothing about whether an
 * account exists. Kept in memory: a restart clears it, and each instance counts on its own.
 *
 * <p>Emailed 6-digit codes (password reset, registration) are counted the same way, per email and kind of code apart
 * from sign-in (a few wrong codes don't lock the password) but sharing the per-address count, so one address can't
 * guess them all at full speed.
 */
@Component
public class LoginThrottle {

    public static final int MAX_PER_ACCOUNT = 5;
    static final int MAX_PER_IP = 30;
    /** Code emails (registration, resend, password reset) one address may ask for per window. */
    static final int MAX_EMAILS_PER_IP = 10;
    public static final Duration WINDOW = Duration.ofMinutes(15);

    private final Clock clock;
    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    public LoginThrottle() { this(Clock.systemUTC()); }

    LoginThrottle(Clock clock) { this.clock = clock; }

    public boolean isBlocked(String email, String ip) {
        return count(accountKey(email)) >= MAX_PER_ACCOUNT || count(ipKey(ip)) >= MAX_PER_IP;
    }

    public void failed(String email, String ip) {
        failed(email, ip, AccountLocked.Reason.PASSWORD);
    }

    /** A wrong try at signing in; the one that locks the account tells its owner ({@link AccountLocked}). */
    public synchronized void failed(String email, String ip, AccountLocked.Reason reason) {
        record(accountKey(email), ipKey(ip));
        if (count(accountKey(email)) == MAX_PER_ACCOUNT) locked(email, ip, reason);
    }

    /** Tries left at a {@code kind} code for this email before it locks (the per-address count aside). */
    public int codeTriesLeft(String kind, String email) {
        return Math.max(0, MAX_PER_ACCOUNT - count(codeKey(kind, email)));
    }

    /** Lock-out emails go out through this (AccountLockAlerts); left unset in unit tests, where nothing is sent. */
    private ApplicationEventPublisher events;

    @Autowired(required = false)
    void setEvents(ApplicationEventPublisher events) { this.events = events; }

    /** The try that just locked this email: its owner is told (AccountLockAlerts). */
    public void locked(String email, String ip, AccountLocked.Reason reason) {
        if (events == null || email == null || email.isBlank()) return;
        try {
            events.publishEvent(new AccountLocked(email.trim(), ip, reason));
        } catch (Exception ignored) {
            // an alert that can't be sent never gets in the way of the lock itself
        }
    }

    /**
     * An account just got locked for {@link #WINDOW}: {@code PASSWORD} wrong passwords, {@code SIGN_IN_CODE} wrong
     * 2FA codes after the right password, {@code TWO_FACTOR_OFF} wrong tries at turning 2FA off.
     */
    public record AccountLocked(String email, String ip, Reason reason) {
        public enum Reason { PASSWORD, SIGN_IN_CODE, TWO_FACTOR_OFF }
    }

    /**
     * Too many wrong {@code kind} codes ("reset", "verify") for this email, or wrong tries from this address: even the
     * right code is refused.
     */
    public boolean isCodeBlocked(String kind, String email, String ip) {
        return count(codeKey(kind, email)) >= MAX_PER_ACCOUNT || count(ipKey(ip)) >= MAX_PER_IP;
    }

    /**
     * One try at a {@code kind} code: counted before it's checked, so a burst of guesses sent at once can't all slip
     * past the limit before any is recorded. False when locked (nothing counted). The right code then calls
     * {@link #codeSucceeded}.
     */
    public synchronized boolean tryCode(String kind, String email, String ip) {
        if (isCodeBlocked(kind, email, ip)) return false;
        record(codeKey(kind, email), ipKey(ip));
        return true;
    }

    /** Whether this address may be sent another code email now (and counts it): stops the site mailing people in bulk. */
    public synchronized boolean allowCodeEmail(String ip) {
        String key = "m:" + ip;
        if (count(key) >= MAX_EMAILS_PER_IP) return false;
        record(key);
        return true;
    }

    public void codeFailed(String kind, String email, String ip) {
        record(codeKey(kind, email), ipKey(ip));
    }

    public void codeSucceeded(String kind, String email) {
        failures.remove(codeKey(kind, email));
    }

    private void record(String... keys) {
        Instant now = clock.instant();
        for (String key : keys) {
            failures.compute(key, (k, times) -> {
                Deque<Instant> t = times == null ? new ArrayDeque<>() : times;
                prune(t, now);
                t.addLast(now);
                return t;
            });
        }
    }

    /** A correct password clears the account's count (not the address's, which may be guessing other accounts). */
    public void succeeded(String email) {
        failures.remove(accountKey(email));
    }

    private int count(String key) {
        Instant now = clock.instant();
        Deque<Instant> t = failures.computeIfPresent(key, (k, times) -> {
            prune(times, now);
            return times.isEmpty() ? null : times;
        });
        return t == null ? 0 : t.size();
    }

    /** Forgets failures older than the window, so the map doesn't grow. */
    @Scheduled(fixedDelay = 600_000)
    public void cleanUp() {
        Instant now = clock.instant();
        failures.replaceAll((k, times) -> { prune(times, now); return times; });
        failures.values().removeIf(Deque::isEmpty);
    }

    private void prune(Deque<Instant> times, Instant now) {
        while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(WINDOW))) times.pollFirst();
    }

    private static String accountKey(String email) {
        return "a:" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT));
    }

    private static String codeKey(String kind, String email) {
        return "c:" + kind + ":" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT));
    }

    private static String ipKey(String ip) {
        return "ip:" + ip;
    }
}
