package kr.kro.backas.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.kro.backas.music.lyrics.SungLine;
import kr.kro.backas.music.lyrics.WordMark;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class WebServerTest {

    private static final String TOKEN = "abcDEF-123_456";
    private static final Pattern LINK = Pattern.compile("(?:href|src)=\"(/[^\"#]*)\"");
    private static final LiveSong SONG = new LiveSong(LiveSong.Status.LYRICS, null, "夜の駅", "가수", null, "#c2412d", 150_000, false,
            List.of(new SungLine(9_000, "君を待ってる", "키미오 맛테루", "너를 기다려", List.of(new WordMark(0, 9_100), new WordMark(2, 9_600))),
                    new SungLine(12_000, "", null, null)));
    private static final LivePanel PANEL = new LivePanel(true, "새벽 통화방", true, false, 10, "NORMAL", "OFF", "NO_REPEAT", false, 0, 1,
            List.of(new LiveTrack("q1", "다음 곡", "가수", null, 200_000, false)), null);

    private final HttpClient http = HttpClient.newHttpClient();
    private volatile LiveSnapshot current = new LiveSnapshot(SONG, new LiveClock(1_000, 250, 100, 1.0, true), PANEL);
    private volatile LiveCommand received;
    private volatile long answerDelayMs;
    private WebServer server;

    @BeforeEach
    void start() throws IOException {
        server = new WebServer("127.0.0.1", 0, new Source(),
                Map.of("base", "https://luffia.test", "version", "Luffia/<9>"));
    }

    @AfterEach
    void stop() {
        server.close();
        http.close();
    }

    private final class Source implements LiveSource {

        @Override
        public LiveSnapshot snapshot(String token) {
            pause(answerDelayMs);
            return token.equals(TOKEN) ? current : null;
        }

        @Override
        public LiveReply act(String token, LiveCommand command) {
            if (!token.equals(TOKEN)) return null;
            received = command;
            pause(answerDelayMs);
            return switch (String.valueOf(command.action())) {
                case "next" -> LiveReply.DONE;
                case "volume" -> LiveReply.done("볼륨 " + (int) command.number(0, 200));
                case "leave" -> LiveReply.refused(LiveControls.ELSEWHERE);
                case "break" -> throw new IllegalStateException("broken on purpose");
                default -> throw new IllegalArgumentException("unknown action");
            };
        }
    }

    @Test
    void homePageFillsInAddressAndVersion() throws Exception {
        HttpResponse<String> page = get("/");
        assertEquals(200, page.statusCode());
        assertEquals("text/html; charset=utf-8", header(page, "Content-Type"));
        assertTrue(page.body().contains("https://luffia.test/assets/share.png"));
        assertTrue(page.body().contains("Luffia/&lt;9&gt;"));
        assertFalse(page.body().contains("{{"));
    }

    @Test
    void everyLocalLinkOnEveryPageResolves() throws Exception {
        for (String path : List.of("/", "/live/demo", "/nowhere")) {
            Matcher links = LINK.matcher(get(path).body());
            int found = 0;
            while (links.find()) {
                found++;
                assertEquals(200, get(links.group(1)).statusCode(), path + " -> " + links.group(1));
            }
            assertTrue(found > 0, path);
        }
        for (String picture : List.of("share.png", "cover-peaks.svg", "cover-bars.svg", "cover-rings.svg", "cover-slant.svg")) {
            assertEquals(200, get("/assets/" + picture).statusCode(), picture);
        }
    }

    @Test
    void everyFontInTheStylesheetIsShipped() throws Exception {
        Matcher fonts = Pattern.compile("url\\(\"([^\"]+)\"\\)").matcher(get("/assets/fonts.css").body());
        int found = 0;
        while (fonts.find()) {
            found++;
            HttpResponse<String> font = get("/assets/" + fonts.group(1));
            assertEquals(200, font.statusCode(), fonts.group(1));
            assertEquals("font/woff2", header(font, "Content-Type"));
        }
        assertTrue(found > 0);
    }

    @Test
    void unchangedAssetsAreNotSentAgain() throws Exception {
        String etag = header(get("/assets/live.js"), "ETag");
        HttpResponse<String> again = http.send(request("/assets/live.js").header("If-None-Match", etag).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(304, again.statusCode());
        assertEquals("", again.body());
    }

    @Test
    void pathsOutsideTheWebFolderAreNotServed() throws Exception {
        for (String path : List.of("/assets/../index.html", "/assets/%2e%2e/%2e%2e/config.yaml", "/assets/", "/config.yaml", "/live/", "/live/a/b")) {
            HttpResponse<String> answer = get(path);
            assertEquals(404, answer.statusCode(), path);
            assertTrue(answer.body().contains("여기에는 아무것도 없어요"), path);
        }
    }

    @Test
    void pagesCanOnlyBeRead() throws Exception {
        HttpResponse<String> answer = http.send(request("/").POST(HttpRequest.BodyPublishers.ofString("x")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(405, answer.statusCode());
        assertEquals("GET, HEAD", header(answer, "Allow"));
        HttpResponse<String> read = get("/live/" + TOKEN + "/act");
        assertEquals(405, read.statusCode());
        assertEquals("POST", header(read, "Allow"));
        assertNull(received);
    }

    @Test
    void commandsReachThePlayerAndItsAnswerComesBack() throws Exception {
        HttpResponse<String> done = act(TOKEN, "{\"action\":\"next\"}");
        assertEquals(200, done.statusCode());
        assertEquals("application/json; charset=utf-8", header(done, "Content-Type"));
        assertEquals("no-store", header(done, "Cache-Control"));
        assertEquals("{\"done\":true}", done.body());
        assertEquals("next", received.action());

        assertEquals("볼륨 200", new ObjectMapper().readTree(act(TOKEN, "{\"action\":\"volume\",\"number\":9999}").body()).path("notice").asText());

        JsonNode refused = new ObjectMapper().readTree(act(TOKEN, "{\"action\":\"leave\"}").body());
        assertFalse(refused.path("done").asBoolean());
        assertEquals(LiveControls.ELSEWHERE, refused.path("notice").asText());
    }

    @Test
    void brokenCommandsAreTurnedAway() throws Exception {
        for (String body : List.of("", "null", "[]", "{", "{\"action\":\"dance\"}", "{\"action\":\"volume\"}", "{\"action\":\"volume\",\"number\":\"NaN\"}")) {
            assertEquals(400, act(TOKEN, body).statusCode(), body);
        }
        assertEquals(413, act(TOKEN, "{\"action\":\"" + "a".repeat(WebServer.MAX_COMMAND_BYTES) + "\"}").statusCode());
        assertEquals(404, act("gone", "{\"action\":\"next\"}").statusCode());
        assertEquals(500, act(TOKEN, "{\"action\":\"break\"}").statusCode());
    }

    @Test
    void otherSitesCannotSendCommands() throws Exception {
        String body = "{\"action\":\"next\"}";
        assertEquals(403, send(command(TOKEN, body).header("Content-Type", "text/plain")));
        assertEquals(403, send(command(TOKEN, body)));
        assertEquals(403, send(command(TOKEN, body).header("Content-Type", "application/json").header("Sec-Fetch-Site", "cross-site")));
        assertEquals(403, send(command(TOKEN, body).header("Content-Type", "application/json").header("Sec-Fetch-Site", "same-site")));
        assertNull(received);
        assertEquals(200, send(command(TOKEN, body).header("Content-Type", "application/json").header("Sec-Fetch-Site", "same-origin")));
    }

    @Test
    void visitorsWhoLeaveEarlyDoNotUseUpTheConnections() throws Exception {
        leaveEarly("GET /live/" + TOKEN + " HTTP/1.1\r\nHost: x\r\n\r\n");
        assertEquals(200, get("/").statusCode());
    }

    @Test
    void shortAnswersNobodyWaitsForDoNotUseUpTheConnections() throws Exception {
        String command = "{\"action\":\"next\"}";
        leaveEarly("POST /live/" + TOKEN + "/act HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nContent-Length: "
                + command.length() + "\r\n\r\n" + command);
        assertEquals(200, get("/").statusCode());
    }

    private void leaveEarly(String request) throws Exception {
        int allowed = Integer.getInteger("jdk.httpserver.maxConnections");
        answerDelayMs = 150;
        for (int left = 0; left < allowed * 2; left += allowed / 2) {
            List<Socket> visitors = new ArrayList<>();
            for (int i = 0; i < allowed / 2; i++) {
                Socket visitor = new Socket("127.0.0.1", server.port());
                visitor.setSoLinger(true, 0);
                visitor.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                visitors.add(visitor);
            }
            pause(60);
            for (Socket visitor : visitors) visitor.close();
            pause(400);
        }
        answerDelayMs = 0;
    }

    @Test
    void oneLinkCannotTakeEveryStream() throws Exception {
        List<InputStream> open = new ArrayList<>();
        try {
            for (int i = 0; i < WebServer.MAX_STREAMS_PER_LINK; i++) {
                HttpResponse<InputStream> stream = openEvents();
                assertEquals(200, stream.statusCode());
                open.add(stream.body());
            }
            HttpResponse<InputStream> refused = openEvents();
            refused.body().close();
            assertEquals(503, refused.statusCode());
            assertEquals("30", header(refused, "Retry-After"));
        } finally {
            for (InputStream stream : open) stream.close();
        }
    }

    @Test
    void livePageKeepsItsAddressPrivate() throws Exception {
        HttpResponse<String> page = get("/live/" + TOKEN);
        assertEquals(200, page.statusCode());
        assertEquals("noindex", header(page, "X-Robots-Tag"));
        assertEquals("no-referrer", header(page, "Referrer-Policy"));
        assertTrue(header(page, "Content-Security-Policy").contains("default-src 'none'"));
        assertFalse(page.body().contains(TOKEN));
    }

    @Test
    void endedLinkStillShowsThePageThatExplainsIt() throws Exception {
        HttpResponse<String> page = get("/live/gone");
        assertEquals(404, page.statusCode());
        assertTrue(page.body().contains("/assets/live.js"));
        assertEquals(404, get("/live/gone/events").statusCode());
    }

    @Test
    void eventsFollowTheSongUntilTheSessionEnds() throws Exception {
        HttpResponse<InputStream> stream = openEvents();
        assertEquals("text/event-stream; charset=utf-8", header(stream, "Content-Type"));
        try (BufferedReader events = new BufferedReader(new InputStreamReader(stream.body(), StandardCharsets.UTF_8))) {
            assertEquals(200, next(events, "options").path("maxVolume").asInt());

            JsonNode panel = next(events, "panel");
            assertTrue(panel.path("allowed").asBoolean());
            assertEquals("다음 곡", panel.path("queue").path(0).path("title").asText());

            JsonNode song = next(events, "song");
            assertEquals("LYRICS", song.path("status").asText());
            assertEquals("夜の駅", song.path("title").asText());
            assertFalse(song.has("artwork"));
            assertEquals(9_000, song.path("lines").path(0).path("timeMs").asLong());
            assertEquals("키미오 맛테루", song.path("lines").path(0).path("pronunciation").asText());
            assertEquals(2, song.path("lines").path(0).path("marks").path(1).path("at").asInt());
            assertEquals(9_600, song.path("lines").path(0).path("marks").path(1).path("ms").asLong());
            assertFalse(song.path("lines").path(1).has("translation"));

            JsonNode clock = song.path("clock");
            assertEquals(1_000, clock.path("positionMs").asLong());
            assertEquals(250, clock.path("shiftMs").asLong());
            assertEquals(100, clock.path("nudgeMs").asLong());
            assertTrue(clock.path("paused").asBoolean());

            current = new LiveSnapshot(SONG, new LiveClock(60_000, 250, 100, 1.0, true), PANEL);
            assertEquals(60_000, next(events, "clock").path("positionMs").asLong());

            current = new LiveSnapshot(LiveSong.IDLE, LiveClock.STOPPED, PANEL);
            assertEquals("IDLE", next(events, "song").path("status").asText());

            current = null;
            next(events, "end");
            assertEquals(-1, events.read());
        }
    }

    private static JsonNode next(BufferedReader events, String expected) throws IOException {
        assertEquals("event: " + expected, events.readLine());
        String data = events.readLine();
        assertTrue(data.startsWith("data: "), data);
        assertEquals("", events.readLine());
        return new ObjectMapper().readTree(data.substring("data: ".length()));
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private HttpResponse<InputStream> openEvents() throws Exception {
        return http.send(request("/live/" + TOKEN + "/events").build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private HttpRequest.Builder command(String token, String body) {
        return request("/live/" + token + "/act").POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private int send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private HttpResponse<String> act(String token, String body) throws Exception {
        return http.send(command(token, body).header("Content-Type", "application/json").build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).orElse("");
    }
}
