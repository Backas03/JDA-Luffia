package kr.kro.backas.music.lyrics.sync;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LineAlignClientTest {

    @Test
    void readsOnsetsInMillisecondsAndKeepsUnplacedLinesAsNull() throws Exception {
        String body = "{\"text\":\"\",\"lines\":["
                + "{\"index\":0,\"text\":\"a\",\"onset\":12.34,\"end\":15.0,\"confidence\":0.81},"
                + "{\"index\":1,\"text\":\"\",\"onset\":null,\"end\":null,\"confidence\":0.0},"
                + "{\"index\":2,\"text\":\"c\",\"onset\":20,\"end\":21.5}],"
                + "\"onsets\":[12.34,null,20]}";
        List<LineAlignClient.LineResult> results = LineAlignClient.parse(body, 3).lines();
        assertEquals(3, results.size());
        assertEquals(12_340L, results.get(0).onsetMs());
        assertEquals(0.81, results.get(0).confidence(), 1e-9);
        assertNull(results.get(1).onsetMs());
        assertEquals(20_000L, results.get(2).onsetMs());
        assertEquals(0.0, results.get(2).confidence(), 1e-9);
    }

    @Test
    void readsWhichHeadAlignedTheLyricsWithItsLanguageAndPhoneErrorRate() throws Exception {
        String body = "{\"text\":\"\",\"lines\":["
                + "{\"index\":0,\"text\":\"a\",\"onset\":1.5,\"end\":2.0,\"confidence\":0.12},"
                + "{\"index\":1,\"text\":\"b\",\"onset\":3.0,\"end\":4.0,\"confidence\":0.08}],"
                + "\"onsets\":[1.5,3.0],\"targets\":\"phone\",\"language\":\"ko\",\"phone_error_rate\":0.42}";
        LineAlignClient.Answer answer = LineAlignClient.parse(body, 2);
        assertEquals("phone", answer.targets());
        assertEquals("ko", answer.language());
        assertEquals(0.42, answer.phoneErrorRate(), 1e-9);
        assertEquals(1_500L, answer.lines().get(0).onsetMs());
        assertEquals(0.08, answer.lines().get(1).confidence(), 1e-9);
        LineAlignClient.Answer kana = LineAlignClient.parse(
                "{\"lines\":[{\"onset\":1.0,\"confidence\":0.5}],\"targets\":\"kana\",\"language\":\"ja\",\"phone_error_rate\":null}", 1);
        assertEquals("kana", kana.targets());
        assertEquals("ja", kana.language());
        assertNull(kana.phoneErrorRate());
    }

    @Test
    void failedWordRequestsDoNotStopTheUsualAlignment() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            LineAlignClient client = new LineAlignClient("http://127.0.0.1:" + server.getAddress().getPort(), 5);
            assertTrue(client.mayAnswerWords());
            assertThrows(AlignerUnreachableException.class, () -> client.alignWords(new byte[44], List.of("a")));
            assertTrue(client.isAvailable());
            assertFalse(client.mayAnswerWords());
            assertThrows(AlignerUnreachableException.class, () -> client.align(new byte[44], List.of("a")));
            assertFalse(client.isAvailable());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theUsualAlignmentWaitsLongerWhileAWordRequestIsRunning() throws Exception {
        LineAlignClient[] client = new LineAlignClient[1];
        Duration[] during = new Duration[1];
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            during[0] = client[0].limit(false);
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
        });
        server.start();
        try {
            client[0] = new LineAlignClient("http://127.0.0.1:" + server.getAddress().getPort(), 5);
            assertEquals(Duration.ofSeconds(5), client[0].limit(false));
            assertThrows(IOException.class, () -> client[0].alignWords(new byte[44], List.of("a")));
            assertEquals(LineAlignClient.WORDS_TIMEOUT.plusSeconds(5), during[0]);
            assertEquals(Duration.ofSeconds(5), client[0].limit(false));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aSongWithoutWordsDiffersFromAServerWithoutWordTimes() throws Exception {
        LineAlignClient.Answer silent = LineAlignClient.parse("{\"lines\":[{\"onset\":1.0,\"confidence\":0.5,\"words\":[]}]}", 1);
        assertTrue(silent.reportsWords());
        assertFalse(silent.hasWords());
        assertFalse(LineAlignClient.parse("{\"lines\":[{\"onset\":1.0,\"confidence\":0.5}]}", 1).reportsWords());
    }

    @Test
    void readsWordTimesWhenTheServerSendsThem() throws Exception {
        LineAlignClient.Answer answer = LineAlignClient.parse("{\"lines\":[{\"onset\":1.0,\"confidence\":0.5,\"words\":["
                + "{\"text\":\"The \",\"onset\":1.0,\"end\":1.25},{\"text\":\"night\",\"onset\":null,\"end\":null}]},"
                + "{\"onset\":null,\"confidence\":0.0,\"words\":[]}]}", 2);
        assertTrue(answer.hasWords());
        assertEquals(List.of(new LineAlignClient.WordResult("The ", 1_000L, 1_250L), new LineAlignClient.WordResult("night", null, null)),
                answer.lines().get(0).words());
        assertTrue(answer.lines().get(1).words().isEmpty());
        assertFalse(LineAlignClient.parse("{\"lines\":[{\"onset\":1.0,\"confidence\":0.5}]}", 1).hasWords());
    }

    @Test
    void anOldServerAnswerHasNoHeadLanguageOrPhoneErrorRate() throws Exception {
        LineAlignClient.Answer answer = LineAlignClient.parse("{\"text\":\"\",\"lines\":[{\"onset\":1.0,\"confidence\":0.5}],\"onsets\":[1.0]}", 1);
        assertNull(answer.targets());
        assertNull(answer.language());
        assertNull(answer.phoneErrorRate());
        assertEquals(1_000L, answer.lines().get(0).onsetMs());
    }

    @Test
    void nullHeadFieldsReadAsMissingButAMistypedTargetIsKeptAsItsJson() throws Exception {
        LineAlignClient.Answer nulls = LineAlignClient.parse(
                "{\"lines\":[{\"onset\":1.0}],\"targets\":null,\"language\":null,\"phone_error_rate\":null}", 1);
        assertNull(nulls.targets());
        assertNull(nulls.language());
        assertNull(nulls.phoneErrorRate());
        LineAlignClient.Answer mistyped = LineAlignClient.parse(
                "{\"lines\":[{\"onset\":1.0}],\"targets\":1,\"language\":[\"ko\"],\"phone_error_rate\":\"0.4\"}", 1);
        assertEquals("1", mistyped.targets());
        assertNull(mistyped.language());
        assertNull(mistyped.phoneErrorRate());
        assertEquals("[\"phone\"]", LineAlignClient.parse("{\"lines\":[{\"onset\":1.0}],\"targets\":[\"phone\"]}", 1).targets());
        assertEquals("{}", LineAlignClient.parse("{\"lines\":[{\"onset\":1.0}],\"targets\":{}}", 1).targets());
        assertEquals("", LineAlignClient.parse("{\"lines\":[{\"onset\":1.0}],\"targets\":\"\"}", 1).targets());
    }

    @Test
    void aBarePhoneErrorRateNanTokenIsAnIoError() {
        String body = "{\"lines\":[{\"onset\":1.0,\"confidence\":0.5}],\"targets\":\"phone\",\"language\":\"ko\",\"phone_error_rate\":NaN}";
        assertThrows(IOException.class, () -> LineAlignClient.parse(body, 1));
    }

    @Test
    void aLineCountMismatchOrBadJsonIsAnIoError() {
        String two = "{\"lines\":[{\"onset\":1.0},{\"onset\":2.0}]}";
        assertThrows(IOException.class, () -> LineAlignClient.parse(two, 3));
        assertThrows(IOException.class, () -> LineAlignClient.parse("{not json", 1));
        assertThrows(IOException.class, () -> LineAlignClient.parse("[]", 0));
        assertThrows(IOException.class, () -> LineAlignClient.parse("{\"text\":\"\"}", 1));
        String four = "{\"lines\":[{\"onset\":1.0},{\"onset\":2.0},{\"onset\":3.0},{\"onset\":4.0}]}";
        assertThrows(IOException.class, () -> LineAlignClient.parse(four, 3));
        assertThrows(IOException.class, () -> LineAlignClient.parse("<html><body>Bad Gateway</body></html>", 2));
    }

    @Test
    void malformedUrlsLeaveTheClientUnconfigured() {
        assertFalse(new LineAlignClient("localhost:8190", 60).isConfigured());
        assertFalse(new LineAlignClient("http://gpu 8190", 60).isConfigured());
        assertFalse(new LineAlignClient("ftp://gpu:8190", 60).isConfigured());
        assertFalse(new LineAlignClient("gpu", 60).isConfigured());
        assertTrue(new LineAlignClient("HTTPS://gpu.example", 60).isConfigured());
    }

    @Test
    void collapsesEveryLineBreakPythonWouldSplitOn() throws Exception {
        String breaks = "a" + (char) 0x2028 + "b" + (char) 0x0085 + "c" + (char) 0x000B + (char) 0x000C + "d"
                + (char) 0x001C + (char) 0x001D + (char) 0x001E + "e" + (char) 0x2029 + "f\r\ng";
        String text = new String(LineAlignClient.multipart("xyz", new byte[]{1}, List.of(breaks, "next"), false), StandardCharsets.UTF_8);
        assertTrue(text.contains("\r\n\r\na b c d e f g\nnext\r\n"));
    }

    @Test
    void emptyUrlDisablesTheClientAndABareHostGetsTheTranscriptionPath() {
        LineAlignClient off = new LineAlignClient("", 60);
        assertFalse(off.isConfigured());
        assertFalse(off.isAvailable());
        assertThrows(IOException.class, () -> off.align(new byte[0], List.of("a")));
        assertEquals("http://gpu:8190/v1/audio/transcriptions", new LineAlignClient("http://gpu:8190/", 60).url());
        assertEquals("http://gpu:8190/custom", new LineAlignClient("http://gpu:8190/custom", 60).url());
    }

    @Test
    void sendsTheLinesAsUtf8TextJoinedByNewlines() throws Exception {
        String text = new String(LineAlignClient.multipart("xyz", new byte[]{1}, List.of("夜に駆ける", "", "沈むように\n溶けてゆくように"), false),
                StandardCharsets.UTF_8);
        assertTrue(text.contains("name=\"response_format\"\r\n\r\njson\r\n"));
        assertTrue(text.contains("name=\"lyrics\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n夜に駆ける\n\n沈むように 溶けてゆくように\r\n"));
        assertTrue(text.endsWith("--xyz--\r\n"));
    }

    @Test
    void postsToTheServerAndReportsItsErrorMessage() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> received = new AtomicReference<>();
        server.createContext("/v1/audio/transcriptions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.set(request);
            boolean fail = request.contains("broken");
            boolean crash = request.contains("crash");
            byte[] body = (fail ? "{\"error\":{\"message\":\"audio too short\",\"type\":\"invalid_request_error\"}}"
                    : crash ? "{\"error\":{\"message\":\"out of memory\",\"type\":\"server_error\"}}"
                    : "{\"lines\":[{\"onset\":1.5,\"confidence\":0.9},{\"onset\":null}]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(fail ? 400 : crash ? 500 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            LineAlignClient client = new LineAlignClient("http://127.0.0.1:" + server.getAddress().getPort(), 10);
            List<LineAlignClient.LineResult> results = client.align(new byte[]{1, 2}, List.of("first", "second"));
            assertEquals(1_500L, results.get(0).onsetMs());
            assertNull(results.get(1).onsetMs());
            assertTrue(received.get().contains("first\nsecond"));
            assertTrue(client.isAvailable());
            assertTrue(client.succeededAt() > 0);
            IOException error = assertThrows(IOException.class, () -> client.align(new byte[]{1}, List.of("broken")));
            assertFalse(error instanceof AlignerUnreachableException);
            assertTrue(error.getMessage().contains("400"));
            assertTrue(error.getMessage().contains("audio too short"));
            assertTrue(client.isAvailable());
            assertThrows(IOException.class, () -> client.align(new byte[]{1}, List.of("one", "two", "three")));
            assertTrue(client.isAvailable());
            IOException down = assertThrows(AlignerUnreachableException.class, () -> client.align(new byte[]{1}, List.of("crash")));
            assertTrue(down.getMessage().contains("500"));
            assertFalse(client.isAvailable());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aBodyThatStallsAfterTheHeadersTimesOutAndBacksOff() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/audio/transcriptions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("{\"lines\":".getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        ExecutorService handlers = Executors.newCachedThreadPool();
        server.setExecutor(handlers);
        server.start();
        try {
            LineAlignClient client = new LineAlignClient("http://127.0.0.1:" + server.getAddress().getPort(), 1);
            long started = System.currentTimeMillis();
            assertThrows(AlignerUnreachableException.class, () -> client.align(new byte[]{1}, List.of("slow")));
            assertTrue(System.currentTimeMillis() - started < 4_000);
            assertFalse(client.isAvailable());
        } finally {
            server.stop(0);
            handlers.shutdownNow();
        }
    }
}
