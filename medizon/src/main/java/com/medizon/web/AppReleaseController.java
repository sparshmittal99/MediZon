package com.medizon.web;

import com.medizon.service.AppReleaseService;
import com.medizon.service.AppReleaseService.Release;
import com.medizon.service.BusinessException;
import com.medizon.service.QrCodes;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Android app updates (AppReleaseService): the admin page that publishes an APK, the check the app makes, and the APK
 * download. The check and the download are public: the app asks before anyone signs in.
 */
@Controller
@RequiredArgsConstructor
public class AppReleaseController {

    public static final String APK_TYPE = "application/vnd.android.package-archive";

    private final AppReleaseService releases;
    private final AppUpdateNotifier notifier;
    private final Map<String, String> qrCache = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ admin (/admin/** is admin-only)

    @GetMapping("/admin/app-updates")
    public String page(Model model) {
        model.addAttribute("active", "app-updates");
        model.addAttribute("release", releases.latest().orElse(null));
        return "admin/app-updates";
    }

    /**
     * The upload: the APK is the raw request body (sent by app-updates.js), so it isn't held to the 5 MB limit of
     * form uploads. Answers JSON for the page to show.
     */
    @PostMapping(value = "/admin/app-updates", consumes = {APK_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @ResponseBody
    public ResponseEntity<Map<String, Object>> upload(@RequestParam(defaultValue = "") String notes,
                                                      @RequestParam(defaultValue = "false") boolean required,
                                                      HttpServletRequest request) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > AppReleaseService.MAX_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "That file is too big for an app update (100 MB at most)."));
        }
        try {
            Release r = releases.publish(request.getInputStream(), notes, required);
            notifier.announce(r);
            return ResponseEntity.ok(Map.of("message", "MediZon " + r.versionName() + " is out. App users are being notified,"
                    + " and phones also find it the next time the app opens."));
        } catch (BusinessException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/admin/app-updates/withdraw")
    public String withdraw(RedirectAttributes ra) {
        releases.withdraw();
        ra.addFlashAttribute("success", "Update withdrawn. Phones won't be offered it any more.");
        return "redirect:/admin/app-updates";
    }

    // ------------------------------------------------------------------ public

    /**
     * Where the "app update" notification leads. The app (1.5 and later) catches this link and shows its own update
     * sheet; older builds and browsers get this page, with the APK to download.
     */
    @GetMapping(AppUpdateNotifier.LINK)
    public String updatePage(Model model) {
        model.addAttribute("release", releases.latest().orElse(null));
        return "app-update";
    }

    /** What the app compares itself with. Empty JSON when nothing is published. */
    @GetMapping("/api/app/android/latest")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> latest() {
        Map<String, Object> body = new LinkedHashMap<>();
        releases.latest().ifPresent(r -> {
            body.put("versionCode", r.versionCode());
            body.put("versionName", r.versionName());
            body.put("notes", r.notes());
            body.put("required", r.required());
            body.put("size", r.size());
            body.put("sha256", r.sha256());
            body.put("url", r.url());
            body.put("publishedAt", r.publishedAt());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    /** The newest APK, for a link that never changes (e.g. sharing the app). */
    @GetMapping(AppReleaseService.DOWNLOAD_PATH + "latest.apk")
    public ResponseEntity<Void> latestApk() {
        return releases.latest()
                .map(r -> ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, r.url())
                        .cacheControl(CacheControl.noStore()).<Void>build())
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * A QR code of the download link, for the "Get the app" banner on a computer: scan it with the phone. Drawn here
     * (QrCodes), so no other site sees the visitor.
     */
    @GetMapping(AppReleaseService.DOWNLOAD_PATH + "qr.svg")
    public ResponseEntity<String> qr() {
        if (releases.latest().isEmpty()) return ResponseEntity.notFound().build();
        String link = ServletUriComponentsBuilder.fromCurrentContextPath().path(AppReleaseService.DOWNLOAD_PATH + "latest.apk").toUriString();
        String svg = qrCache.computeIfAbsent(link, l -> {
            if (qrCache.size() > 8) qrCache.clear();   // one or two hosts in practice; never let odd Host headers pile up
            return QrCodes.svg(l, "QR code to download the MediZon Android app");
        });
        return ResponseEntity.ok().contentType(MediaType.valueOf("image/svg+xml"))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate()).body(svg);
    }

    /** One version's APK. Each file name holds its version, so it never changes and can be cached. */
    @GetMapping(AppReleaseService.DOWNLOAD_PATH + "{name:medizon-\\d+\\.apk}")
    public ResponseEntity<Resource> apk(@PathVariable String name) {
        Path p = releases.apk(name).orElse(null);
        if (p == null) return ResponseEntity.notFound().build();
        String version = releases.latest().filter(r -> r.file().equals(name)).map(Release::versionName)
                .orElse(name.replaceAll("\\D", ""));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(APK_TYPE))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("MediZon-" + version + ".apk").build().toString())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic().immutable())
                .body(new FileSystemResource(p));
    }
}
