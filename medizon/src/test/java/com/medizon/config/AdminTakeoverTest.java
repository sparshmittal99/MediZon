package com.medizon.config;

import com.medizon.domain.Role;
import com.medizon.domain.User;
import com.medizon.repository.UserRepository;
import com.medizon.service.SignInService;
import com.medizon.service.TrustedDeviceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The admin's 2FA code: asked at every sign-in when 2FA is on. Only a sign-in while the account is in use elsewhere
 * gets the "Signed in on another device" page; a clean one gets the usual code page.
 */
class AdminTakeoverTest {

    private final UserRepository users = mock(UserRepository.class);
    private final SignInService signIns = mock(SignInService.class);
    private final TrustedDeviceService trusted = mock(TrustedDeviceService.class);
    private final SignInFlow flow = new SignInFlow(users, mock(AppUserDetailsService.class), mock(MediZonRememberMeServices.class),
            mock(org.springframework.security.core.session.SessionRegistry.class), null, null, signIns,
            mock(LoginThrottle.class), trusted, null);
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        request = new MockHttpServletRequest("POST", "/login");
        response = new MockHttpServletResponse();
    }

    private User account(String email, Role role, boolean twoFactor) {
        User u = new User();
        u.setEmail(email);
        u.setRole(role);
        if (twoFactor) {
            u.setTwoFactorSecret("secret");
            u.setTwoFactorEnabledAt(LocalDateTime.now());
        }
        when(users.findByEmailIgnoreCase(email)).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void adminWith2faIsAlwaysAskedForTheCode() {
        // The password alone must never be enough for the admin, even while no other device is in use
        account("admin@medizon.in", Role.ADMIN, true);
        assertThat(flow.needsCode("admin@medizon.in", request)).isTrue();
    }

    @Test
    void customersWith2faStillGetAsked() {
        account("asha@example.com", Role.CUSTOMER, true);
        assertThat(flow.needsCode("asha@example.com", request)).isTrue();
    }

    @Test
    void inUseWith2faAsksForTheCodeToTakeOver() throws Exception {
        account("admin@medizon.in", Role.ADMIN, true);
        flow.afterAdminInUse(request, response, "admin@medizon.in");
        assertThat(response.getRedirectedUrl()).isEqualTo("/login/verify");
        SignInFlow.Pending p = flow.pending(request);
        assertThat(p).isNotNull();
        assertThat(p.takeover()).isTrue();
        assertThat(p.endOthers()).isTrue();
        verify(signIns, never()).endOthers(any(), any());     // nothing ended until the code is right
    }

    @Test
    void aCleanAdminSignInGetsTheUsualCodePage() throws Exception {
        account("admin@medizon.in", Role.ADMIN, true);
        request.setAttribute(SignInFlow.NEEDS_CODE, Boolean.TRUE);
        request.setAttribute(SignInFlow.ADMIN_CLAIM, Boolean.TRUE);
        flow.afterPassword(request, response,
                org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin@medizon.in", null, java.util.List.of()));
        assertThat(response.getRedirectedUrl()).isEqualTo("/login/verify");
        SignInFlow.Pending p = flow.pending(request);
        assertThat(p.takeover()).isFalse();                   // not "Signed in on another device"
        assertThat(p.endOthers()).isTrue();                   // but still the only sign-in once the code is right
        verify(signIns, never()).endOthers(any(), any());
    }

    @Test
    void inUseWithout2faIsRefusedAsBefore() throws Exception {
        account("admin@medizon.in", Role.ADMIN, false);
        flow.afterAdminInUse(request, response, "admin@medizon.in");
        assertThat(response.getRedirectedUrl()).isEqualTo("/login?inUse");
        assertThat(flow.pending(request)).isNull();
    }
}
