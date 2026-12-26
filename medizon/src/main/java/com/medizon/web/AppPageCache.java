package com.medizon.web;

import com.medizon.domain.User;
import com.medizon.service.CartService;
import com.medizon.service.CurrentUser;
import com.medizon.service.LiveUpdates;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.support.RequestContextUtils;
import org.springframework.web.servlet.view.RedirectView;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Back in the Android app shows the previous screen at once, like a native app, instead of downloading it again.
 * <p>
 * Spring Security marks every page {@code no-store}, so the app's WebView could not keep pages and Back reloaded
 * each one. Pages opened in the app are sent {@code private, no-cache} instead: a normal visit still asks the server
 * every time, but Back may show the copy it kept. Each such page carries what it was built from (meta
 * {@code mz_page_key} and {@code mz_page_v}); shown again by Back, app.js asks {@code /api/app/page-state} and
 * refreshes the page in place if the data, the account, the delivery location or the visitor cart changed since.
 * A signed-in page shown again when the phone isn't signed in as that account (signed out, someone else, a staff
 * account) stays hidden from its first paint until that check passes (app-kept.js), so nobody glimpses it.
 * <p>
 * Only the app: website visitors keep {@code no-store} (a shared computer's Back button must not show an account
 * after signing out). Never kept: checkout and payment, sign-in and security pages, results of a form (a page with
 * a one-off message) and anything that isn't a plain 200 page. Old app builds get this too: it needs nothing new
 * from the app.
 */
@Component
@RequiredArgsConstructor
public class AppPageCache implements HandlerInterceptor {

    static final String CACHE_CONTROL = "private, no-cache";

    /** A page fetched the moment a finger touches its link (app-nav.js): good for the tap that follows, no longer. */
    static final String WARM_HEADER = "X-MZ-Warm";
    static final String WARM_CACHE_CONTROL = "private, max-age=3";

    /** Views never kept: payment in progress, one-time codes, sign-in forms with single-use values. */
    private static final List<String> NEVER = List.of("auth/", "checkout", "payment", "wallet-add", "account-two-factor",
            "account-backup-codes", "error", "pdf/", "emails/");

    /** Viewer state a page shows that has no change version: where orders go, the language. */
    private static final List<String> STATE_COOKIES = List.of(DeliveryLocations.PIN_COOKIE, DeliveryLocations.LABEL_COOKIE,
            DeliveryLocations.ADDRESS_COOKIE, DeliveryLocations.OWNER_COOKIE, "googtrans");

    private final CurrentUser currentUser;
    private final LiveUpdates liveUpdates;
    private final CartService cartService;

    @Override
    public void postHandle(HttpServletRequest request, HttpServletResponse response, Object handler, ModelAndView mav) {
        if (mav == null || !keepable(request, response, mav)) return;
        // Set before the page is written, so Spring Security's no-store header writer leaves it alone
        response.setHeader(HttpHeaders.CACHE_CONTROL, request.getHeader(WARM_HEADER) == null ? CACHE_CONTROL : WARM_CACHE_CONTROL);
        mav.addObject("appPageKey", key(request));
        mav.addObject("appPageVersion", version());
        // Whose page it is: shown again after signing out (or as someone else), it stays hidden until checked
        mav.addObject("appPageUser", currentUser.find().map(u -> u.getId().toString()).orElse(""));
    }

    private static boolean keepable(HttpServletRequest request, HttpServletResponse response, ModelAndView mav) {
        if (!"GET".equals(request.getMethod()) || !GlobalModelAdvice.isApp(request)) return false;
        if (response.getStatus() != HttpServletResponse.SC_OK || response.isCommitted()) return false;
        if (mav.getStatus() != null && mav.getStatus().value() != HttpServletResponse.SC_OK) return false;
        if (mav.getView() instanceof RedirectView) return false;
        String view = mav.getViewName();
        if (view == null || view.startsWith("redirect:") || view.startsWith("forward:")) return false;
        if (NEVER.stream().anyMatch(view::startsWith)) return false;
        // "Saved", "Added to cart"...: shown once after a form, not again on Back
        Map<String, ?> flash = RequestContextUtils.getInputFlashMap(request);
        return flash == null || flash.isEmpty();
    }

    /** Who is looking and what they've picked; a page built for a different one is refreshed, whatever its version. */
    public String key(HttpServletRequest request) {
        StringBuilder s = new StringBuilder();
        Optional<User> user = currentUser.find();
        s.append(user.map(u -> "u" + u.getId()).orElse("guest"));
        if (user.isEmpty()) s.append('|').append(new TreeMap<>(cartService.guestQuantities(request.getSession(false))));
        Cookie[] cookies = request.getCookies();
        for (String name : STATE_COOKIES) {
            s.append('|');
            if (cookies == null) continue;
            for (Cookie c : cookies) if (name.equals(c.getName())) s.append(c.getValue());
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(s.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(s.toString().hashCode());
        }
    }

    /** The newest change the viewer's pages show (LiveUpdates); visitors see only catalogue changes. */
    public long version() {
        return currentUser.find().map(liveUpdates::version).orElseGet(liveUpdates::everyoneVersion);
    }

    /** {@link #version} without changes to the cart: a page behind only on those is corrected in place. */
    public long versionBesidesCart() {
        return currentUser.find().map(liveUpdates::versionBesidesCart).orElseGet(liveUpdates::everyoneVersion);
    }
}
