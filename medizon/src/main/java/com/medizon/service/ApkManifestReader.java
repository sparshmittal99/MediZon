package com.medizon.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads an Android app's package name and version from its APK, so an app update is published from the file alone
 * (nobody types a version number). The manifest inside an APK is Android's compiled "binary XML": a string pool, a map
 * from attribute names to Android resource ids, then one chunk per element. Only the root {@code <manifest>} element is
 * read.
 */
public final class ApkManifestReader {

    /** What the APK says it is. */
    public record ApkInfo(String packageName, int versionCode, String versionName) {}

    private static final int RES_XML = 0x0003;
    private static final int RES_STRING_POOL = 0x0001;
    private static final int RES_XML_RESOURCE_MAP = 0x0180;
    private static final int RES_XML_START_ELEMENT = 0x0102;
    private static final int ATTR_VERSION_CODE = 0x0101021b;
    private static final int ATTR_VERSION_NAME = 0x0101021c;
    private static final int TYPE_STRING = 0x03;
    private static final int UTF8_FLAG = 0x100;
    private static final int MAX_MANIFEST = 4 * 1024 * 1024;

    private ApkManifestReader() {}

    /** @throws BusinessException when the file isn't an Android app */
    public static ApkInfo read(Path apk) {
        byte[] xml;
        try (ZipFile zip = new ZipFile(apk.toFile())) {
            ZipEntry e = zip.getEntry("AndroidManifest.xml");
            if (e == null) throw notAnApp();
            try (InputStream in = zip.getInputStream(e)) {
                xml = in.readNBytes(MAX_MANIFEST);
            }
        } catch (IOException e) {
            throw notAnApp();
        }
        try {
            return parse(xml);
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            throw notAnApp();
        }
    }

    static ApkInfo parse(byte[] xml) {
        ByteBuffer b = ByteBuffer.wrap(xml).order(ByteOrder.LITTLE_ENDIAN);
        if (xml.length < 8 || u16(b, 0) != RES_XML) throw notAnApp();
        List<String> strings = List.of();
        int[] resIds = new int[0];
        int pos = u16(b, 2);
        while (pos + 8 <= xml.length) {
            int type = u16(b, pos), headerSize = u16(b, pos + 2), size = b.getInt(pos + 4);
            if (size < 8 || pos + size > xml.length) break;
            if (type == RES_STRING_POOL) {
                strings = strings(b, pos, headerSize);
            } else if (type == RES_XML_RESOURCE_MAP) {
                resIds = new int[(size - headerSize) / 4];
                for (int i = 0; i < resIds.length; i++) resIds[i] = b.getInt(pos + headerSize + 4 * i);
            } else if (type == RES_XML_START_ELEMENT) {
                int ext = pos + headerSize;
                if ("manifest".equals(str(strings, b.getInt(ext + 4)))) return manifest(b, ext, strings, resIds);
            }
            pos += size;
        }
        throw notAnApp();
    }

    private static ApkInfo manifest(ByteBuffer b, int ext, List<String> strings, int[] resIds) {
        int attrStart = u16(b, ext + 8), attrSize = u16(b, ext + 10), count = u16(b, ext + 12);
        String pkg = null, name = null;
        Integer code = null;
        for (int i = 0; i < count; i++) {
            int a = ext + attrStart + i * attrSize;
            int nameIdx = b.getInt(a + 4), raw = b.getInt(a + 8), dataType = b.get(a + 15) & 0xff, data = b.getInt(a + 16);
            int resId = nameIdx >= 0 && nameIdx < resIds.length ? resIds[nameIdx] : 0;
            String attr = str(strings, nameIdx);
            String value = raw >= 0 ? str(strings, raw) : dataType == TYPE_STRING ? str(strings, data) : null;
            if (resId == ATTR_VERSION_CODE || (resId == 0 && "versionCode".equals(attr))) {
                code = value != null ? Integer.valueOf(value.trim()) : data;
            } else if (resId == ATTR_VERSION_NAME || (resId == 0 && "versionName".equals(attr))) {
                name = value;
            } else if ("package".equals(attr)) {
                pkg = value;
            }
        }
        if (pkg == null || code == null) throw notAnApp();
        return new ApkInfo(pkg, code, name == null ? String.valueOf(code) : name);
    }

    private static List<String> strings(ByteBuffer b, int pos, int headerSize) {
        int count = b.getInt(pos + 8), flags = b.getInt(pos + 16), stringsStart = b.getInt(pos + 20);
        boolean utf8 = (flags & UTF8_FLAG) != 0;
        List<String> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int at = pos + stringsStart + b.getInt(pos + headerSize + 4 * i);
            out.add(utf8 ? utf8(b, at) : utf16(b, at));
        }
        return out;
    }

    private static String utf8(ByteBuffer b, int at) {
        at += (b.get(at) & 0x80) != 0 ? 2 : 1;                 // length in UTF-16 units, skipped
        int len = b.get(at) & 0xff;
        if ((len & 0x80) != 0) { len = ((len & 0x7f) << 8) | (b.get(at + 1) & 0xff); at += 2; } else at += 1;
        byte[] bytes = new byte[len];
        b.get(at, bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String utf16(ByteBuffer b, int at) {
        int len = u16(b, at);
        if ((len & 0x8000) != 0) { len = ((len & 0x7fff) << 16) | u16(b, at + 2); at += 4; } else at += 2;
        char[] chars = new char[len];
        for (int i = 0; i < len; i++) chars[i] = (char) u16(b, at + 2 * i);
        return new String(chars);
    }

    private static String str(List<String> strings, int i) { return i >= 0 && i < strings.size() ? strings.get(i) : null; }

    private static int u16(ByteBuffer b, int at) { return b.getShort(at) & 0xffff; }

    private static BusinessException notAnApp() { return new BusinessException("That file isn't an Android app (APK)."); }
}
