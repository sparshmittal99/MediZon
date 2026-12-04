package com.medizon.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Entity
@Table(name = "users")
@Getter @Setter @NoArgsConstructor
public class User {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String fullName;

    /** Bumped by "Sign out other devices" and password changes: ends every remembered sign-in (MediZonRememberMeServices). */
    @Column(columnDefinition = "integer default 0 not null")
    private int rememberEpoch;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String password;

    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role = Role.CUSTOMER;

    private String addressLine;
    private String city;
    private String state;
    private String pincode;

    /** Where invoices are billed; empty means "bill to the delivery address". Set from the account menu. */
    @Embedded
    private BillingAddress billing;

    private LocalDateTime createdAt = LocalDateTime.now();

    /** Admins can disable an account; a disabled user can't sign in and is signed out everywhere. */
    @Column(columnDefinition = "boolean not null default true")
    private boolean enabled = true;

    private LocalDateTime lastLoginAt;

    /** The store a STORE account works for. */
    @ManyToOne(fetch = FetchType.EAGER)
    private Store store;

    /**
     * Deleted accounts can't sign in and their personal data is gone; the row stays, renamed, so the orders and
     * invoices kept for the accounts still point at someone.
     */
    @Column(columnDefinition = "boolean not null default false")
    private boolean deleted;

    private LocalDateTime deletedAt;

    @Column(columnDefinition = "integer not null default 0")
    private int loginCount;

    /** The Google account ("sub") this account signs in with, once it has used Sign in with Google. */
    @Column(length = 64, unique = true)
    private String googleSubject;

    /**
     * False for an account made with Google: it has a random password nobody knows, so Account settings doesn't ask
     * for one (deleting it takes typing DELETE). A password reset sets one.
     */
    @Column(columnDefinition = "boolean not null default true")
    private boolean passwordSet = true;

    /**
     * The owner proved this email is theirs: a 6-digit code sent to it at registration (EmailVerificationService), a
     * password reset, or Google. Until then the account can't sign in, so nobody can claim someone else's email.
     * Accounts from before this existed count as verified (the column's default).
     */
    @Column(columnDefinition = "boolean not null default true")
    private boolean emailVerified = true;

    /** The registration code, hashed like a password; null once verified. */
    @Column(length = 100)
    private String emailCode;
    private LocalDateTime emailCodeExpiresAt;
    private LocalDateTime emailCodeSentAt;

    /** The authenticator app's secret, encrypted (TwoFactorService); null while 2FA is off. */
    @Column(length = 200)
    private String twoFactorSecret;

    /** When 2FA was turned on; null while it's off. */
    private LocalDateTime twoFactorEnabledAt;

    /** SHA-256 hashes of the unused backup codes, comma separated. */
    @Column(length = 1000)
    private String twoFactorBackupCodes;

    /** The last 30-second step a code was accepted for, so the same code can't be used twice. */
    @Column(columnDefinition = "bigint not null default 0")
    private long twoFactorLastStep;

    public boolean isTwoFactorEnabled() { return twoFactorEnabledAt != null && twoFactorSecret != null; }

    /** Unused backup codes left. */
    public int getBackupCodesLeft() {
        return twoFactorBackupCodes == null || twoFactorBackupCodes.isBlank() ? 0 : twoFactorBackupCodes.split(",").length;
    }

    public boolean isAdmin() { return role == Role.ADMIN; }

    /** Any back-office account: admin, pharmacist, support, finance or store. Staff can't shop. */
    public boolean isStaff() { return role.isStaff(); }

    public boolean isCustomer() { return role == Role.CUSTOMER; }

    /** A store account; it only sees its own store's catalogue, orders and returns. */
    public boolean isStoreStaff() { return role == Role.STORE; }

    public boolean is(Role r) { return role == r; }

    public boolean hasAddress() {
        return notBlank(addressLine) && notBlank(city) && notBlank(pincode);
    }

    public String getFormattedAddress() {
        return Stream.of(addressLine, city, state, pincode)
                .filter(User::notBlank)
                .collect(Collectors.joining(", "));
    }

    public boolean hasBillingAddress() { return billing != null && billing.isSet(); }

    public String getFirstName() {
        return fullName == null ? "" : fullName.trim().split("\\s+")[0];
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
}
