package kr.kro.backas.music.lyrics.sync;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import kr.kro.backas.Luffia;
import kr.kro.backas.Main;
import kr.kro.backas.config.Config;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.ai.AiTrackTagger;
import kr.kro.backas.music.cache.DiskCache;
import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.Lyrics;
import kr.kro.backas.music.lyrics.TranslationJobs;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class LyricsTranscriber {

    public static final String NOTE = "AI로 생성된 가사입니다. 정확하지 않을 수 있습니다.";
    public record Stored(@Nullable List<AiLyricsStore.Line> lines, long at, int version, long coveredMs, @Nullable String language) {
    }

    private record Sung(long onsetMs, long endMs) {
    }

    record Heard(List<LyricLine> lines, @Nullable String language) {
    }

    static final int VERSION = 7;
    private static final String UNCACHED_PREFIX = "uncached:";
    static final long TAIL_MS = 30_000;
    static final long REST_GAP_MS = 3_000;
    static final long REST_DELAY_MS = 500;
    static final long SNAP_MS = 30;
    static final long CJK_CHAR_MS = 200;
    static final long LATIN_CHAR_MS = 110;
    static final long MIN_SUNG_MS = 250;
    static final long SMEAR_RATIO = 5;
    static final long SMEAR_MS = 3_000;
    private static final Pattern BRACKETED = Pattern.compile("^[\\[(（【♪].*[\\])）】♪]$");
    static final int MAX_PROMPT_LENGTH = 100;
    static final String ENGLISH = "en";
    static final double ENGLISH_SHARE = 0.8;
    static final int MIN_ENGLISH_LETTERS = 60;
    static final int DENSE_SCRIPT_WEIGHT = 3;
    static final String JAPANESE = "ja";
    static final String KOREAN = "ko";
    static final double KANA_SHARE = 0.2;
    static final int MIN_KANA_LETTERS = 20;
    static final int LEADING_ECHO_LINES = 4;
    static final long LANGUAGE_GUESS_TIMEOUT_MS = 30_000;
    private static final Set<String> HINTABLE_LANGUAGES = Set.of("ko", "ja", "en", "zh");
    private static final Pattern PROMPT_BRACKETS = Pattern.compile("\\([^)]*\\)|\\[[^\\]]*\\]|【[^】]*】|（[^）]*）|［[^］]*］|〔[^〕]*〕");
    private static final Pattern PROMPT_NOISE = Pattern.compile("(?iu)\\b(official|music\\s*video|lyric\\s*video|lyrics?|visualizer|audio|mv|m/v|hd|4k|full\\s*ver\\.?|ver\\.)\\b"
            + "|ミュージックビデオ|歌詞付き|フルver|公式|뮤직비디오|가사");
    private static final Pattern PROMPT_AUTHOR_NOISE = Pattern.compile("(?iu)\\s*-\\s*topic$|vevo$|\\s+official(\\s+channel)?$");
    private static final Pattern PROMPT_EDGES = Pattern.compile("^[\\s\\-–—|｜/:：・]+|[\\s\\-–—|｜/:：・]+$");
    private static final List<String> HALLUCINATIONS = List.of(
            "ご視聴ありがとう", "ご清聴ありがとう", "チャンネル登録", "高評価", "作詞", "作曲", "編曲", "字幕",
            "시청해 주셔서", "시청해주셔서", "구독", "좋아요와", "자막", "다음 영상에서", "이 시각 세계", "mbc 뉴스",
            "thank you for watching", "thanks for watching", "subscribe", "subtitles by", "transcribed by");
    private static final Set<String> SOUND_TAGS = Set.of("음악", "音楽", "music");
    private static final Logger LOGGER = LoggerFactory.getLogger(LyricsTranscriber.class);
    private static final Map<String, CompletableFuture<Optional<Lyrics>>> IN_FLIGHT = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<Long>> EXTENDING = new ConcurrentHashMap<>();

    private LyricsTranscriber() {
    }

    public static boolean isEnabled() {
        return Config.get().asr().transcribe().enabled() && LyricsConverter.isAvailable();
    }

    @Nullable
    public static Lyrics cached(AudioTrack track) {
        Stored stored = DiskCache.defaultCache().read(path(track), Stored.class);
        if (stored == null || stored.version() != VERSION || stored.lines() == null || stored.lines().isEmpty()) return null;
        List<LyricLine> lines = new ArrayList<>();
        for (AiLyricsStore.Line line : stored.lines()) lines.add(new LyricLine(line.timeMs(), line.text()));
        return lyrics(track.getInfo(), lines);
    }

    public static CompletableFuture<Optional<Lyrics>> transcribe(MusicPlayerClient client, AudioTrack track) {
        Stored stored = DiskCache.defaultCache().read(path(track), Stored.class);
        if (stored != null && stored.version() == VERSION) return CompletableFuture.completedFuture(Optional.ofNullable(cached(track)));
        return run(client, track, track.getIdentifier(), true);
    }

    public static long uncoveredFrom(AudioTrack track) {
        Stored stored = DiskCache.defaultCache().read(path(track), Stored.class);
        return uncoveredFrom(track, stored);
    }

    private static long uncoveredFrom(AudioTrack track, @Nullable Stored stored) {
        AudioTrackInfo info = track.getInfo();
        if (!track.isSeekable() || info.isStream || info.length <= 0) return -1;
        if (stored == null || stored.version() != VERSION || stored.lines() == null || stored.lines().isEmpty()) return -1;
        return uncoveredFrom(coveredMs(stored.coveredMs(), LyricsConverter.MAX_SECONDS * 1000L), info.length);
    }

    static long coveredMs(long storedMs, long windowMs) {
        return storedMs > 0 ? storedMs : windowMs;
    }

    static long uncoveredFrom(long coveredMs, long lengthMs) {
        return coveredMs + TAIL_MS >= lengthMs ? -1 : coveredMs;
    }

    public static boolean extensionDue(long uncoveredFrom, long positionMs) {
        return extensionDue(uncoveredFrom, positionMs, LyricsConverter.MAX_SECONDS * 1000L);
    }

    static boolean extensionDue(long uncoveredFrom, long positionMs, long windowMs) {
        return uncoveredFrom >= 0 && uncoveredFrom - positionMs < windowMs / 2;
    }

    public static CompletableFuture<Long> extend(MusicPlayerClient client, AudioTrack track) {
        AsrClient asr = asr();
        if (asr == null || !asr.isAvailable()) return CompletableFuture.failedFuture(new IOException("no asr endpoint available"));
        String key = track.getIdentifier();
        CompletableFuture<Long> job = EXTENDING.computeIfAbsent(key, started -> CompletableFuture
                .supplyAsync(() -> DiskCache.defaultCache().read(path(track), Stored.class), TranslationJobs.EXECUTOR)
                .thenCompose(stored -> extend(client, asr, track, stored)));
        job.whenComplete((result, error) -> EXTENDING.remove(key, job));
        return job;
    }

    private static CompletableFuture<Long> extend(MusicPlayerClient client, AsrClient asr, AudioTrack track, @Nullable Stored stored) {
        AudioTrackInfo info = track.getInfo();
        long from = uncoveredFrom(track, stored);
        if (from < 0) return CompletableFuture.completedFuture(-1L);
        int seconds = (int) Math.min(LyricsConverter.MAX_SECONDS, (info.length - from) / 1000 + 2);
        long started = System.currentTimeMillis();
        String language = stored.language() != null ? stored.language() : languageHint(info, null);
        String prompt = prompt(info);
        CompletableFuture<Long> job = ScratchCapture.capture(client.getAudioPlayerManager(), track, from, seconds)
                .thenApplyAsync(captured -> {
                    if (captured == null) throw new IllegalStateException("no audio captured from " + from + "ms");
                    Heard stretch;
                    try {
                        stretch = hear(asr, captured.wav(), captured.capturedMs(), language, prompt);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    List<LyricLine> heard = LyricsTimestamper.placeRests(stretch.lines(), VocalActivity.of(captured.wav()));
                    List<AiLyricsStore.Line> joined = join(stored.lines(), heard, captured.startMs());
                    long covered = captured.startMs() + captured.capturedMs();
                    DiskCache.defaultCache().write(path(track), new Stored(joined, System.currentTimeMillis(), VERSION, covered, stored.language()));
                    LOGGER.info("transcribed {}s more of {} from {}s ({}): {} line(s) now, {} letters added ({}ms)", captured.capturedMs() / 1000,
                            info.title, captured.startMs() / 1000, stretch.language() == null ? "auto" : stretch.language(), joined.size(), letters(heard),
                            System.currentTimeMillis() - started);
                    return uncoveredFrom(covered, info.length);
                }, TranslationJobs.EXECUTOR);
        job.whenComplete((result, error) -> {
            if (error != null) LOGGER.info("extending the transcribed lyrics failed for {}: {}", info.title, error.toString());
        });
        return job;
    }

    static List<AiLyricsStore.Line> join(List<AiLyricsStore.Line> earlier, List<LyricLine> heard, long startMs) {
        List<AiLyricsStore.Line> joined = new ArrayList<>(earlier);
        for (LyricLine line : heard) {
            boolean rest = line.text().isBlank();
            if (rest && !joined.isEmpty() && joined.getLast().text().isBlank()) continue;
            long at = startMs + line.timeMs();
            if (!joined.isEmpty() && at <= joined.getLast().timeMs()) at = joined.getLast().timeMs() + 1;
            joined.add(new AiLyricsStore.Line(at, line.text()));
        }
        return joined;
    }

    public static CompletableFuture<Optional<Lyrics>> transcribeUncached(MusicPlayerClient client, AudioTrack track) {
        return run(client, track, UNCACHED_PREFIX + track.getIdentifier(), false);
    }

    private static CompletableFuture<Optional<Lyrics>> run(MusicPlayerClient client, AudioTrack track, String key, boolean persist) {
        AsrClient asr = asr();
        if (asr == null || !asr.isAvailable()) return CompletableFuture.completedFuture(Optional.empty());
        CompletableFuture<Optional<Lyrics>> job = IN_FLIGHT.computeIfAbsent(key, started -> start(client, asr, track, persist));
        job.whenComplete((result, error) -> IN_FLIGHT.remove(key, job));
        return job;
    }

    private static CompletableFuture<Optional<Lyrics>> start(MusicPlayerClient client, AsrClient asr, AudioTrack track, boolean persist) {
        AudioTrackInfo info = track.getInfo();
        long length = info.length;
        int seconds = (int) (length <= 0 ? LyricsConverter.MAX_SECONDS : Math.min(LyricsConverter.MAX_SECONDS, length / 1000 + 2));
        long started = System.currentTimeMillis();
        CompletableFuture<String> spoken = languageHint(info, null) != null
                ? CompletableFuture.completedFuture(null)
                : CompletableFuture.supplyAsync(() -> spokenLanguage(track), TranslationJobs.EXECUTOR)
                .completeOnTimeout(null, LANGUAGE_GUESS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(error -> null);
        String prompt = prompt(info);
        CompletableFuture<Optional<Lyrics>> job = ScratchCapture.capture(client.getAudioPlayerManager(), track, seconds)
                .thenApplyAsync(captured -> {
                    if (captured == null) {
                        LOGGER.info("not enough audio captured to transcribe lyrics for {}", info.title);
                        return Optional.<Lyrics>empty();
                    }
                    String hinted = languageHint(info, spoken.join());
                    Heard heard;
                    try {
                        heard = hear(asr, captured.wav(), captured.capturedMs(), hinted, prompt);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    String language = heard.language();
                    List<LyricLine> lines = LyricsTimestamper.placeRests(withoutLeadingEcho(heard.lines()), VocalActivity.of(captured.wav()));
                    boolean usable = letters(lines) >= Config.get().asr().transcribe().minLetters();
                    if (persist) {
                        List<AiLyricsStore.Line> stored = new ArrayList<>();
                        for (LyricLine line : lines) stored.add(new AiLyricsStore.Line(line.timeMs(), line.text()));
                        DiskCache.defaultCache().write(path(track),
                                new Stored(usable ? stored : null, System.currentTimeMillis(), VERSION, captured.capturedMs(), hinted));
                    }
                    LOGGER.info("transcribed lyrics for {} ({}, prompt {}): {} line(s), {} letters, {} ({}ms)", info.title,
                            language == null ? "auto" : language, prompt == null ? "none" : "'" + prompt + "'", lines.size(), letters(lines),
                            usable ? "shown" : "too little to show", System.currentTimeMillis() - started);
                    return usable ? Optional.of(lyrics(info, lines)) : Optional.<Lyrics>empty();
                }, TranslationJobs.EXECUTOR);
        job.whenComplete((result, error) -> {
            if (error != null) LOGGER.info("lyrics transcription failed for {}: {}", info.title, error.toString());
        });
        return job;
    }

    static Heard hear(AsrClient asr, byte[] wav, long audioMs, @Nullable String language, @Nullable String prompt) throws IOException {
        List<LyricLine> lines = lines(asr.transcribeDetailed(wav, language, prompt), audioMs);
        List<LyricLine> sungLines = withoutLeadingEcho(lines);
        String sung = sungInEnglish(language, sungLines) ? ENGLISH : sungInJapanese(language, sungLines) ? JAPANESE : null;
        if (sung == null) return new Heard(lines, language);
        try {
            List<LyricLine> again = lines(asr.transcribeDetailed(wav, sung, null), audioMs);
            if (letters(again) * 2 >= letters(sungLines)) {
                LOGGER.info("lyrics hinted as {} came out in {}, so they were transcribed again as {}: {} line(s) instead of {}",
                        language, sung, sung, again.size(), lines.size());
                return new Heard(again, sung);
            }
            LOGGER.info("transcribing again as {} gave too little ({} of {} letters), keeping the {} lyrics", sung, letters(again), letters(sungLines), language);
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) throw e;
            LOGGER.info("could not transcribe again as {}, keeping the {} lyrics: {}", sung, language, e.toString());
        }
        return new Heard(lines, language);
    }

    static boolean sungInJapanese(@Nullable String language, List<LyricLine> lines) {
        if (!KOREAN.equals(language)) return false;
        int kana = 0;
        int letters = 0;
        for (LyricLine line : lines) {
            String text = line.text();
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                if (!Character.isLetter(cp)) continue;
                letters++;
                Character.UnicodeScript script = Character.UnicodeScript.of(cp);
                if (script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) kana++;
            }
        }
        return kana >= MIN_KANA_LETTERS && kana >= KANA_SHARE * letters;
    }

    static List<LyricLine> withoutLeadingEcho(List<LyricLine> lines) {
        int first = 0;
        while (first < lines.size() && lines.get(first).text().isBlank()) first++;
        if (first == lines.size()) return lines;
        String echoed = LyricsAligner.normalize(lines.get(first).text());
        int end = first;
        int repeats = 0;
        while (end < lines.size()) {
            String text = lines.get(end).text();
            if (!text.isBlank()) {
                if (!LyricsAligner.normalize(text).equals(echoed)) break;
                repeats++;
            }
            end++;
        }
        if (repeats < LEADING_ECHO_LINES) return lines;
        List<LyricLine> kept = new ArrayList<>();
        if (end < lines.size() && lines.get(end).timeMs() > REST_GAP_MS) kept.add(new LyricLine(0, ""));
        kept.addAll(lines.subList(end, lines.size()));
        return kept;
    }

    static boolean sungInEnglish(@Nullable String language, List<LyricLine> lines) {
        if (language == null || language.equals(ENGLISH)) return false;
        int english = 0;
        int other = 0;
        for (LyricLine line : lines) {
            String text = line.text();
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                if (!Character.isLetter(cp)) continue;
                if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN) english++;
                else other += DENSE_SCRIPT_WEIGHT;
            }
        }
        return english >= MIN_ENGLISH_LETTERS && english >= ENGLISH_SHARE * (english + other);
    }

    static List<LyricLine> lines(AsrClient.Transcript transcript, long audioMs) {
        List<LyricLine> lines = new ArrayList<>();
        long lastEnd = -1;
        for (AsrClient.Segment segment : transcript.segments()) {
            String text = segment.text().strip();
            if (!isLyric(text)) continue;
            List<AsrClient.Word> words = sungWords(transcript.words(), segment);
            Sung sung = words.isEmpty() ? new Sung(segment.startMs(), segment.endMs()) : sung(segment, words);
            if (lastEnd < 0 && sung.onsetMs() > REST_GAP_MS) add(lines, 0, "");
            if (lastEnd >= 0 && sung.onsetMs() - lastEnd > REST_GAP_MS) add(lines, lastEnd + REST_DELAY_MS, "");
            add(lines, Math.max(0, sung.onsetMs() - LyricsTimestamper.LINE_LEAD_MS), text);
            lastEnd = Math.max(lastEnd, sung.endMs());
        }
        if (!lines.isEmpty() && lastEnd + REST_GAP_MS < audioMs) add(lines, lastEnd + REST_DELAY_MS, "");
        return lines;
    }

    private static List<AsrClient.Word> sungWords(List<AsrClient.Word> words, AsrClient.Segment segment) {
        List<AsrClient.Word> sung = new ArrayList<>();
        for (AsrClient.Word word : words) {
            if (word.startMs() < segment.startMs() || word.startMs() >= segment.endMs()) continue;
            if (!LyricsAligner.normalize(word.text()).isEmpty()) sung.add(word);
        }
        return sung;
    }

    private static Sung sung(AsrClient.Segment segment, List<AsrClient.Word> words) {
        int head = 0;
        while (head < words.size() && smeared(words.get(head))) head++;
        int tail = words.size();
        while (tail > head && smeared(words.get(tail - 1))) tail--;
        AsrClient.Word last = words.getLast();
        if (head == words.size() && last.endMs() - words.getFirst().startMs() >= SMEAR_MS) {
            return new Sung(last.endMs() - sungMs(words, 0, words.size()), last.endMs());
        }
        long onset = head > 0 && words.get(head - 1).endMs() - words.getFirst().startMs() >= SMEAR_MS
                ? words.get(head).startMs() - sungMs(words, 0, head)
                : onsetMs(segment, words);
        long end = tail < words.size() && last.endMs() - words.get(tail).startMs() >= SMEAR_MS
                ? words.get(tail).startMs() + sungMs(words, tail, words.size())
                : last.endMs();
        return new Sung(onset, Math.max(onset, end));
    }

    private static boolean smeared(AsrClient.Word word) {
        return word.endMs() - word.startMs() >= SMEAR_RATIO * sungMs(word.text());
    }

    private static long sungMs(List<AsrClient.Word> words, int from, int to) {
        long total = 0;
        for (int i = from; i < to; i++) total += sungMs(words.get(i).text());
        return total;
    }

    private static long onsetMs(AsrClient.Segment segment, List<AsrClient.Word> words) {
        AsrClient.Word first = words.getFirst();
        long duration = sungMs(first.text());
        boolean snapped = first.startMs() - segment.startMs() <= SNAP_MS;
        long onset = Math.max(first.startMs(), first.endMs() - (snapped ? 0 : duration));
        if (words.size() > 1) onset = Math.max(onset, Math.min(words.get(1).startMs() - duration, first.endMs() + MIN_SUNG_MS));
        return onset;
    }

    private static long sungMs(String text) {
        long total = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetterOrDigit(cp)) continue;
            total += cp < 0x3000 ? LATIN_CHAR_MS : CJK_CHAR_MS;
        }
        return Math.max(MIN_SUNG_MS, total);
    }

    private static void add(List<LyricLine> lines, long at, String text) {
        if (!lines.isEmpty() && at <= lines.getLast().timeMs()) at = lines.getLast().timeMs() + 1;
        lines.add(new LyricLine(at, text));
    }

    static boolean isLyric(String text) {
        String normalized = LyricsAligner.normalize(text);
        if (normalized.isEmpty() || BRACKETED.matcher(text).matches()) return false;
        for (String tag : SOUND_TAGS) {
            if (normalized.replace(tag, "").isEmpty()) return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String phrase : HALLUCINATIONS) {
            if (lower.contains(phrase)) return false;
        }
        return true;
    }

    static int letters(List<LyricLine> lines) {
        int count = 0;
        for (LyricLine line : lines) count += LyricsAligner.normalize(line.text()).length();
        return count;
    }

    @Nullable
    static String languageHint(AudioTrackInfo info, @Nullable String spoken) {
        String text = info.title + " " + info.author;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x3040 && c <= 0x30FF) return "ja";
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) return "ko";
        }
        return spoken != null && HINTABLE_LANGUAGES.contains(spoken) ? spoken : null;
    }

    @Nullable
    private static String spokenLanguage(AudioTrack track) {
        Luffia luffia = Main.getLuffia();
        if (luffia == null || !luffia.getMusicPlayerController().getTranslationClient().isAvailable()) return null;
        AiTrackTagger tagger = luffia.getMusicPlayerController().getAiTrackTagger();
        try {
            AiTrackTagger.Tag tag = tagger.tag(List.of(track), done -> {
            }).get(track);
            return tag == null ? null : tag.language();
        } catch (IOException | RuntimeException e) {
            LOGGER.info("could not guess the vocal language of {}: {}", track.getInfo().title, e.toString());
            return null;
        }
    }

    @Nullable
    static String prompt(AudioTrackInfo info) {
        String title = cleanPrompt(info.title, PROMPT_NOISE);
        String author = cleanPrompt(info.author, PROMPT_AUTHOR_NOISE);
        String line;
        if (title.isEmpty()) line = author;
        else if (author.isEmpty() || title.toLowerCase(Locale.ROOT).contains(author.toLowerCase(Locale.ROOT))) line = title;
        else line = author + " - " + title;
        if (line.isEmpty()) return null;
        if (line.codePointCount(0, line.length()) > MAX_PROMPT_LENGTH) {
            line = line.substring(0, line.offsetByCodePoints(0, MAX_PROMPT_LENGTH)).strip();
        }
        return line;
    }

    private static String cleanPrompt(@Nullable String text, Pattern noise) {
        if (text == null) return "";
        String cleaned = PROMPT_BRACKETS.matcher(text).replaceAll(" ");
        cleaned = noise.matcher(cleaned).replaceAll(" ");
        cleaned = cleaned.replaceAll("[\\s\\u3000]+", " ").strip();
        return PROMPT_EDGES.matcher(cleaned).replaceAll("").strip();
    }

    private static Lyrics lyrics(AudioTrackInfo info, List<LyricLine> lines) {
        StringBuilder plain = new StringBuilder();
        for (LyricLine line : lines) {
            if (!line.text().isBlank()) plain.append(line.text()).append('\n');
        }
        return new Lyrics(info.title, info.author, plain.toString().strip(), lines, false, false, true, Lyrics.Source.AI);
    }

    private static String path(AudioTrack track) {
        return "ai-transcripts/" + DiskCache.safeName(track.getIdentifier()) + ".json";
    }

    @Nullable
    private static AsrClient asr() {
        Luffia luffia = Main.getLuffia();
        return luffia == null ? null : luffia.getMusicPlayerController().getAsrClient();
    }
}
