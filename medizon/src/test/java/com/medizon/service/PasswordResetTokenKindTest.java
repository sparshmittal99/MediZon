package com.medizon.service;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Only the verified token may set a password; the emailed 6-digit code must go through verifyCode and its limit. */
class PasswordResetTokenKindTest {

    @Test
    void theEmailedCodeCantSetAPassword() {
        assertThat(PasswordResetService.isVerifiedToken("123456")).isFalse();
        assertThat(PasswordResetService.isVerifiedToken(" 123456 ")).isFalse();
        assertThat(PasswordResetService.isVerifiedToken("")).isFalse();
        assertThat(PasswordResetService.isVerifiedToken(null)).isFalse();
    }

    @Test
    void theVerifiedTokenCan() {
        String verified = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        assertThat(PasswordResetService.isVerifiedToken(verified)).isTrue();
        assertThat(PasswordResetService.isVerifiedToken(verified.substring(1))).isFalse();
    }
}
