package com.lyricsync.app.ai.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.lyricsync.app.ai.auth.CodexAuth;
import com.lyricsync.app.ai.model.AiChatMessage;
import com.lyricsync.app.ai.tools.AiToolExecutor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import okhttp3.OkHttpClient;

/**
 * Streaming AI client for LyricSync (Lyra): dispatches to ChatGPT (Codex Responses API) or any
 * configured OpenAI-compatible provider (DeepSeek, OpenRouter, OpenAI, River, local Ollama…)
 * with up to {@link #MAX_TOOL_ITERATIONS} tool round-trips (Exa web search, web fetch, and
 * live lyric/player actions).
 */
public class AiApiClient {

    /** Tool round-trips per request: enough to look, edit and verify, bounded against loops. */
    public static final int MAX_TOOL_ITERATIONS = 8;

    /** Handle to an in-flight request. */
    public interface Cancellable {
        void cancel();

        boolean isCancelled();
    }

    public interface StreamListener {
        default void onDelta(String textDelta) {
            onChunk(textDelta);
        }

        default void onChunk(String text) {
        }

        default void onToolExecuting(String toolName, String queryOrUrl) {
        }

        default void onToolCompleted(String toolName, int resultsCount) {
        }

        /** {@code isError}: the tool failed; the model gets the error and carries on. */
        default void onToolCompleted(String toolName, int resultsCount, boolean isError) {
            onToolCompleted(toolName, resultsCount);
        }

        default void onComplete(String fullResponse, List<String> webSources) {
        }

        default void onComplete(String fullText, List<String> webSources, int promptTokens, int candidateTokens) {
            onComplete(fullText, webSources);
        }

        void onError(Exception error);
    }

    public interface CompletionCallback {
        void onComplete(String fullText, List<String> webSources, int promptTokens, int candidateTokens);

        void onError(Exception error);
    }

    /** A function call from the model; {@code rawPart} may carry wire metadata if needed. */
    public static class FunctionCall {
        public final String name;
        public final JsonObject args;
        public final String id;
        public final String thoughtSignature;
        public final JsonObject rawPart;

        public FunctionCall(String name, JsonObject args) {
            this(name, args, null, null, null);
        }

        public FunctionCall(String name, JsonObject args, String id, String thoughtSignature) {
            this(name, args, id, thoughtSignature, null);
        }

        public FunctionCall(String name, JsonObject args, String id, String thoughtSignature, JsonObject rawPart) {
            this.name = name != null ? name : "";
            this.args = args != null ? args : new JsonObject();
            this.id = id;
            this.thoughtSignature = thoughtSignature;
            this.rawPart = rawPart;
        }

        public String getName() {
            return name;
        }

        public JsonObject getArgs() {
            return args;
        }

        public String getId() {
            return id;
        }

        public String getThoughtSignature() {
            return thoughtSignature;
        }

        public JsonObject getRawPart() {
            return rawPart;
        }
    }

    final OkHttpClient httpClient;
    final AiToolExecutor toolExecutor;
    volatile LyricActionDelegate lyricActionDelegate;
    private volatile Supplier<AiProvider.Settings> providerSettings;
    private volatile CodexAuth codexAuth;

    public AiApiClient() {
        this(null, null);
    }

    public AiApiClient(OkHttpClient httpClient) {
        this(httpClient, null);
    }

    public AiApiClient(OkHttpClient httpClient, AiToolExecutor toolExecutor) {
        this.httpClient = httpClient != null ? httpClient : new OkHttpClient.Builder()
                .connectTimeout(60, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build();
        this.toolExecutor = toolExecutor != null ? toolExecutor : new AiToolExecutor(this.httpClient);
    }

    public void setLyricActionDelegate(LyricActionDelegate delegate) {
        this.lyricActionDelegate = delegate;
    }

    /** Supplies the active AI provider settings (OpenAI-compatible or ChatGPT Codex). */
    public void setProviderSettings(Supplier<AiProvider.Settings> settings) {
        providerSettings = settings;
        toolExecutor.setProviderSettings(settings);
    }

    /** ChatGPT sign-in used when the Codex provider is selected. */
    public void setCodexAuth(CodexAuth auth) {
        codexAuth = auth;
    }

    /** The active configured provider (OpenAI-compatible or Codex), or null when none is set up. */
    AiProvider.Settings activeProvider() {
        Supplier<AiProvider.Settings> s = providerSettings;
        AiProvider.Settings settings = s != null ? s.get() : null;
        return settings != null && settings.customReady() ? settings : null;
    }

    public boolean usesCustomProvider() {
        return activeProvider() != null;
    }

    /** True when a configured AI backend is ready (OpenAI-compatible profile or signed-in Codex). */
    public boolean isAuthenticated() {
        AiProvider.Settings active = activeProvider();
        if (active == null) return false;
        return !active.codex || (codexAuth != null && codexAuth.isSignedIn());
    }

    public static JsonArray buildToolDeclarations() {
        return buildToolDeclarations(true);
    }

    public static JsonArray buildToolDeclarations(boolean enableWebSearch) {
        return LyricTools.declarations(enableWebSearch);
    }

    public Cancellable generateContentStream(String model, List<AiChatMessage> history,
                                            String userPrompt, boolean enableTools, StreamListener listener) {
        List<AiChatMessage> messages = new ArrayList<>();
        if (history != null) messages.addAll(history);
        if (userPrompt != null && !userPrompt.trim().isEmpty()) messages.add(AiChatMessage.user(userPrompt.trim()));
        return generateContentStream(model, messages, enableTools, null, listener);
    }

    /** Streams a reply, running tools as the model asks for them. */
    public Cancellable generateContentStream(final String modelId, final List<AiChatMessage> messages,
                                            final boolean enableWebSearch, final String effortLevel,
                                            final StreamListener listener) {
        AiProvider.Settings active = activeProvider();
        if (active != null && active.codex) {
            CodexTurn t = new CodexTurn(this, this::codexToken, active, messages, enableWebSearch, listener);
            t.stream();
            return t;
        }
        if (active != null) {
            OpenAiTurn t = new OpenAiTurn(this, active, messages, enableWebSearch, listener);
            t.stream();
            return t;
        }
        if (listener != null) {
            listener.onError(new IOException("No AI provider configured. Set up ChatGPT (Codex) or an OpenAI-compatible provider in Settings → AI."));
        }
        return NOOP_CANCELLABLE;
    }

    private void codexToken(CodexTurn.TokenReady ready) {
        CodexAuth auth = codexAuth;
        if (auth == null || !auth.isSignedIn()) {
            ready.onError("Sign in with ChatGPT first (Settings → AI provider).");
            return;
        }
        auth.token(new CodexAuth.TokenCallback() {
            @Override
            public void onToken(String accessToken, String accountId) {
                ready.onToken(accessToken, accountId);
            }

            @Override
            public void onError(String message) {
                ready.onError(message);
            }
        });
    }

    /** Non-streaming convenience (batch translation/transliteration). */
    public Cancellable generateContent(String modelId, List<AiChatMessage> messages,
                                      boolean enableWebSearch, String effortLevel,
                                      final CompletionCallback callback) {
        return generateContentStream(modelId, messages, enableWebSearch, effortLevel, new StreamListener() {
            @Override
            public void onComplete(String fullText, List<String> webSources, int promptTokens, int candidateTokens) {
                if (callback != null) callback.onComplete(fullText, webSources, promptTokens, candidateTokens);
            }

            @Override
            public void onError(Exception error) {
                if (callback != null) callback.onError(error);
            }
        });
    }

    private static final Cancellable NOOP_CANCELLABLE = new Cancellable() {
        @Override
        public void cancel() {}

        @Override
        public boolean isCancelled() {
            return true;
        }
    };
}
