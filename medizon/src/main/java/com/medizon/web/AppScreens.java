package com.medizon.web;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The Android app's screens: which pages have an app bar (back arrow and title) instead of the search header, and which
 * are sign-in screens. The shopping pages (home, shop, product) aren't listed and keep the search header. The website
 * doesn't use this.
 */
public final class AppScreens {

    /**
     * One screen. {@code title}: shown in the app bar. {@code up}: where back goes when there's nothing to go back to
     * (opened from a notification); null for the bottom tabs' own screens, which have no back arrow. {@code auth}: a
     * sign-in screen; one without a title (sign in itself) has the large welcome header. {@code ownHeading}: the page's heading says more than the title (an order number), so it stays.
     */
    public record Screen(String title, String up, boolean auth, boolean ownHeading) {}

    private static final Map<Pattern, Screen> SCREENS = new LinkedHashMap<>();

    static {
        tab("/cart", "Your cart");
        tab("/plans", "My medicines");
        tab("/you", "Account");

        screen("/checkout", "Checkout", "/cart");
        screen("/checkout/coupons", "Coupons", "/checkout");
        screen("/checkout/payment", "Payment", "/checkout");
        screen("/orders", "Your orders", "/you");
        own("/orders/[^/]+", "Order details", "/orders");
        screen("/orders/[^/]+/invoice", "Tax invoice", "/orders");
        own("/orders/[^/]+/return", "Return or exchange", "/orders");
        screen("/plans/new", "Add a medicine", "/plans");
        screen("/plans/save", "Medicine", "/plans");
        screen("/plans/[^/]+/edit", "Edit medicine", "/plans");
        own("/plans/[^/]+/history", "Dose history", "/plans");
        own("/medicines/[^/]+/price-history", "Price history", "/medicines");

        put("/account/phone", new Screen("MediZon", null, true, false));    // asked for before anything else: no way back
        auth("/account/secure");
        screen("/account", "Account settings", "/you");
        screen("/account/devices", "Signed-in devices", "/account");
        screen("/account/two-factor/backup-codes", "Backup codes", "/account");
        screen("/account/two-factor/.+", "Two-step verification", "/account");
        screen("/profile", "Profile", "/you");
        screen("/addresses", "Saved addresses", "/you");
        screen("/addresses/new", "Add address", "/addresses");
        screen("/addresses/save", "Delivery address", "/addresses");
        screen("/addresses/[^/]+/edit", "Edit address", "/addresses");
        screen("/billing-address", "Billing address", "/you");
        screen("/members", "Family members", "/you");
        screen("/wallet", "MediZon Money", "/you");
        screen("/wallet/add", "Add money", "/wallet");
        screen("/health-summary", "Monthly health summary", "/you");
        screen("/prescriptions", "Prescriptions", "/you");
        screen("/prescriptions/review", "Check your prescription", "/prescriptions");
        screen("/prescriptions/[^/]+/edit", "Edit prescription", "/prescriptions");
        own("/prescriptions/[^/]+", "Prescription", "/prescriptions");
        screen("/notifications", "Notifications", "/you");
        screen("/notifications/settings", "Alerts on this device", "/notifications");
        screen("/support", "Help & support", "/you");
        screen("/support/new", "Raise a ticket", "/support");
        own("/support/tickets/[^/]+", "Support ticket", "/support");
        screen("/help", "Help & FAQ", "/");
        own("/app/update", "App update", "/you");

        put("/login", new Screen(null, "/", true, false));
        auth("/login/verify");
        auth("/register");
        auth("/forgot-password");
        auth("/verify-code");
        auth("/verify-email");
        auth("/reset-password");
    }

    private AppScreens() {}

    /** The screen at this path (without the context path), or null for one with the search header. */
    public static Screen of(String path) {
        String p = path == null ? "" : path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        for (Map.Entry<Pattern, Screen> e : SCREENS.entrySet()) {
            if (e.getKey().matcher(p).matches()) return e.getValue();
        }
        return null;
    }

    private static void tab(String path, String title) { put(path, new Screen(title, null, false, false)); }

    private static void screen(String path, String title, String up) { put(path, new Screen(title, up, false, false)); }

    private static void own(String path, String title, String up) { put(path, new Screen(title, up, false, true)); }

    private static void auth(String path) { put(path, new Screen("MediZon", "/", true, false)); }

    private static void put(String path, Screen s) { SCREENS.put(Pattern.compile(path), s); }
}
