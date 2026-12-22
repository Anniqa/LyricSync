package com.lyricsync.app.lyrics.nativecore;

import com.lyricsync.app.lyrics.model.LyricsData;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * JNI bridge to the zero-dependency Rust native lyrics engine ({@code liblyricsync_core.so}).
 *
 * <p>Provides native zero-regex parsing (TTML, QRC, KRC, YRC, Musixmatch RichSync, Enhanced LRC,
 * Standard LRC, Plain), native RFC 1950/1951 KRC decryption, native credit/header filtering, and
 * multi-script fuzzy track matching. All strings cross JNI as UTF-8 {@code byte[]} to avoid
 * Modified UTF-8 issues, and parsed lyrics return in the compact {@code LS\x01} binary format.
 *
 * <p>If the native library cannot be loaded in an unsupported host environment, {@link #isAvailable()}
 * returns {@code false} and callers transparently fall back to their pure-Java implementations.
 */
public final class RustLyricsCore {

    public static final int FMT_AUTO = 0;
    public static final int FMT_TTML = 1;
    public static final int FMT_QRC = 2;
    public static final int FMT_KRC = 3;
    public static final int FMT_YRC = 4;
    public static final int FMT_ENHANCED_LRC = 5;
    public static final int FMT_LRC = 6;
    public static final int FMT_PLAIN = 7;
    public static final int FMT_RICHSYNC = 8;

    private static final boolean AVAILABLE;
    private static final int LOADED_VERSION;

    static {
        boolean loaded = false;
        int ver = 0;
        try {
            System.loadLibrary("lyricsync_core");
            ver = nativeVersion();
            loaded = ver >= 100;
        } catch (UnsatisfiedLinkError | SecurityException e) {
            // Host JVM unit tests without -Djava.library.path: probe local build output
            loaded = tryLoadHostBuild();
            if (loaded) {
                try {
                    ver = nativeVersion();
                    loaded = ver >= 100;
                } catch (Throwable ignored) {
                    loaded = false;
                }
            }
        } catch (Throwable ignored) {
            loaded = false;
        }
        AVAILABLE = loaded;
        LOADED_VERSION = ver;
    }

    private RustLyricsCore() {}

    private static boolean tryLoadHostBuild() {
        String[] candidates = {
                "build/rustHostLib/liblyricsync_core.so",
                "app/build/rustHostLib/liblyricsync_core.so",
                "build/rustHostLib/liblyricsync_core.dylib",
                "app/build/rustHostLib/liblyricsync_core.dylib"
        };
        for (String path : candidates) {
            File f = new File(path);
            if (f.isFile()) {
                try {
                    System.load(f.getAbsolutePath());
                    return true;
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static int version() {
        return LOADED_VERSION;
    }

    public static int detectFormat(String raw) {
        if (!AVAILABLE) return -1;
        return nativeDetectFormat(utf8(raw));
    }

    public static LyricsData parse(String raw, int formatCode) {
        if (!AVAILABLE) return null;
        byte[] encoded = nativeParse(utf8(raw), formatCode);
        return decodeBinary(encoded);
    }

    public static byte[] decryptKrc(byte[] rawKrc) {
        if (!AVAILABLE || rawKrc == null) return null;
        return nativeDecryptKrc(rawKrc);
    }

    public static LyricsData decryptAndParseKrc(byte[] rawKrc) {
        if (!AVAILABLE || rawKrc == null) return null;
        byte[] encoded = nativeDecryptAndParseKrc(rawKrc);
        return decodeBinary(encoded);
    }

    public static double scoreCandidate(String qTitle, List<String> aliases, String qArtist, long qDurationMs,
                                        String cTitle, String cArtist, long cDurationMs) {
        if (!AVAILABLE) return Double.NaN;
        byte[] aliasBytes;
        if (aliases == null || aliases.isEmpty()) {
            aliasBytes = new byte[0];
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < aliases.size(); i++) {
                String a = aliases.get(i);
                if (a != null && !a.isEmpty()) {
                    if (sb.length() > 0) sb.append('\0');
                    sb.append(a);
                }
            }
            aliasBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        }
        return nativeScoreCandidate(
                utf8(qTitle), aliasBytes, utf8(qArtist), qDurationMs,
                utf8(cTitle), utf8(cArtist), cDurationMs);
    }

    public static double titleSimilarity(String a, String b) {
        if (!AVAILABLE) return Double.NaN;
        return nativeTitleSimilarity(utf8(a), utf8(b));
    }

    public static double artistSimilarity(String a, String b) {
        if (!AVAILABLE) return Double.NaN;
        return nativeArtistSimilarity(utf8(a), utf8(b));
    }

    public static Boolean isOtherVersion(String query, String candidate) {
        if (!AVAILABLE) return null;
        return nativeIsOtherVersion(utf8(query), utf8(candidate));
    }

    public static String normalize(String s) {
        if (!AVAILABLE) return null;
        byte[] out = nativeNormalize(utf8(s));
        return out == null ? "" : new String(out, StandardCharsets.UTF_8);
    }

    public static Boolean isJunkLine(String line, String title, int seen, int index) {
        if (!AVAILABLE) return null;
        return nativeIsJunkLine(utf8(line), utf8(title), seen, index);
    }

    /** Decodes Rust's compact {@code LS\x01} little-endian payload into {@link LyricsData}. */
    static LyricsData decodeBinary(byte[] bytes) {
        if (bytes == null || bytes.length < 8) return null;
        if (bytes[0] != 'L' || bytes[1] != 'S' || bytes[2] != 1) return null;
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(3);
        int typeCode = buf.get() & 0xFF;
        LyricsData.Type type;
        switch (typeCode) {
            case 0:
                type = LyricsData.Type.SYLLABLE;
                break;
            case 2:
                type = LyricsData.Type.STATIC;
                break;
            default:
                type = LyricsData.Type.LINE;
                break;
        }
        LyricsData out = new LyricsData(type);
        int lineCount = buf.getInt();
        if (lineCount < 0 || lineCount > 50_000) return out;
        out.lines = new ArrayList<>(lineCount);
        for (int i = 0; i < lineCount; i++) {
            long startMs = buf.getLong();
            long endMs = buf.getLong();
            int flags = buf.get() & 0xFF;
            String text = readStr(buf);
            LyricsData.LyricsLine line = new LyricsData.LyricsLine(startMs, endMs, text);
            line.isInterlude = (flags & 1) != 0;

            int wordCount = buf.getInt();
            if (wordCount > 0) {
                line.words = new ArrayList<>(wordCount);
                for (int w = 0; w < wordCount; w++) {
                    line.words.add(readWord(buf));
                }
            }

            int bgCount = buf.getInt();
            if (bgCount > 0) {
                line.backgroundVocals = new ArrayList<>(bgCount);
                for (int b = 0; b < bgCount; b++) {
                    long bgStart = buf.getLong();
                    long bgEnd = buf.getLong();
                    String bgText = readStr(buf);
                    LyricsData.LyricsLine bgLine = new LyricsData.LyricsLine(bgStart, bgEnd, bgText);
                    int bgWords = buf.getInt();
                    if (bgWords > 0) {
                        bgLine.words = new ArrayList<>(bgWords);
                        for (int bw = 0; bw < bgWords; bw++) {
                            bgLine.words.add(readWord(buf));
                        }
                    }
                    line.backgroundVocals.add(bgLine);
                }
            }
            out.lines.add(line);
        }
        return out;
    }

    private static LyricsData.Word readWord(ByteBuffer buf) {
        long ws = buf.getLong();
        long we = buf.getLong();
        int wflags = buf.get() & 0xFF;
        String wt = readStr(buf);
        LyricsData.Word word = new LyricsData.Word(ws, we, wt);
        word.isPartOfWord = (wflags & 1) != 0;
        return word;
    }

    private static String readStr(ByteBuffer buf) {
        int len = buf.getInt();
        if (len <= 0) return "";
        byte[] tmp = new byte[len];
        buf.get(tmp);
        return new String(tmp, StandardCharsets.UTF_8);
    }

    private static byte[] utf8(String s) {
        return s == null || s.isEmpty() ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
    }

    // ── Native JNI entrypoints (implemented in rust-core/src/jni.rs) ─────────

    private static native int nativeVersion();

    private static native int nativeDetectFormat(byte[] rawUtf8);

    private static native byte[] nativeParse(byte[] rawUtf8, int formatCode);

    private static native byte[] nativeDecryptKrc(byte[] rawKrc);

    private static native byte[] nativeDecryptAndParseKrc(byte[] rawKrc);

    private static native double nativeScoreCandidate(
            byte[] qTitle, byte[] aliasesNulSep, byte[] qArtist, long qDurationMs,
            byte[] cTitle, byte[] cArtist, long cDurationMs);

    private static native double nativeTitleSimilarity(byte[] a, byte[] b);

    private static native double nativeArtistSimilarity(byte[] a, byte[] b);

    private static native boolean nativeIsOtherVersion(byte[] query, byte[] candidate);

    private static native byte[] nativeNormalize(byte[] s);

    private static native boolean nativeIsJunkLine(byte[] line, byte[] title, int seen, int index);
}
