package com.medizon.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Publishing Android app updates. The real APK is used when it has been built on this machine
 * (mobile/app/build/outputs/apk/release/app-release.apk); the other checks need no APK.
 */
class AppReleaseServiceTest {

    private static final Path BUILT = Path.of("..", "mobile", "app", "build", "outputs", "apk", "release", "app-release.apk");

    @TempDir Path uploads;

    @Test
    void readsTheVersionFromTheBuiltApkAndPublishesIt() throws Exception {
        assumeTrue(Files.isRegularFile(BUILT), "APK not built on this machine");
        ApkManifestReader.ApkInfo info = ApkManifestReader.read(BUILT);
        assertThat(info.packageName()).isEqualTo(AppReleaseService.PACKAGE);
        assertThat(info.versionCode()).isPositive();
        assertThat(info.versionName()).isNotBlank();

        AppReleaseService service = new AppReleaseService(uploads.toString());
        assertThat(service.latest()).isEmpty();
        // An older version already on the server: deleted once the new one is published
        Path old = Files.createDirectories(uploads.resolve("android")).resolve("medizon-1.apk");
        Files.write(old, new byte[]{1, 2, 3});
        byte[] apk = Files.readAllBytes(BUILT);
        AppReleaseService.Release r = service.publish(new ByteArrayInputStream(apk), "  Price history  ", true);
        assertThat(r.versionCode()).isEqualTo(info.versionCode());
        assertThat(r.notes()).isEqualTo("Price history");
        assertThat(r.required()).isTrue();
        assertThat(r.size()).isEqualTo(apk.length);
        assertThat(r.sha256()).hasSize(64);
        assertThat(r.url()).isEqualTo("/app/android/medizon-" + info.versionCode() + ".apk");
        assertThat(service.latest()).get().extracting(AppReleaseService.Release::versionCode).isEqualTo(info.versionCode());
        assertThat(service.apk(r.file())).isPresent();
        assertThat(old).doesNotExist();

        // The same version again isn't newer
        assertThatThrownBy(() -> service.publish(new ByteArrayInputStream(apk), "", false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("isn't newer");

        service.withdraw();
        assertThat(service.latest()).isEmpty();
    }

    @Test
    void theBuiltApkIsSignedWithTheMediZonKey() throws Exception {
        assumeTrue(Files.isRegularFile(BUILT), "APK not built on this machine");
        assertThat(ApkSignatureVerifier.verify(BUILT)).containsExactly(AppReleaseService.MEDIZON_CERT);
    }

    @Test
    void refusesAnApkChangedAfterSigning() throws Exception {
        assumeTrue(Files.isRegularFile(BUILT), "APK not built on this machine");
        byte[] apk = Files.readAllBytes(BUILT);
        apk[apk.length / 2] ^= 0x01;   // inside the app's code, well before the signing block
        AppReleaseService service = new AppReleaseService(uploads.toString());
        assertThatThrownBy(() -> service.publish(new ByteArrayInputStream(apk), "", false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("changed after it was signed");
        assertThat(service.latest()).isEmpty();
    }

    @Test
    void refusesAnApkSignedWithAnotherKey() throws Exception {
        assumeTrue(Files.isRegularFile(BUILT), "APK not built on this machine");
        // The real APK, but the server trusts only some other key
        AppReleaseService service = new AppReleaseService(uploads.toString(), "AA:".repeat(31) + "AA");
        assertThatThrownBy(() -> service.publish(new ByteArrayInputStream(Files.readAllBytes(BUILT)), "", false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("different key");
        assertThat(service.latest()).isEmpty();
        try (var files = Files.list(uploads.resolve("android"))) {
            assertThat(files.toList()).isEmpty();
        }
    }

    @Test
    void refusesFilesThatArentAnApp() throws Exception {
        AppReleaseService service = new AppReleaseService(uploads.toString());
        assertThatThrownBy(() -> service.publish(new ByteArrayInputStream("not an apk".getBytes()), "", false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("isn't an Android app");

        // A zip without a manifest
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry("hello.txt"));
            z.write("hi".getBytes());
        }
        assertThatThrownBy(() -> service.publish(new ByteArrayInputStream(zip.toByteArray()), "", false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("isn't an Android app");
        assertThat(service.latest()).isEmpty();
        // Nothing half-written is left behind
        try (var files = Files.list(uploads.resolve("android"))) {
            assertThat(files.toList()).isEmpty();
        }
    }

    @Test
    void onlyItsOwnApkNamesCanBeDownloaded() {
        AppReleaseService service = new AppReleaseService(uploads.toString());
        assertThat(service.apk("../latest.json")).isEmpty();
        assertThat(service.apk("medizon-5.apk")).isEmpty();
        assertThat(service.apk("other.apk")).isEmpty();
    }
}
