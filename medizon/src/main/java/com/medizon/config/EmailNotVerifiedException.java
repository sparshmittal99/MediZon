package com.medizon.config;

import org.springframework.security.authentication.AccountStatusException;

/**
 * The password was right but the account's email hasn't been verified yet: a code is sent and the email check page
 * comes next (SecurityConfig's failure handler). Thrown after the password check, so it says nothing to a guesser.
 */
public class EmailNotVerifiedException extends AccountStatusException {
    public EmailNotVerifiedException() {
        super("Email not verified");
    }
}
