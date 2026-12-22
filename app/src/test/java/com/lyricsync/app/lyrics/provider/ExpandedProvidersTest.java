package com.lyricsync.app.lyrics.provider;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lyricsync.app.lyrics.model.LyricsData;
import com.lyricsync.app.lyrics.util.TrackQuery;

import org.junit.Test;

import java.util.List;

/**
 * Offline unit tests for the new syllable/synced providers and canonical metadata enricher:
 * {@link AppleMusicLyricsProvider}, {@link MusixmatchProvider}, {@link QQMusicProvider},
 * and {@link TrackMetadataEnricher}.
 */
public class ExpandedProvidersTest {

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void appleMusic_ranksStudioTrackAndParsesTtml() {
        JsonObject search = obj("{\"results\":["
                + "{\"trackId\":111,\"trackName\":\"Monokrom (Live)\",\"artistName\":\"Tulus\",\"trackTimeMillis\":215000},"
                + "{\"trackId\":222,\"trackName\":\"Monokrom\",\"artistName\":\"Tulus\",\"trackTimeMillis\":214567},"
                + "{\"trackId\":333,\"trackName\":\"Unrelated\",\"artistName\":\"Other\",\"trackTimeMillis\":180000}"
                + "]}");
        List<String> ids = AppleMusicLyricsProvider.rankTrackIds(search, TrackQuery.of("Monokrom", "Tulus", 214_500));
        assertEquals("222", ids.get(0));
        assertEquals(2, ids.size());

        JsonObject resp = obj("{\"type\":\"Syllable\",\"ttmlContent\":"
                + "\"<tt itunes:timing=\\\"Word\\\"><body><div>"
                + "<p begin=\\\"22.459\\\" end=\\\"25.821\\\"><span begin=\\\"22.459\\\" end=\\\"23.100\\\">Lem</span>"
                + "<span begin=\\\"23.100\\\" end=\\\"23.900\\\">baran</span> <span begin=\\\"23.900\\\" end=\\\"25.821\\\">foto</span></p>"
                + "</div></body></tt>\"}");
        LyricsData l = AppleMusicLyricsProvider.parseLyricsResponse(resp);
        assertNotNull(l);
        assertEquals(LyricsData.Type.SYLLABLE, l.type);
        assertEquals("Apple Music", l.provider);
        assertEquals("Lembaran foto", l.lines.get(0).text);
        assertTrue(l.lines.get(0).words.get(0).isPartOfWord);
    }

    @Test
    public void musixmatch_parsesRichSyncAndRejectsWrongSong() {
        JsonObject richResp = obj("{\"message\":{\"header\":{\"status_code\":200},\"body\":{\"richsync\":{"
                + "\"richsync_body\":\"[{\\\"ts\\\":1.5,\\\"te\\\":3.5,\\\"l\\\":[{\\\"c\\\":\\\"Blinding\\\",\\\"o\\\":0},{\\\"c\\\":\\\" \\\",\\\"o\\\":0.8},{\\\"c\\\":\\\"lights\\\",\\\"o\\\":0.9}],\\\"x\\\":\\\"Blinding lights\\\"}]\""
                + "}}}}");
        LyricsData rs = MusixmatchProvider.parseRichSyncResponse(richResp);
        assertNotNull(rs);
        assertEquals(LyricsData.Type.SYLLABLE, rs.type);
        assertEquals("Musixmatch", rs.provider);
        assertEquals("Blinding lights", rs.lines.get(0).text);
        assertEquals(2, rs.lines.get(0).words.size());
        assertEquals(2400, rs.lines.get(0).words.get(1).startTime);

        // Wrong song in macro.subtitles.get must be rejected by Rust TrackMatcher
        JsonObject wrongMacro = obj("{\"message\":{\"header\":{\"status_code\":200},\"body\":{\"macro_calls\":{"
                + "\"matcher.track.get\":{\"message\":{\"header\":{\"status_code\":200},\"body\":{\"track\":{"
                + "\"track_id\":999,\"track_name\":\"NOKIA\",\"artist_name\":\"Drake\",\"track_length\":200,\"has_richsync\":1}}}},"
                + "\"track.subtitles.get\":{\"message\":{\"header\":{\"status_code\":200},\"body\":{\"subtitle_list\":[{"
                + "\"subtitle\":{\"subtitle_body\":\"[00:01.00]Wrong lyrics\"}}]}}}"
                + "}}}}");
        assertNull(MusixmatchProvider.parseMacroResponse(wrongMacro, TrackQuery.of("Blinding Lights", "The Weeknd", 200_000)));
    }

    @Test
    public void qqMusic_ranksTradSimpCjkAndParsesQrcAndLrc() {
        JsonObject search = obj("{\"data\":{\"song\":{\"list\":["
                + "{\"songmid\":\"midLive\",\"songname\":\"晴天 (Live)\",\"singer\":[{\"name\":\"周杰伦\"}],\"interval\":269},"
                + "{\"songmid\":\"midStudio\",\"songname\":\"晴天\",\"singer\":[{\"name\":\"周杰伦\"}],\"interval\":269}"
                + "]}}}");
        // Traditional query matches Simplified catalog via Rust matcher
        List<QQMusicProvider.Candidate> ranked = QQMusicProvider.rankCandidates(
                search, TrackQuery.of("晴天", "周杰倫", 269_000));
        assertEquals("midStudio", ranked.get(0).songMid);

        JsonObject qrcResp = obj("{\"lyric\":\"[1000,1500]故事(1000,700)的小黄花(1700,800)\"}");
        LyricsData qrc = QQMusicProvider.parseLyricResponse(qrcResp);
        assertNotNull(qrc);
        assertEquals(LyricsData.Type.SYLLABLE, qrc.type);
        assertEquals("QQ Music", qrc.provider);
        assertEquals("故事的小黄花", qrc.lines.get(0).text);
    }

    @Test
    public void metadataEnricher_extractsCanonicalAlbumDurationAndCrossScriptAlias() {
        TrackQuery noisy = TrackQuery.of("YOASOBI - Idol (Official Music Video)", "YOASOBI", 240_000);
        assertTrue(noisy.fromVideo);

        JsonObject itunes = obj("{\"results\":[{\"trackId\":1679278167,\"trackName\":\"Idol\",\"artistName\":\"YOASOBI\","
                + "\"collectionName\":\"Idol - Single\",\"trackTimeMillis\":213234}]}");
        TrackMetadataEnricher.Match m = TrackMetadataEnricher.pickBestItunes(itunes, noisy);
        assertNotNull(m);
        assertEquals("1679278167", m.appleTrackId);
        assertEquals("Idol", m.album);
        assertEquals(213234, m.durationMs);

        TrackQuery enriched = noisy.withEnrichment(m.album, m.durationMs, java.util.Collections.singletonList("アイドル"), m.appleTrackId);
        assertEquals("Idol", enriched.album);
        assertEquals(213234, enriched.durationMs);
        assertEquals("1679278167", enriched.appleTrackId);
        assertTrue(enriched.aliases.contains("アイドル"));
    }
}
