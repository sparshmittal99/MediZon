package com.medizon.repository;

import com.medizon.domain.HealthSummarySettings;
import com.medizon.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface HealthSummarySettingsRepository extends JpaRepository<HealthSummarySettings, Long> {
    Optional<HealthSummarySettings> findByUser(User user);
    List<HealthSummarySettings> findByEnabledTrue();
}
