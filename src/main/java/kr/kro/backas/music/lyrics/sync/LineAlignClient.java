package kr.kro.backas.music.lyrics.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.kro.backas.config.LuffiaConfig;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class LineAlignClient {

    public record WordResult(String text, @Nullable Long onsetMs, @Nullable Long endMs) {
    }

    public record LineResult(@Nullable Long onsetMs, double confidence, List<WordResult> words) {

        public LineResult(@Nullable Long onsetMs, double confidence) {
            this(onsetMs, confidence, List.of());
        }
    }

    public record Answer(List<LineResult> lines, @Nullable String targets, @Nullable String language, @Nullable Double phoneErrorRate,
                         boolean reportsWords) {

        public Answer(List<LineResult> lines, @Nullable String targets, @Nullable String language, @Nullable Double phoneErrorRate) {
            this(lines, targets, language, phoneErrorRate, false);
        }

        public boolean hasWords() {
            return lines.stream().anyMatch(line -> !line.words().isEmpty());
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(LineAlignClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    static final int DEFAULT_TIMEOUT_SECONDS = 60;
    static final long WORDLESS_RETRY_MS = 3_600_000;
    static final Duration WORDS_TIMEOUT = Duration.ofSeconds(180);
    private static final String LINE_BREAKS = "[\\r\\n\\u000B\\u000C\\u001C\\u001D\\u001E\\u0085\\u2028\\u2029]+";

    @Nullable
    private final String url;
    private final Duration timeout;
    private volatile long failedAt;
    private volatile long succeededAt;
    private volatile long wordlessAt;
    private volatile long wordsFailedAt;
    private final AtomicInteger wordRequests = new AtomicInteger();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();

    public LineAlignClient(@Nullable String url, int timeoutSeconds) {
        this.url = endpoint(url);
        this.timeout = Duration.ofSeconds(timeoutSeconds <= 0 ? DEFAULT_TIMEOUT_SECONDS : timeoutSeconds);
    }

    @Nullable
    static String endpoint(@Nullable String url) {
        String base = url == null ? "" : url.trim().replaceAll("/+$", "");
        if (base.isBlank()) return null;
        try {
            URI uri = new URI(base);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null && !uri.getHost().isBlank()) {
                return AsrClient.transcriptionUrl(base);
            }
        } catch (URISyntaxException | IllegalArgumentException e) {
            LOGGER.debug("could not parse the line aligner url {}", base, e);
        }
        LOGGER.warn("ignoring the line aligner url {}: it needs to be an http or https url with a host", base);
        return null;
    }

    public static LineAlignClient fromConfig(@Nullable LuffiaConfig.Aligner config) {
        return config == null ? new LineAlignClient(null, 0) : new LineAlignClient(config.url(), config.timeoutSeconds());
    }

    @Nullable
    public String url() {
        return url;
    }

    public boolean isConfigured() {
        return url != null;
    }

    public boolean isAvailable() {
        return url != null && System.currentTimeMillis() - failedAt >= AsrClient.RETRY_FAILED_MS;
    }

    public long succeededAt() {
        return succeededAt;
    }

    public List<LineResult> align(byte[] wav, List<String> lines) throws IOException {
        return alignDetailed(wav, lines).lines();
    }

    public boolean mayAnswerWords() {
        long now = System.currentTimeMillis();
        return now - wordlessAt >= WORDLESS_RETRY_MS && now - wordsFailedAt >= AsrClient.RETRY_FAILED_MS;
    }

    public Answer alignWords(byte[] wav, List<String> lines) throws IOException {
        wordRequests.incrementAndGet();
        try {
            Answer answer = request(wav, lines, true);
            wordlessAt = answer.reportsWords() ? 0 : System.currentTimeMillis();
            return answer;
        } finally {
            wordRequests.decrementAndGet();
        }
    }

    public Answer alignDetailed(byte[] wav, List<String> lines) throws IOException {
        return request(wav, lines, false);
    }

    private Answer request(byte[] wav, List<String> lines, boolean words) throws IOException {
        if (url == null) throw new IOException("no line aligner configured");
        Duration limit = limit(words);
        String boundary = "luffia-" + UUID.randomUUID();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(limit)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart(boundary, wav, lines, words)))
                .build();
        CompletableFuture<HttpResponse<String>> pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try {
            response = pending.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            failed(words);
            throw new AlignerUnreachableException("line aligner gave no full response within " + limit.toSeconds() + "s", e);
        } catch (ExecutionException e) {
            failed(words);
            Throwable cause = e.getCause();
            if (cause instanceof Error error) throw error;
            throw new AlignerUnreachableException("line aligner request failed: " + cause, cause);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("line aligner request interrupted", e);
        }
        int status = response.statusCode();
        if (status != 200) {
            String message = "line aligner " + status + ": " + errorMessage(response.body());
            if (status < 500) throw new IOException(message);
            failed(words);
            throw new AlignerUnreachableException(message);
        }
        Answer answer = parse(response.body(), lines.size());
        failedAt = 0;
        succeededAt = System.currentTimeMillis();
        return answer;
    }

    Duration limit(boolean words) {
        if (words) return timeout.compareTo(WORDS_TIMEOUT) < 0 ? WORDS_TIMEOUT : timeout;
        return wordRequests.get() > 0 ? timeout.plus(WORDS_TIMEOUT) : timeout;
    }

    private void failed(boolean words) {
        if (words) wordsFailedAt = System.currentTimeMillis();
        else failedAt = System.currentTimeMillis();
    }

    static byte[] multipart(String boundary, byte[] wav, List<String> lines, boolean words) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(wav.length + 1024);
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(wav);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n")
                .getBytes(StandardCharsets.UTF_8));
        if (words) {
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"words\"\r\n\r\ntrue\r\n"
                    + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"timing\"\r\n\r\nvoice\r\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        List<String> flat = new ArrayList<>(lines.size());
        for (String line : lines) flat.add(line == null ? "" : line.replaceAll(LINE_BREAKS, " ").strip());
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"lyrics\"\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n\r\n" + String.join("\n", flat) + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    static Answer parse(String body, int expected) throws IOException {
        JsonNode root = MAPPER.readTree(body);
        if (root == null || !root.isObject()) throw new IOException("line aligner returned no json object");
        JsonNode lines = root.path("lines");
        if (!lines.isArray()) throw new IOException("line aligner returned no lines");
        if (lines.size() != expected) {
            throw new IOException("line aligner returned " + lines.size() + " lines for " + expected);
        }
        List<LineResult> results = new ArrayList<>(expected);
        boolean reportsWords = false;
        for (JsonNode line : lines) {
            reportsWords |= line.path("words").isArray();
            List<WordResult> words = new ArrayList<>();
            for (JsonNode word : line.path("words")) {
                words.add(new WordResult(word.path("text").asText(""), milliseconds(word.path("onset")), milliseconds(word.path("end"))));
            }
            results.add(new LineResult(milliseconds(line.path("onset")), line.path("confidence").asDouble(0), List.copyOf(words)));
        }
        JsonNode targets = root.path("targets");
        JsonNode language = root.path("language");
        JsonNode rate = root.path("phone_error_rate");
        String head = targets.isMissingNode() || targets.isNull() ? null : targets.isTextual() ? targets.asText() : targets.toString();
        return new Answer(results, head, language.isTextual() ? language.asText() : null, rate.isNumber() ? rate.asDouble() : null, reportsWords);
    }

    @Nullable
    private static Long milliseconds(JsonNode seconds) {
        return seconds.isNumber() ? Math.round(seconds.asDouble() * 1000) : null;
    }

    static String errorMessage(String body) {
        String abbreviated = body.length() > 200 ? body.substring(0, 200) + "..." : body;
        try {
            JsonNode message = MAPPER.readTree(body).path("error").path("message");
            return message.isTextual() && !message.asText().isBlank() ? message.asText() : abbreviated;
        } catch (IOException e) {
            return abbreviated;
        }
    }
}
