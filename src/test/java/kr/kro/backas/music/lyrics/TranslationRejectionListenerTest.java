package kr.kro.backas.music.lyrics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import kr.kro.backas.music.cache.DiskCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TranslationRejectionListenerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> LINES = List.of("夜に駆ける", "君の声が聞こえる");

    private record Rejection(String source, String translated, int depth) {
    }

    @TempDir
    Path directory;

    private List<String> lastResult;

    @Test
    void reportsTheRejectedAnswerAndTheDepthBeforeARetryFixesIt() throws Exception {
        List<Rejection> rejections = translate(request -> request == 1
                ? answer("밤을 달려", "君の声が聞こえるよ")
                : answer("네 목소리가 들려"));

        assertEquals(List.of(new Rejection("君の声が聞こえる", "君の声が聞こえるよ", 0)), rejections);
        assertEquals(List.of("밤을 달려", "네 목소리가 들려"), lastResult);
    }

    @Test
    void reportsAMissingAnswerAsNullAndEveryRetryThatStillFails() throws Exception {
        List<Rejection> rejections = translate(request -> request == 1
                ? answer("밤을 달려", null)
                : answer("君の声"));

        assertEquals(List.of(
                new Rejection("君の声が聞こえる", null, 0),
                new Rejection("君の声が聞こえる", "君の声", 2)), rejections);
        assertEquals(List.of("밤을 달려", "君の声が聞こえる"), lastResult);
    }

    private List<Rejection> translate(IntFunction<String> answers) throws Exception {
        AtomicInteger translations = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> respond(exchange, "{\"object\":\"list\",\"data\":[{\"id\":\"m\"}]}"));
        server.createContext("/v1/chat/completions", exchange -> {
            JsonNode body = MAPPER.readTree(exchange.getRequestBody());
            String content = "lyrics_translation".equals(body.path("response_format").path("json_schema").path("name").asText())
                    ? answers.apply(translations.incrementAndGet())
                    : "1 2 3";
            ObjectNode response = MAPPER.createObjectNode();
            response.putArray("choices").addObject().putObject("message").put("content", content);
            response.putObject("usage").put("completion_tokens", 30);
            respond(exchange, response.toString());
        });
        server.start();
        try {
            TranslationClient client = new TranslationClient(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "|gpu|m", new DiskCache(directory));
            List<Rejection> rejections = Collections.synchronizedList(new ArrayList<>());
            client.onRejected((source, translated, depth) -> rejections.add(new Rejection(source, translated, depth)));
            lastResult = client.translate("auto", LINES);
            return rejections;
        } finally {
            server.stop(0);
        }
    }

    private static String answer(String... translations) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode entries = root.putArray("t");
        List<String> sources = translations.length == 1 ? List.of(LINES.get(1)) : LINES;
        for (int i = 0; i < translations.length; i++) {
            if (translations[i] == null) continue;
            entries.addObject().put("n", i + 1).put("s", sources.get(i).substring(0, 3)).put("k", translations[i]);
        }
        return root.toString();
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
