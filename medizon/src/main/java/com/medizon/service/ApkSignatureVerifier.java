package com.medizon.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks an APK's signature the way Android does when it installs one (APK Signature Scheme v2 and v3): each signer's
 * signature over its signed data, that data's digest of the whole APK (so nothing was changed after signing), and that
 * the certificate holds the signing key. Returns the signers' certificates as SHA-256 fingerprints, for
 * {@link AppReleaseService} to compare with MediZon's release key.
 *
 * <p>Format: https://source.android.com/docs/security/features/apksigning/v2 and .../v3. The older v1 (JAR) signature is
 * not read: the app needs Android 8 or later, where v2/v3 is what counts.
 */
final class ApkSignatureVerifier {

    /** Why an APK was refused. The message is shown to the admin. */
    static final class Refused extends Exception {
        Refused(String message) { super(message); }
    }

    private static final int V2 = 0x7109871a;
    private static final int V3 = 0xf05368c0;
    private static final byte[] MAGIC = "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);
    private static final int EOCD_MIN = 22;
    private static final int CHUNK = 1024 * 1024;
    private static final long MAX_BLOCK = 16L * 1024 * 1024;

    private ApkSignatureVerifier() {}

    /** The verified signers' certificate fingerprints (SHA-256, lower-case hex). */
    static Set<String> verify(Path apk) throws Refused, IOException {
        try (FileChannel ch = FileChannel.open(apk, StandardOpenOption.READ)) {
            return new ApkSignatureVerifier.Run(ch).verify();
        } catch (GeneralSecurityException | RuntimeException e) {
            // Malformed lengths, unknown key types...: not a signature Android would accept either
            throw new Refused("That APK's signature can't be read: " + e.getMessage());
        }
    }

    private static final class Run {
        private final FileChannel ch;
        private final long size;
        private long eocdPos, cdOffset, cdSize, blockStart;
        private final Map<String, byte[]> contentDigests = new HashMap<>();

        Run(FileChannel ch) throws IOException {
            this.ch = ch;
            this.size = ch.size();
        }

        Set<String> verify() throws Refused, IOException, GeneralSecurityException {
            findCentralDirectory();
            ByteBuffer pairs = signingBlock();
            ByteBuffer v2 = null, v3 = null;
            while (pairs.hasRemaining()) {
                if (pairs.remaining() < 8) throw new Refused("That APK's signing block is damaged.");
                long len = pairs.getLong();
                if (len < 4 || len > pairs.remaining()) throw new Refused("That APK's signing block is damaged.");
                ByteBuffer pair = slice(pairs, (int) len);
                int id = pair.getInt();
                if (id == V2) v2 = pair.slice().order(ByteOrder.LITTLE_ENDIAN);
                else if (id == V3) v3 = pair.slice().order(ByteOrder.LITTLE_ENDIAN);
            }
            if (v2 == null && v3 == null) throw unsigned();
            // Every signature present must hold: a phone checks the newest scheme it knows
            Set<String> certs = new LinkedHashSet<>();
            if (v2 != null) certs.addAll(signers(v2, false));
            if (v3 != null) certs.addAll(signers(v3, true));
            return certs;
        }

        private void findCentralDirectory() throws Refused, IOException {
            if (size < EOCD_MIN) throw unsigned();
            int tail = (int) Math.min(size, EOCD_MIN + 0xFFFF);
            ByteBuffer end = read(size - tail, tail);
            for (int i = tail - EOCD_MIN; i >= 0; i--) {
                if (end.getInt(i) == 0x06054b50 && i + EOCD_MIN + (end.getShort(i + 20) & 0xFFFF) == tail) {
                    eocdPos = size - tail + i;
                    cdSize = end.getInt(i + 12) & 0xFFFFFFFFL;
                    cdOffset = end.getInt(i + 16) & 0xFFFFFFFFL;
                    if (cdOffset + cdSize != eocdPos) throw new Refused("That APK's zip structure is damaged.");
                    return;
                }
            }
            throw unsigned();
        }

        /** The ID-value pairs of the APK Signing Block, which sits just before the central directory. */
        private ByteBuffer signingBlock() throws Refused, IOException {
            if (cdOffset < 32) throw unsigned();
            ByteBuffer footer = read(cdOffset - 24, 24);
            byte[] magic = new byte[16];
            footer.position(8);
            footer.get(magic);
            if (!Arrays.equals(magic, MAGIC)) throw unsigned();
            long blockSize = footer.getLong(0);
            blockStart = cdOffset - blockSize - 8;
            if (blockSize < 24 || blockSize > MAX_BLOCK || blockStart < 0) throw new Refused("That APK's signing block is damaged.");
            if (read(blockStart, 8).getLong() != blockSize) throw new Refused("That APK's signing block is damaged.");
            return read(blockStart + 8, (int) (blockSize - 24));
        }

        private List<String> signers(ByteBuffer scheme, boolean v3) throws Refused, IOException, GeneralSecurityException {
            ByteBuffer signers = lengthPrefixed(scheme);
            List<String> certs = new ArrayList<>();
            while (signers.hasRemaining()) certs.add(signer(lengthPrefixed(signers), v3));
            if (certs.isEmpty()) throw unsigned();
            return certs;
        }

        /** One signer: its signature is checked, then its digest of the APK. Returns its certificate's fingerprint. */
        private String signer(ByteBuffer signer, boolean v3) throws Refused, IOException, GeneralSecurityException {
            ByteBuffer signedData = lengthPrefixed(signer);
            int minSdk = 0, maxSdk = 0;
            if (v3) { minSdk = signer.getInt(); maxSdk = signer.getInt(); }
            ByteBuffer signatures = lengthPrefixed(signer);
            byte[] publicKey = bytes(lengthPrefixed(signer));

            // The signature over the signed data, with the strongest algorithm offered that Java knows
            int chosen = -1;
            byte[] chosenSig = null;
            while (signatures.hasRemaining()) {
                ByteBuffer s = lengthPrefixed(signatures);
                int alg = s.getInt();
                byte[] sig = bytes(lengthPrefixed(s));
                if (javaName(alg) != null && (chosen == -1 || strength(alg) > strength(chosen))) { chosen = alg; chosenSig = sig; }
            }
            if (chosen == -1) throw new Refused("That APK is signed with an algorithm this server can't check.");
            PublicKey key = KeyFactory.getInstance(keyType(chosen)).generatePublic(new X509EncodedKeySpec(publicKey));
            Signature verifier = Signature.getInstance(javaName(chosen));
            if (isPss(chosen)) verifier.setParameter(pss(chosen));
            verifier.initVerify(key);
            verifier.update(signedData.duplicate());
            if (!verifier.verify(chosenSig)) throw tampered();

            // What was signed: the APK's digest and the certificates
            ByteBuffer digests = lengthPrefixed(signedData);
            ByteBuffer certificates = lengthPrefixed(signedData);
            if (v3 && (signedData.getInt() != minSdk || signedData.getInt() != maxSdk)) throw tampered();

            byte[] expected = null;
            while (digests.hasRemaining()) {
                ByteBuffer d = lengthPrefixed(digests);
                int alg = d.getInt();
                byte[] value = bytes(lengthPrefixed(d));
                if (alg == chosen) expected = value;
            }
            if (expected == null) throw tampered();
            if (!MessageDigest.isEqual(expected, contentDigest(digestName(chosen)))) throw tampered();

            if (!certificates.hasRemaining()) throw unsigned();
            byte[] der = bytes(lengthPrefixed(certificates));
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(der));
            if (!Arrays.equals(cert.getPublicKey().getEncoded(), publicKey)) throw tampered();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(der));
        }

        /**
         * The APK's digest as v2/v3 signs it: the zip entries, the central directory and the end record (its
         * central-directory offset pointing at the signing block instead), in 1 MB chunks.
         */
        private byte[] contentDigest(String alg) throws IOException, GeneralSecurityException {
            byte[] cached = contentDigests.get(alg);
            if (cached != null) return cached;
            ByteBuffer eocd = read(eocdPos, (int) (size - eocdPos));
            eocd.putInt(16, (int) blockStart);
            MessageDigest chunkMd = MessageDigest.getInstance(alg);
            MessageDigest top = MessageDigest.getInstance(alg);
            List<byte[]> chunkDigests = new ArrayList<>();
            ByteBuffer buf = ByteBuffer.allocate(CHUNK);
            for (long[] section : new long[][]{{0, blockStart}, {cdOffset, cdOffset + cdSize}}) {
                for (long pos = section[0]; pos < section[1]; ) {
                    int n = (int) Math.min(CHUNK, section[1] - pos);
                    buf.clear().limit(n);
                    readFully(buf, pos);
                    buf.flip();
                    chunkDigests.add(chunk(chunkMd, buf, n));
                    pos += n;
                }
            }
            for (int pos = 0; pos < eocd.capacity(); pos += CHUNK) {
                int n = Math.min(CHUNK, eocd.capacity() - pos);
                chunkDigests.add(chunk(chunkMd, eocd.duplicate().position(pos).limit(pos + n), n));
            }
            top.update((byte) 0x5a);
            top.update(intLE(chunkDigests.size()));
            chunkDigests.forEach(top::update);
            byte[] digest = top.digest();
            contentDigests.put(alg, digest);
            return digest;
        }

        private static byte[] chunk(MessageDigest md, ByteBuffer data, int len) {
            md.update((byte) 0xa5);
            md.update(intLE(len));
            md.update(data);
            return md.digest();
        }

        private ByteBuffer read(long pos, int len) throws IOException {
            ByteBuffer b = ByteBuffer.allocate(len);
            readFully(b, pos);
            return b.flip().order(ByteOrder.LITTLE_ENDIAN);
        }

        private void readFully(ByteBuffer b, long pos) throws IOException {
            while (b.hasRemaining()) {
                int n = ch.read(b, pos);
                if (n < 0) throw new IOException("unexpected end of file");
                pos += n;
            }
        }
    }

    // ------------------------------------------------------------------ format helpers

    private static ByteBuffer lengthPrefixed(ByteBuffer b) {
        int len = b.getInt();
        if (len < 0 || len > b.remaining()) throw new IllegalArgumentException("bad length");
        return slice(b, len);
    }

    private static ByteBuffer slice(ByteBuffer b, int len) {
        ByteBuffer s = b.slice().limit(len).order(ByteOrder.LITTLE_ENDIAN);
        b.position(b.position() + len);
        return s;
    }

    private static byte[] bytes(ByteBuffer b) {
        byte[] out = new byte[b.remaining()];
        b.get(out);
        return out;
    }

    private static byte[] intLE(int v) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
    }

    /** Signature algorithm IDs from the v2 format (the APK Verity ones aren't needed: the plain digest is always there too). */
    private static String javaName(int alg) {
        return switch (alg) {
            case 0x0101, 0x0102 -> "RSASSA-PSS";
            case 0x0103 -> "SHA256withRSA";
            case 0x0104 -> "SHA512withRSA";
            case 0x0201 -> "SHA256withECDSA";
            case 0x0202 -> "SHA512withECDSA";
            case 0x0301 -> "SHA256withDSA";
            default -> null;
        };
    }

    private static boolean isPss(int alg) { return alg == 0x0101 || alg == 0x0102; }

    private static PSSParameterSpec pss(int alg) {
        return alg == 0x0101
                ? new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1)
                : new PSSParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1);
    }

    private static String keyType(int alg) {
        return switch (alg >> 8) { case 1 -> "RSA"; case 2 -> "EC"; default -> "DSA"; };
    }

    private static String digestName(int alg) {
        return alg == 0x0102 || alg == 0x0104 || alg == 0x0202 ? "SHA-512" : "SHA-256";
    }

    private static int strength(int alg) {
        return digestName(alg).equals("SHA-512") ? 2 : 1;
    }

    private static Refused unsigned() {
        return new Refused("That APK isn't signed for Android 7 or later (APK Signature Scheme v2/v3). Build it with "
                + "assembleRelease and the MediZon release key.");
    }

    private static Refused tampered() {
        return new Refused("That APK's signature doesn't match its contents: it was changed after it was signed.");
    }
}
