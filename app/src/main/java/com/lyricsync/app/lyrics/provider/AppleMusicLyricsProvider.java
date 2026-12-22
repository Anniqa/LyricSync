package com.lyricsync.app.lyrics.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lyricsync.app.lyrics.model.LyricsData;
import com.lyricsync.app.lyrics.model.LyricsFormat;
import com.lyricsync.app.lyrics.model.SyllableLyricsParser;
import com.lyricsync.app.lyrics.model.TtmlParser;
import com.lyricsync.app.lyrics.util.TrackMatcher;
import com.lyricsync.app.lyrics.util.TrackQuery;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import okhttp3.OkHttpClient;

/**
 * Apple Music syllable lyrics via official iTunes track ID resolution + public Apple Music
 * TTML cache ({@code lyrics.paxsenix.org/apple-music/lyrics?id=}).
 *
 * <p>Delivers word-by-word Apple Music TTML (with background vocals) across English, Indonesian,
 * Japanese, Korean, and Chinese catalogs without requiring any account or API key. Parsed natively
 * by the Rust TTML/Enhanced-LRC/LRC engine.
 */
public class AppleMusicLyricsProvider implements LyricsProvider {

    private static final String ITUNES_SEARCH = "https://itunes.apple.com/search";
    private static final String PAXS_LYRICS = "https://lyrics.paxsenix.org/apple-music/lyrics?id=";
    private static final double MIN_ITUNES_SCORE = 0.62;

    private static final Map<String, List<String>> ID_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, List<String>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<String>> eldest) {
                    return size() > 256;
                }
            });

    private final OkHttpClient client;

    public AppleMusicLyricsProvider() {
        this(Http.CLIENT);
    }

    public AppleMusicLyricsProvider(OkHttpClient client) {
        this.client = client != null ? client : Http.CLIENT;
    }

    @Override
    public String getName() {
        return "Apple Music";
    }

    @Override
    public LyricsData fetchLyrics(TrackQuery q) throws Exception {
        if (q == null || q.isEmpty()) return null;

        Set<String> trackIds = new LinkedHashSet<>();
        if (q.appleTrackId != null && !q.appleTrackId.isEmpty()) {
            trackIds.add(q.appleTrackId);
        }
        if (trackIds.isEmpty()) {
            trackIds.addAll(resolveTrackIds(q));
        }

        LyricsData fallback = null;
        int tried = 0;
        for (String id : trackIds) {
            if (tried >= 2) break;
            tried++;
            LyricsData data = fetchById(id);
            if (data == null || data.isEmpty()) continue;
            if (data.type == LyricsData.Type.SYLLABLE) return data;
            if (fallback == null) fallback = data;
        }
        return fallback;
    }

    private List<String> resolveTrackIds(TrackQuery q) {
        String key = (q.title + "|" + q.artist).toLowerCase(Locale.ROOT);
        List<String> cached = ID_CACHE.get(key);
        if (cached != null) return cached;

        Set<String> rankedIds = new LinkedHashSet<>();
        int queries = 0;
        for (String title : q.titles()) {
            if (queries >= 2) break;
            queries++;
            String term = q.hasArtist() ? (title + " " + q.artist) : title;
            JsonObject root = searchItunes(term, null);
            rankedIds.addAll(rankTrackIds(root, q));
            if (!rankedIds.isEmpty()) break;
        }
        List<String> out = new ArrayList<>(rankedIds);
        if (!out.isEmpty()) ID_CACHE.put(key, out);
        return out;
    }

    private JsonObject searchItunes(String term, String country) {
        String url = ITUNES_SEARCH + "?term=" + Http.enc(term) + "&entity=song&limit=10"
                + (country != null ? "&country=" + country : "");
        try {
            return Http.obj(Http.getJson(client, url, "User-Agent", Http.BROWSER_UA));
        } catch (IOException e) {
            return null;
        }
    }

    /** Package-private: ranks iTunes Search results via Rust {@link TrackMatcher}, best trackId first. */
    static List<String> rankTrackIds(JsonObject root, TrackQuery q) {
        List<String> out = new ArrayList<>();
        if (root == null || !root.has("results") || !root.get("results").isJsonArray()) return out;
        JsonArray results = root.getAsJsonArray("results");
        List<ScoredId> scored = new ArrayList<>();
        for (JsonElement el : results) {
            JsonObject o = Http.obj(el);
            if (o == null) continue;
            long id = Http.num(o, "trackId");
            if (id <= 0) continue;
            String name = Http.str(o, "trackName");
            String artist = Http.str(o, "artistName");
            long dur = Http.num(o, "trackTimeMillis");
            double score = q.score(name, artist, dur);
            if (score < MIN_ITUNES_SCORE) continue;
            scored.add(new ScoredId(String.valueOf(id), score));
        }
        scored.sort((a, b) -> Double.compare(b.score, a.score));
        for (ScoredId s : scored) {
            if (!out.contains(s.id)) out.add(s.id);
        }
        return out;
    }

    private LyricsData fetchById(String trackId) {
        try {
            JsonObject root = Http.obj(Http.getJson(client, PAXS_LYRICS + Http.enc(trackId),
                    "User-Agent", "LyricSync (https://github.com/Anniqa/LyricSync)"));
            return parseLyricsResponse(root);
        } catch (IOException e) {
            return null;
        }
    }

    /** Package-private: parses Paxsenix Apple Music response (TTML -> Enhanced LRC -> LRC). */
    static LyricsData parseLyricsResponse(JsonObject root) {
        if (root == null) return null;
        String ttml = Http.str(root, "ttmlContent");
        if (!ttml.trim().isEmpty()) {
            LyricsData l = TtmlParser.parse(ttml);
            if (!l.isEmpty()) {
                l.provider = "Apple Music";
                return l;
            }
        }
        String elrc = Http.str(root, "elrc");
        if (!elrc.trim().isEmpty()) {
            LyricsData l = LyricsFormat.parse(elrc);
            if (!l.isEmpty()) {
                l.provider = "Apple Music";
                return l;
            }
        }
        String lrc = Http.str(root, "lrc");
        if (!lrc.trim().isEmpty()) {
            LyricsData l = SyllableLyricsParser.parseLrc(lrc);
            if (!l.isEmpty()) {
                l.provider = "Apple Music";
                return l;
            }
        }
        return null;
    }

    private static final class ScoredId {
        final String id;
        final double score;

        ScoredId(String id, double score) {
            this.id = id;
            this.score = score;
        }
    }
}
