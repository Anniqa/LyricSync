package com.lyricsync.app.ai.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.lyricsync.app.ai.model.AiChatMessage;
import com.lyricsync.app.ai.tools.AiToolExecutor;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

/**
 * Shared test doubles and tool-loop verification for {@link AiApiClient} over OpenAI-compatible
 * and Codex streams.
 */
public class AiApiClientToolLoopTest {

    public static final class MultiTurnMockInterceptor implements Interceptor {
        private final List<String> bodies = new ArrayList<>();
        public final List<Request> recordedRequests = new ArrayList<>();
        public final List<String> recordedRequestBodies = new ArrayList<>();
        private int idx;

        public void enqueueSseResponse(String sseBody) {
            bodies.add(sseBody);
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            Request req = chain.request();
            recordedRequests.add(req);
            String captured = "";
            if (req.body() != null) {
                Buffer buf = new Buffer();
                req.body().writeTo(buf);
                captured = buf.readUtf8();
            }
            recordedRequestBodies.add(captured);
            String resp = idx < bodies.size() ? bodies.get(idx++) : "data: [DONE]\n\n";
            return new Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ResponseBody.create(MediaType.parse("text/event-stream; charset=utf-8"), resp))
                    .build();
        }
    }

    public static final class FakeToolExecutor extends AiToolExecutor {
        public FakeToolExecutor() {
            super(null);
        }

        @Override
        public AiApiClient.Cancellable executeWebSearch(String query, int maxResults, ToolCallback callback) {
            if (callback != null) {
                callback.onResult(new ToolResult(false, "{\"results\":[{\"title\":\"Mock\",\"url\":\"https://example.com\"}]}",
                        Collections.singletonList(new SourceItem("Mock", "https://example.com"))));
            }
            return new ToolCancellable();
        }
    }

    public static final class RecordingDelegate implements LyricActionDelegate {
        private final List<String> calls;

        public RecordingDelegate(List<String> calls) {
            this.calls = calls;
        }

        @Override public void getState(ActionCallback cb) { calls.add("state"); cb.onSuccess("{}"); }

        @Override public void readLyrics(int from, int to, boolean words, ActionCallback cb) {
            calls.add("read:" + from + ":" + to + ":" + words);
            cb.onSuccess("{\"lines\":[{\"line\":0,\"text\":\"I love\",\"words\":[\"I\",\"love\"]}]}");
        }

        @Override public void editLyrics(JsonArray ops, ActionCallback cb) { calls.add("edit:" + ops.size()); cb.onSuccess("ok"); }

        @Override public void undoEdit(boolean all, ActionCallback cb) { calls.add("undo:" + all); cb.onSuccess("ok"); }

        @Override public void translateLyrics(String lang, ActionCallback cb) { calls.add("translate:" + lang); cb.onSuccess("ok"); }

        @Override public void transliterateLyrics(String mode, boolean original, ActionCallback cb) {
            calls.add("translit:" + mode + ":" + original);
            cb.onSuccess("ok");
        }

        @Override public void setDisplay(Display d, ActionCallback cb) {
            calls.add("display:romaji=" + d.romaji + ",original=" + d.originalScript);
            cb.onSuccess("ok");
        }

        @Override public void controlPlayback(String action, int line, long pos, ActionCallback cb) {
            calls.add("playback:" + action + ":" + line);
            cb.onSuccess("ok");
        }

        @Override public void findLyrics(String action, String title, String artist, int index, String text, ActionCallback cb) {
            calls.add("lyrics:" + action + ":" + title + ":" + index);
            cb.onSuccess("ok");
        }
    }

    @Test
    public void unconfiguredClientReportsNotAuthenticatedAndErrorsCleanly() throws Exception {
        AiApiClient client = new AiApiClient();
        assertFalse(client.isAuthenticated());
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Exception> err = new AtomicReference<>();
        client.generateContentStream("", Collections.singletonList(AiChatMessage.user("hi")),
                false, null, new AiApiClient.StreamListener() {
                    @Override public void onError(Exception error) {
                        err.set(error);
                        latch.countDown();
                    }
                });
        assertTrue(latch.await(2, TimeUnit.SECONDS));
        assertTrue(err.get().getMessage().contains("No AI provider configured"));
    }

    @Test
    public void customOpenAiProviderIsAuthenticated() {
        AiApiClient client = new AiApiClient();
        client.setProviderSettings(() -> new AiProvider.Settings(true, "https://api.deepseek.com/v1", "sk-test", "deepseek-chat", ""));
        assertTrue(client.isAuthenticated());
        assertEquals(true, client.usesCustomProvider());
    }
}
