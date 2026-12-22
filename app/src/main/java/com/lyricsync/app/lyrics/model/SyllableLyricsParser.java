package com.lyricsync.app.lyrics.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lyricsync.app.lyrics.nativecore.RustLyricsCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;

/**
 * Parsers for the lyric formats the providers return. Delegates to the native Rust
 * engine ({@link RustLyricsCore}) when available, with a pure-JVM fallback.
 * <ul>
 *   <li>YRC (Netease): {@code [lineStart,dur](wordStart,dur,0)word…} — absolute word times</li>
 *   <li>KRC (Kugou, XOR+zlib encrypted): {@code [lineStart,dur]<offset,dur,0>word…} — offsets</li>
 *   <li>QRC (QQ Music): {@code [lineStart,dur]word(start,dur)…} — text before its absolute time,
 *       usually inside an XML envelope ({@code LyricContent="…"})</li>
 *   <li>RichSync (Musixmatch): JSON lines with per-syllable {@code c}/{@code o} offsets</li>
 *   <li>LRC: {@code [mm:ss.xx]line}, repeated tags &amp; {@code [offset:]} allowed — line-synced</li>
 * </ul>
 * A word-timed format with no usable word lines falls back to LINE.
 */
public final class SyllableLyricsParser {

    private static final int[] KRC_KEY = {
            0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
            0x51, 0x36, 0x31, 0x2d, 0xce, 0xd2, 0x6e, 0x69};

    private static final Pattern LINE_HEADER = Pattern.compile("^\\[(\\d+),(\\d+)]");
    private static final Pattern YRC_WORD = Pattern.compile("\\((\\d+),(\\d+),-?\\d+\\)([^()]*)");
    private static final Pattern KRC_WORD = Pattern.compile("<(\\d+),(\\d+),-?\\d+>([^<>]*)");
    private static final Pattern QRC_TIME = Pattern.compile("\\((\\d+),(\\d+)\\)");
    private static final Pattern QRC_BODY = Pattern.compile("LyricContent=\"([\\s\\S]*?)\"\\s*(?:/?>|[A-Za-z_]+=)");
    private static final Pattern LRC_TIME = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final long INTERLUDE_GAP_MS = 3000;

    private SyllableLyricsParser() {}

    /** Kugou KRC: optional "krc1" magic, XOR with the fixed key, then zlib. */
    public static byte[] decryptKrc(byte[] raw) throws Exception {
        if (raw == null || raw.length < 4) throw new IllegalArgumentException("KRC payload too short");
        if (RustLyricsCore.isAvailable()) {
            byte[] dec = RustLyricsCore.decryptKrc(raw);
            if (dec != null) return dec;
        }
        int off = raw[0] == 'k' && raw[1] == 'r' && raw[2] == 'c' && raw[3] == '1' ? 4 : 0;
        byte[] x = new byte[raw.length - off];
        for (int i = 0; i < x.length; i++) x[i] = (byte) (raw[i + off] ^ KRC_KEY[i % KRC_KEY.length]);
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(x));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    public static LyricsData parseYrc(String raw) {
        if (raw != null && RustLyricsCore.isAvailable()) {
            LyricsData nativeOut = RustLyricsCore.parse(raw, RustLyricsCore.FMT_YRC);
            if (nativeOut != null) return nativeOut;
        }
        return parseWordTimed(raw, YRC_WORD, false);
    }

    public static LyricsData parseKrc(String raw) {
        if (raw != null && RustLyricsCore.isAvailable()) {
            LyricsData nativeOut = RustLyricsCore.parse(raw, RustLyricsCore.FMT_KRC);
            if (nativeOut != null) return nativeOut;
        }
        return parseWordTimed(raw, KRC_WORD, true);
    }

    /** Musixmatch RichSync JSON array → SYLLABLE LyricsData (Rust-first with Gson fallback). */
    public static LyricsData parseRichSync(String raw) {
        LyricsData lyrics = new LyricsData(LyricsData.Type.SYLLABLE);
        if (raw == null || raw.trim().isEmpty()) return asLine(lyrics);
        if (RustLyricsCore.isAvailable()) {
            LyricsData nativeOut = RustLyricsCore.parse(raw, RustLyricsCore.FMT_RICHSYNC);
            if (nativeOut != null) return nativeOut;
        }
        try {
            JsonElement root = JsonParser.parseString(raw);
            if (!root.isJsonArray()) return asLine(lyrics);
            for (JsonElement el : root.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                if (!obj.has("ts")) continue;
                long lineStart = Math.round(obj.get("ts").getAsDouble() * 1000.0);
                long lineEnd = obj.has("te") ? Math.round(obj.get("te").getAsDouble() * 1000.0) : lineStart + 3000;
                String fallback = obj.has("x") && !obj.get("x").isJsonNull() ? obj.get("x").getAsString() : "";
                SyllableLine syl = new SyllableLine();
                if (obj.has("l") && obj.get("l").isJsonArray()) {
                    JsonArray arr = obj.getAsJsonArray("l");
                    for (int i = 0; i < arr.size(); i++) {
                        JsonObject tok = arr.get(i).getAsJsonObject();
                        String c = tok.has("c") && !tok.get("c").isJsonNull() ? tok.get("c").getAsString() : "";
                        long off = tok.has("o") ? Math.round(tok.get("o").getAsDouble() * 1000.0) : 0;
                        if (c.trim().isEmpty()) {
                            if (!c.isEmpty()) syl.space(false);
                            continue;
                        }
                        long ws = lineStart + off;
                        long we = lineEnd;
                        if (i + 1 < arr.size()) {
                            JsonObject nxt = arr.get(i + 1).getAsJsonObject();
                            long nxtOff = nxt.has("o") ? Math.round(nxt.get("o").getAsDouble() * 1000.0) : off;
                            if (lineStart + nxtOff > ws) we = lineStart + nxtOff;
                        }
                        syl.syllable(ws, Math.max(we, ws + 100), c, false);
                    }
                }
                LyricsData.LyricsLine ll = syl.build(lineStart, lineEnd, fallback);
                if (ll != null) {
                    if (ll.words.isEmpty()) splitLineIntoWords(ll);
                    lyrics.lines.add(ll);
                }
            }
        } catch (RuntimeException ignored) {
        }
        if (lyrics.lines.isEmpty()) return asLine(lyrics);
        lyrics.lines.sort((a, b) -> Long.compare(a.startTime, b.startTime));
        LyricsData.insertInterludes(lyrics, INTERLUDE_GAP_MS);
        return lyrics;
    }

    /** YRC and KRC share one shape; KRC word times are offsets from the line start. */
    private static LyricsData parseWordTimed(String raw, Pattern word, boolean relative) {
        LyricsData lyrics = new LyricsData(LyricsData.Type.SYLLABLE);
        if (raw == null) return asLine(lyrics);
        for (String rawLine : raw.split("\\r?\\n")) {
            String line = rawLine.trim();
            Matcher h = LINE_HEADER.matcher(line);
            if (!h.find()) continue; // metadata ([ti:], [ar:], {json} …)
            long lineStart = Long.parseLong(h.group(1));
            LyricsData.LyricsLine ll = new LyricsData.LyricsLine(lineStart, lineStart + Long.parseLong(h.group(2)), "");
            StringBuilder text = new StringBuilder();
            Matcher w = word.matcher(line.substring(h.end()));
            while (w.find()) {
                String t = w.group(3);
                if (t.isEmpty()) continue;
                long start = Long.parseLong(w.group(1)) + (relative ? lineStart : 0);
                ll.words.add(new LyricsData.Word(start, start + Long.parseLong(w.group(2)), t));
                text.append(t);
            }
            ll.text = text.toString().trim();
            if (!ll.text.isEmpty()) lyrics.lines.add(ll);
        }
        if (lyrics.lines.isEmpty()) return asLine(lyrics);
        LyricsData.insertInterludes(lyrics, INTERLUDE_GAP_MS);
        return lyrics;
    }

    /**
     * QRC: each word is followed by its own {@code (start,dur)}; spaces belong to the word
     * before them, so "Let (1,2)it(3,4)" is two words. Accepts the bare body or the
     * {@code <QrcInfos>} XML envelope the APIs wrap it in.
     */
    public static LyricsData parseQrc(String raw) {
        LyricsData lyrics = new LyricsData(LyricsData.Type.SYLLABLE);
        if (raw == null) return asLine(lyrics);
        if (RustLyricsCore.isAvailable()) {
            LyricsData nativeOut = RustLyricsCore.parse(raw, RustLyricsCore.FMT_QRC);
            if (nativeOut != null) return nativeOut;
        }
        Matcher env = QRC_BODY.matcher(raw);
        String body = env.find() ? xmlUnescape(env.group(1)) : raw;
        for (String rawLine : body.split("\\r?\\n")) {
            String line = rawLine.trim();
            Matcher h = LINE_HEADER.matcher(line);
            if (!h.find()) continue;
            long lineStart = Long.parseLong(h.group(1));
            LyricsData.LyricsLine ll = new LyricsData.LyricsLine(lineStart, lineStart + Long.parseLong(h.group(2)), "");
            String rest = line.substring(h.end());
            StringBuilder text = new StringBuilder();
            Matcher w = QRC_TIME.matcher(rest);
            int from = 0;
            while (w.find()) {
                String t = rest.substring(from, w.start());
                from = w.end();
                if (t.trim().isEmpty()) {
                    if (!t.isEmpty() && text.length() > 0 && text.charAt(text.length() - 1) != ' ') text.append(' ');
                    continue; // QQ times bare spaces too; they only separate words
                }
                long start = Long.parseLong(w.group(1));
                ll.words.add(new LyricsData.Word(start, start + Long.parseLong(w.group(2)), t.trim()));
                if (Character.isWhitespace(t.charAt(0)) && text.length() > 0 && text.charAt(text.length() - 1) != ' ') text.append(' ');
                text.append(t.trim());
                if (Character.isWhitespace(t.charAt(t.length() - 1))) text.append(' ');
            }
            ll.text = text.toString().trim();
            if (!ll.text.isEmpty()) lyrics.lines.add(ll);
        }
        if (lyrics.lines.isEmpty()) return asLine(lyrics);
        LyricsData.insertInterludes(lyrics, INTERLUDE_GAP_MS);
        return lyrics;
    }

    private static String xmlUnescape(String s) {
        return s.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&#10;", "\n").replace("&amp;", "&");
    }

    /**
     * Standard LRC → Type.LINE with words timed by length. Handles repeated time tags
     * ("[00:12.00][01:30.00]chorus"), 1–3 digit fractions, "mm:ss:xx", metadata tags,
     * {@code [offset:±ms]}, and out-of-order lines.
     */
    public static LyricsData parseLrc(String raw) {
        LyricsData lyrics = new LyricsData(LyricsData.Type.LINE);
        if (raw == null) return lyrics;
        if (RustLyricsCore.isAvailable()) {
            LyricsData nativeOut = RustLyricsCore.parse(raw, RustLyricsCore.FMT_LRC);
            if (nativeOut != null) return nativeOut;
        }
        for (String rawLine : raw.split("\\r?\\n")) {
            String line = rawLine.trim();
            Matcher tag = LRC_TIME.matcher(line);
            List<Long> starts = new ArrayList<>();
            int textStart = 0;
            while (tag.find() && tag.start() == textStart) {
                starts.add(timestamp(tag.group(1), tag.group(2), tag.group(3)));
                textStart = tag.end();
            }
            String text = line.substring(textStart).trim();
            if (starts.isEmpty() || text.isEmpty()) continue;
            for (long s : starts) lyrics.lines.add(new LyricsData.LyricsLine(s, s + 5000, text));
        }
        lyrics.lines.sort((a, b) -> Long.compare(a.startTime, b.startTime));
        for (int i = 0; i + 1 < lyrics.lines.size(); i++) {
            lyrics.lines.get(i).endTime = lyrics.lines.get(i + 1).startTime;
        }
        for (LyricsData.LyricsLine ll : lyrics.lines) splitLineIntoWords(ll);
        LyricsData.insertInterludes(lyrics, INTERLUDE_GAP_MS);
        return lyrics;
    }

    /** Spreads a line's duration over its words in proportion to their length. */
    public static void splitLineIntoWords(LyricsData.LyricsLine line) {
        if (line == null || line.text == null || line.text.trim().isEmpty()) return;
        String[] tokens = line.text.trim().split("\\s+");
        int chars = 0;
        for (String t : tokens) chars += t.length();
        long duration = Math.max(line.endTime - line.startTime, 500);
        long t0 = line.startTime;
        for (int i = 0; i < tokens.length; i++) {
            long d = i == tokens.length - 1 ? Math.max(line.endTime - t0, 100) : duration * tokens[i].length() / chars;
            line.words.add(new LyricsData.Word(t0, t0 + d, tokens[i]));
            t0 += d;
        }
    }

    /** "mm", "ss", fraction of 1–3 digits (".5" = 500 ms, ".05" = 50 ms, ".005" = 5 ms). */
    static long timestamp(String min, String sec, String frac) {
        long ms = 0;
        if (frac != null && !frac.isEmpty()) {
            ms = Long.parseLong(frac);
            if (frac.length() == 1) ms *= 100;
            else if (frac.length() == 2) ms *= 10;
        }
        return Long.parseLong(min) * 60_000L + Long.parseLong(sec) * 1000L + ms;
    }

    private static LyricsData asLine(LyricsData empty) {
        empty.type = LyricsData.Type.LINE;
        return empty;
    }
}
