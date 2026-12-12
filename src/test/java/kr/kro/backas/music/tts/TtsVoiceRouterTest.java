package kr.kro.backas.music.tts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsVoiceRouterTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final byte[] PRESET_PCM = {1, 0, 1, 0};
    private static final byte[] CLONE_PCM = {2, 0, 2, 0, 2, 0};

    @TempDir
    Path directory;

    private final List<String> presetLog = new CopyOnWriteArrayList<>();
    private final List<String> cloneLog = new CopyOnWriteArrayList<>();
    private final Set<String> registered = ConcurrentHashMap.newKeySet();
    private final List<HttpServer> servers = new CopyOnWriteArrayList<>();
    private volatile int[] registerStatus = {200};
    private TtsVoiceStore store;
    private TtsClient preset;
    private TtsClient clone;
    private VoiceCloning cloning;
    private ExecutorService network;
    private TtsVoiceRouter router;

    @BeforeEach
    void setUp() throws IOException {
        preset = new TtsClient(start(this::preset), "sohee", "Korean", Duration.ofSeconds(5));
        clone = new TtsClient(start(this::clone), "sohee", "Korean", Duration.ofSeconds(5));
        store = TtsVoiceStore.open(directory);
        network = Executors.newSingleThreadExecutor();
        cloning = new VoiceCloning(store, clone, System::nanoTime, Runnable::run, network);
        router = new TtsVoiceRouter(preset, clone, cloning);
    }

    @AfterEach
    void stop() throws InterruptedException {
        network.shutdown();
        network.awaitTermination(10, TimeUnit.SECONDS);
        for (HttpServer server : servers) server.stop(0);
    }

    private String start(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "tts-stub");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void reply(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private void preset(HttpExchange exchange) throws IOException {
        JsonNode body = MAPPER.readTree(exchange.getRequestBody());
        presetLog.add(body.get("voice").asText());
        reply(exchange, 200, PRESET_PCM);
    }

    private void clone(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (method.equals("DELETE") && path.startsWith("/v1/audio/voices/")) {
            String name = path.substring("/v1/audio/voices/".length());
            cloneLog.add("delete " + name);
            registered.remove(name);
            reply(exchange, 200, "{}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        JsonNode body = MAPPER.readTree(exchange.getRequestBody());
        if (path.equals("/v1/audio/voices")) {
            cloneLog.add("register " + body.get("name").asText());
            assertTrue(body.get("ref_text") == null, "ref_text 는 보내지 않아야 합니다");
            byte[] wav = Base64.getDecoder().decode(body.get("wav_b64").asText());
            assertTrue(VoiceSegments.readWav(wav) != null);
            if (registerStatus[0] == 200) registered.add(body.get("name").asText());
            reply(exchange, registerStatus[0], "{\"status\":\"registered\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String voice = body.get("voice").asText();
        cloneLog.add("speech " + voice);
        if (!registered.contains(voice)) {
            reply(exchange, 400, ("{\"error\":{\"message\":\"unknown voice '" + voice + "'\",\"type\":\"server_error\"}}")
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        reply(exchange, 200, CLONE_PCM);
    }

    private void learnUsableVoice(long userId) {
        store.consent(userId);
        store.offer(userId, store.epoch(userId), TtsVoiceStoreTest.voiced(4, 0.5, 1));
        store.offer(userId, store.epoch(userId), TtsVoiceStoreTest.voiced(4, 0.6, 2));
        store.setPrefersOwn(userId, true);
    }

    @Test
    void defaultVoiceGoesToThePresetServer() throws IOException {
        assertArrayEquals(new short[]{1, 1}, router.synthesize("안녕", TtsVoice.DEFAULT, () -> false));
        assertEquals(List.of("sohee"), presetLog);
        assertTrue(cloneLog.isEmpty());
    }

    @Test
    void clonedVoiceGoesToTheCloneServer() throws IOException {
        learnUsableVoice(7);
        registered.add("u7");
        assertArrayEquals(new short[]{2, 2, 2}, router.synthesize("안녕", TtsVoice.cloned(7), () -> false));
        assertEquals(List.of("speech u7"), cloneLog);
        assertTrue(presetLog.isEmpty());
    }

    @Test
    void unknownVoiceIsRegisteredFromTheStoredReferenceAndRetried() throws IOException {
        learnUsableVoice(7);
        assertArrayEquals(new short[]{2, 2, 2}, router.synthesize("안녕", TtsVoice.cloned(7), () -> false));
        assertEquals(List.of("speech u7", "register u7", "speech u7"), cloneLog);
        assertTrue(presetLog.isEmpty());
    }

    @Test
    void fallsBackToTheDefaultVoiceWhenCloningFails() throws IOException {
        learnUsableVoice(8);
        registerStatus = new int[]{500};
        assertArrayEquals(new short[]{1, 1}, router.synthesize("안녕", TtsVoice.cloned(8), () -> false),
                "등록에 실패하면 기본 목소리로 읽어야 합니다");
        servers.get(1).stop(0);
        registered.add("u8");
        assertArrayEquals(new short[]{1, 1}, router.synthesize("안녕", TtsVoice.cloned(8), () -> false),
                "복제 서버가 꺼져 있으면 기본 목소리로 읽어야 합니다");
        assertEquals(2, presetLog.size());
    }

    @Test
    void reChecksConsentAndPreferenceAtSynthesisTime() throws IOException {
        learnUsableVoice(7);
        registered.add("u7");
        store.setPrefersOwn(7, false);
        assertArrayEquals(new short[]{1, 1}, router.synthesize("안녕", TtsVoice.cloned(7), () -> false),
                "기본 목소리로 바꿨으면 기본 목소리로 읽어야 합니다");
        store.setPrefersOwn(7, true);
        cloning.withdraw(7);
        assertArrayEquals(new short[]{1, 1}, router.synthesize("안녕", TtsVoice.cloned(7), () -> false),
                "철회 전에 들어온 메시지도 기본 목소리로 읽어야 합니다");
        assertArrayEquals(new short[]{1, 1}, router.synthesize("안녕", TtsVoice.cloned(99), () -> false),
                "학습이 안 된 목소리는 기본 목소리로 읽어야 합니다");
        assertTrue(cloneLog.stream().noneMatch(line -> line.startsWith("speech")));
    }

    @Test
    void withdrawDeletesTheRegisteredVoice() throws Exception {
        learnUsableVoice(9);
        assertTrue(cloning.registerAndWait(9));
        assertTrue(registered.contains("u9"));
        cloning.withdraw(9);
        cloning.awaitNetwork();
        assertTrue(cloneLog.contains("delete u9"));
        assertTrue(!registered.contains("u9"));
    }
}
