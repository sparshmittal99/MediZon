package com.medizon.service;

import com.medizon.config.LoginThrottle;
import com.medizon.domain.Role;
import com.medizon.domain.User;
import com.medizon.dto.RegisterForm;
import com.medizon.repository.StoreRepository;
import com.medizon.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Registration proves the email: a 6-digit code, limited like the password reset's. */
class EmailVerificationTest {

    private final UserRepository users = mock(UserRepository.class);
    private final EmailService email = mock(EmailService.class);
    private final UserService userService = mock(UserService.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private EmailVerificationService verification;
    private User asha;

    @BeforeEach
    void setUp() {
        verification = new EmailVerificationService(users, encoder, email, userService, new LoginThrottle());
        asha = new User();
        asha.setId(7L);
        asha.setEmail("asha@example.com");
        asha.setFullName("Asha Rao");
        asha.setRole(Role.CUSTOMER);
        asha.setEmailVerified(false);
        when(users.findByEmailIgnoreCase(anyString())).thenAnswer(inv ->
                "asha@example.com".equalsIgnoreCase(inv.getArgument(0, String.class).trim()) ? Optional.of(asha) : Optional.empty());
    }

    @SuppressWarnings("unchecked")
    private String sentCode() {
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(email, atLeastOnce()).sendTemplate(eq("asha@example.com"), anyString(), eq("emails/forgot-password"), vars.capture(), anyString());
        assertThat(vars.getValue()).containsEntry("purpose", "verify");
        return (String) vars.getValue().get("code");
    }

    @Test
    void theRightCodeVerifiesTheEmail() {
        verification.sendCode(asha, "1.1.1.1");
        String code = sentCode();
        assertThat(asha.getEmailCode()).isNotEqualTo(code);     // stored hashed, never as typed

        verification.verify("Asha@Example.com ", code, "1.1.1.1", signedIn());
        assertThat(asha.isEmailVerified()).isTrue();
        assertThat(asha.getEmailCode()).isNull();
        verify(userService).sendWelcomeEmail(asha);
        assertThat(verification.awaitsCode("asha@example.com")).isFalse();
    }

    @Test
    void fiveWrongCodesLockTheEmailEvenForTheRightOne() {
        verification.sendCode(asha, "1.1.1.1");
        String code = sentCode();
        String wrong = code.equals("111111") ? "222222" : "111111";
        for (int i = 0; i < 5; i++) {      // LoginThrottle.MAX_PER_ACCOUNT
            assertThatThrownBy(() -> verification.verify("asha@example.com", wrong, "1.1.1.1", EmailVerificationService.signedIn("asha@example.com")))
                    .hasMessage(EmailVerificationService.WRONG_CODE);
        }
        assertThatThrownBy(() -> verification.verify("asha@example.com", code, "2.2.2.2", EmailVerificationService.signedIn("asha@example.com")))
                .hasMessage(EmailVerificationService.TOO_MANY_CODES);
        assertThat(asha.isEmailVerified()).isFalse();
    }

    @Test
    void anExpiredCodeIsRefused() {
        verification.sendCode(asha, "1.1.1.1");
        String code = sentCode();
        asha.setEmailCodeExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertThatThrownBy(() -> verification.verify("asha@example.com", code, "1.1.1.1", EmailVerificationService.signedIn("asha@example.com")))
                .hasMessage(EmailVerificationService.WRONG_CODE);
    }

    @Test
    void anUnknownEmailGetsTheSameAnswerAndNoEmail() {
        assertThatThrownBy(() -> verification.verify("nobody@example.com", "123456", "1.1.1.1", EmailVerificationService.signedIn("nobody@example.com")))
                .hasMessage(EmailVerificationService.WRONG_CODE);
        verification.resend("nobody@example.com", "1.1.1.1");
        verifyNoInteractions(email);
    }

    @Test
    void aResendWithinTheCooldownSendsNothing() {
        verification.sendCode(asha, "1.1.1.1");
        verification.resend("asha@example.com", "1.1.1.1");
        verify(email, times(1)).sendTemplate(anyString(), anyString(), anyString(), anyMap(), anyString());
    }

    // ---- registration ----

    private UserService realUserService() {
        return new UserService(users, encoder, mock(SessionRegistry.class), mock(StoreRepository.class),
                mock(NotificationService.class), email, mock(SignInService.class));
    }

    private static RegisterForm form(String password) {
        RegisterForm f = new RegisterForm();
        f.setFullName("Asha Rao");
        f.setEmail("asha@example.com");
        f.setPhone("9876543210");
        f.setPassword(password);
        return f;
    }

    private static EmailVerificationService.Signup signedIn() {
        return EmailVerificationService.signedIn("asha@example.com");
    }

    @Test
    void aCodeNeedsASignUpFromThisBrowser() {
        verification.sendCode(asha, "1.1.1.1");
        String code = sentCode();
        // The code alone, from a browser that neither registered nor signed in: nothing happens, and no try is used
        assertThatThrownBy(() -> verification.verify("asha@example.com", code, "1.1.1.1", null))
                .hasMessage(EmailVerificationService.SIGN_IN_AGAIN);
        assertThatThrownBy(() -> verification.verify("asha@example.com", code, "1.1.1.1",
                EmailVerificationService.signedIn("ravi@example.com")))
                .hasMessage(EmailVerificationService.SIGN_IN_AGAIN);
        assertThat(asha.isEmailVerified()).isFalse();
    }

    @Test
    void reRegisteringMidVerificationCantPlantAPassword() {
        when(users.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        asha.setPassword(encoder.encode("owners-password"));
        EmailVerificationService.Signup owners = verification.registered("asha@example.com", "Asha Rao", "9876543210", "owners-password");
        verification.sendCode(asha, "1.1.1.1");
        String code = sentCode();

        // An attacker registers the same email meanwhile, with their own password
        User again = realUserService().register(form("attackers-pass"));
        assertThat(again).isSameAs(asha);
        assertThat(encoder.matches("owners-password", asha.getPassword())).isTrue();   // nothing changed

        verification.verify("asha@example.com", code, "1.1.1.1", owners);     // the owner enters the code on their browser
        assertThat(asha.isEmailVerified()).isTrue();
        assertThat(encoder.matches("owners-password", asha.getPassword())).isTrue();
        assertThat(encoder.matches("attackers-pass", asha.getPassword())).isFalse();
    }

    @Test
    void theOwnersSignUpReplacesASquattersDetails() {
        asha.setPassword(encoder.encode("squatters-pass"));        // registered first by someone else
        asha.setFullName("Squatter");
        verification.sendCode(asha, "1.1.1.1");
        String code = sentCode();                                  // reaches the owner's inbox
        verification.verify("asha@example.com", code, "2.2.2.2",
                verification.registered("asha@example.com", "Asha Rao", "9876543210", "owners-password"));
        assertThat(encoder.matches("owners-password", asha.getPassword())).isTrue();
        assertThat(asha.getFullName()).isEqualTo("Asha Rao");
    }

    @Test
    void oneAddressCantMailPeopleInBulk() {
        for (int i = 0; i < 10; i++) {                             // LoginThrottle.MAX_EMAILS_PER_IP
            User u = new User();
            u.setId(100L + i);
            u.setEmail("someone" + i + "@example.com");
            u.setRole(Role.CUSTOMER);
            u.setEmailVerified(false);
            verification.sendCode(u, "6.6.6.6");
        }
        verification.sendCode(asha, "6.6.6.6");
        verify(email, never()).sendTemplate(eq("asha@example.com"), anyString(), anyString(), anyMap(), anyString());
        verification.sendCode(asha, "7.7.7.7");                    // another address still can
        verify(email).sendTemplate(eq("asha@example.com"), anyString(), anyString(), anyMap(), anyString());
    }

    @Test
    void aVerifiedAccountCantBeRegisteredAgain() {
        asha.setEmailVerified(true);
        assertThatThrownBy(() -> realUserService().register(form("whatever1")))
                .isInstanceOf(BusinessException.class);
    }
}
