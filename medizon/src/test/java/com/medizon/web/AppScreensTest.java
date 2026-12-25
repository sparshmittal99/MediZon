package com.medizon.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AppScreensTest {

    @Test
    void shoppingPagesKeepTheSearchHeader() {
        assertThat(AppScreens.of("/")).isNull();
        assertThat(AppScreens.of("/medicines")).isNull();
        assertThat(AppScreens.of("/medicines/abc123")).isNull();
        assertThat(AppScreens.of("/admin/orders")).isNull();
        assertThat(AppScreens.of(null)).isNull();
    }

    @Test
    void theMoreSpecificScreenWins() {
        assertThat(AppScreens.of("/orders").title()).isEqualTo("Your orders");
        assertThat(AppScreens.of("/orders/").title()).isEqualTo("Your orders");
        assertThat(AppScreens.of("/orders/Hn4x").title()).isEqualTo("Order details");
        assertThat(AppScreens.of("/orders/Hn4x/invoice").title()).isEqualTo("Tax invoice");
        assertThat(AppScreens.of("/prescriptions/review").title()).isEqualTo("Check your prescription");
        assertThat(AppScreens.of("/plans/new").title()).isEqualTo("Add a medicine");
        assertThat(AppScreens.of("/account/two-factor/backup-codes").title()).isEqualTo("Backup codes");
    }

    @Test
    void tabsHaveNoWayUpAndSignInScreensAreMarked() {
        assertThat(AppScreens.of("/cart").up()).isNull();
        assertThat(AppScreens.of("/profile").up()).isEqualTo("/you");
        assertThat(AppScreens.of("/login").auth()).isTrue();
        assertThat(AppScreens.of("/login").title()).isNull();
        assertThat(AppScreens.of("/login/verify").title()).isNotNull();
        assertThat(AppScreens.of("/account/phone").up()).isNull();
        assertThat(AppScreens.of("/account/phone").auth()).isTrue();
        assertThat(AppScreens.of("/account").auth()).isFalse();
    }
}
