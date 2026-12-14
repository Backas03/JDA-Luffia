package kr.kro.backas.music.lyrics.sync;

import com.sun.net.httpserver.HttpServer;
import kr.kro.backas.music.lyrics.LyricLine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricsConverterFinalPassTest {

    private static final List<String> LINES = List.of("first line", "second line", "third line", "fourth line", "fifth line");
    private static final byte[] WAV = LeadingQuietTest.wav(8, 0.3);
    private static final long AUDIO_MS = 8_000;
    private static final Optional<LyricsTimestamper.Result> ASR = Optional.of(new LyricsTimestamper.Result(
            List.of(new LyricLine(500, "first line"), new LyricLine(3_000, "second line"), new LyricLine(4_000, "third line"),
                    new LyricLine(5_000, "fourth line"), new LyricLine(6_000, "fifth line")), 2, 5));

    private final List<HttpServer> servers = new ArrayList<>();
    private final AtomicInteger hits = new AtomicInteger();

    @AfterEach
    void stopServers() {
        for (HttpServer server : servers) server.stop(0);
    }

    private LineAlignClient serve(int status, String body) throws Exception {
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
        return new LineAlignClient("http://127.0.0.1:" + server.getAddress().getPort(), 10);
    }

    private static String answer(double confidence) {
        StringBuilder lines = new StringBuilder();
        double[] onsets = {1.0, 2.2, 3.4, 4.6, 5.8};
        for (double onset : onsets) {
            if (!lines.isEmpty()) lines.append(',');
            lines.append("{\"onset\":").append(onset).append(",\"confidence\":").append(confidence).append('}');
        }
        return "{\"text\":\"\",\"lines\":[" + lines + "]}";
    }

    private static List<Long> sungTimes(LyricsTimestamper.Result result) {
        return result.lines().stream().filter(line -> !line.text().isBlank()).map(LyricLine::timeMs).toList();
    }

    @Test
    void aConfidentAlignerAnswerReplacesTheAsrResult() throws Exception {
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, answer(0.5)), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER, decided.source());
        assertEquals(List.of(1_000L, 2_200L, 3_400L, 4_600L, 5_800L), sungTimes(decided.result().orElseThrow()));
        assertEquals(5, decided.result().get().matched());
    }

    @Test
    void aConfidentAlignerAnswerIsUsedEvenWhenAsrFoundNothing() throws Exception {
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(Optional.empty(), serve(200, answer(0.5)), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER, decided.source());
        assertTrue(decided.result().isPresent());
    }

    @Test
    void aRejectedAlignerAnswerKeepsTheAsrResult() throws Exception {
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, answer(0.05)), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
        assertTrue(decided.note().contains("rejected"));
    }

    @Test
    void anUnconfiguredAlignerKeepsTheAsrResult() {
        assertEquals(AiLyricsStore.SOURCE_ASR, LyricsConverter.finalPass(ASR, null, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS).source());
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, new LineAlignClient("", 60), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
    }

    @Test
    void anAlignerServerErrorMarksTheResultAsMadeWhileTheAlignerWasDownAndBacksOff() throws Exception {
        LineAlignClient aligner = serve(500, "{\"error\":{\"message\":\"boom\"}}");
        LyricsConverter.FinalPass failed = LyricsConverter.finalPass(ASR, aligner, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER_DOWN, failed.source());
        assertSame(ASR, failed.result());
        LyricsConverter.FinalPass backedOff = LyricsConverter.finalPass(ASR, aligner, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER_DOWN, backedOff.source());
        assertSame(ASR, backedOff.result());
        assertEquals(1, hits.get());
    }

    @Test
    void aRequestTheAlignerRefusesKeepsAsrWithoutMarkingItDown() throws Exception {
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(400, "{\"error\":{\"message\":\"bad\"}}"), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
    }

    @Test
    void anAlignerThatBreaksKeepsAsrWithoutMarkingItDown() {
        LineAlignClient aligner = new LineAlignClient("http://127.0.0.1:1", 10) {
            @Override
            public List<LineResult> align(byte[] wav, List<String> lines) {
                throw new IllegalStateException("unexpected");
            }
        };
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, aligner, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
    }

    @Test
    void aRefusedConnectionMarksTheResultAsMadeWhileTheAlignerWasDown() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        LineAlignClient aligner = new LineAlignClient("http://127.0.0.1:" + port, 10);
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, aligner, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER_DOWN, decided.source());
        assertSame(ASR, decided.result());
    }
}
