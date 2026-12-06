package kr.kro.backas.music.lyrics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import kr.kro.backas.music.ai.AiTrackTagger;
import kr.kro.backas.music.cache.DiskCache;
import kr.kro.backas.music.llm.LlmPriority;
import kr.kro.backas.music.llm.LlmScheduler;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

public final class LlmCompareTool {

    private static final Logger LOGGER = LoggerFactory.getLogger(LlmCompareTool.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CACHE_PROPERTY = "luffia.cache.dir";
    private static final String DEFAULT_CACHE_DIR = "build/llm-compare/cache";
    private static final int DEFAULT_MAX_TRANSLATE = 8;
    private static final int TRANSLATION_CHUNK = 400;
    private static final long DETECT_WAIT_MS = 10_000;
    private static final long CALIBRATION_QUEUE_MS = 1_000;
    private static final long BACKOFF_CAP_MS = 2 * LlmScheduler.RETRY_FAILED_MS;
    private static final long BACKOFF_SLACK_MS = 2_000;
    private static final String BACKOFF_TIMEOUT = "서버 백오프 대기 시간 초과";
    private static final int MAX_ERROR_LENGTH = 200;
    private static final Pattern LRC_METADATA = Pattern.compile(
            "^\\s*\\[(?:ar|ti|al|by|offset|length|re|ve|au|la|id):[^\\]]*]\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LRC_TIME = Pattern.compile(
            "\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?]|<\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?>");
    private static final Pattern SECTION_HEADER = Pattern.compile("^\\[[^\\[\\]]*]$");
    private static final Pattern UNSAFE_FILE_CHARS = Pattern.compile("[\\\\/:*?\"<>|]");
    private static final Pattern MARKDOWN_SPECIAL = Pattern.compile("([`*_~<>\\[\\]|])");
    private static final Set<String> FLAGS = Set.of("--songs", "--model", "--lyrics-dir", "--max-translate", "--out");
    private static final String USAGE = String.join("\n",
            "사용법: ./gradlew llmCompare --args=\"--songs <파일> --model <이름>=<주소>|<모델> --model <이름>=<주소>|<모델> [옵션]\"",
            "  --songs <파일>                한 줄에 한 곡 (아티스트 - 제목). 빈 줄과 # 주석은 무시합니다.",
            "  --model <이름>=<주소>|<모델>  비교할 모델. 2개 이상, 반복합니다. 예: gemma12=http://gpu-pc-2:11434|gemma4:12b",
            "  --lyrics-dir <폴더>           '<곡 줄 그대로>.txt' 또는 '.lrc' 가 있으면 LRCLIB 대신 씁니다.",
            "                                파일 이름에 쓸 수 없는 \\ / : * ? \" < > | 는 _ 로 바꾼 이름도 찾습니다.",
            "  --max-translate <n>           가사가 있는 앞의 n곡만 번역합니다 (기본 " + DEFAULT_MAX_TRANSLATE + "). 태깅은 모든 곡.",
            "  --out <파일>                  보고서 경로 (기본 build/llm-compare/report-<시각>.md)");

    record Song(String line, String artist, String title) {
    }

    record ModelSpec(String label, String url, String model) {
    }

    record Options(Path songs, List<ModelSpec> models, @Nullable Path lyricsDir, int maxTranslate, @Nullable Path out) {
    }

    record Rejection(String source, @Nullable String translated, int depth) {
    }

    private interface Attempt {
        void run() throws IOException;
    }

    private record Outcome(@Nullable String error, long millis, boolean retried) {
    }

    private record Comparison(Set<Integer> common, int excluded, @Nullable Run baseline) {
    }

    private record Stats(int ok, int failed, long millis, int lines, int firstRejected, int finalFailed, int kept,
                         int fromModel, int fallback, int compared, int genreSame, int languageSame) {
    }

    private static final class Entry {
        final Song song;
        final AudioTrack track;
        List<String> lines = List.of();
        String source = "";
        @Nullable
        String skipped;

        Entry(Song song) {
            this.song = song;
            this.track = new DelegatedAudioTrack(new AudioTrackInfo(song.title(), song.artist(), 0,
                    "llm-compare:" + song.line(), false, null)) {
                @Override
                public void process(LocalAudioTrackExecutor executor) {
                }
            };
        }

        boolean translated() {
            return skipped == null;
        }
    }

    private static final class Run {
        final ModelSpec spec;
        @Nullable
        String setupError;
        final Map<Integer, List<String>> results = new HashMap<>();
        final Map<Integer, String> errors = new HashMap<>();
        final Map<Integer, Long> millis = new HashMap<>();
        final Map<Integer, List<Rejection>> rejections = new HashMap<>();
        final Set<Integer> retried = new HashSet<>();
        long tagMillis;
        @Nullable
        String tagError;
        boolean tagRetried;
        boolean unloaded;
        final Map<Integer, AiTrackTagger.Tag> tags = new HashMap<>();

        Run(ModelSpec spec) {
            this.spec = spec;
        }
    }

    private LlmCompareTool() {
    }

    public static void main(String[] args) throws Exception {
        if (System.getProperty(CACHE_PROPERTY) == null) System.setProperty(CACHE_PROPERTY, DEFAULT_CACHE_DIR);
        if (args.length == 1 && (args[0].equals("--help") || args[0].equals("-h"))) {
            System.out.println(USAGE);
            System.exit(0);
        }
        Options options;
        List<Song> songs;
        try {
            options = parseArgs(args);
            songs = readSongs(options.songs());
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        } catch (IOException e) {
            System.err.println("곡 목록을 읽을 수 없습니다: " + e);
            System.err.println(USAGE);
            System.exit(2);
            return;
        }

        LocalDateTime startedAt = LocalDateTime.now();
        String stamp = startedAt.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path out = options.out() != null ? options.out() : Path.of("build", "llm-compare", "report-" + stamp + ".md");
        List<Entry> entries = new ArrayList<>();
        for (Song song : songs) entries.add(new Entry(song));
        resolveLyrics(entries, options);

        Path clientCaches = Path.of(System.getProperty(CACHE_PROPERTY), "clients", stamp);
        List<Run> runs = new ArrayList<>();
        for (ModelSpec spec : options.models()) {
            runs.add(runModel(spec, entries, clientCaches.resolve(DiskCache.safeName(spec.label()))));
        }

        Comparison comparison = compare(entries, runs);
        String report = report(startedAt, options, entries, runs, comparison);
        printSummary(entries, runs, comparison);
        try {
            Path parent = out.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(out, report, StandardCharsets.UTF_8);
            System.out.println("보고서: " + out.toAbsolutePath());
        } catch (IOException | RuntimeException e) {
            System.err.println("보고서를 " + out.toAbsolutePath() + " 에 쓰지 못해 아래에 그대로 출력합니다: " + e);
            System.out.println(report);
        }
        System.exit(0);
    }

    static Options parseArgs(String[] args) {
        Path songs = null;
        Path lyricsDir = null;
        Path out = null;
        int maxTranslate = DEFAULT_MAX_TRANSLATE;
        List<ModelSpec> models = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            if (!FLAGS.contains(flag)) throw new IllegalArgumentException("알 수 없는 인자: " + flag);
            if (i + 1 >= args.length) throw new IllegalArgumentException(flag + " 뒤에 값이 없습니다");
            String value = args[++i];
            switch (flag) {
                case "--songs" -> songs = Path.of(value);
                case "--model" -> models.add(parseModel(value));
                case "--lyrics-dir" -> lyricsDir = Path.of(value);
                case "--out" -> out = Path.of(value);
                default -> {
                    try {
                        maxTranslate = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("--max-translate 는 0 이상의 정수입니다: " + value);
                    }
                    if (maxTranslate < 0) throw new IllegalArgumentException("--max-translate 는 0 이상의 정수입니다: " + value);
                }
            }
        }
        if (songs == null) throw new IllegalArgumentException("--songs 가 필요합니다");
        if (models.size() < 2) throw new IllegalArgumentException("--model 을 2개 이상 지정해야 합니다");
        Set<String> labels = new HashSet<>();
        for (ModelSpec model : models) {
            if (!labels.add(model.label())) throw new IllegalArgumentException("모델 이름이 겹칩니다: " + model.label());
        }
        if (lyricsDir != null && !Files.isDirectory(lyricsDir)) {
            throw new IllegalArgumentException("--lyrics-dir 폴더가 없습니다: " + lyricsDir);
        }
        if (out != null) checkOut(out);
        return new Options(songs, List.copyOf(models), lyricsDir, maxTranslate, out);
    }

    static void checkOut(Path out) {
        Path absolute = out.toAbsolutePath().normalize();
        if (Files.isDirectory(absolute)) throw new IllegalArgumentException("--out 은 파일 경로여야 합니다 (폴더임): " + out);
        Path existing = absolute.getParent();
        while (existing != null && !Files.exists(existing)) existing = existing.getParent();
        if (existing == null || !Files.isDirectory(existing) || !Files.isWritable(existing)) {
            throw new IllegalArgumentException("--out 의 폴더를 만들 수 없습니다: " + out);
        }
    }

    static ModelSpec parseModel(String spec) {
        int equals = spec.indexOf('=');
        int bar = equals < 0 ? -1 : spec.indexOf('|', equals + 1);
        if (equals <= 0 || bar < 0) throw new IllegalArgumentException("--model 은 <이름>=<주소>|<모델> 형식입니다: " + spec);
        String label = spec.substring(0, equals).strip();
        String url = spec.substring(equals + 1, bar).strip().replaceAll("/+$", "");
        String model = spec.substring(bar + 1).strip();
        if (label.isEmpty() || url.isEmpty() || model.isEmpty() || label.contains("|") || model.contains("|")
                || spec.contains(",")) {
            throw new IllegalArgumentException("--model 은 <이름>=<주소>|<모델> 형식입니다 (쉼표 불가): " + spec);
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("--model 주소는 http:// 또는 https:// 로 시작해야 합니다: " + spec);
        }
        return new ModelSpec(label, url, model);
    }

    static List<Song> readSongs(Path path) throws IOException {
        List<String> raw = Files.readAllLines(path, StandardCharsets.UTF_8);
        List<Song> songs = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            try {
                Song song = parseSong(raw.get(i));
                if (song != null) songs.add(song);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(path + ":" + (i + 1) + ": " + e.getMessage());
            }
        }
        if (songs.isEmpty()) throw new IllegalArgumentException("곡 목록이 비어 있습니다: " + path);
        return songs;
    }

    @Nullable
    static Song parseSong(String raw) {
        String line = raw.replace("﻿", "").strip();
        if (line.isEmpty() || line.startsWith("#")) return null;
        int separator = line.indexOf(" - ");
        if (separator < 0) throw new IllegalArgumentException("'아티스트 - 제목' 형식이 아닙니다: " + line);
        String artist = line.substring(0, separator).strip();
        String title = line.substring(separator + 3).strip();
        if (artist.isEmpty() || title.isEmpty()) throw new IllegalArgumentException("'아티스트 - 제목' 형식이 아닙니다: " + line);
        return new Song(line, artist, title);
    }

    static List<String> fileLines(String content) {
        List<String> lines = new ArrayList<>();
        for (String raw : content.replace("﻿", "").split("\\r?\\n")) {
            String text = stripLrc(raw);
            if (!text.isBlank()) lines.add(text);
        }
        return lines;
    }

    static String stripLrc(String line) {
        if (LRC_METADATA.matcher(line).matches()) return "";
        String text = LRC_TIME.matcher(line).replaceAll("").strip();
        return SECTION_HEADER.matcher(text).matches() ? "" : text;
    }

    static String safeFileName(String line) {
        return UNSAFE_FILE_CHARS.matcher(line).replaceAll("_");
    }

    static String escape(@Nullable String text) {
        if (text == null) return "";
        String escaped = MARKDOWN_SPECIAL.matcher(text.replace("\\", "\\\\")).replaceAll("\\\\$1");
        return escaped.replace("\r\n", "<br>").replace("\n", "<br>").replace("\r", "<br>");
    }

    static String message(Throwable error) {
        String text = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        text = text.replaceAll("\\s+", " ").strip();
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) + "…" : text;
    }

    static boolean keptOriginal(String source, String translated) {
        return LyricsLanguage.isLatinOnly(source) && source.equals(translated);
    }

    private static void resolveLyrics(List<Entry> entries, Options options) {
        LrcLibClient lrcLib = new LrcLibClient();
        int translatable = 0;
        for (Entry entry : entries) {
            if (translatable >= options.maxTranslate()) {
                entry.skipped = "--max-translate " + options.maxTranslate() + " 초과 (가사 조회 안 함)";
                continue;
            }
            entry.skipped = resolve(entry, options.lyricsDir(), lrcLib);
            if (entry.translated()) {
                translatable++;
                LOGGER.info("가사 준비: {} ({}, 번역 대상 {}줄)", entry.song.line(), entry.source, entry.lines.size());
            } else {
                LOGGER.info("번역하지 않음: {} ({})", entry.song.line(), entry.skipped);
            }
        }
    }

    @Nullable
    private static String resolve(Entry entry, @Nullable Path lyricsDir, LrcLibClient lrcLib) {
        List<String> all = null;
        if (lyricsDir != null) {
            String line = entry.song.line();
            Set<String> names = new LinkedHashSet<>(List.of(line, safeFileName(line)));
            search:
            for (String name : names) {
                for (String extension : List.of(".txt", ".lrc")) {
                    Path file;
                    try {
                        file = lyricsDir.resolve(name + extension);
                    } catch (InvalidPathException e) {
                        continue;
                    }
                    if (!Files.isRegularFile(file)) continue;
                    try {
                        all = fileLines(Files.readString(file, StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        return "가사 파일을 읽을 수 없음: " + message(e);
                    }
                    entry.source = "파일 " + file.getFileName();
                    break search;
                }
            }
            if (all == null && names.size() > 1) {
                LOGGER.warn("가사 파일이 없습니다: {} (파일 이름에 쓸 수 없는 문자가 있어 '{}.txt' 로도 찾았습니다)",
                        line, safeFileName(line));
            }
        }
        if (all == null) {
            Lyrics lyrics;
            try {
                lyrics = lrcLib.find(entry.track.getInfo());
            } catch (IOException | RuntimeException e) {
                return "LRCLIB 조회 실패: " + message(e);
            }
            if (lyrics == null) return "가사 없음";
            if (lyrics.instrumental()) return "연주곡";
            all = new ArrayList<>();
            if (lyrics.hasSynced()) {
                for (LyricLine line : lyrics.synced()) all.add(line.text());
            } else if (lyrics.hasPlain()) {
                all.addAll(Arrays.asList(lyrics.plain().split("\\r?\\n")));
            }
            all.removeIf(line -> line == null || line.isBlank());
            entry.source = "LRCLIB " + (lyrics.hasSynced() ? "싱크" : "일반") + " 가사 ("
                    + lyrics.artistName() + " - " + lyrics.trackName() + ")";
        }
        if (all.isEmpty()) return "가사 없음";
        List<LyricLine> asLines = all.stream().map(text -> new LyricLine(0, text)).toList();
        if (LyricsLanguage.KOREAN.equals(LyricsLanguage.detect(asLines))) return "한국어 가사 (봇도 번역하지 않음)";
        List<String> lines = all.stream().filter(LyricsLanguage::needsTranslation).toList();
        if (lines.isEmpty()) return "번역할 줄 없음";
        entry.lines = lines;
        return null;
    }

    private static Run runModel(ModelSpec spec, List<Entry> entries, Path cacheDir) {
        Run run = new Run(spec);
        LOGGER.info("[{}] {} ({}) 비교 시작", spec.label(), spec.model(), spec.url());
        TranslationClient client = new TranslationClient(
                spec.url() + "|" + spec.label() + "|" + spec.model() + "|1", new DiskCache(cacheDir));
        AtomicReference<List<Rejection>> sink = new AtomicReference<>();
        client.onRejected((source, translated, depth) -> {
            List<Rejection> current = sink.get();
            if (current != null) current.add(new Rejection(source, translated, depth));
        });
        try {
            awaitDetection(client);
            if (!client.isLlm()) {
                run.setupError = status(client).available()
                        ? "OpenAI 호환 LLM 서버로 감지되지 않음 (" + spec.url() + "/v1/models)"
                        : "연결할 수 없음 (" + spec.url() + "/v1/models)";
                LOGGER.warn("[{}] {}", spec.label(), run.setupError);
                return run;
            }
            try {
                client.translate("auto", List.of("Hello"), (index, text) -> {
                }, new TranslationClient.Cancellation(), null, () -> LlmPriority.BACKGROUND);
            } catch (IOException | RuntimeException e) {
                run.setupError = "워밍업 실패: " + message(e);
                LOGGER.warn("[{}] {}", spec.label(), run.setupError);
                return run;
            }
            int total = (int) entries.stream().filter(Entry::translated).count();
            int done = 0;
            for (int i = 0; i < entries.size(); i++) {
                Entry entry = entries.get(i);
                if (!entry.translated()) continue;
                int index = i;
                AtomicReference<List<String>> result = new AtomicReference<>();
                Outcome outcome = attempt(client, spec.label(), entry.song.line(), () -> {
                    List<Rejection> rejections = Collections.synchronizedList(new ArrayList<>());
                    run.rejections.put(index, rejections);
                    sink.set(rejections);
                    try {
                        result.set(translateSong(client, entry));
                    } finally {
                        sink.set(null);
                    }
                });
                if (outcome.error() == null) run.results.put(i, result.get());
                else run.errors.put(i, outcome.error());
                if (outcome.retried()) run.retried.add(i);
                run.millis.put(i, outcome.millis());
                LOGGER.info("[{}] 번역 {}/{} {} {}s{}{}", spec.label(), ++done, total, entry.song.line(), seconds(outcome.millis()),
                        outcome.retried() ? " (재시도 1회)" : "", outcome.error() == null ? "" : " 실패: " + outcome.error());
            }
            AiTrackTagger tagger = new AiTrackTagger(client);
            List<AudioTrack> tracks = entries.stream().map(entry -> entry.track).toList();
            Outcome tagging = attempt(client, spec.label(), "태깅", () -> tagger.tag(tracks, finished -> {
            }));
            run.tagError = tagging.error();
            run.tagRetried = tagging.retried();
            run.tagMillis = tagging.millis();
            for (int i = 0; i < entries.size(); i++) {
                AiTrackTagger.Tag tag = tagger.cached(entries.get(i).track);
                if (tag != null) run.tags.put(i, tag);
            }
            LOGGER.info("[{}] 태깅 {}곡 {}s{}{}", spec.label(), tracks.size(), seconds(run.tagMillis),
                    run.tagRetried ? " (재시도 1회)" : "", run.tagError == null ? "" : " 실패: " + run.tagError);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            run.setupError = "중단됨";
        } finally {
            client.onRejected(null);
            client.shutdown();
            run.unloaded = unloadOllama(spec);
        }
        return run;
    }

    private static List<String> translateSong(TranslationClient client, Entry entry) throws IOException {
        List<String> merged = new ArrayList<>(entry.lines.size());
        for (int from = 0; from < entry.lines.size(); from += TRANSLATION_CHUNK) {
            List<String> chunk = entry.lines.subList(from, Math.min(from + TRANSLATION_CHUNK, entry.lines.size()));
            merged.addAll(client.translate("auto", chunk, (index, text) -> {
            }, new TranslationClient.Cancellation(), TranslationJobs.songContext(entry.track)));
        }
        return merged;
    }

    private static Outcome attempt(TranslationClient client, String label, String what, Attempt attempt)
            throws InterruptedException {
        if (!awaitBackoff(client, label)) return new Outcome(BACKOFF_TIMEOUT, 0, false);
        boolean retried = false;
        while (true) {
            long startedAt = System.nanoTime();
            String error = null;
            try {
                attempt.run();
            } catch (IOException | RuntimeException e) {
                error = message(e);
            }
            long millis = (System.nanoTime() - startedAt) / 1_000_000;
            if (error == null || retried || client.hasUsableGpu()) return new Outcome(error, millis, retried);
            LOGGER.warn("[{}] {} 이(가) 연결 오류로 실패해 백오프가 끝나면 한 번 더 시도합니다: {}", label, what, error);
            retried = true;
            if (!awaitBackoff(client, label)) return new Outcome(error + " (" + BACKOFF_TIMEOUT + ")", millis, true);
        }
    }

    private static boolean awaitBackoff(TranslationClient client, String label) throws InterruptedException {
        if (client.hasUsableGpu()) return true;
        LOGGER.info("[{}] 서버가 실패로 표시돼 백오프가 끝날 때까지 기다립니다 (최대 {}초)", label, BACKOFF_CAP_MS / 1000);
        long deadline = System.currentTimeMillis() + BACKOFF_CAP_MS;
        while (!client.hasUsableGpu()) {
            if (System.currentTimeMillis() >= deadline) {
                LOGGER.warn("[{}] {}", label, BACKOFF_TIMEOUT);
                return false;
            }
            Thread.sleep(250);
        }
        Thread.sleep(BACKOFF_SLACK_MS);
        return true;
    }

    // 생성자가 감지 직후 BACKGROUND 로 보내는 속도 측정 요청이 먼저 줄을 서게 한다.
    // 같은 우선순위는 먼저 온 순서대로 처리되므로 BACKGROUND 워밍업이 끝나면 측정 요청도 끝나 있다.
    private static void awaitDetection(TranslationClient client) throws InterruptedException {
        long deadline = System.currentTimeMillis() + DETECT_WAIT_MS;
        while (!client.isLlm() && status(client).available() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        if (!client.isLlm()) return;
        long queued = System.currentTimeMillis() + CALIBRATION_QUEUE_MS;
        while (status(client).inUse() == 0 && System.currentTimeMillis() < queued) Thread.sleep(10);
    }

    private static LlmScheduler.EndpointStatus status(TranslationClient client) {
        return client.scheduler().snapshot().get(0);
    }

    private static boolean unloadOllama(ModelSpec spec) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            HttpResponse<String> version = http.send(HttpRequest.newBuilder(URI.create(spec.url() + "/api/version"))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (version.statusCode() != 200 || !version.body().contains("\"version\"")) return false;
            String body = MAPPER.writeValueAsString(Map.of("model", spec.model(), "keep_alive", 0));
            HttpResponse<String> unload = http.send(HttpRequest.newBuilder(URI.create(spec.url() + "/api/generate"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(60))
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (unload.statusCode() / 100 != 2) {
                LOGGER.warn("[{}] Ollama 에서 {} 를 내리지 못했습니다: {} {}", spec.label(), spec.model(), unload.statusCode(),
                        message(new IOException(unload.body())));
                return false;
            }
            LOGGER.info("[{}] Ollama 에서 {} 를 내렸습니다", spec.label(), spec.model());
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[{}] Ollama 가 아니거나 응답이 없어 모델을 내리지 않습니다: {}", spec.label(), e.toString());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static Comparison compare(List<Entry> entries, List<Run> runs) {
        List<Run> working = runs.stream().filter(run -> run.setupError == null).toList();
        Set<Integer> common = new LinkedHashSet<>();
        int translated = 0;
        for (int i = 0; i < entries.size(); i++) {
            if (!entries.get(i).translated()) continue;
            translated++;
            int index = i;
            if (!working.isEmpty() && working.stream().allMatch(run -> run.results.containsKey(index))) common.add(i);
        }
        Run baseline = working.stream().filter(run -> run.tagError == null).findFirst().orElse(null);
        return new Comparison(common, translated - common.size(), baseline);
    }

    private static Stats stats(Run run, Comparison comparison, List<Entry> entries) {
        int ok = 0;
        int failed = 0;
        for (int i = 0; i < entries.size(); i++) {
            if (!entries.get(i).translated() || run.setupError != null) continue;
            if (run.results.containsKey(i)) ok++;
            else failed++;
        }
        long millis = 0;
        int lines = 0;
        int firstRejected = 0;
        int finalFailed = 0;
        int kept = 0;
        if (run.setupError == null) {
            for (int i : comparison.common()) {
                Entry entry = entries.get(i);
                List<String> result = run.results.get(i);
                millis += run.millis.get(i);
                lines += entry.lines.size();
                firstRejected += firstRejectedSources(run, i).size();
                for (int j = 0; j < entry.lines.size(); j++) {
                    String source = entry.lines.get(j);
                    if (keptOriginal(source, result.get(j))) kept++;
                    else if (!TranslationClient.isAcceptable(source, result.get(j))) finalFailed++;
                }
            }
        }
        int fromModel = run.tags.size();
        int fallback = run.setupError == null && run.tagError == null ? entries.size() - fromModel : 0;
        int compared = 0;
        int genreSame = 0;
        int languageSame = 0;
        Run baseline = comparison.baseline();
        if (baseline != null && baseline != run && run.tagError == null) {
            for (Map.Entry<Integer, AiTrackTagger.Tag> tag : run.tags.entrySet()) {
                AiTrackTagger.Tag reference = baseline.tags.get(tag.getKey());
                if (reference == null) continue;
                compared++;
                if (reference.genre().equals(tag.getValue().genre())) genreSame++;
                if (reference.language().equals(tag.getValue().language())) languageSame++;
            }
        }
        return new Stats(ok, failed, millis, lines, firstRejected, finalFailed, kept, fromModel, fallback, compared,
                genreSame, languageSame);
    }

    private static Set<String> firstRejectedSources(Run run, int entry) {
        Set<String> sources = new HashSet<>();
        List<Rejection> rejections = run.rejections.getOrDefault(entry, List.of());
        synchronized (rejections) {
            for (Rejection rejection : rejections) {
                if (rejection.depth() == 0) sources.add(rejection.source());
            }
        }
        return sources;
    }

    @Nullable
    private static Rejection lastRejection(Run run, int entry, String source) {
        Rejection last = null;
        List<Rejection> rejections = run.rejections.getOrDefault(entry, List.of());
        synchronized (rejections) {
            for (Rejection rejection : rejections) {
                if (rejection.source().equals(source)) last = rejection;
            }
        }
        return last;
    }

    private static String report(LocalDateTime startedAt, Options options, List<Entry> entries, List<Run> runs,
                                 Comparison comparison) {
        long translated = entries.stream().filter(Entry::translated).count();
        Run baseline = comparison.baseline();
        StringBuilder md = new StringBuilder();
        md.append("# 번역 모델 비교 (").append(startedAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))).append(")\n\n");
        md.append("- 곡 목록: ``").append(options.songs()).append("`` (").append(entries.size()).append("곡, 번역 ")
                .append(translated).append("곡, 태깅 ").append(entries.size()).append("곡)\n");
        if (options.lyricsDir() != null) md.append("- 가사 폴더: ``").append(options.lyricsDir()).append("``\n");
        md.append("- 봇과 같은 ``TranslationClient`` / ``AiTrackTagger`` 로 요청합니다 (프롬프트, 스키마, 재시도, 수용 검사 동일).\n");
        md.append("- 시간은 모델 로딩을 뺀 값입니다 (모델마다 속도 측정과 워밍업 요청을 끝낸 뒤 측정).\n");
        if (comparison.excluded() > 0) {
            md.append("- 시간, 거절, 실패 지표는 모든 모델이 번역에 성공한 ").append(comparison.common().size())
                    .append("곡 기준입니다 (어느 모델에서든 실패한 ").append(comparison.excluded()).append("곡 제외).\n");
        } else {
            md.append("- 시간, 거절, 실패 지표는 번역한 ").append(comparison.common().size()).append("곡 전체 기준입니다.\n");
        }
        md.append("- 1차 거절 줄: 첫 요청의 답이 봇의 수용 검사 (``isAcceptable``) 에 걸린 줄 수 (같은 줄 반복은 한 번). 작은 모델로 바꿀 때 가장 중요한 품질 지표입니다.\n");
        md.append("- 최종 실패 줄: 재시도까지 모두 거절돼 봇이 번역을 못 보여 주는 줄. 표에서 ``⚠ 번역 실패: <마지막으로 거절된 답>`` 으로 표시합니다.\n");
        md.append("- ``↻`` 는 처음엔 거절됐지만 재시도로 고쳐진 줄입니다. 봇이 원문을 그대로 두는 영어 줄은 원문대로 보여 줍니다.\n");
        md.append("- 태깅 프롬프트에는 곡 길이와 ISRC 가 없어 운영과 절대 정확도는 다를 수 있습니다. 모델끼리 비교하기에는 공정합니다.\n");
        md.append(baseline == null ? "- 태그 일치 기준 모델 없음 (태깅에 성공한 모델이 없음)\n"
                : "- 태그 일치 기준 모델: " + escape(baseline.spec.label()) + "\n");
        md.append("\n| 이름 | 주소 | 모델 ID | 비고 |\n|---|---|---|---|\n");
        for (Run run : runs) {
            List<String> notes = new ArrayList<>();
            if (run.setupError != null) notes.add(run.setupError);
            if (run.tagError != null) notes.add("태깅 실패: " + run.tagError);
            if (run.tagRetried) notes.add("태깅 재시도 1회");
            if (run.unloaded) notes.add("비교 후 Ollama 에서 내림");
            md.append("| ").append(escape(run.spec.label())).append(" | ").append(escape(run.spec.url())).append(" | ")
                    .append(escape(run.spec.model())).append(" | ").append(escape(String.join(", ", notes))).append(" |\n");
        }

        md.append("\n## 요약\n\n");
        md.append("| 모델 | 번역 성공 / 실패 | 번역 시간 (s) | 100줄당 (s) | 1차 거절 줄 | 최종 실패 줄 | 원문 유지 줄 | 태깅 시간 (s) | 태그 모델 / fallback | 장르 일치 | 언어 일치 |\n");
        md.append("|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Run run : runs) {
            md.append("| ").append(escape(run.spec.label())).append(" | ");
            if (run.setupError != null) {
                md.append("준비 실패 | - | - | - | - | - | - | - | - | - |\n");
                continue;
            }
            Stats stats = stats(run, comparison, entries);
            md.append(stats.ok()).append(" / ").append(stats.failed()).append(" | ")
                    .append(stats.lines() == 0 ? "-" : seconds(stats.millis())).append(" | ")
                    .append(stats.lines() == 0 ? "-" : seconds(stats.millis() * 100 / stats.lines())).append(" | ")
                    .append(stats.firstRejected()).append(" / ").append(stats.lines()).append(" | ")
                    .append(stats.finalFailed()).append(" / ").append(stats.lines()).append(" | ")
                    .append(stats.kept()).append(" | ")
                    .append(seconds(run.tagMillis)).append(" | ")
                    .append(run.tagError != null ? "실패" : stats.fromModel() + " / " + stats.fallback()).append(" | ")
                    .append(agreement(run, baseline, stats.genreSame(), stats.compared())).append(" | ")
                    .append(agreement(run, baseline, stats.languageSame(), stats.compared())).append(" |\n");
        }

        md.append("\n## 번역\n");
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (!entry.translated()) continue;
            md.append("\n### ").append(i + 1).append(". ").append(escape(entry.song.line())).append("\n\n");
            md.append("가사: ").append(escape(entry.source)).append(", 번역 대상 ").append(entry.lines.size()).append("줄");
            if (!comparison.common().contains(i)) md.append(" (요약 지표에서 제외)");
            for (Run run : runs) {
                md.append(" · ").append(escape(run.spec.label())).append(' ');
                if (run.setupError != null) {
                    md.append("준비 실패");
                    continue;
                }
                md.append(run.errors.containsKey(i) ? "실패 " : "").append(seconds(run.millis.get(i))).append('s');
                if (run.retried.contains(i)) md.append(" (재시도 1회)");
                if (run.errors.containsKey(i)) md.append(": ").append(escape(run.errors.get(i)));
            }
            md.append("\n\n| # | 원문 |");
            for (Run run : runs) md.append(' ').append(escape(run.spec.label())).append(" |");
            md.append("\n|---|---|").append("---|".repeat(runs.size())).append('\n');
            for (int j = 0; j < entry.lines.size(); j++) {
                String source = entry.lines.get(j);
                md.append("| ").append(j + 1).append(" | ").append(escape(source)).append(" |");
                for (Run run : runs) md.append(' ').append(translationCell(run, i, j, source)).append(" |");
                md.append('\n');
            }
        }

        md.append("\n## 태깅\n\n| 곡 |");
        for (Run run : runs) md.append(' ').append(escape(run.spec.label())).append(" |");
        md.append("\n|---|").append("---|".repeat(runs.size())).append('\n');
        for (int i = 0; i < entries.size(); i++) {
            md.append("| ").append(escape(entries.get(i).song.line())).append(" |");
            AiTrackTagger.Tag reference = baseline == null ? null : baseline.tags.get(i);
            for (Run run : runs) md.append(' ').append(tagCell(run, run == baseline ? null : reference, i)).append(" |");
            md.append('\n');
        }

        List<Entry> skipped = entries.stream().filter(entry -> !entry.translated()).toList();
        if (!skipped.isEmpty()) {
            md.append("\n## 번역하지 않은 곡\n\n");
            for (Entry entry : skipped) {
                md.append("- ").append(escape(entry.song.line())).append(": ").append(escape(entry.skipped)).append('\n');
            }
        }
        return md.toString();
    }

    private static String translationCell(Run run, int entry, int line, String source) {
        if (run.setupError != null) return "(준비 실패)";
        List<String> result = run.results.get(entry);
        if (result == null) return "(실패)";
        String translated = result.get(line);
        if (keptOriginal(source, translated)) return escape(translated);
        if (!TranslationClient.isAcceptable(source, translated)) {
            Rejection last = lastRejection(run, entry, source);
            return last == null || last.translated() == null || last.translated().isBlank()
                    ? "⚠ 번역 실패 (응답 없음)"
                    : "⚠ 번역 실패: " + escape(last.translated());
        }
        return firstRejectedSources(run, entry).contains(source) ? "↻ " + escape(translated) : escape(translated);
    }

    private static String tagCell(Run run, @Nullable AiTrackTagger.Tag reference, int entry) {
        if (run.setupError != null) return "(준비 실패)";
        if (run.tagError != null) return "(실패)";
        AiTrackTagger.Tag tag = run.tags.get(entry);
        if (tag == null) return "(fallback)";
        String text = escape(tag.genre() + " / " + tag.language() + " / " + tag.energy());
        boolean differs = reference != null
                && (!reference.genre().equals(tag.genre()) || !reference.language().equals(tag.language()));
        return differs ? "**" + text + "**" : text;
    }

    private static String agreement(Run run, @Nullable Run baseline, int same, int compared) {
        if (run == baseline) return "기준";
        return compared == 0 ? "-" : same + " / " + compared;
    }

    private static void printSummary(List<Entry> entries, List<Run> runs, Comparison comparison) {
        System.out.println();
        System.out.println("=== 번역 모델 비교 결과 ===");
        if (comparison.excluded() > 0) {
            System.out.println("(시간·거절·실패는 모든 모델이 성공한 " + comparison.common().size() + "곡 기준, "
                    + comparison.excluded() + "곡 제외)");
        }
        for (Run run : runs) {
            if (run.setupError != null) {
                System.out.println(run.spec.label() + ": " + run.setupError);
                continue;
            }
            Stats stats = stats(run, comparison, entries);
            System.out.println(run.spec.label() + ": 번역 " + stats.ok() + "곡 성공 / " + stats.failed() + "곡 실패, "
                    + seconds(stats.millis()) + "s"
                    + (stats.lines() == 0 ? "" : " (100줄당 " + seconds(stats.millis() * 100 / stats.lines()) + "s)")
                    + ", 1차 거절 " + stats.firstRejected() + "/" + stats.lines() + "줄"
                    + ", 최종 실패 " + stats.finalFailed() + "/" + stats.lines() + "줄"
                    + ", 태깅 " + seconds(run.tagMillis) + "s ("
                    + (run.tagError != null ? "실패: " + run.tagError : "모델 " + stats.fromModel() + " / fallback " + stats.fallback())
                    + ")");
        }
    }

    private static String seconds(long millis) {
        return String.format(Locale.ROOT, "%.1f", millis / 1000.0);
    }
}
