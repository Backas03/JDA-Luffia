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
        return answer(confidence, "");
    }

    private static String answer(double confidence, String heads) {
        StringBuilder lines = new StringBuilder();
        double[] onsets = {1.0, 2.2, 3.4, 4.6, 5.8};
        for (double onset : onsets) {
            if (!lines.isEmpty()) lines.append(',');
            lines.append("{\"onset\":").append(onset).append(",\"confidence\":").append(confidence).append('}');
        }
        return "{\"text\":\"\",\"lines\":[" + lines + "]" + heads + "}";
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
    void aPhoneAnswerWithALowPhoneErrorRateReplacesTheAsrResultDespiteLowConfidence() throws Exception {
        String body = answer(0.05, ",\"targets\":\"phone\",\"language\":\"ko\",\"phone_error_rate\":0.6");
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, body), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER, decided.source());
        assertEquals(List.of(1_000L, 2_200L, 3_400L, 4_600L, 5_800L), sungTimes(decided.result().orElseThrow()));
        assertTrue(decided.note().startsWith("source aligner, "
                + String.format("phone error rate %.2f, median confidence %.2f", 0.6, 0.05) + ", aligner "));
        assertTrue(decided.note().endsWith("ms, targets phone, language ko"));
    }

    @Test
    void aPhoneAnswerWithAHighPhoneErrorRateKeepsTheAsrResultDespiteHighConfidence() throws Exception {
        String body = answer(0.9, ",\"targets\":\"phone\",\"language\":\"en\",\"phone_error_rate\":0.72");
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, body), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
        assertTrue(decided.note().startsWith("source asr, aligner rejected: phone error rate " + String.format("%.2f", 0.72) + " is too high, "
                + String.format("phone error rate %.2f, median confidence %.2f", 0.72, 0.9) + ", aligner "));
        assertTrue(decided.note().endsWith("ms, targets phone, language en"));
    }

    @Test
    void aPhoneAnswerWithoutAPhoneErrorRateKeepsTheAsrResultAndSaysSoOnce() throws Exception {
        String body = answer(0.9, ",\"targets\":\"phone\",\"language\":\"ko\",\"phone_error_rate\":null");
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, body), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
        String note = decided.note();
        assertTrue(note.startsWith("source asr, aligner rejected: a non-kana answer came without a phone error rate, "
                + String.format("median confidence %.2f", 0.9) + ", aligner "));
        assertEquals(note.indexOf("phone error rate"), note.lastIndexOf("phone error rate"));
        assertTrue(note.endsWith("ms, targets phone, language ko"));
    }

    @Test
    void aBareNanPhoneErrorRateKeepsTheAsrResultWithoutMarkingTheAlignerDown() throws Exception {
        LineAlignClient aligner = serve(200, answer(0.9, ",\"targets\":\"phone\",\"language\":\"ko\",\"phone_error_rate\":NaN"));
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, aligner, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ASR, decided.source());
        assertSame(ASR, decided.result());
        assertTrue(decided.note().startsWith("source asr, aligner failed: "));
        assertTrue(aligner.isAvailable());
        assertEquals(AiLyricsStore.SOURCE_ASR, LyricsConverter.finalPass(ASR, aligner, LINES, WAV, VocalActivity.of(WAV), AUDIO_MS).source());
        assertEquals(2, hits.get());
    }

    @Test
    void theHeadAndLanguageAreLoggedWithoutControlCharactersAndCutShort() throws Exception {
        String head = "pho\\nne\\u0007\\r" + "x".repeat(30);
        String body = answer(0.05, ",\"targets\":\"" + head + "\",\"language\":\"k\\to\\u0085\",\"phone_error_rate\":0.3");
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, body), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER, decided.source());
        assertTrue(decided.note().endsWith("ms, targets phone" + "x".repeat(15) + ", language ko"));
        assertTrue(decided.note().codePoints().noneMatch(Character::isISOControl));
        assertEquals("가나다라마바사아자차카타파하가나다라마바", LyricsConverter.loggable("가나다라마바사아자차카타파하가나다라마바사아"));
        assertEquals("🎵".repeat(20), LyricsConverter.loggable("🎵".repeat(25)));
        assertEquals("short", LyricsConverter.loggable("short"));
    }

    @Test
    void aKanaAnswerIsStillJudgedByItsMedianConfidence() throws Exception {
        String body = answer(0.5, ",\"targets\":\"kana\",\"language\":\"ja\",\"phone_error_rate\":0.9");
        LyricsConverter.FinalPass decided = LyricsConverter.finalPass(ASR, serve(200, body), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertEquals(AiLyricsStore.SOURCE_ALIGNER, decided.source());
        assertTrue(decided.note().startsWith("source aligner, "
                + String.format("median confidence %.2f, phone error rate %.2f", 0.5, 0.9) + ", aligner "));
        assertTrue(decided.note().endsWith("ms, targets kana, language ja"));
        LyricsConverter.FinalPass old = LyricsConverter.finalPass(ASR, serve(200, answer(0.5)), LINES, WAV, VocalActivity.of(WAV), AUDIO_MS);
        assertTrue(old.note().startsWith("source aligner, " + String.format("median confidence %.2f", 0.5) + ", aligner "));
        assertTrue(old.note().endsWith("ms"));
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
            public Answer alignDetailed(byte[] wav, List<String> lines) {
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
