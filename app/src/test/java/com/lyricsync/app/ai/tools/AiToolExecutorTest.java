package com.lyricsync.app.ai.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class AiToolExecutorTest {

    @Test
    public void blocksUnsafePrivateAndNonHttpUrls() {
        assertFalse(AiToolExecutor.isSafePublicUrl(null));
        assertFalse(AiToolExecutor.isSafePublicUrl(""));
        assertFalse(AiToolExecutor.isSafePublicUrl("file:///etc/passwd"));
        assertFalse(AiToolExecutor.isSafePublicUrl("javascript:alert(1)"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://localhost:8080/test"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://127.0.0.1/secret"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://169.254.169.254/latest/meta-data"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://10.0.0.1/internal"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://192.168.1.1/admin"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://[fe80::1]"));
        assertFalse(AiToolExecutor.isSafePublicUrl("http://[fc00::1]"));
    }

    @Test
    public void extractsReadableTextAndTitleFromHtml() {
        String html = "<html><head><title>Bohemian &amp; Rhapsody</title><style>body{color:red;}</style>"
                + "<script>alert('x');</script></head>"
                + "<body><h1>Song Meaning</h1><p>Line one &amp; two.</p></body></html>";
        assertEquals("Bohemian & Rhapsody", AiToolExecutor.extractTitle(html));
        String text = AiToolExecutor.extractReadableText(html);
        assertTrue(text.contains("Song Meaning"));
        assertTrue(text.contains("Line one & two."));
        assertFalse(text.contains("alert"));
        assertFalse(text.contains("color:red"));
    }

    @Test
    public void webSearchRequiresExaKey() throws Exception {
        AiToolExecutor executor = new AiToolExecutor();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<AiToolExecutor.ToolResult> res = new AtomicReference<>();
        executor.executeWebSearch("Powfu death bed", 3, result -> {
            res.set(result);
            latch.countDown();
        });
        assertTrue(latch.await(2, TimeUnit.SECONDS));
        assertTrue(res.get().isError);
        assertTrue(res.get().content.contains("Exa API key"));
    }
}
