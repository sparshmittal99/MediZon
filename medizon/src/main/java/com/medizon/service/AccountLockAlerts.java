package com.medizon.service;

import com.medizon.config.LoginThrottle;
import com.medizon.config.LoginThrottle.AccountLocked;
import com.medizon.domain.NotificationType;
import com.medizon.domain.User;
import com.medizon.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Tells an account's owner it was just locked for too many wrong tries (LoginThrottle): an email, sent to every
 * account (staff and admin too, unlike ordinary alerts, since it is about the account's safety), and the same in the
 * notification bell. One per lock: only the try that reaches the limit sends it. Emails with no account behind them
 * send nothing.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountLockAlerts {

    private final UserRepository users;
    private final EmailService email;
    private final NotificationService notifications;

    @Value("${medizon.base-url:http://localhost:8080}")
    private String baseUrl;

    @EventListener
    public void accountLocked(AccountLocked event) {
        try {
            users.findByEmailIgnoreCase(event.email())
                    .filter(u -> !u.isDeleted())
                    .ifPresent(u -> tell(u, event));
        } catch (Exception e) {
            log.warn("Could not send the lock-out alert for {}: {}", event.email(), e.getMessage());
        }
    }

    private void tell(User u, AccountLocked event) {
        long minutes = LoginThrottle.WINDOW.toMinutes();
        String title;
        String what;
        String advice;
        switch (event.reason()) {
            case SIGN_IN_CODE -> {
                title = "Too many wrong sign-in codes";
                what = "Someone entered your correct password, then a wrong two-step verification code "
                        + LoginThrottle.MAX_PER_ACCOUNT + " times.";
                advice = "If this wasn't you, someone knows your password: change it now.";
            }
            case TWO_FACTOR_OFF -> {
                title = "Too many tries at turning off two-step verification";
                what = "Someone signed in to your account tried to turn off two-step verification with a wrong password or code "
                        + LoginThrottle.MAX_PER_ACCOUNT + " times.";
                advice = "If this wasn't you, change your password now and sign out your other devices in Account settings.";
            }
            default -> {
                title = "Too many wrong passwords";
                what = "Someone entered a wrong password for your account " + LoginThrottle.MAX_PER_ACCOUNT + " times.";
                advice = "If this wasn't you, your account is still safe, but consider changing your password"
                        + (u.isTwoFactorEnabled() ? "." : " and turning on two-step verification.");
            }
        }
        boolean signInLock = event.reason() != AccountLocked.Reason.TWO_FACTOR_OFF;
        String locked = signInLock
                ? "Signing in to this account is paused for " + minutes + " minutes."
                : "Turning off two-step verification is paused for " + minutes + " minutes.";
        String message = what + " " + locked + " " + advice;

        // The bell (and phones) only: the email below goes to every role, customers included, so not twice
        try {
            notifications.notify(u, NotificationType.INFO, title, message, "/account", null, false);
        } catch (Exception e) {
            log.warn("Could not add the lock-out notification for account {}: {}", u.getId(), e.getMessage());
        }

        String when = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH));
        String base = baseUrl.replaceAll("/+$", "");
        String name = u.getFirstName() == null || u.getFirstName().isBlank() ? "there" : u.getFirstName();
        String body = "Hi " + name + ",\n\n"
                + what + "\n\n"
                + locked + "\n\n"
                + "When: " + when + "\n"
                + (event.ip() == null || event.ip().isBlank() ? "" : "From address: " + event.ip() + "\n")
                + "\n" + advice + "\n\n"
                + "Change your password: " + base + "/forgot-password\n"
                + "Account settings: " + base + "/account\n\n"
                + "If this was you, you can ignore this email and try again after " + minutes + " minutes.\n\n"
                + "- MediZon";
        email.send(u.getEmail(), "MediZon security alert: " + title, body);
        log.info("Lock-out alert ({}) sent for account {}", event.reason(), u.getId());
    }
}
