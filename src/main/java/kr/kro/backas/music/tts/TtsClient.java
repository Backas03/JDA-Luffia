package kr.kro.backas.music.tts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class TtsClient implements VoiceCloning.VoiceServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final int MAX_SECONDS = 30;
    private static final int ERROR_BODY_LIMIT = 300;
    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "tts-deadline");
        thread.setDaemon(true);
        return thread;
    });

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final URI speech;
    private final String base;
    private final String voice;
    private final String language;
    private final Duration timeout;
    private final int maxSamples;

    public TtsClient(String baseUrl, String voice, String language, Duration timeout) {
        this(baseUrl, voice, language, timeout, MAX_SECONDS * TtsAudio.SOURCE_RATE);
    }

    TtsClient(String baseUrl, String voice, String language, Duration timeout, int maxSamples) {
        String base = baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        this.base = base;
        this.speech = URI.create(base + "/v1/audio/speech");
        this.voice = voice;
        this.language = language;
        this.timeout = timeout;
        this.maxSamples = maxSamples;
    }

    public short[] synthesize(String text, BooleanSupplier cancelled) throws IOException {
        return synthesize(text, voice, cancelled);
    }

    @Override
    public void register(String name, byte[] wav, @Nullable String transcript) throws IOException {
        ObjectNode body = MAPPER.createObjectNode()
                .put("name", name)
                .put("wav_b64", Base64.getEncoder().encodeToString(wav));
        if (transcript != null && !transcript.isBlank()) body.put("ref_text", transcript);
        send(HttpRequest.newBuilder(URI.create(base + "/v1/audio/voices"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                .build());
    }

    @Override
    public void delete(String name) throws IOException {
        send(HttpRequest.newBuilder(URI.create(base + "/v1/audio/voices/" + URLEncoder.encode(name, StandardCharsets.UTF_8)))
                .timeout(timeout)
                .DELETE()
                .build());
    }

    private void send(HttpRequest request) throws IOException {
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("TTS 요청이 중단되었습니다");
        }
        if (response.statusCode() != 200) {
            String error = response.body() == null ? "" : response.body().strip();
            throw new TtsHttpException(response.statusCode(), error.length() > ERROR_BODY_LIMIT ? error.substring(0, ERROR_BODY_LIMIT) : error);
        }
    }

    public short[] synthesize(String text, String voiceName, BooleanSupplier cancelled) throws IOException {
        ObjectNode body = MAPPER.createObjectNode()
                .put("input", text)
                .put("voice", voiceName)
                .put("language", language)
                .put("response_format", "pcm")
                .put("max_new_tokens", TtsTake.maxNewTokens(text));
        HttpRequest request = HttpRequest.newBuilder(speech)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        long startedAt = System.nanoTime();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("TTS 요청이 중단되었습니다");
        }
        AtomicBoolean timedOut = new AtomicBoolean();
        long remaining = Math.max(1, timeout.toNanos() - (System.nanoTime() - startedAt));
        try (InputStream in = response.body()) {
            ScheduledFuture<?> deadline = DEADLINES.schedule(() -> {
                timedOut.set(true);
                closeQuietly(in);
            }, remaining, TimeUnit.NANOSECONDS);
            try {
                if (response.statusCode() != 200) {
                    String error = new String(in.readNBytes(ERROR_BODY_LIMIT), StandardCharsets.UTF_8).strip();
                    throw new TtsHttpException(response.statusCode(), error);
                }
                byte[] pcm = read(in, cancelled);
                if (timedOut.get()) throw new HttpTimeoutException("TTS 응답이 " + timeout.toSeconds() + "초 안에 끝나지 않았습니다");
                return toSamples(pcm);
            } catch (IOException e) {
                if (timedOut.get() && !(e instanceof HttpTimeoutException)) {
                    throw new HttpTimeoutException("TTS 응답이 " + timeout.toSeconds() + "초 안에 끝나지 않았습니다");
                }
                throw e;
            } finally {
                deadline.cancel(false);
            }
        }
    }

    private byte[] read(InputStream in, BooleanSupplier cancelled) throws IOException {
        int limit = maxSamples * Short.BYTES;
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 64 * 1024));
        byte[] buffer = new byte[8192];
        while (out.size() < limit) {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("TTS 합성이 취소되었습니다");
            int read = in.read(buffer, 0, Math.min(buffer.length, limit - out.size()));
            if (read < 0) return out.toByteArray();
            out.write(buffer, 0, read);
        }
        LOGGER.info("TTS 음성이 {}초를 넘어 잘랐습니다", maxSamples / TtsAudio.SOURCE_RATE);
        return out.toByteArray();
    }

    static short[] toSamples(byte[] pcm) {
        short[] samples = new short[pcm.length / 2];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (short) ((pcm[2 * i] & 0xFF) | (pcm[2 * i + 1] << 8));
        }
        return samples;
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException e) {
            LOGGER.debug("TTS 응답 스트림을 닫지 못했습니다", e);
        }
    }
}
