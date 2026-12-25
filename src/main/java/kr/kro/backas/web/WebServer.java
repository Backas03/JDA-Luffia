package kr.kro.backas.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WebServer implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebServer.class);
    private static final ObjectMapper JSON = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private static final Pattern LIVE = Pattern.compile("/live/([A-Za-z0-9_-]{1,64})(/events|/act)?");
    private static final String ASSET_PREFIX = "/assets/";
    private static final String DEMO = "demo";
    private static final String CONTENT_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; "
            + "img-src 'self' https:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";
    static final int MAX_STREAMS = 200;
    static final int MAX_STREAMS_PER_LINK = 20;
    static final int MAX_CONNECTIONS = 512;
    static final int MAX_REQUEST_SECONDS = 10;
    static final int MAX_COMMAND_BYTES = 2_048;
    static final long POLL_MS = 200;
    static final long CLOCK_INTERVAL_MS = 5_000;

    private record SongEvent(@JsonUnwrapped LiveSong song, LiveClock clock) {
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final LiveSource source;
    private final WebAssets assets;
    private final AtomicInteger streams = new AtomicInteger();
    private final Map<String, Integer> streamsByLink = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public WebServer(String host, int port, LiveSource source, Map<String, String> pageVariables) throws IOException {
        this.source = source;
        this.assets = new WebAssets(pageVariables);
        limitSlowClients();
        this.server = HttpServer.create(new InetSocketAddress(host, port), 0);
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.server.setExecutor(executor);
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    private static void limitSlowClients() {
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", String.valueOf(MAX_REQUEST_SECONDS));
        }
        if (System.getProperty("jdk.httpserver.maxConnections") == null) {
            System.setProperty("jdk.httpserver.maxConnections", String.valueOf(MAX_CONNECTIONS));
        }
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            secure(exchange.getResponseHeaders());
            answer(exchange);
        } catch (IOException e) {
            LOGGER.debug("web client went away", e);
            throw e;
        }
    }

    private void answer(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            Matcher live = LIVE.matcher(path);
            boolean acting = live.matches() && "/act".equals(live.group(2));
            String method = exchange.getRequestMethod();
            if (acting ? !method.equals("POST") : !method.equals("GET") && !method.equals("HEAD")) {
                exchange.getResponseHeaders().set("Allow", acting ? "POST" : "GET, HEAD");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (acting) act(exchange, live.group(1));
            else route(exchange, path);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to answer a web request", e);
            if (exchange.getResponseCode() != -1) throw new IOException("the answer broke off", e);
            exchange.sendResponseHeaders(500, -1);
        }
    }

    private void act(HttpExchange exchange, String token) throws IOException {
        if (!sameSite(exchange.getRequestHeaders())) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(MAX_COMMAND_BYTES + 1);
        if (body.length > MAX_COMMAND_BYTES) {
            exchange.sendResponseHeaders(413, -1);
            return;
        }
        LiveReply reply;
        try {
            LiveCommand command = JSON.readValue(body, LiveCommand.class);
            if (command == null) throw new IllegalArgumentException("empty command");
            reply = source.act(token, command);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            LOGGER.debug("refused a web command", e);
            exchange.sendResponseHeaders(400, -1);
            return;
        }
        if (reply == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        byte[] answer = JSON.writeValueAsBytes(reply);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        deliver(exchange, 200, answer);
    }

    static boolean sameSite(Headers headers) {
        String type = headers.getFirst("Content-Type");
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) return false;
        String site = headers.getFirst("Sec-Fetch-Site");
        return site == null || site.equals("same-origin");
    }

    private void route(HttpExchange exchange, String path) throws IOException {
        if (path.equals("/")) {
            send(exchange, 200, assets.page("index"));
            return;
        }
        if (path.startsWith(ASSET_PREFIX) || path.equals("/robots.txt")) {
            WebAssets.Asset asset = assets.asset(path.startsWith(ASSET_PREFIX) ? path.substring(ASSET_PREFIX.length()) : path.substring(1));
            if (asset == null) send(exchange, 404, assets.page("missing"));
            else send(exchange, 200, asset);
            return;
        }
        Matcher live = LIVE.matcher(path);
        if (!live.matches()) {
            send(exchange, 404, assets.page("missing"));
            return;
        }
        exchange.getResponseHeaders().set("X-Robots-Tag", "noindex");
        String token = live.group(1);
        if (live.group(2) != null) stream(exchange, token);
        else send(exchange, token.equals(DEMO) || source.snapshot(token) != null ? 200 : 404, assets.page("live"));
    }

    private static void secure(Headers headers) {
        headers.set("Content-Security-Policy", CONTENT_POLICY);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
    }

    private static void send(HttpExchange exchange, int status, WebAssets.Asset asset) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", asset.type());
        headers.set("Cache-Control", "no-cache");
        headers.set("ETag", asset.etag());
        if (status == 200 && asset.etag().equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1);
            return;
        }
        if (exchange.getRequestMethod().equals("HEAD")) {
            headers.set("Content-Length", String.valueOf(asset.body().length));
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        deliver(exchange, status, asset.body());
    }

    private static void deliver(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.getResponseBody().flush();
    }

    private void stream(HttpExchange exchange, String token) throws IOException {
        LiveSnapshot first = source.snapshot(token);
        if (first == null || exchange.getRequestMethod().equals("HEAD")) {
            exchange.sendResponseHeaders(first == null ? 404 : 200, -1);
            return;
        }
        if (!openStream(token)) {
            exchange.getResponseHeaders().set("Retry-After", "30");
            exchange.sendResponseHeaders(503, -1);
            return;
        }
        try {
            Headers headers = exchange.getResponseHeaders();
            headers.set("Content-Type", "text/event-stream; charset=utf-8");
            headers.set("Cache-Control", "no-cache, no-transform");
            headers.set("X-Accel-Buffering", "no");
            exchange.sendResponseHeaders(200, 0);
            follow(exchange.getResponseBody(), token, first);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeStream(token);
        }
    }

    private boolean openStream(String token) {
        int total = streams.incrementAndGet();
        int ofLink = streamsByLink.merge(token, 1, Integer::sum);
        if (total <= MAX_STREAMS && ofLink <= MAX_STREAMS_PER_LINK) return true;
        closeStream(token);
        return false;
    }

    private void closeStream(String token) {
        streams.decrementAndGet();
        streamsByLink.computeIfPresent(token, (link, open) -> open > 1 ? open - 1 : null);
    }

    private void follow(OutputStream out, String token, LiveSnapshot first) throws IOException, InterruptedException {
        write(out, "options", LiveOptions.ALL);
        LiveSong sentSong = null;
        LivePanel sentPanel = null;
        LiveClock sentClock = null;
        long sentAt = 0;
        for (LiveSnapshot now = first; !closed; now = source.snapshot(token)) {
            if (now == null) {
                write(out, "end", Map.of());
                return;
            }
            if (!now.panel().equals(sentPanel)) {
                write(out, "panel", now.panel());
                sentPanel = now.panel();
            }
            boolean songChanged = !now.song().equals(sentSong);
            if (songChanged) {
                write(out, "song", new SongEvent(now.song(), now.clock()));
                sentSong = now.song();
                sentClock = now.clock();
                sentAt = System.nanoTime();
            }
            long nanos = System.nanoTime();
            long elapsedMs = (nanos - sentAt) / 1_000_000;
            if (elapsedMs >= CLOCK_INTERVAL_MS || !now.clock().continues(sentClock, elapsedMs)) {
                write(out, "clock", now.clock());
                sentClock = now.clock();
                sentAt = nanos;
            }
            Thread.sleep(POLL_MS);
        }
    }

    private static void write(OutputStream out, String event, Object data) throws IOException {
        out.write(("event: " + event + "\ndata: " + JSON.writeValueAsString(data) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @Override
    public void close() {
        closed = true;
        server.stop(0);
        executor.shutdownNow();
    }
}
