package com.medizon.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * An account's monthly health summary email (HealthSummaryService): on or off, the day of the month and time it goes
 * out, and the family members it covers, each in a report of their own.
 */
@Entity
@Table(name = "health_summary_settings")
@Getter @Setter @NoArgsConstructor
public class HealthSummarySettings {

    public static final int DEFAULT_DAY = 1;
    public static final LocalTime DEFAULT_TIME = LocalTime.of(9, 0);

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(optional = false, fetch = FetchType.LAZY)
    @JoinColumn(unique = true)
    private User user;

    private boolean enabled;

    /** 1 to 28, so every month has the day. */
    private int dayOfMonth = DEFAULT_DAY;

    private LocalTime sendTime = DEFAULT_TIME;

    /** The members (ids) who get a report. */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "health_summary_members", joinColumns = @JoinColumn(name = "settings_id"))
    @Column(name = "member_id")
    private Set<Long> memberIds = new LinkedHashSet<>();

    /** The month ("2026-12") whose emails have gone out, so each month sends once. */
    @Column(length = 7)
    private String lastSentMonth;

    public HealthSummarySettings(User user) { this.user = user; }
}
