package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.config.Config;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.Luffia;
import kr.kro.backas.Main;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.Lyrics;
import kr.kro.backas.music.lyrics.LyricsSession;
import kr.kro.backas.music.lyrics.TranslationJobs;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public final class LyricsAutoSync {

    static final int CAPTURE_SECONDS = PcmCapture.DEFAULT_SECONDS;

    public record Result(Optional<LyricsAligner.Alignment> alignment, boolean precise) {
        static final Result NONE = new Result(Optional.empty(), false);
    }

    record Job(CompletableFuture<Result> result, CompletableFuture<Void> fellBack, boolean precise) {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(LyricsAutoSync.class);
    private static final Map<String, Job> IN_FLIGHT = new ConcurrentHashMap<>();

    private LyricsAutoSync() {
    }

    public static boolean isEnabled() {
        AsrClient asr = asr();
        LineAlignClient aligner = aligner();
        boolean configured = (asr != null && asr.isConfigured()) || (aligner != null && aligner.isConfigured());
        return configured && Config.get().asr().autoSync().enabled();
    }

    @Nullable
    private static AsrClient asr() {
        Luffia luffia = Main.getLuffia();
        return luffia == null ? null : luffia.getMusicPlayerController().getAsrClient();
    }

    @Nullable
    private static LineAlignClient aligner() {
        Luffia luffia = Main.getLuffia();
        return luffia == null ? null : luffia.getMusicPlayerController().getLineAlignClient();
    }

    public static void apply(MusicPlayerClient client, AudioTrack track, Lyrics lyrics, LyricsSession session) {
        if (lyrics.aiTimed() || lyrics.aiGenerated()) return;
        LyricsOffsets.Entry cached = LyricsOffsets.defaultStore().get(track.getIdentifier());
        if (cached != null) {
            session.setAutoOffsetMs(cached.offsetMs());
            return;
        }
        Job job = schedule(client, track, lyrics);
        if (job == null) return;
        session.autoSyncStarted(job.precise());
        job.fellBack().thenRun(session::autoSyncFellBack);
        job.result().whenComplete((result, error) -> {
            boolean found = result != null && result.alignment().isPresent();
            session.autoSyncFinished(found && result.precise());
            if (!found) return;
            LyricsSession current = client.getLyricsSession();
            if (current != null && current.isForTrack(track)) current.setAutoOffsetMs(result.alignment().get().offsetMs());
        });
    }

    @Nullable
    private static Job schedule(MusicPlayerClient client, AudioTrack track, Lyrics lyrics) {
        if (!lyrics.hasSynced()) return null;
        AsrClient asr = asr();
        LineAlignClient aligner = aligner();
        AsrClient usableAsr = asr != null && asr.isAvailable() ? asr : null;
        LineAlignClient usableAligner = aligner != null && aligner.isAvailable() ? aligner : null;
        if (usableAsr == null && usableAligner == null) return null;
        String identifier = track.getIdentifier();
        Job job = IN_FLIGHT.computeIfAbsent(identifier, key -> start(key, client, usableAsr, usableAligner, lyrics, track));
        job.result().whenComplete((result, error) -> IN_FLIGHT.remove(identifier, job));
        return job;
    }

    private static Job start(String identifier, MusicPlayerClient client, @Nullable AsrClient asr, @Nullable LineAlignClient aligner,
                             Lyrics lyrics, AudioTrack track) {
        LyricsOffsets store = LyricsOffsets.defaultStore();
        String title = track.getInfo().title;
        long started = System.currentTimeMillis();
        CompletableFuture<Void> fellBack = new CompletableFuture<>();
        long from = aligner == null || !track.isSeekable() ? 0 : PreciseOffset.windowStart(lyrics.synced(), CAPTURE_SECONDS * 1000L);
        CompletableFuture<Result> result = capture(client.getAudioPlayerManager(), track, from)
                .thenApplyAsync(captured -> run(identifier, title, captured, asr, aligner, lyrics, store, fellBack, started),
                        TranslationJobs.EXECUTOR);
        result.whenComplete((done, error) -> {
            if (error != null) LOGGER.info("lyrics alignment failed for {}: {}", title, error.toString());
        });
        return new Job(result, fellBack, aligner != null);
    }

    private static CompletableFuture<ScratchCapture.Captured> capture(AudioPlayerManager manager, AudioTrack track, long from) {
        if (from <= 0) return ScratchCapture.capture(manager, track, CAPTURE_SECONDS);
        return ScratchCapture.capture(manager, track, from, CAPTURE_SECONDS)
                .handle((captured, error) -> {
                    if (error == null && captured != null) return CompletableFuture.completedFuture(captured);
                    LOGGER.info("could not capture {} from {}s ({}), capturing from the start instead", track.getInfo().title, from / 1000,
                            error == null ? "not enough audio" : error.toString());
                    return ScratchCapture.capture(manager, track, CAPTURE_SECONDS);
                })
                .thenCompose(capturing -> capturing);
    }

    private static String span(ScratchCapture.Captured captured) {
        String length = captured.capturedMs() / 1000 + "s audio";
        return captured.startMs() <= 0 ? length : length + " from " + captured.startMs() / 1000 + "s";
    }

    static Result run(String identifier, String title, @Nullable ScratchCapture.Captured captured, @Nullable AsrClient asr,
                      @Nullable LineAlignClient aligner, Lyrics lyrics, LyricsOffsets store, CompletableFuture<Void> fellBack, long started) {
        if (captured == null) {
            LOGGER.info("not enough audio captured to align lyrics for {}", title);
            return Result.NONE;
        }
        List<LyricLine> lines = PreciseOffset.shift(lyrics.synced(), captured.startMs());
        if (aligner != null) {
            Optional<LyricsAligner.Alignment> precise = Optional.empty();
            try {
                precise = precise(aligner, lines, captured, title, started);
            } catch (IOException e) {
                if (asr == null) throw new UncheckedIOException(e);
                LOGGER.info("precise lyrics alignment failed for {}, falling back to asr: {}", title, e.toString());
            } catch (RuntimeException e) {
                if (asr == null) throw e;
                LOGGER.warn("precise lyrics alignment broke for {}, falling back to asr", title, e);
            }
            if (precise.isPresent()) {
                store.put(identifier, precise.get().offsetMs(), LyricsOffsets.SOURCE_PRECISE);
                return new Result(precise, true);
            }
            if (asr == null) {
                store.put(identifier, 0, LyricsOffsets.SOURCE_NONE);
                return Result.NONE;
            }
            fellBack.complete(null);
        }
        return new Result(legacy(identifier, asr, lines, captured, title, started, store), false);
    }

    private static Optional<LyricsAligner.Alignment> precise(LineAlignClient aligner, List<LyricLine> lines, ScratchCapture.Captured captured,
                                                             String title, long started) throws IOException {
        List<LyricLine> sent = PreciseOffset.select(lines, captured.capturedMs());
        if (sent.isEmpty()) {
            LOGGER.info("too few lyric lines inside the captured audio for precise alignment of {}, falling back", title);
            return Optional.empty();
        }
        List<String> texts = new ArrayList<>(sent.size());
        for (LyricLine line : sent) texts.add(line.text());
        List<LineAlignClient.LineResult> results = aligner.align(captured.wav(), texts);
        Optional<LyricsAligner.Alignment> found = PreciseOffset.compute(sent, results, captured.capturedMs());
        long elapsed = System.currentTimeMillis() - started;
        if (found.isEmpty()) {
            LOGGER.info("precise lyrics alignment found no reliable agreement for {} ({} lines sent, {}ms), falling back", title, sent.size(), elapsed);
            return Optional.empty();
        }
        LyricsAligner.Alignment raw = found.get();
        long offset = PreciseOffset.resolve(raw.offsetMs());
        LOGGER.info("aligned lyrics for {} via precise path: offset {}ms (raw {}ms from {} of {} lines, spread {}ms; {}, {}ms)",
                title, offset, raw.offsetMs(), raw.matchedLines(), sent.size(), raw.spreadMs(), span(captured), elapsed);
        return Optional.of(new LyricsAligner.Alignment(offset, raw.matchedLines(), raw.spreadMs()));
    }

    private static Optional<LyricsAligner.Alignment> legacy(String identifier, @Nullable AsrClient asr, List<LyricLine> lines, ScratchCapture.Captured captured,
                                                            String title, long started, LyricsOffsets store) {
        if (asr == null) return Optional.empty();
        String hint = LyricsAligner.languageHint(lines);
        List<AsrClient.Word> words;
        try {
            words = asr.transcribe(captured.wav(), hint, null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Optional<LyricsAligner.Alignment> result = LyricsAligner.align(words, lines, captured.capturedMs());
        long elapsed = System.currentTimeMillis() - started;
        if (result.isPresent()) {
            LyricsAligner.Alignment coarse = result.get();
            OnsetRefiner.Refinement fine = OnsetRefiner.refine(captured.wav(), lines, coarse.offsetMs()).orElse(null);
            long offset = OffsetPolicy.resolve(coarse.offsetMs(), fine);
            result = Optional.of(new LyricsAligner.Alignment(offset, coarse.matchedLines(), coarse.spreadMs()));
            store.put(identifier, offset, LyricsOffsets.SOURCE_AUTO);
            LOGGER.info("aligned lyrics for {}: offset {}ms (asr {}ms from {} lines, spread {}ms; onsets {}; {}, {}ms)",
                    title, offset, coarse.offsetMs(), coarse.matchedLines(), coarse.spreadMs(),
                    fine == null ? "no clear peak" : fine.offsetMs() + "ms z=" + String.format("%.1f", fine.confidence()),
                    span(captured), elapsed);
        } else {
            store.put(identifier, 0, LyricsOffsets.SOURCE_NONE);
            LOGGER.info("lyrics alignment found no reliable match for {} ({} words, {}ms)", title, words.size(), elapsed);
        }
        return result;
    }
}
