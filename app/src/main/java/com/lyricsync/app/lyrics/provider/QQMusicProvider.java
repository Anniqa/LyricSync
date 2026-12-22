package com.lyricsync.app.lyrics.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lyricsync.app.lyrics.model.LyricsData;
import com.lyricsync.app.lyrics.model.LyricsFormat;
import com.lyricsync.app.lyrics.util.TrackMatcher;
import com.lyricsync.app.lyrics.util.TrackQuery;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import okhttp3.OkHttpClient;

/**
 * Direct QQ Music lyrics provider: searches QQ Music's catalogue and fetches QRC/LRC lyrics.
 *
 * <p>Strong on Mandopop, Cantopop, J-Pop, K-Pop, Anime OSTs, and Southeast Asian tracks.
 * Candidates are ranked with the Rust {@link TrackMatcher} (including Traditional↔Simplified
 * CJK and Katakana↔Hiragana folding) and parsed natively via {@link LyricsFormat}.
 */
public class QQMusicProvider implements LyricsProvider {

    private static final String SEARCH_URL = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp";
    private static final String LYRIC_URL = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg";
    private static final String REFERER = "https://y.qq.com/";

    private final OkHttpClient client;

    public QQMusicProvider() {
        this(Http.CLIENT);
    }

    public QQMusicProvider(OkHttpClient client) {
        this.client = client != null ? client : Http.CLIENT;
    }

    @Override
    public String getName() {
        return "QQ Music";
    }

    @Override
    public LyricsData fetchLyrics(TrackQuery q) throws Exception {
        if (q == null || q.isEmpty()) return null;

        List<Candidate> ranked = new ArrayList<>();
        int searched = 0;
        for (String title : q.titles()) {
            if (searched >= 2) break;
            searched++;
            String keyword = q.hasArtist() ? (q.artist + " " + title) : title;
            JsonObject resp = search(keyword);
            ranked.addAll(rankCandidates(resp, q));
            ranked.sort((a, b) -> Double.compare(b.score, a.score));
            if (!ranked.isEmpty() && ranked.get(0).score >= 0.85) break;
        }

        LyricsData fallback = null;
        Set<String> tried = new HashSet<>();
        for (Candidate c : ranked) {
            if (tried.size() >= 2) break;
            if (!tried.add(c.songMid)) continue;
            LyricsData l = fetchLyric(c.songMid);
            if (l == null || l.isEmpty()) continue;
            if (l.type == LyricsData.Type.SYLLABLE) return l;
            if (fallback == null || LyricsData.rankOf(l.type) > LyricsData.rankOf(fallback.type)) {
                fallback = l;
            }
        }
        return fallback;
    }

    static final class Candidate {
        final String songMid;
        final String name;
        final String singer;
        final long durationMs;
        final double score;

        Candidate(String songMid, String name, String singer, long durationMs, double score) {
            this.songMid = songMid;
            this.name = name;
            this.singer = singer;
            this.durationMs = durationMs;
            this.score = score;
        }
    }

    /** Package-private: ranks captured QQ Music search results using Rust {@link TrackMatcher}. */
    static List<Candidate> rankCandidates(JsonObject root, TrackQuery q) {
        List<Candidate> out = new ArrayList<>();
        JsonObject data = root == null ? null : Http.obj(root.get("data"));
        JsonObject song = data == null ? null : Http.obj(data.get("song"));
        JsonArray list = song != null && song.has("list") && song.get("list").isJsonArray()
                ? song.getAsJsonArray("list") : null;
        if (list == null) return out;

        for (JsonElement el : list) {
            JsonObject o = Http.obj(el);
            if (o == null) continue;
            String mid = Http.str(o, "songmid");
            if (mid.isEmpty()) continue;
            String name = Http.str(o, "songname");
            String singer = singers(o);
            long durMs = Http.num(o, "interval") * 1000L;
            double score = q.score(name, singer, durMs);
            if (score < TrackMatcher.MIN_SCORE) continue;
            out.add(new Candidate(mid, name, singer, durMs, score));
        }
        out.sort((a, b) -> Double.compare(b.score, a.score));
        return out;
    }

    private static String singers(JsonObject song) {
        if (!song.has("singer") || !song.get("singer").isJsonArray()) return "";
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : song.getAsJsonArray("singer")) {
            String n = Http.str(Http.obj(el), "name");
            if (!n.isEmpty()) sb.append(sb.length() > 0 ? ", " : "").append(n);
        }
        return sb.toString();
    }

    private JsonObject search(String keyword) {
        String url = SEARCH_URL + "?w=" + Http.enc(keyword) + "&format=json&n=8&p=1";
        try {
            return Http.obj(Http.getJson(client, url,
                    "User-Agent", Http.BROWSER_UA,
                    "Referer", REFERER));
        } catch (IOException e) {
            return null;
        }
    }

    private LyricsData fetchLyric(String songMid) {
        String url = LYRIC_URL + "?songmid=" + Http.enc(songMid) + "&format=json&nobase64=1";
        try {
            JsonObject root = Http.obj(Http.getJson(client, url,
                    "User-Agent", Http.BROWSER_UA,
                    "Referer", REFERER));
            return parseLyricResponse(root);
        } catch (IOException e) {
            return null;
        }
    }

    /** Package-private: parses QQ Music lyric response (plain or base64, QRC or LRC). */
    static LyricsData parseLyricResponse(JsonObject root) {
        if (root == null) return null;
        String raw = Http.str(root, "lyric");
        if (raw.trim().isEmpty()) return null;

        // Decode base64 if QQ ignored nobase64=1
        if (!raw.contains("[") && !raw.contains("<")) {
            try {
                raw = new String(Base64.getMimeDecoder().decode(raw), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
            }
        }
        raw = unescapeBasicHtml(raw);
        if (raw.trim().isEmpty()) return null;

        LyricsData l = LyricsFormat.parse(raw);
        if (l.isEmpty() || l.type == LyricsData.Type.STATIC) return null;
        l.provider = "QQ Music";
        return l;
    }

    private static String unescapeBasicHtml(String s) {
        if (s == null || !s.contains("&")) return s;
        return s.replace("&#32;", " ")
                .replace("&#10;", "\n")
                .replace("&#13;", "")
                .replace("&#38;", "&")
                .replace("&#39;", "'")
                .replace("&#40;", "(")
                .replace("&#41;", ")")
                .replace("&#45;", "-")
                .replace("&#58;", ":")
                .replace("&apos;", "'")
                .replace("&quot;", "\"")
                .replace("&amp;", "&");
    }
}
