package com.lyricsync.app.lyrics.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lyricsync.app.lyrics.model.LyricsData;
import com.lyricsync.app.lyrics.model.SyllableLyricsParser;
import com.lyricsync.app.lyrics.util.TrackMatcher;
import com.lyricsync.app.lyrics.util.TrackQuery;

import java.io.IOException;
import java.util.UUID;

import okhttp3.OkHttpClient;

/**
 * Musixmatch Desktop API provider: fetches word-by-word RichSync ({@link LyricsData.Type#SYLLABLE})
 * and line-synced subtitles ({@link LyricsData.Type#LINE}) using an anonymous cached desktop token.
 *
 * <p>Uses a single {@code macro.subtitles.get} round-trip to resolve track metadata + synced
 * subtitles, validates the matched track through the Rust {@link TrackMatcher} so Musixmatch's
 * fuzzy search never returns the wrong song, and upgrades to {@code track.richsync.get} when
 * RichSync syllable timing is available.
 */
public class MusixmatchProvider implements LyricsProvider {

    private static final String BASE = "https://apic-desktop.musixmatch.com/ws/1.1/";
    private static final String APP_ID = "web-desktop-app-v1.0";
    private static final long TOKEN_TTL_MS = 10 * 60 * 1000L;

    private static final Object TOKEN_LOCK = new Object();
    private static volatile String cachedToken;
    private static volatile String cachedGuid;
    private static volatile long tokenAt;

    private final OkHttpClient client;

    public MusixmatchProvider() {
        this(Http.CLIENT);
    }

    public MusixmatchProvider(OkHttpClient client) {
        this.client = client != null ? client : Http.CLIENT;
    }

    @Override
    public String getName() {
        return "Musixmatch";
    }

    @Override
    public LyricsData fetchLyrics(TrackQuery q) throws Exception {
        if (q == null || q.isEmpty() || !q.hasArtist()) return null;

        String token = getToken(false);
        if (token == null) return null;

        LyricsData fallback = null;
        int tried = 0;
        for (String title : q.titles()) {
            if (tried >= 2) break;
            tried++;

            StringBuilder url = new StringBuilder(BASE)
                    .append("macro.subtitles.get?app_id=").append(APP_ID)
                    .append("&usertoken=").append(Http.enc(token))
                    .append("&format=json&namespace=lyrics_richsynched&subtitle_format=lrc")
                    .append("&q_track=").append(Http.enc(title))
                    .append("&q_artist=").append(Http.enc(q.artist));
            if (!q.album.isEmpty()) url.append("&q_album=").append(Http.enc(q.album));
            if (q.durationMs > 0 && !q.fromVideo) {
                url.append("&q_duration=").append(Math.round(q.durationMs / 1000.0));
            }

            JsonObject root = get(url.toString());
            if (isAuthError(root)) {
                token = getToken(true);
                if (token == null) return fallback;
                continue;
            }
            MacroResult parsed = parseMacroResponse(root, q);
            if (parsed == null) continue;

            if (parsed.richSync != null && !parsed.richSync.isEmpty()) {
                return parsed.richSync;
            }
            if (parsed.hasRichSync && parsed.trackId > 0) {
                LyricsData rs = fetchRichSync(token, parsed.trackId);
                if (rs != null && !rs.isEmpty()) return rs;
            }
            if (parsed.subtitles != null && !parsed.subtitles.isEmpty() && fallback == null) {
                fallback = parsed.subtitles;
            }
        }
        return fallback;
    }

    private LyricsData fetchRichSync(String token, long trackId) {
        String url = BASE + "track.richsync.get?app_id=" + APP_ID
                + "&usertoken=" + Http.enc(token)
                + "&track_id=" + trackId
                + "&format=json";
        JsonObject root = get(url);
        return parseRichSyncResponse(root);
    }

    static final class MacroResult {
        final long trackId;
        final boolean hasRichSync;
        final LyricsData richSync;
        final LyricsData subtitles;

        MacroResult(long trackId, boolean hasRichSync, LyricsData richSync, LyricsData subtitles) {
            this.trackId = trackId;
            this.hasRichSync = hasRichSync;
            this.richSync = richSync;
            this.subtitles = subtitles;
        }
    }

    /** Package-private: parses {@code macro.subtitles.get} offline and validates via {@link TrackMatcher}. */
    static MacroResult parseMacroResponse(JsonObject root, TrackQuery q) {
        JsonObject body = messageBody(root);
        JsonObject calls = body == null ? null : Http.obj(body.get("macro_calls"));
        if (calls == null) return null;

        long trackId = 0;
        boolean hasRichSync = false;

        JsonObject trackBody = messageBody(Http.obj(calls.get("matcher.track.get")));
        JsonObject track = trackBody == null ? null : Http.obj(trackBody.get("track"));
        if (track != null) {
            trackId = Http.num(track, "track_id");
            hasRichSync = Http.num(track, "has_richsync") == 1;
            String mTitle = Http.str(track, "track_name");
            String mArtist = Http.str(track, "artist_name");
            long mDur = Http.num(track, "track_length") * 1000L;
            if (q != null && !mTitle.isEmpty()) {
                double score = q.score(mTitle, mArtist, mDur);
                if (score < TrackMatcher.MIN_SCORE) {
                    return null; // wrong song returned by Musixmatch
                }
            }
        }

        // Some macro responses include richsync directly under track.richsync.get
        LyricsData rich = parseRichSyncResponse(Http.obj(calls.get("track.richsync.get")));

        // Synced LRC subtitles
        LyricsData subs = null;
        JsonObject subBody = messageBody(Http.obj(calls.get("track.subtitles.get")));
        if (subBody != null && subBody.has("subtitle_list") && subBody.get("subtitle_list").isJsonArray()) {
            JsonArray list = subBody.getAsJsonArray("subtitle_list");
            for (JsonElement el : list) {
                JsonObject item = Http.obj(el);
                JsonObject sub = item == null ? null : Http.obj(item.get("subtitle"));
                String lrc = Http.str(sub, "subtitle_body");
                if (!lrc.trim().isEmpty()) {
                    LyricsData parsed = SyllableLyricsParser.parseLrc(lrc);
                    if (!parsed.isEmpty()) {
                        parsed.provider = "Musixmatch";
                        subs = parsed;
                        break;
                    }
                }
            }
        }

        if (trackId == 0 && rich == null && subs == null) return null;
        return new MacroResult(trackId, hasRichSync, rich, subs);
    }

    /** Package-private: parses {@code track.richsync.get} JSON into SYLLABLE {@link LyricsData}. */
    static LyricsData parseRichSyncResponse(JsonObject root) {
        JsonObject body = messageBody(root);
        JsonObject rich = body == null ? null : Http.obj(body.get("richsync"));
        String richBody = Http.str(rich, "richsync_body");
        if (richBody.trim().isEmpty()) return null;
        LyricsData parsed = SyllableLyricsParser.parseRichSync(richBody);
        if (parsed.isEmpty()) return null;
        parsed.provider = "Musixmatch";
        return parsed;
    }

    private String getToken(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        if (!forceRefresh && cachedToken != null && now - tokenAt < TOKEN_TTL_MS) {
            return cachedToken;
        }
        synchronized (TOKEN_LOCK) {
            now = System.currentTimeMillis();
            if (!forceRefresh && cachedToken != null && now - tokenAt < TOKEN_TTL_MS) {
                return cachedToken;
            }
            String guid = UUID.randomUUID().toString();
            String url = BASE + "token.get?app_id=" + APP_ID + "&t=" + now;
            JsonObject root = getWithGuid(url, guid);
            JsonObject body = messageBody(root);
            String tok = Http.str(body, "user_token");
            if (tok.isEmpty() || tok.startsWith("00000000") || tok.contains("UpgradeOnly")) {
                return null; // rate-limited or dummy token
            }
            cachedToken = tok;
            cachedGuid = guid;
            tokenAt = System.currentTimeMillis();
            return cachedToken;
        }
    }

    private static boolean isAuthError(JsonObject root) {
        JsonObject msg = root == null ? null : Http.obj(root.get("message"));
        JsonObject hdr = msg == null ? null : Http.obj(msg.get("header"));
        long code = Http.num(hdr, "status_code");
        return code == 401 || code == 403;
    }

    private static JsonObject messageBody(JsonObject root) {
        JsonObject msg = root == null ? null : Http.obj(root.get("message"));
        if (msg == null) return null;
        JsonObject hdr = Http.obj(msg.get("header"));
        if (hdr != null) {
            long code = Http.num(hdr, "status_code");
            if (code != 0 && code != 200) return null;
        }
        return Http.obj(msg.get("body"));
    }

    private JsonObject get(String url) {
        String guid = cachedGuid != null ? cachedGuid : UUID.randomUUID().toString();
        return getWithGuid(url, guid);
    }

    private JsonObject getWithGuid(String url, String guid) {
        try {
            return Http.obj(Http.getJson(client, url,
                    "User-Agent", Http.BROWSER_UA,
                    "Cookie", "x-mxm-token-guid=" + guid));
        } catch (IOException e) {
            return null;
        }
    }
}
