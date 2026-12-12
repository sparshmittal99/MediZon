package com.medizon.web;

import com.medizon.domain.NotificationType;
import com.medizon.domain.User;
import com.medizon.repository.NotificationDeviceRepository;
import com.medizon.service.AppReleaseService.Release;
import com.medizon.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Tells app users a new version is out: a notification in the bell and a push to their phones, no email. Only
 * customers with the Android app on a phone that's still on an older version. Tapping it opens {@link #LINK}, which
 * the app turns into its update sheet.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AppUpdateNotifier {

    public static final String LINK = "/app/update";

    private final NotificationDeviceRepository devices;
    private final NotificationService notifications;

    @Async
    public void announce(Release r) {
        List<User> users;
        try {
            users = devices.findCustomersWithOlderApp(r.versionCode());
        } catch (Exception e) {
            log.warn("Couldn't find app users to tell about {}: {}", r.versionName(), e.getMessage());
            return;
        }
        String title = "MediZon app update: version " + r.versionName();
        String message = (r.required() ? "Please update the app to keep using it. " : "A new version of the app is ready. ")
                + "Tap to update." + (r.notes() == null || r.notes().isBlank() ? "" : " What's new: " + firstLine(r.notes()));
        int told = 0;
        for (User u : users) {
            try {
                notifications.notify(u, NotificationType.ANNOUNCEMENT, title, message, LINK, null, false);
                told++;
            } catch (Exception e) {
                log.warn("Couldn't tell user {} about app {}: {}", u.getId(), r.versionName(), e.getMessage());
            }
        }
        log.info("App {} ({}): {} customer(s) notified", r.versionName(), r.versionCode(), told);
    }

    private static String firstLine(String notes) {
        String line = notes.strip().lines().findFirst().orElse("");
        return line.length() > 160 ? line.substring(0, 157) + "…" : line;
    }
}
