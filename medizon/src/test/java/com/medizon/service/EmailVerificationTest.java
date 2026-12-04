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
        verification.sendCode(asha);
        String code = sentCode();
        assertThat(asha.getEmailCode()).isNotEqualTo(code);     // stored hashed, never as typed

        verification.verify("Asha@Example.com ", code, "1.1.1.1");
        assertThat(asha.isEmailVerified()).isTrue();
        assertThat(asha.getEmailCode()).isNull();
        verify(userService).sendWelcomeEmail(asha);
        assertThat(verification.awaitsCode("asha@example.com")).isFalse();
    }

    @Test
    void fiveWrongCodesLockTheEmailEvenForTheRightOne() {
        verification.sendCode(asha);
        String code = sentCode();
        String wrong = code.equals("111111") ? "222222" : "111111";
        for (int i = 0; i < 5; i++) {      // LoginThrottle.MAX_PER_ACCOUNT
            assertThatThrownBy(() -> verification.verify("asha@example.com", wrong, "1.1.1.1"))
                    .hasMessage(EmailVerificationService.WRONG_CODE);
        }
        assertThatThrownBy(() -> verification.verify("asha@example.com", code, "2.2.2.2"))
                .hasMessage(EmailVerificationService.TOO_MANY_CODES);
        assertThat(asha.isEmailVerified()).isFalse();
    }

    @Test
    void anExpiredCodeIsRefused() {
        verification.sendCode(asha);
        String code = sentCode();
        asha.setEmailCodeExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertThatThrownBy(() -> verification.verify("asha@example.com", code, "1.1.1.1"))
                .hasMessage(EmailVerificationService.WRONG_CODE);
    }

    @Test
    void anUnknownEmailGetsTheSameAnswerAndNoEmail() {
        assertThatThrownBy(() -> verification.verify("nobody@example.com", "123456", "1.1.1.1"))
                .hasMessage(EmailVerificationService.WRONG_CODE);
        verification.resend("nobody@example.com");
        verifyNoInteractions(email);
    }

    @Test
    void aResendWithinTheCooldownSendsNothing() {
        verification.sendCode(asha);
        verification.resend("asha@example.com");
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

    @Test
    void registeringAgainTakesOverAnAccountNeverVerified() {
        when(users.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        asha.setPassword(encoder.encode("squatter"));
        User u = realUserService().register(form("owners-password"));
        assertThat(u).isSameAs(asha);
        assertThat(encoder.matches("owners-password", u.getPassword())).isTrue();
        assertThat(u.isEmailVerified()).isFalse();             // still needs the code sent to the email
    }

    @Test
    void aVerifiedAccountCantBeRegisteredAgain() {
        asha.setEmailVerified(true);
        assertThatThrownBy(() -> realUserService().register(form("whatever1")))
                .isInstanceOf(BusinessException.class);
    }
}
