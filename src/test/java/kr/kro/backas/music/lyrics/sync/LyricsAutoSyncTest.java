package kr.kro.backas.music.lyrics.sync;

import com.sun.net.httpserver.HttpServer;
import kr.kro.backas.music.cache.DiskCache;
import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.Lyrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricsAutoSyncTest {

    private static final String ID = "track-id";
    private static final long CAPTURED_MS = 90_000;
    private static final Lyrics LYRICS = new Lyrics("t", "a", null, List.of(
            new LyricLine(10_000, "first line"),
            new LyricLine(20_000, "second line"),
            new LyricLine(30_000, "third line"),
            new LyricLine(40_000, "fourth line"),
            new LyricLine(50_000, "fifth line")), false);

    @TempDir
    Path tempDir;

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        for (HttpServer server : servers) server.stop(0);
    }

    private String serve(int status, String body, AtomicInteger hits) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/audio/transcriptions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            hits.incrementAndGet();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static String onsets(double... seconds) {
        StringBuilder lines = new StringBuilder();
        for (double second : seconds) {
            if (!lines.isEmpty()) lines.append(',');
            lines.append("{\"onset\":").append(second).append(",\"confidence\":0.8}");
        }
        return "{\"text\":\"\",\"lines\":[" + lines + "]}";
    }

    private static ScratchCapture.Captured captured() {
        return new ScratchCapture.Captured(LeadingQuietTest.wav(3, 0.3), CAPTURED_MS);
    }

    private LyricsOffsets store() {
        return new LyricsOffsets(new DiskCache(tempDir));
    }

    @Test
    void preciseSuccessStoresTheResolvedOffsetWithoutFallingBack() throws Exception {
        AtomicInteger alignerHits = new AtomicInteger();
        AtomicInteger asrHits = new AtomicInteger();
        LineAlignClient aligner = new LineAlignClient(serve(200, onsets(12.0, 22.01, 31.99, 42.0, 52.0), alignerHits), 10);
        AsrClient asr = new AsrClient(serve(200, "{\"words\":[]}", asrHits));
        LyricsOffsets store = store();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        LyricsAutoSync.Result result = LyricsAutoSync.run(ID, "t", captured(), asr, aligner, LYRICS, store, fellBack, System.currentTimeMillis());
        assertTrue(result.precise());
        assertEquals(-2_000, result.alignment().orElseThrow().offsetMs());
        assertFalse(fellBack.isDone());
        assertEquals(1, alignerHits.get());
        assertEquals(0, asrHits.get());
        LyricsOffsets.Entry entry = store.get(ID);
        assertNotNull(entry);
        assertEquals(LyricsOffsets.SOURCE_PRECISE, entry.source());
        assertEquals(-2_000, entry.offsetMs());
    }

    @Test
    void aWindowTakenLaterInTheSongCountsLyricTimesFromItsStart() throws Exception {
        Lyrics lateStart = new Lyrics("t", "a", null, List.of(
                new LyricLine(59_380, "first line"),
                new LyricLine(66_930, "second line"),
                new LyricLine(74_320, "third line"),
                new LyricLine(81_780, "fourth line"),
                new LyricLine(140_000, "past the window")), false);
        AtomicInteger alignerHits = new AtomicInteger();
        LineAlignClient aligner = new LineAlignClient(serve(200, onsets(16.5, 24.05, 31.44, 38.9), alignerHits), 10);
        ScratchCapture.Captured window = new ScratchCapture.Captured(LeadingQuietTest.wav(3, 0.3), CAPTURED_MS, 44_380);
        LyricsOffsets store = store();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        LyricsAutoSync.Result result = LyricsAutoSync.run(ID, "t", window, null, aligner, lateStart, store, fellBack, System.currentTimeMillis());
        assertTrue(result.precise());
        assertEquals(-1_500, result.alignment().orElseThrow().offsetMs());
        assertEquals(1, alignerHits.get());
        assertEquals(-1_500, store.get(ID).offsetMs());
    }

    @Test
    void anAlignerServerErrorFallsBackToTheAsrPath() throws Exception {
        AtomicInteger asrHits = new AtomicInteger();
        LineAlignClient aligner = new LineAlignClient(serve(500, "{\"error\":{\"message\":\"boom\"}}", new AtomicInteger()), 10);
        AsrClient asr = new AsrClient(serve(200, "{\"words\":[]}", asrHits));
        LyricsOffsets store = store();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        LyricsAutoSync.Result result = LyricsAutoSync.run(ID, "t", captured(), asr, aligner, LYRICS, store, fellBack, System.currentTimeMillis());
        assertTrue(fellBack.isDone());
        assertEquals(1, asrHits.get());
        assertFalse(result.precise());
        assertTrue(result.alignment().isEmpty());
        assertEquals(LyricsOffsets.SOURCE_NONE, store.get(ID).source());
    }

    @Test
    void anAlignerThatBreaksUnexpectedlyFallsBackToTheAsrPath() throws Exception {
        AtomicInteger asrHits = new AtomicInteger();
        LineAlignClient aligner = new LineAlignClient("http://127.0.0.1:1", 10) {
            @Override
            public List<LineResult> align(byte[] wav, List<String> lines) {
                throw new IllegalStateException("unexpected");
            }
        };
        AsrClient asr = new AsrClient(serve(200, "{\"words\":[]}", asrHits));
        LyricsOffsets store = store();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        LyricsAutoSync.Result result = LyricsAutoSync.run(ID, "t", captured(), asr, aligner, LYRICS, store, fellBack, System.currentTimeMillis());
        assertTrue(fellBack.isDone());
        assertEquals(1, asrHits.get());
        assertFalse(result.precise());
        assertEquals(LyricsOffsets.SOURCE_NONE, store.get(ID).source());
    }

    @Test
    void noAgreementWithoutAsrStoresNoMatch() throws Exception {
        LineAlignClient aligner = new LineAlignClient(serve(200, onsets(11.0, 23.0, 35.0, 47.0, 59.0), new AtomicInteger()), 10);
        LyricsOffsets store = store();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        LyricsAutoSync.Result result = LyricsAutoSync.run(ID, "t", captured(), null, aligner, LYRICS, store, fellBack, System.currentTimeMillis());
        assertSame(LyricsAutoSync.Result.NONE, result);
        assertFalse(fellBack.isDone());
        assertEquals(LyricsOffsets.SOURCE_NONE, store.get(ID).source());
    }

    @Test
    void anAlignerFailureWithoutAsrFailsTheJobAndStoresNothing() throws Exception {
        LineAlignClient aligner = new LineAlignClient(serve(500, "{\"error\":{\"message\":\"boom\"}}", new AtomicInteger()), 10);
        LyricsOffsets store = store();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        assertThrows(UncheckedIOException.class,
                () -> LyricsAutoSync.run(ID, "t", captured(), null, aligner, LYRICS, store, fellBack, System.currentTimeMillis()));
        assertFalse(fellBack.isDone());
        assertNull(store.get(ID));
    }
}
