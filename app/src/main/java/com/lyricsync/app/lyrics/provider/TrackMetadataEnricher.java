package com.lyricsync.app.lyrics.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lyricsync.app.lyrics.util.TrackMatcher;
import com.lyricsync.app.lyrics.util.TrackQuery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/**
 * Fast, bounded canonical metadata resolver using iTunes Search and Deezer Search APIs.
 *
 * <p>When the media player sends noisy YouTube/video metadata, missing album tags, or missing
 * duration, this enricher resolves canonical album, accurate track duration, cross-script aliases
 * (e.g. {@code "Idol"} &lt;-&gt; {@code "アイドル"}), and the numeric Apple Music {@code trackId}
 * in under ~900 ms. Results are validated through the Rust {@link TrackMatcher} and LRU-cached.
 */
public final class TrackMetadataEnricher {

    private static final String ITUNES_SEARCH = "https://itunes.apple.com/search";
    private static final String DEEZER_SEARCH = "https://api.deezer.com/search";
    private static final double MIN_MATCH_SCORE = 0.72;
    private static final long ENRICH_TIMEOUT_MS = 900;

    static final class Match {
        final String title;
        final String album;
        final long durationMs;
        final String appleTrackId;
        final double score;

        Match(String title, String album, long durationMs, String appleTrackId, double score) {
            this.title = title;
            this.album = album;
            this.durationMs = durationMs;
            this.appleTrackId = appleTrackId;
            this.score = score;
        }
    }

    private static final Map<String, TrackQuery> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, TrackQuery>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TrackQuery> eldest) {
                    return size() > 256;
                }
            });

    private TrackMetadataEnricher() {}

    /**
     * Enriches {@code q} when album/duration/appleTrackId are missing or the query came from a video.
     * Never throws; returns {@code q} unchanged on timeout or failure.
     */
    public static TrackQuery enrich(TrackQuery q, ExecutorService pool) {
        return enrich(q, pool, Http.CLIENT);
    }

    static TrackQuery enrich(TrackQuery q, ExecutorService pool, OkHttpClient client) {
        if (q == null || q.isEmpty()) return q;
        String key = (q.title + "|" + q.artist + "|" + q.album + "|" + q.durationMs).toLowerCase(Locale.ROOT);
        TrackQuery cached = CACHE.get(key);
        if (cached != null) return cached;

        boolean needFull = q.album.isEmpty() || q.durationMs <= 0 || q.fromVideo;
        String term = q.hasArtist() ? (q.title + " " + q.artist) : q.title;

        Future<Match> itunesFut = null;
        Future<Match> deezerFut = null;
        try {
            itunesFut = pool.submit(() -> queryItunes(client, term, q));
            if (needFull) {
                deezerFut = pool.submit(() -> queryDeezer(client, term, q));
            }
        } catch (Exception ignored) {
            return q;
        }

        Match itunes = await(itunesFut, ENRICH_TIMEOUT_MS);
        Match deezer = needFull ? await(deezerFut, 250) : null;
        if (itunesFut != null && !itunesFut.isDone()) itunesFut.cancel(true);
        if (deezerFut != null && !deezerFut.isDone()) deezerFut.cancel(true);

        if (itunes == null && deezer == null) return q;

        String album = "";
        long durationMs = 0;
        String appleId = null;
        List<String> extraAliases = new ArrayList<>();

        if (itunes != null) {
            appleId = itunes.appleTrackId;
            if (!itunes.album.isEmpty()) album = itunes.album;
            if (itunes.durationMs > 0) durationMs = itunes.durationMs;
            if (!itunes.title.isEmpty()) extraAliases.add(itunes.title);
        }
        if (deezer != null) {
            if (album.isEmpty() && !deezer.album.isEmpty()) album = deezer.album;
            if (durationMs <= 0 && deezer.durationMs > 0) durationMs = deezer.durationMs;
            if (!deezer.title.isEmpty()) extraAliases.add(deezer.title);
        }

        TrackQuery enriched = q.withEnrichment(album, durationMs, extraAliases, appleId);
        CACHE.put(key, enriched);
        return enriched;
    }

    private static Match await(Future<Match> f, long timeoutMs) {
        if (f == null) return null;
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Match queryItunes(OkHttpClient client, String term, TrackQuery q) {
        try {
            String url = ITUNES_SEARCH + "?term=" + Http.enc(term) + "&entity=song&limit=6";
            JsonObject root = Http.obj(Http.getJson(client, url, "User-Agent", Http.BROWSER_UA));
            return pickBestItunes(root, q);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Match queryDeezer(OkHttpClient client, String term, TrackQuery q) {
        try {
            String url = DEEZER_SEARCH + "?q=" + Http.enc(term) + "&limit=6";
            JsonObject root = Http.obj(Http.getJson(client, url, "User-Agent", Http.BROWSER_UA));
            return pickBestDeezer(root, q);
        } catch (Exception ignored) {
            return null;
        }
    }

    static Match pickBestItunes(JsonObject root, TrackQuery q) {
        if (root == null || !root.has("results") || !root.get("results").isJsonArray()) return null;
        JsonArray results = root.getAsJsonArray("results");
        Match best = null;
        for (JsonElement el : results) {
            JsonObject o = Http.obj(el);
            if (o == null) continue;
            long id = Http.num(o, "trackId");
            if (id <= 0) continue;
            String name = Http.str(o, "trackName");
            String artist = Http.str(o, "artistName");
            String album = cleanAlbum(Http.str(o, "collectionName"));
            long dur = Http.num(o, "trackTimeMillis");
            double s = q.score(name, artist, dur);
            if (s < MIN_MATCH_SCORE) continue;
            if (best == null || s > best.score) {
                best = new Match(name, album, dur, String.valueOf(id), s);
            }
        }
        return best;
    }

    static Match pickBestDeezer(JsonObject root, TrackQuery q) {
        if (root == null || !root.has("data") || !root.get("data").isJsonArray()) return null;
        JsonArray data = root.getAsJsonArray("data");
        Match best = null;
        for (JsonElement el : data) {
            JsonObject o = Http.obj(el);
            if (o == null) continue;
            String name = Http.str(o, "title");
            String artist = Http.str(Http.obj(o.get("artist")), "name");
            String album = cleanAlbum(Http.str(Http.obj(o.get("album")), "title"));
            long dur = Http.num(o, "duration") * 1000L;
            double s = q.score(name, artist, dur);
            if (s < MIN_MATCH_SCORE) continue;
            if (best == null || s > best.score) {
                best = new Match(name, album, dur, null, s);
            }
        }
        return best;
    }

    private static String cleanAlbum(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("(?i)\\s*-\\s*(?:Single|EP)$", "").trim();
    }
}
