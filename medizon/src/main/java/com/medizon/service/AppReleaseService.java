package com.medizon.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Android app updates without the Play Store. The admin uploads a signed APK (Admin > App updates); it's kept with the
 * other uploads (android/medizon-5.apk) along with android/latest.json, which says what the newest version is. The app
 * asks {@code /api/app/android/latest} and, when there's something newer than itself, downloads and installs it.
 * The version is read from the APK itself, and it must be higher than the one already published.
 */
@Slf4j
@Service
public class AppReleaseService {

    public static final String PACKAGE = "in.medizon.app";
    /** Largest APK accepted. */
    public static final long MAX_BYTES = 100L * 1024 * 1024;
    public static final String DOWNLOAD_PATH = "/app/android/";
    private static final Pattern FILE = Pattern.compile("medizon-\\d{1,9}\\.apk");
    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH);
    private static final int NOTES_MAX = 1000;

    /** The published version: what latest.json holds. */
    public record Release(int versionCode, String versionName, String notes, boolean required, long size,
                          String sha256, String file, String publishedAt) {
        public String url() { return DOWNLOAD_PATH + file; }
        public String sizeText() { return String.format(Locale.ENGLISH, "%.1f MB", size / 1024.0 / 1024.0); }
        public String publishedText() {
            try { return LocalDateTime.parse(publishedAt).format(SHOWN); } catch (Exception e) { return publishedAt; }
        }
    }

    private final Path dir;
    private final JsonMapper json = JsonMapper.builder().build();

    /** SHA-256 of the MediZon release key's certificate (mobile/README.md): the only signer an update may have. */
    public static final String MEDIZON_CERT = "f4ec35969e76c6d1d696fb4b06040f47459b8f19aa45a8d9f96968b851f67149";
    private final Set<String> trustedCerts;

    @Autowired
    public AppReleaseService(@Value("${medizon.upload-dir:uploads}") String uploads,
                             @Value("${medizon.app.signing-certs:" + MEDIZON_CERT + "}") String trustedCerts) {
        this.dir = Paths.get(uploads).toAbsolutePath().normalize().resolve("android");
        this.trustedCerts = Arrays.stream(trustedCerts.split(","))
                .map(c -> c.replace(":", "").strip().toLowerCase(Locale.ROOT))
                .filter(c -> !c.isEmpty()).collect(Collectors.toUnmodifiableSet());
        if (this.trustedCerts.isEmpty()) throw new IllegalStateException("medizon.app.signing-certs is empty");
    }

    public AppReleaseService(String uploads) {
        this(uploads, MEDIZON_CERT);
    }

    /** How long {@link #latest()} trusts what it last read: every page asks (the "Get the app" banner and footer). */
    private static final long CACHE_MS = 60_000;
    private volatile Optional<Release> cached;
    private volatile long cachedAt;

    /** The published version, if any. Read from disk at most once a minute; publishing or withdrawing resets it. */
    public Optional<Release> latest() {
        Optional<Release> c = cached;
        if (c != null && System.currentTimeMillis() - cachedAt < CACHE_MS) return c;
        Optional<Release> fresh = read();
        cached = fresh;
        cachedAt = System.currentTimeMillis();
        return fresh;
    }

    private Optional<Release> read() {
        Path p = dir.resolve("latest.json");
        if (!Files.isRegularFile(p)) return Optional.empty();
        try {
            Release r = json.readValue(p.toFile(), Release.class);
            return Files.isRegularFile(dir.resolve(r.file())) ? Optional.of(r) : Optional.empty();
        } catch (Exception e) {
            log.warn("App update info unreadable: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** The APK file for a download link, or empty for any other name. */
    public Optional<Path> apk(String name) {
        if (name == null || !FILE.matcher(name).matches()) return Optional.empty();
        Path p = dir.resolve(name).normalize();
        return p.startsWith(dir) && Files.isRegularFile(p) ? Optional.of(p) : Optional.empty();
    }

    /**
     * Publishes the APK in {@code body} (the upload, read up to {@link #MAX_BYTES}). It must be MediZon's app with a
     * higher version than the one out now. Every older APK is deleted, so only the newest takes up space.
     */
    public synchronized Release publish(InputStream body, String notes, boolean required) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BusinessException("The update couldn't be saved. Try again.");
        }
        Path incoming = dir.resolve(".incoming-" + UUID.randomUUID() + ".apk");
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long size;
            try (InputStream in = new DigestInputStream(body, sha); OutputStream out = Files.newOutputStream(incoming)) {
                size = copyLimited(in, out);
            }
            if (size == 0) throw new BusinessException("Choose the APK file to upload.");

            ApkManifestReader.ApkInfo info = ApkManifestReader.read(incoming);
            if (!PACKAGE.equals(info.packageName())) {
                throw new BusinessException("That APK is a different app (" + info.packageName() + "), not MediZon.");
            }
            // Signed with MediZon's release key, and unchanged since: Android would refuse it as an update otherwise,
            // and a first install from the website has nothing else to compare with
            Set<String> signers;
            try {
                signers = ApkSignatureVerifier.verify(incoming);
            } catch (ApkSignatureVerifier.Refused e) {
                throw new BusinessException(e.getMessage());
            }
            if (!trustedCerts.containsAll(signers)) {
                log.warn("App update refused: signed by {}, not the MediZon release key", signers);
                throw new BusinessException("That APK is signed with a different key, not MediZon's release key. Only builds "
                        + "signed with the MediZon key (mobile/keystore/medizon-release.jks) can be published.");
            }
            Optional<Release> now = read();
            if (now.isPresent() && info.versionCode() <= now.get().versionCode()) {
                throw new BusinessException("Version " + info.versionName() + " (" + info.versionCode() + ") isn't newer than "
                        + now.get().versionName() + " (" + now.get().versionCode() + "), which is out now. Raise versionCode in "
                        + "mobile/app/build.gradle.kts and build again.");
            }

            String file = "medizon-" + info.versionCode() + ".apk";
            Files.move(incoming, dir.resolve(file), StandardCopyOption.REPLACE_EXISTING);
            String cleanNotes = notes == null ? "" : notes.strip();
            if (cleanNotes.length() > NOTES_MAX) cleanNotes = cleanNotes.substring(0, NOTES_MAX);
            Release r = new Release(info.versionCode(), info.versionName(), cleanNotes, required, size,
                    HexFormat.of().formatHex(sha.digest()), file, LocalDateTime.now().withNano(0).toString());

            Path tmp = dir.resolve(".latest-" + UUID.randomUUID() + ".json");
            json.writeValue(tmp.toFile(), r);
            Files.move(tmp, dir.resolve("latest.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            cached = null;
            removeOld(file);
            log.info("Android app {} ({}) published, {} bytes{}", r.versionName(), r.versionCode(), size, required ? ", required" : "");
            return r;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("App update upload failed: {}", e.getMessage());
            throw new BusinessException("The update couldn't be saved. Try again.");
        } finally {
            try { Files.deleteIfExists(incoming); } catch (IOException ignored) { }
        }
    }

    /** Stops offering the update (phones keep what they have). The file stays until the next one is published. */
    public synchronized void withdraw() {
        try {
            Files.deleteIfExists(dir.resolve("latest.json"));
            cached = null;
        } catch (IOException e) {
            throw new BusinessException("Couldn't withdraw the update. Try again.");
        }
    }

    private static long copyLimited(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        for (int n; (n = in.read(buf)) != -1; ) {
            total += n;
            if (total > MAX_BYTES) throw new BusinessException("That file is too big for an app update (100 MB at most).");
            out.write(buf, 0, n);
        }
        return total;
    }

    /** Deletes every APK but {@code keep}. */
    private void removeOld(String keep) {
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> FILE.matcher(p.getFileName().toString()).matches())
                    .filter(p -> !p.getFileName().toString().equals(keep))
                    .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
    }
}
