package com.lyricsync.app.lyrics.nativecore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.lyricsync.app.lyrics.model.LyricsData;
import com.lyricsync.app.lyrics.model.LyricsFormat;
import com.lyricsync.app.lyrics.model.SyllableLyricsParser;
import com.lyricsync.app.lyrics.util.LyricsCleanup;
import com.lyricsync.app.lyrics.util.TrackMatcher;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.DeflaterOutputStream;

/**
 * End-to-end JNI verification of the native Rust lyrics engine ({@code liblyricsync_core.so}).
 */
public class RustLyricsCoreTest {

    @Test
    public void nativeLibraryLoadsInJvmTests() {
        assertTrue("Expected native liblyricsync_core.so to load in JVM tests", RustLyricsCore.isAvailable());
        assertTrue(RustLyricsCore.version() >= 100);
    }

    @Test
    public void nativeParsesAllSyllableAndSyncedFormats() {
        // RichSync JSON (Musixmatch)
        String richSync = "[{\"ts\":10.25,\"te\":13.0,\"l\":["
                + "{\"c\":\"Hel\",\"o\":0},{\"c\":\"lo\",\"o\":0.3},{\"c\":\" \",\"o\":0.6},{\"c\":\"world\",\"o\":0.7}"
                + "],\"x\":\"Hello world\"}]";
        assertEquals(LyricsFormat.Kind.RICHSYNC, LyricsFormat.detect(richSync));
        LyricsData rs = LyricsFormat.parse(richSync);
        assertEquals(LyricsData.Type.SYLLABLE, rs.type);
        assertEquals("Hello world", rs.lines.get(0).text);
        assertEquals(3, rs.lines.get(0).words.size());
        assertTrue(rs.lines.get(0).words.get(0).isPartOfWord);
        assertEquals(10250, rs.lines.get(0).words.get(0).startTime);
        assertEquals(10550, rs.lines.get(0).words.get(1).startTime);
        assertEquals(10950, rs.lines.get(0).words.get(2).startTime);

        // LRC with [offset:500]
        LyricsData lrc = SyllableLyricsParser.parseLrc("[offset:500]\n[00:10.50]Line one\n[00:12.00]Line two");
        assertEquals(LyricsData.Type.LINE, lrc.type);
        LyricsData.LyricsLine first = lrc.lines.get(0).isInterlude ? lrc.lines.get(1) : lrc.lines.get(0);
        assertEquals(10000, first.startTime);
    }

    @Test
    public void nativeDecryptAndParseKrcRoundTrip() throws Exception {
        int[] key = {0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47, 0x51, 0x36, 0x31, 0x2d, 0xce, 0xd2, 0x6e, 0x69};
        String krcText = "[ti:Test]\n[2000,1500]<0,500,0>Hel<500,500,0>lo <1000,500,0>世界";
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(z)) {
            out.write(krcText.getBytes(StandardCharsets.UTF_8));
        }
        byte[] packed = z.toByteArray();
        byte[] raw = new byte[packed.length + 4];
        raw[0] = 'k'; raw[1] = 'r'; raw[2] = 'c'; raw[3] = '1';
        for (int i = 0; i < packed.length; i++) raw[i + 4] = (byte) (packed[i] ^ key[i % key.length]);

        LyricsData parsed = RustLyricsCore.decryptAndParseKrc(raw);
        assertNotNull(parsed);
        assertEquals(LyricsData.Type.SYLLABLE, parsed.type);
        assertEquals("Hello 世界", parsed.lines.get(0).text);
        assertEquals(3, parsed.lines.get(0).words.size());
        assertTrue(parsed.lines.get(0).words.get(0).isPartOfWord);
        assertEquals(3000, parsed.lines.get(0).words.get(2).startTime);
    }

    @Test
    public void nativeMatcherMultiScriptFuzzyAndVersionGuards() {
        // Katakana <-> Hiragana folding
        assertEquals(TrackMatcher.normalize("アイドル"), TrackMatcher.normalize("あいどる"));
        // Traditional <-> Simplified CJK folding
        assertEquals(TrackMatcher.normalize("夢裡花"), TrackMatcher.normalize("梦里花"));
        // Contraction folding
        assertEquals("dont stop", TrackMatcher.normalize("Don't Stop"));
        // Fuzzy typo matching
        assertTrue(TrackMatcher.titleSimilarity("Monokrom", "Monokrome") >= 0.80);
        // Indonesian version guards
        assertTrue(TrackMatcher.isOtherVersion("Sial", "Sial (Versi Koplo)"));
        assertTrue(TrackMatcher.isOtherVersion("Komang", "Komang (Akustik)"));
        assertFalse(TrackMatcher.isOtherVersion("Komang (Akustik)", "Komang (Akustik 2024)"));
        // Alias scoring
        double score = TrackMatcher.score(
                "アイドル", Arrays.asList("Idol"), "YOASOBI", 213_000,
                "Idol", "YOASOBI", 213_500);
        assertTrue("Expected high score for alias match, got " + score, score > 0.90);
        // Unrelated track still rejected
        assertEquals(0.0, TrackMatcher.score("Without You", Collections.emptyList(), "Avicii", 181_000,
                "Completely Different Song", "Other Band", 181_000), 0.001);
    }

    @Test
    public void nativeCleanupFiltersIndonesianAndCjkCredits() {
        LyricsData d = new LyricsData(LyricsData.Type.LINE);
        d.lines.add(new LyricsData.LyricsLine(0, 1000, "Pencipta: Tulus"));
        d.lines.add(new LyricsData.LyricsLine(1000, 2000, "Aransemen: Ari Renaldi"));
        d.lines.add(new LyricsData.LyricsLine(2000, 4000, "Lembaran foto hitam putih"));
        LyricsCleanup.clean(d, "Monokrom");
        assertEquals(1, d.lines.size());
        assertEquals("Lembaran foto hitam putih", d.lines.get(0).text);
    }
}
