package com.medizon.config;

import com.medizon.repository.UserRepository;
import com.medizon.service.CartService;
import com.medizon.service.EmailVerificationService;
import com.medizon.service.GoogleAccountService;
import com.medizon.service.SignInService;
import com.medizon.service.UserService;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

@Slf4j
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /**
     * Where pages may load code and data from: this site, jsDelivr (Bootstrap, Bootstrap Icons, Leaflet), Google
     * Translate (the language picker), OpenStreetMap map tiles (images; address lookups go through /api/location),
     * Google Fonts, and Razorpay
     * (the checkout window on the payment page). Images may come from any https site, since a product's
     * picture can be a link. No inline scripts or event handlers; inline styles are allowed (Bootstrap and the
     * translator use them). What the browser blocks is reported to Admin > Monitoring as a browser error.
     */
    static final String CONTENT_SECURITY_POLICY = String.join("; ",
            "default-src 'self'",
            "script-src 'self' https://cdn.jsdelivr.net https://translate.google.com https://translate.googleapis.com"
                    + " https://translate-pa.googleapis.com https://www.gstatic.com https://*.razorpay.com"
                    + " https://static.cloudflareinsights.com",
            "style-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net https://fonts.googleapis.com https://www.gstatic.com"
                    + " https://translate.googleapis.com",
            "font-src 'self' data: https://cdn.jsdelivr.net https://fonts.gstatic.com",
            "img-src 'self' data: blob: https:",
            // jsDelivr: the browser fetches Bootstrap's source maps; Cloudflare: its Web Analytics beacon
            "connect-src 'self' https://cdn.jsdelivr.net https://translate.googleapis.com"
                    + " https://translate-pa.googleapis.com https://*.razorpay.com https://cloudflareinsights.com",
            // 'self': Google's translator puts this site's own page in a hidden frame and reads it
            "frame-src 'self' https://translate.google.com https://translate.googleapis.com https://*.razorpay.com",
            "object-src 'none'",
            "base-uri 'self'",
            "form-action 'self' https://*.razorpay.com",
            // Only this site may frame its pages (the translator's frame above); no other site can
            "frame-ancestors 'self'",
            "report-uri /api/monitoring/csp-report");

    /**
     * Google's website translator injects inline scripts, so a visitor who picked another language gets the same
     * policy with inline scripts allowed. Everyone browsing in English keeps the strict one.
     */
    static final String CONTENT_SECURITY_POLICY_TRANSLATED =
            CONTENT_SECURITY_POLICY.replace("script-src 'self'", "script-src 'self' 'unsafe-inline'");

    /** The footer's language picker stores the choice in Google's "googtrans" cookie (see medizon.js). */
    private static boolean usesTranslator(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return false;
        for (Cookie c : cookies) {
            if ("googtrans".equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) return true;
        }
        return false;
    }

    private static final RequestMatcher API = PathPatternRequestMatcher.pathPattern("/api/**");

    /**
     * An async dispatch only carries on a request that was already let through: the live-update stream
     * (/api/notifications/stream) being closed once its browser has gone. Checking the user again then fails whenever
     * the sign-in ended meanwhile (signed out, or ended from another device), on a response already sent, and was
     * logged as a server error. The stream itself is still checked when it is opened.
     */
    static AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry continueStartedRequests(
            AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry auth) {
        return auth.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll();
    }

    /**
     * Every sign-in gets its own HTTP session, so any number of customers and admins can be signed in
     * at once (one per browser or private window). The registry lets admins see who is online and
     * sign a user out everywhere.
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, AppUserDetailsService userDetailsService,
                                           SessionRegistry sessionRegistry, @Lazy UserService userService,
                                           @Lazy CartService cartService, LoginThrottle loginThrottle,
                                           @Value("${medizon.monitoring.token:}") String monitoringToken,
                                           MediZonRememberMeServices rememberMeServices,
                                           UserRepository users, @Lazy SignInService signIns, @Lazy SignInFlow signInFlow,
                                           @Lazy GoogleAccountService googleAccounts,
                                           @Lazy EmailVerificationService emailVerification,
                                           ObjectProvider<ClientRegistrationRepository> google) throws Exception {
        http
            // Refuses sign-in while an email or address is locked out for too many wrong passwords
            .addFilterBefore(loginThrottleFilter(loginThrottle), UsernamePasswordAuthenticationFilter.class)
            // Signs out disabled accounts and sessions ended from another device, remember-me ones (the app) included
            .addFilterAfter(new SignInGuard(users, signIns, rememberMeServices), RememberMeAuthenticationFilter.class)
            .authorizeHttpRequests(auth -> continueStartedRequests(auth)
                // Monitoring: health for load balancers and uptime checks; Prometheus with a bearer token or as an admin
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/actuator/prometheus").access(adminOrToken(monitoringToken))
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                // Browsers report JavaScript errors and page load times, signed in or not
                .requestMatchers("/api/monitoring/**").permitAll()
                // The Android app's background sync and alarm screen: a bearer sync token, checked in AppApi
                .requestMatchers("/api/app/schedule", "/api/app/doses", "/api/app/push-token").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/app/page-state").permitAll()
                .requestMatchers("/api/app/link", "/api/app/unlink").hasRole("CUSTOMER")
                // App updates without the Play Store (AppReleaseController): the version check and the APK itself
                .requestMatchers(HttpMethod.GET, "/api/app/android/latest", "/app/android/*", "/app/update").permitAll()
                // Razorpay's webhook: signed with the webhook secret, checked in RazorpayWebhookApi
                .requestMatchers(HttpMethod.POST, com.medizon.api.RazorpayWebhookApi.PATH).permitAll()
                .requestMatchers("/", "/medicines", "/medicines/**", "/help", "/settings", "/register", "/verify-email", "/verify-email/resend", "/login", "/login/**", "/account/secure", "/forgot-password", "/verify-code", "/reset-password", "/resend-code", "/api/auth/**",
                        "/css/**", "/js/**", "/images/**", "/medicine-images/**", "/error").permitAll()
                // Site icons, also under their content-hashed names (favicon-3f9a….svg) from the resource chain
                .requestMatchers("/favicon*", "/apple-touch-icon*").permitAll()
                // Android App Links verification (AppLinksController)
                .requestMatchers("/.well-known/assetlinks.json").permitAll()
                // Visitors can fill a cart and pick a delivery location before signing in; checkout needs an account.
                // Admin accounts are turned away in CartController / CartService.
                .requestMatchers("/cart", "/cart/add", "/cart/*/remove", "/api/cart", "/api/cart/*", "/api/location/**", "/api/search/**").permitAll()
                // The back office. One admin can do everything; every other staff role only reaches its own pages.
                .requestMatchers("/admin/users/**", "/admin/stores/**", "/admin/locations/**", "/admin/monitoring/**").hasRole("ADMIN")
                .requestMatchers("/admin/prescriptions/**").hasAnyRole("ADMIN", "PHARMACIST")
                .requestMatchers("/admin/reviews/**").hasAnyRole("ADMIN", "SUPPORT")
                .requestMatchers("/admin/sales", "/admin/sales.csv", "/admin/sales.xlsx").hasAnyRole("ADMIN", "FINANCE")
                .requestMatchers("/admin/returns/settings").hasRole("ADMIN")
                .requestMatchers("/api/catalog-images/**").hasRole("ADMIN")
                .requestMatchers("/admin/medicines/**", "/admin/returns/**").hasAnyRole("ADMIN", "STORE")
                // Support and finance can look orders up and open invoices; only the store (and admin) move them along
                .requestMatchers(HttpMethod.POST, "/admin/orders/**").hasAnyRole("ADMIN", "STORE")
                .requestMatchers("/admin/orders/**").hasAnyRole("ADMIN", "STORE", "SUPPORT", "FINANCE")
                .requestMatchers("/admin").hasRole("STAFF")
                // Every staff role has a support desk: support and the admin see all tickets, each team its own (SupportService)
                .requestMatchers("/admin/support", "/admin/support/**").hasRole("STAFF")
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .requestMatchers("/prescriptions/*/file", "/returns/*/images/*").authenticated()   // owner or admin, checked in the service
                .requestMatchers("/support/attachments/**").authenticated()   // the customer or the staff on the ticket (SupportService)
                // Shopping and dose reminders are for customers; admin accounts only run the store.
                // The assistant API is open to both roles; each role gets its own actions in AssistantTools.
                .requestMatchers("/cart/**", "/api/cart/**", "/api/orders/**", "/api/checkout/**", "/checkout", "/checkout/**", "/wallet", "/wallet/**", "/api/wallet/**", "/orders/**", "/plans/**",
                        "/prescriptions/**", "/support", "/support/**", "/members/**", "/addresses/**", "/billing-address/**", "/notifications/settings", "/notifications/devices/**",
                        "/stock-alerts/**", "/api/stock-alerts/**", "/health-summary", "/health-summary/**").hasRole("CUSTOMER")
                .anyRequest().authenticated())
            // sendBeacon can't send the CSRF header (telemetry); the app's sync sends a bearer token and no cookies;
            // Razorpay's webhook is signed instead
            .csrf(csrf -> csrf.ignoringRequestMatchers("/api/monitoring/**", "/api/auth/**", "/api/app/schedule", "/api/app/doses", "/api/app/push-token",
                    com.medizon.api.RazorpayWebhookApi.PATH))
            // On top of Spring's defaults (nosniff, HSTS over HTTPS, no-store). Frames: same origin only, as frame-ancestors
            .headers(headers -> headers
                .frameOptions(frame -> frame.sameOrigin())
                .addHeaderWriter((request, response) -> response.setHeader("Content-Security-Policy",
                        usesTranslator(request) ? CONTENT_SECURITY_POLICY_TRANSLATED : CONTENT_SECURITY_POLICY))
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy",
                        "geolocation=(self), camera=(self), microphone=(), payment=(), usb=()")))
            // The JSON API answers 401 instead of sending the caller to the login page
            .exceptionHandling(ex -> ex
                .defaultAuthenticationEntryPointFor((request, response, e) ->
                        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Sign in to continue."), API)
                .accessDeniedHandler(accessDeniedHandler()))
            .formLogin(form -> form
                .loginPage("/login")
                .usernameParameter("email")
                // A 2FA code next when the account has it on and this device isn't trusted (SignInFlow)
                .successHandler((request, response, authentication) -> signInFlow.afterPassword(request, response, authentication))
                .failureHandler(failureHandler(loginThrottle, signInFlow, emailVerification))
                .permitAll())
            .logout(logout -> logout
                .logoutSuccessUrl("/?signedOut")
                // This device no longer counts as signed in (Account > "signed in on N devices")
                .addLogoutHandler((request, response, auth) -> {
                    if (auth != null) signIns.signedOut(auth.getName(), request);
                })
                // The "Delivers to" location belongs to whoever picked it: signing out goes back to "Select location"
                .deleteCookies("mz_pin", "mz_loc", "mz_addr", "mz_loc_by")
                .permitAll())
            // Website: the "Keep me signed in" box, 14 days. Android app: always, until the user signs out
            .rememberMe(rm -> rm
                .rememberMeServices(rememberMeServices)
                .key(rememberMeServices.getKey()))
            .requestCache(cache -> cache.requestCache(pageVisitsOnly()))
            .sessionManagement(session -> session
                .maximumSessions(-1)            // no limit on concurrent sessions per account
                .sessionRegistry(sessionRegistry)
                .expiredUrl("/login?expired"));
        // Sign in with Google on the website, when GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET are set (GoogleSignInConfig)
        if (google.getIfAvailable() != null) {
            http.oauth2Login(oauth -> oauth
                .loginPage("/login")
                .successHandler(googleSuccessHandler(googleAccounts, signInFlow))
                .failureHandler((request, response, e) -> {
                    log.info("Sign in with Google failed: {}", e.getMessage());
                    response.sendRedirect(request.getContextPath() + "/login?google=failed");
                }));
        }
        return http.build();
    }

    /**
     * Back from Google: the MediZon account for that Google account (linked or made), then a 2FA code if needed. The
     * Google sign-in itself is replaced by the MediZon account's (SignInFlow), so the rest of the app sees an email.
     */
    private AuthenticationSuccessHandler googleSuccessHandler(GoogleAccountService googleAccounts, SignInFlow signInFlow) {
        return (request, response, authentication) -> {
            HttpSession session = request.getSession();
            boolean remember = Boolean.TRUE.equals(session.getAttribute(SignInFlow.GOOGLE_REMEMBER));
            session.removeAttribute(SignInFlow.GOOGLE_REMEMBER);
            try {
                if (!(authentication.getPrincipal() instanceof OidcUser google)) {
                    throw new GoogleAccountService.Refused(GoogleAccountService.Refusal.FAILED);
                }
                GoogleAccountService.Result r = googleAccounts.resolve(google.getSubject(), google.getEmail(),
                        Boolean.TRUE.equals(google.getEmailVerified()), google.getFullName());
                signInFlow.afterGoogle(request, response, r.user(), remember, r.created());
            } catch (GoogleAccountService.Refused e) {
                SecurityContextHolder.clearContext();
                session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
                response.sendRedirect(request.getContextPath() + "/login?google=" + e.reason().name().toLowerCase());
            }
        };
    }

    /** Admins, or a scraper sending "Authorization: Bearer <MONITORING_TOKEN>" when a token is set. */
    private static AuthorizationManager<RequestAuthorizationContext> adminOrToken(String token) {
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        return (authentication, ctx) -> {
            String header = ctx.getRequest().getHeader("Authorization");
            boolean tokenOk = !token.isBlank() && header != null
                    && MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8));
            boolean admin = authentication.get() != null && authentication.get().getAuthorities().stream()
                    .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            return new AuthorizationDecision(tokenOk || admin);
        };
    }

    /**
     * Staff who follow a customer link, or a page outside their role, land on their own home instead of a bare 403.
     * The JSON API always answers 403 (AppErrorController turns it into JSON).
     */
    private AccessDeniedHandler accessDeniedHandler() {
        AccessDeniedHandlerImpl fallback = new AccessDeniedHandlerImpl();
        return (request, response, exception) -> {
            if (API.matches(request)) response.sendError(HttpServletResponse.SC_FORBIDDEN, exception instanceof CsrfException
                    ? "Missing or invalid CSRF token. Reload the page and try again." : "You don't have access to this.");
            else if (request.isUserInRole("STAFF")) response.sendRedirect(request.getContextPath() + "/admin?denied");
            else fallback.handle(request, response, exception);
        };
    }

    private AuthenticationFailureHandler failureHandler(LoginThrottle loginThrottle, SignInFlow signInFlow,
                                                        EmailVerificationService emailVerification) {
        return (request, response, exception) -> {
            if (exception instanceof EmailNotVerifiedException) {
                // The password was right, the email isn't verified yet: a fresh code, then the page to enter it
                String email = request.getParameter("email");
                // The right password: this browser may finish the sign-up with the code (its details stay as they are)
                request.getSession().setAttribute(EmailVerificationService.SIGNUP, EmailVerificationService.signedIn(email));
                emailVerification.resend(email, request.getRemoteAddr());
                response.sendRedirect(request.getContextPath() + "/verify-email?email="
                        + java.net.URLEncoder.encode(email == null ? "" : email.trim(), StandardCharsets.UTF_8));
                return;
            }
            if (exception instanceof AdminInUseException) {
                // The password was right: not a failed attempt for the lockout. With 2FA set up, the code takes the
                // account over from the other device; without it, refused as before.
                signInFlow.afterAdminInUse(request, response, request.getParameter("email"));
                return;
            }
            loginThrottle.failed(request.getParameter("email"), request.getRemoteAddr());
            response.sendRedirect(request.getContextPath()
                    + (exception instanceof DisabledException ? "/login?disabled" : "/login?error"));
        };
    }

    /**
     * Checks the password against the account, then lets the admin account in on one device at a time
     * (SignInService#claimOnlySignIn). As the only provider, it replaces the one Spring Boot would set up.
     */
    @Bean
    public DaoAuthenticationProvider authenticationProvider(AppUserDetailsService userDetailsService,
                                                            PasswordEncoder passwordEncoder, @Lazy SignInService signIns,
                                                            @Lazy SignInFlow signInFlow) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        provider.setPostAuthenticationChecks(user -> {
            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) return;
            HttpServletRequest request = attrs.getRequest();
            // Registered but the emailed code was never entered: nobody signs in until the email is proven theirs
            if (signInFlow.awaitsEmailCode(user.getUsername())) throw new EmailNotVerifiedException();
            boolean admin = user.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            // Right password, but the account has 2FA on and this device isn't trusted: a code comes next, and no
            // "Keep me signed in" cookie until then (SignInFlow, MediZonRememberMeServices)
            boolean needsCode = signInFlow.needsCode(user.getUsername(), request);
            if (admin) {
                if (needsCode) {
                    // The password alone ends nothing: in use elsewhere, the code takes it over (as before);
                    // otherwise the other sign-ins end once the code is right
                    if (signIns.inUseElsewhere(user.getUsername(), request)) throw new AdminInUseException();
                    request.setAttribute(SignInFlow.ADMIN_CLAIM, Boolean.TRUE);
                } else if (!signIns.claimOnlySignIn(user.getUsername(), request)) {
                    throw new AdminInUseException();
                }
            }
            if (needsCode) request.setAttribute(SignInFlow.NEEDS_CODE, Boolean.TRUE);
        });
        return provider;
    }

    /**
     * What sign-in returns to: only a page the visitor opened (a GET asking for HTML outside /api). Without this, a
     * background request made while signed out (the notification check after a restart ended the session, a site
     * icon) became the place to land after signing in, showing raw JSON or a full-screen icon.
     */
    private static RequestCache pageVisitsOnly() {
        HttpSessionRequestCache cache = new HttpSessionRequestCache();
        cache.setRequestMatcher(new AndRequestMatcher(
                PathPatternRequestMatcher.pathPattern(HttpMethod.GET, "/**"),
                new NegatedRequestMatcher(API),
                request -> {
                    String accept = request.getHeader("Accept");
                    return accept != null && accept.contains("text/html");
                }));
        return cache;
    }

    /** Runs before the password is checked, so a locked-out email can't be guessed at, even with the right password. */
    private static OncePerRequestFilter loginThrottleFilter(LoginThrottle loginThrottle) {
        RequestMatcher signIn = PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/login");
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                if (signIn.matches(request) && loginThrottle.isBlocked(request.getParameter("email"), request.getRemoteAddr())) {
                    response.sendRedirect(request.getContextPath() + "/login?locked");
                    return;
                }
                chain.doFilter(request, response);
            }
        };
    }

    /**
     * Remember-me cookies are signed with this key, so it must be secret: anyone with it and a password hash (from a
     * database backup) could forge a sign-in cookie. Without REMEMBER_ME_KEY a random key is made at startup, which is
     * safe but signs everyone's "Keep me signed in" out on every restart.
     */
    @Bean
    public MediZonRememberMeServices rememberMeServices(AppUserDetailsService userDetailsService, UserRepository users,
                                                        @Value("${medizon.security.remember-me-key:}") String key) {
        return new MediZonRememberMeServices(rememberMeKey(key), userDetailsService, users);
    }

    private static String rememberMeKey(String configured) {
        if (!configured.isBlank()) return configured;
        log.warn("REMEMBER_ME_KEY isn't set: using a random key, so \"Keep me signed in\" ends when the app restarts");
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    @Bean
    public SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Tells the registry when sessions end, so "online now" stays accurate. */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
