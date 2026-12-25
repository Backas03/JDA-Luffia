package kr.kro.backas.music.lyrics.sync;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.Luffia;
import kr.kro.backas.Main;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.cache.DiskCache;
import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.LyricsJumps;
import kr.kro.backas.music.lyrics.LyricsSession;
import kr.kro.backas.music.lyrics.TranslationJobs;
import kr.kro.backas.music.lyrics.WordMark;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class WordTimes {

    static final int VERSION = 1;
    static final long HOLD_MS = 1_000;
    static final long TAIL_MS = 400;
    static final long MAX_LINE_DRIFT_MS = 3_000;
    static final long LEAD_MS = 200;
    static final long LONGEST_TRACK_MS = 600_000;
    static final int UNKNOWN_LENGTH_SECONDS = 600;
    static final long REJECTED_RETRY_MS = 7 * 86_400_000L;
    static final long MISSING_END_MS = 10_000;
    private static final Logger LOGGER = LoggerFactory.getLogger(WordTimes.class);

    private static final Map<String, Job> IN_FLIGHT = new ConcurrentHashMap<>();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "word-times");
        thread.setDaemon(true);
        return thread;
    });

    private record Job(List<BooleanSupplier> listeners, CompletableFuture<List<List<WordMark>>> marks) {

        boolean wanted() {
            return listeners.stream().anyMatch(BooleanSupplier::getAsBoolean);
        }
    }

    record Stored(int version, List<String> texts, List<List<WordMark>> marks, long rejectedAt) {

        boolean answers(List<String> asked, long now) {
            return version == VERSION && asked.equals(texts) && (!marks.isEmpty() || now - rejectedAt < REJECTED_RETRY_MS);
        }
    }

    private WordTimes() {
    }

    public static CompletableFuture<List<List<WordMark>>> of(MusicPlayerClient client, AudioTrack track, List<LyricLine> lines) {
        List<String> texts = lines.stream().map(LyricLine::text).toList();
        return CompletableFuture.supplyAsync(() -> DiskCache.defaultCache().read(path(track.getIdentifier()), Stored.class), TranslationJobs.EXECUTOR)
                .thenCompose(stored -> stored != null && stored.answers(texts, System.currentTimeMillis())
                        ? CompletableFuture.completedFuture(stored.marks())
                        : share(track.getIdentifier() + "\n" + texts.hashCode(), () -> playing(client, track), () -> find(client, track, lines, texts)));
    }

    static CompletableFuture<List<List<WordMark>>> share(String key, BooleanSupplier wanted, Supplier<List<List<WordMark>>> work) {
        return IN_FLIGHT.compute(key, (same, running) -> {
            Job job = running == null ? new Job(new CopyOnWriteArrayList<>(), new CompletableFuture<>()) : running;
            job.listeners().add(wanted);
            if (running == null) WORKER.execute(() -> run(key, job, work));
            return job;
        }).marks();
    }

    private static void run(String key, Job job, Supplier<List<List<WordMark>>> work) {
        try {
            boolean wanted = IN_FLIGHT.computeIfPresent(key, (same, current) -> current.wanted() ? current : null) != null;
            job.marks().complete(wanted ? work.get() : List.of());
        } catch (RuntimeException e) {
            job.marks().completeExceptionally(e);
        } finally {
            IN_FLIGHT.remove(key, job);
        }
    }

    private static boolean playing(MusicPlayerClient client, AudioTrack track) {
        LyricsSession session = client.getLyricsSession();
        return session != null && session.isForTrack(track);
    }

    static boolean cutShort(long capturedMs, long lengthMs) {
        return lengthMs > 0 && capturedMs < lengthMs - MISSING_END_MS;
    }

    private static List<List<WordMark>> find(MusicPlayerClient client, AudioTrack track, List<LyricLine> lines, List<String> texts) {
        LineAlignClient aligner = aligner();
        if (aligner == null || !aligner.isAvailable() || !aligner.mayAnswerWords()) return List.of();
        if (track.getInfo().isStream || track.getInfo().length > LONGEST_TRACK_MS) return List.of();
        List<Integer> sung = new ArrayList<>();
        List<String> sent = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!LyricsJumps.sung(lines.get(i))) continue;
            sung.add(i);
            sent.add(lines.get(i).text().strip());
        }
        if (sent.size() < LyricsTimestamper.MIN_MATCHED) return List.of();
        long started = System.currentTimeMillis();
        String title = track.getInfo().title;
        try {
            ScratchCapture.Captured captured = ScratchCapture.capture(client.getAudioPlayerManager(), track, seconds(track)).join();
            if (captured == null || cutShort(captured.capturedMs(), track.getInfo().length)) {
                LOGGER.info("could not get the whole audio of {} for word times", title);
                return List.of();
            }
            LineAlignClient.Answer answer = aligner.alignWords(captured.wav(), sent);
            if (!answer.reportsWords()) {
                LOGGER.info("the line aligner does not report word times yet, lyrics of {} fill at an even pace", title);
                return List.of();
            }
            AlignedTimestamps.Verdict verdict = AlignedTimestamps.judge(answer, sent.size(), captured.capturedMs());
            if (!verdict.accepted()) {
                LOGGER.info("word times of {} rejected: {}, {}", title, verdict.reason(), verdict.scores());
                return reject(track, texts);
            }
            List<List<WordMark>> marks = place(lines, sung, answer.lines());
            if (marks.stream().allMatch(List::isEmpty)) return reject(track, texts);
            DiskCache.defaultCache().write(path(track.getIdentifier()), new Stored(VERSION, texts, marks, 0));
            LOGGER.info("found word times for {} of {} lines of {} ({}, {}ms)", marks.stream().filter(line -> !line.isEmpty()).count(),
                    sent.size(), title, verdict.scores(), System.currentTimeMillis() - started);
            return marks;
        } catch (IOException | RuntimeException e) {
            LOGGER.info("could not find word times for {}: {}", title, e.toString());
            return List.of();
        }
    }

    private static List<List<WordMark>> reject(AudioTrack track, List<String> texts) {
        DiskCache.defaultCache().write(path(track.getIdentifier()), new Stored(VERSION, texts, List.of(), System.currentTimeMillis()));
        return List.of();
    }

    static List<List<WordMark>> place(List<LyricLine> lines, List<Integer> sung, List<LineAlignClient.LineResult> results) {
        List<List<WordMark>> marks = new ArrayList<>(Collections.nCopies(lines.size(), List.of()));
        List<Long> drifts = new ArrayList<>();
        for (int i = 0; i < sung.size(); i++) {
            int index = sung.get(i);
            List<WordMark> found = marksOf(lines.get(index).text().strip(), results.get(i).words());
            if (found.isEmpty()) continue;
            marks.set(index, found);
            drifts.add(found.getFirst().ms() - lines.get(index).timeMs());
        }
        if (drifts.isEmpty()) return marks;
        Collections.sort(drifts);
        long usual = LyricsAligner.median(drifts);
        List<WordMark> next = null;
        for (int i = marks.size() - 1; i >= 0; i--) {
            List<WordMark> line = marks.get(i);
            if (line.isEmpty()) continue;
            boolean strayed = Math.abs(line.getFirst().ms() - lines.get(i).timeMs() - usual) > MAX_LINE_DRIFT_MS;
            boolean overtaken = next != null && line.getFirst().ms() >= next.getFirst().ms();
            if (strayed || overtaken) {
                marks.set(i, List.of());
                continue;
            }
            if (next != null) marks.set(i, finishedBefore(line, next.getFirst().ms() - LEAD_MS));
            next = line;
        }
        return marks;
    }

    private static List<WordMark> finishedBefore(List<WordMark> line, long deadline) {
        WordMark last = line.getLast();
        if (last.ms() <= deadline) return line;
        List<WordMark> finished = new ArrayList<>(line);
        finished.set(finished.size() - 1, new WordMark(last.at(), Math.max(line.get(line.size() - 2).ms(), deadline)));
        return finished;
    }

    static List<WordMark> marksOf(String text, List<LineAlignClient.WordResult> words) {
        List<int[]> spans = new ArrayList<>();
        List<LineAlignClient.WordResult> timed = new ArrayList<>();
        int cursor = 0;
        long latest = Long.MIN_VALUE;
        for (LineAlignClient.WordResult word : words) {
            String part = word.text().strip();
            if (part.isEmpty()) continue;
            int at = text.indexOf(part, cursor);
            if (at < 0) return List.of();
            cursor = at + part.length();
            if (word.onsetMs() == null || word.onsetMs() < latest) continue;
            latest = word.onsetMs();
            spans.add(new int[] {at, cursor});
            timed.add(word);
        }
        List<WordMark> marks = new ArrayList<>(timed.size() * 2);
        for (int i = 0; i < timed.size(); i++) {
            long onset = timed.get(i).onsetMs();
            long end = timed.get(i).endMs() == null ? onset : Math.max(onset, timed.get(i).endMs());
            long until = end + TAIL_MS;
            if (i + 1 < timed.size()) {
                long next = timed.get(i + 1).onsetMs();
                until = next - end <= HOLD_MS ? next : Math.min(next, until);
            }
            marks.add(new WordMark(spans.get(i)[0], onset));
            marks.add(new WordMark(spans.get(i)[1], until));
        }
        return marks;
    }

    private static int seconds(AudioTrack track) {
        long length = track.getInfo().length;
        return (int) (length <= 0 ? UNKNOWN_LENGTH_SECONDS : length / 1000 + 2);
    }

    @Nullable
    private static LineAlignClient aligner() {
        Luffia luffia = Main.getLuffia();
        return luffia == null ? null : luffia.getMusicPlayerController().getLineAlignClient();
    }

    private static String path(String identifier) {
        return "word-times/" + DiskCache.safeName(identifier) + ".json";
    }
}
