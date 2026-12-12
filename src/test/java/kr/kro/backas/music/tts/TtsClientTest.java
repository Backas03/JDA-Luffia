package kr.kro.backas.music.tts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsClientTest {
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private String start(int status, byte[] body, int repeat, long stallMs, AtomicReference<String> received) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/audio/speech", exchange -> {
            if (received != null) received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(status, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < repeat; i++) {
                    out.write(body);
                    out.flush();
                }
                if (stallMs > 0) Thread.sleep(stallMs);
            } catch (IOException | InterruptedException e) {
                exchange.close();
            }
        });
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "tts-stub");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @Test
    void readsLittleEndianPcmAndSendsTheConfiguredVoice() throws Exception {
        AtomicReference<String> received = new AtomicReference<>();
        byte[] pcm = {0x01, 0x00, (byte) 0xFF, 0x7F, 0x00, (byte) 0x80, (byte) 0xFF, (byte) 0xFF};
        String url = start(200, pcm, 1, 0, received);
        TtsClient client = new TtsClient(url, "sohee", "Korean", Duration.ofSeconds(5));
        short[] samples = client.synthesize("안녕하세요", () -> false);
        assertArrayEquals(new short[]{1, Short.MAX_VALUE, Short.MIN_VALUE, -1}, samples);
        JsonNode body = new ObjectMapper().readTree(received.get());
        assertEquals("안녕하세요", body.get("input").asText());
        assertEquals("sohee", body.get("voice").asText());
        assertEquals("Korean", body.get("language").asText());
        assertEquals("pcm", body.get("response_format").asText());
        assertEquals(TtsTake.maxNewTokens("안녕하세요"), body.get("max_new_tokens").asInt());
        assertEquals(82, body.get("max_new_tokens").asInt());
    }

    @Test
    void nonOkStatusIsAnIOException() throws Exception {
        String url = start(500, "{\"error\":\"boom\"}".getBytes(StandardCharsets.UTF_8), 1, 0, null);
        TtsClient client = new TtsClient(url, "sohee", "Korean", Duration.ofSeconds(5));
        IOException error = assertThrows(IOException.class, () -> client.synthesize("안녕", () -> false));
        assertTrue(error.getMessage().contains("500"), error.getMessage());
    }

    @Test
    void unreachableServerIsAnIOException() throws Exception {
        String url = start(200, new byte[0], 0, 0, null);
        server.stop(0);
        server = null;
        TtsClient client = new TtsClient(url, "sohee", "Korean", Duration.ofSeconds(2));
        assertThrows(IOException.class, () -> client.synthesize("안녕", () -> false));
    }

    @Test
    void runawayGenerationIsCutAtTheCap() throws Exception {
        byte[] chunk = new byte[4800];
        String url = start(200, chunk, 1000, 0, null);
        TtsClient client = new TtsClient(url, "sohee", "Korean", Duration.ofSeconds(10), 24000);
        short[] samples = client.synthesize("ㅋㅋㅋ", () -> false);
        assertEquals(24000, samples.length, "상한까지만 읽고 끊어야 합니다");
    }

    @Test
    void stalledStreamTimesOut() throws Exception {
        String url = start(200, new byte[480], 1, 10_000, null);
        TtsClient client = new TtsClient(url, "sohee", "Korean", Duration.ofSeconds(1));
        long startedAt = System.nanoTime();
        assertThrows(IOException.class, () -> client.synthesize("안녕", () -> false));
        assertTrue(System.nanoTime() - startedAt < 5_000_000_000L, "제한 시간 뒤에 끊어야 합니다");
    }

    @Test
    void cancellationStopsReading() throws Exception {
        String url = start(200, new byte[4800], 100, 0, null);
        TtsClient client = new TtsClient(url, "sohee", "Korean", Duration.ofSeconds(5));
        assertThrows(IOException.class, () -> client.synthesize("안녕", () -> true));
    }

    @Test
    void registrationSendsTheTranscriptOnlyWhenThereIsOne() throws Exception {
        java.util.List<String> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/audio/voices", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] ok = "{\"name\":\"u1\",\"status\":\"registered\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(ok);
            }
        });
        server.start();
        TtsClient client = new TtsClient("http://127.0.0.1:" + server.getAddress().getPort(), "sohee", "Korean", Duration.ofSeconds(5));
        byte[] wav = {1, 2, 3};
        client.register("u1", wav, "안녕하세요 반갑습니다");
        client.register("u1", wav, null);
        JsonNode withText = new ObjectMapper().readTree(bodies.get(0));
        assertEquals("u1", withText.get("name").asText());
        assertEquals("AQID", withText.get("wav_b64").asText());
        assertEquals("안녕하세요 반갑습니다", withText.get("ref_text").asText());
        assertEquals(3, withText.size());
        JsonNode withoutText = new ObjectMapper().readTree(bodies.get(1));
        assertTrue(withoutText.get("ref_text") == null, "받아쓰기가 없으면 ref_text 를 보내지 않아야 합니다");
        assertEquals(2, withoutText.size());
    }
}
