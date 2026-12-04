package com.medizon.service;

import com.medizon.config.LoginThrottle;
import com.medizon.domain.User;
import com.medizon.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Registration proves the email is the customer's: a 6-digit code goes to it, as for a password reset, and the
 * account can't sign in until it's entered. Without this anyone could register someone else's email and be in that
 * account when its owner later signs in with Google.
 *
 * <p>Codes last {@link #EXPIRY_MINUTES}, can be resent every {@link #RESEND_COOLDOWN_SECONDS}, are stored hashed, and
 * a few wrong ones lock the email for a while ({@link LoginThrottle}).
 *
 * <p>The code only finishes a sign-up started on the same browser ({@link Signup}, kept in its session): the name,
 * phone and password registered there are applied when the code is right. Anyone can register an email that isn't
 * verified yet, so the account's stored password may be a stranger's; it's never what the owner's code confirms.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailVerificationService {

    public static final int EXPIRY_MINUTES = 15;
    public static final int RESEND_COOLDOWN_SECONDS = 30;
    static final String WRONG_CODE = "Invalid or expired verification code. Please check your email or request a new code.";
    static final String TOO_MANY_CODES = "Too many wrong codes. Please wait 15 minutes and request a new code.";
    private static final String CODE_KIND = "verify";
    static final String SIGN_IN_AGAIN = "Sign in or register again on this device, then enter the code we email you.";
    /** Session attribute holding this browser's {@link Signup}. */
    public static final String SIGNUP = "mz.signup";

    /**
     * What this browser registered (or signed in with) for {@code email}, applied once its code is right. Null fields
     * keep what the account has: signing in proved the stored password is theirs.
     */
    public record Signup(String email, String fullName, String phone, String passwordHash) implements Serializable {
        boolean isFor(String other) { return other != null && email.equalsIgnoreCase(other.trim()); }
    }

    /** A registration on this browser: its details wait in the session for the code. */
    public Signup registered(String email, String fullName, String phone, String password) {
        return new Signup(email.trim().toLowerCase(Locale.ROOT), fullName.trim(), phone, encoder.encode(password));
    }

    /** The right password for an account still waiting for its code: its details stay as they are. */
    public static Signup signedIn(String email) {
        return new Signup(email == null ? "" : email.trim().toLowerCase(Locale.ROOT), null, null, null);
    }

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final EmailService emailService;
    private final UserService userService;
    private final LoginThrottle throttle;

    private final SecureRandom random = new SecureRandom();

    /** A customer account still waiting for its email code (signing in is refused until then). */
    public boolean awaitsCode(String email) {
        return find(email).isPresent();
    }

    /** Sends a code to a new account, unless one went out moments ago or {@code ip} has asked for too many. */
    @Transactional
    public void sendCode(User user, String ip) {
        if (user.isEmailVerified()) return;
        if (!throttle.allowCodeEmail(ip)) {
            log.warn("Email code not sent for account {}: too many code emails asked from {}", user.getId(), ip);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (user.getEmailCodeSentAt() != null && user.getEmailCodeSentAt().isAfter(now.minusSeconds(RESEND_COOLDOWN_SECONDS))) {
            log.info("Email code for account {} asked again within the cooldown; not resent", user.getId());
            return;
        }
        String code = String.valueOf(100_000 + random.nextInt(900_000));
        user.setEmailCode(encoder.encode(code));
        user.setEmailCodeExpiresAt(now.plusMinutes(EXPIRY_MINUTES));
        user.setEmailCodeSentAt(now);
        users.save(user);
        String text = "Hi " + user.getFirstName() + ",\n\n"
                + "Your MediZon code to verify your email address is: " + code + "\n\n"
                + "It's valid for " + EXPIRY_MINUTES + " minutes. Do not share it with anyone.\n\n"
                + "If you didn't sign up for MediZon, you can ignore this email.";
        emailService.sendTemplate(user.getEmail(), "Your MediZon Verification Code: " + code, "emails/forgot-password",
                Map.of("user", user, "code", code, "expiryMinutes", EXPIRY_MINUTES, "purpose", "verify"), text);
        log.info("Email verification code sent for account {}", user.getId());
    }

    /** "Resend code", and signing in to an account still waiting: says nothing about whether the email has one. */
    @Transactional
    public void resend(String email, String ip) {
        find(email).ifPresent(u -> sendCode(u, ip));
    }

    /**
     * The right code verifies the email and applies this browser's {@code signup}; wrong ones count toward the lock.
     * Without a sign-up from this browser for this email, nothing is checked.
     */
    @Transactional
    public void verify(String email, String code, String ip, Signup signup) {
        if (email == null || email.isBlank()) throw new BusinessException("Please enter your email address.");
        if (code == null || !code.trim().matches("\\d{6}")) throw new BusinessException("Please enter the 6-digit verification code.");
        String clean = email.trim().toLowerCase(Locale.ROOT);
        if (signup == null || !signup.isFor(clean)) throw new BusinessException(SIGN_IN_AGAIN);
        if (!throttle.tryCode(CODE_KIND, clean, ip)) {
            log.warn("Email code for {} refused: too many wrong codes", clean);
            throw new BusinessException(TOO_MANY_CODES);
        }
        // One answer for an unknown email, one already verified, a wrong or an expired code
        User user = find(clean)
                .filter(u -> u.getEmailCode() != null && u.getEmailCodeExpiresAt() != null
                        && u.getEmailCodeExpiresAt().isAfter(LocalDateTime.now())
                        && encoder.matches(code.trim(), u.getEmailCode()))
                .orElse(null);
        if (user == null) throw new BusinessException(WRONG_CODE);    // the try is already counted
        throttle.codeSucceeded(CODE_KIND, clean);
        // What this browser registered: the owner's own name, phone and password, whatever was registered since
        if (signup.fullName() != null) user.setFullName(signup.fullName());
        if (signup.phone() != null) user.setPhone(signup.phone());
        if (signup.passwordHash() != null) user.setPassword(signup.passwordHash());
        markVerified(user);
        users.save(user);
        log.info("Email verified for account {}", user.getId());
        userService.sendWelcomeEmail(user);
    }

    /** The email is proven some other way (a password reset code, Google): no code needed any more. */
    public static void markVerified(User user) {
        user.setEmailVerified(true);
        user.setEmailCode(null);
        user.setEmailCodeExpiresAt(null);
        user.setEmailCodeSentAt(null);
    }

    private Optional<User> find(String email) {
        if (email == null || email.isBlank()) return Optional.empty();
        return users.findByEmailIgnoreCase(email.trim())
                .filter(u -> !u.isEmailVerified() && u.isCustomer() && !u.isDeleted() && u.isEnabled());
    }
}
