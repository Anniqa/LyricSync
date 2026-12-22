package com.lyricsync.app.ai.client;

import android.content.Context;
import android.content.SharedPreferences;

import com.lyricsync.app.ai.auth.CodexAuth;

/** Builds an AI client wired to the active provider profile (OpenAI-compatible or ChatGPT Codex). */
public final class AiClients {
    private AiClients() {}

    public static AiApiClient forApp(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences("lyricsync", Context.MODE_PRIVATE);
        AiApiClient client = new AiApiClient();
        client.setProviderSettings(() -> AiProvider.read(prefs));
        client.setCodexAuth(CodexAuth.get(app));
        return client;
    }
}
