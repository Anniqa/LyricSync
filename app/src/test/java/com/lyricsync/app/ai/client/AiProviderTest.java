package com.lyricsync.app.ai.client;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** What users paste as a base URL, which web search engine runs, and the /models scan. */
public class AiProviderTest {

    @Test
    public void baseUrlAcceptsWhatUsersPaste() {
        assertEquals("https://api.deepseek.com/v1", AiProvider.normalizeBaseUrl("api.deepseek.com"));
        assertEquals("https://api.river.ai/v1", AiProvider.normalizeBaseUrl(" https://api.river.ai/v1/ "));
        assertEquals("https://openrouter.ai/api/v1", AiProvider.normalizeBaseUrl("https://openrouter.ai/api/v1/chat/completions"));
        assertEquals("http://192.168.1.5:11434/v1", AiProvider.normalizeBaseUrl("http://192.168.1.5:11434"));
        assertEquals("https://api.example.com/openai/v1", AiProvider.normalizeBaseUrl("https://api.example.com/openai/v1/models"));
        assertEquals("", AiProvider.normalizeBaseUrl("not a url at all"));
        assertEquals("", AiProvider.normalizeBaseUrl(""));
    }

    @Test
    public void customProviderNeedsUrlAndModelButNotAKey() {
        assertTrue(new AiProvider.Settings(true, "localhost:11434", "", "llama3", "").customReady());
        assertFalse(new AiProvider.Settings(true, "api.deepseek.com", "sk", "", "").customReady());
        assertFalse(new AiProvider.Settings(false, "api.deepseek.com", "sk", "deepseek-chat", "").customReady());
    }

    @Test
    public void searchUsesExaWhenKeyPresent() {
        AiProvider.Settings none = new AiProvider.Settings(true, "x.ai", "", "m", "");
        AiProvider.Settings exa = new AiProvider.Settings(true, "x.ai", "", "m", "exa-key");
        assertEquals(AiProvider.ENGINE_EXA, AiProvider.searchEngine(exa));
        assertNull(AiProvider.searchEngine(none));
        assertNull(AiProvider.searchEngine(null));
    }

    @Test
    public void modelScanReadsOpenAiAndOtherShapes() {
        assertEquals(Arrays.asList("deepseek-ai/DeepSeek-V4.1-Flash", "moonshotai/Kimi-K3"), OpenAiModels.parse(
                "{\"object\":\"list\",\"data\":[{\"id\":\"moonshotai/Kimi-K3\",\"object\":\"model\"},"
                        + "{\"id\":\"deepseek-ai/DeepSeek-V4.1-Flash\",\"object\":\"model\"},{\"id\":\"moonshotai/Kimi-K3\"}]}"));
        assertEquals(Arrays.asList("a", "b"), OpenAiModels.parse("{\"models\":[{\"name\":\"b\"},{\"name\":\"a\"}]}"));
        assertEquals(Arrays.asList("x"), OpenAiModels.parse("[\"x\"]"));
        assertTrue(OpenAiModels.parse("<html>502</html>").isEmpty());
    }
}
