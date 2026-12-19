package kr.kro.backas.music.lyrics;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.Main;
import kr.kro.backas.config.Config;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.TrackCard;
import kr.kro.backas.music.lyrics.sync.LyricsTranscriber;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

final class TranscriptFollower {

    static final long POLL_MS = 15_000;
    static final long RETRY_MS = 60_000;
    static final int MAX_FAILURES = 3;
    private static final Logger LOGGER = LoggerFactory.getLogger(TranscriptFollower.class);
    private static final Set<TrackCard> FOLLOWING = ConcurrentHashMap.newKeySet();

    private final MusicPlayerClient client;
    private final AudioTrack track;
    private final TrackCard card;
    private long from = -1;
    private boolean grown;
    private int failures;

    private TranscriptFollower(MusicPlayerClient client, AudioTrack track, TrackCard card) {
        this.client = client;
        this.track = track;
        this.card = card;
    }

    static void follow(MusicPlayerClient client, AudioTrack track, TrackCard card) {
        if (!Config.get().asr().transcribe().enabled() || !FOLLOWING.add(card)) return;
        TranscriptFollower follower = new TranscriptFollower(client, track, card);
        follower.guarded(() -> TranslationJobs.EXECUTOR.execute(() -> follower.guarded(() -> {
            follower.from = LyricsTranscriber.uncoveredFrom(track);
            follower.step();
        })));
    }

    private void step() {
        AudioTrack playing = client.getAudioPlayer().getPlayingTrack();
        LyricsSession session = playing == null ? null : shownSession();
        if (session == null) {
            stop();
            return;
        }
        if (from >= 0 && !LyricsTranscriber.isEnabled()) {
            if (grown) show(session);
            later(RETRY_MS);
            return;
        }
        if (LyricsTranscriber.extensionDue(from, playing.getPosition())) {
            LyricsTranscriber.extend(client, track)
                    .whenCompleteAsync((next, error) -> guarded(() -> extended(next, error)), TranslationJobs.EXECUTOR);
            return;
        }
        if (grown) show(session);
        if (from >= 0) later(POLL_MS);
        else stop();
    }

    private void stop() {
        FOLLOWING.remove(card);
        if (from >= 0 && client.getAudioPlayer().getPlayingTrack() != null && shownSession() != null) follow(client, track, card);
    }

    private void extended(@Nullable Long next, @Nullable Throwable error) {
        if (error == null && next != null && (next < 0 || next > from)) {
            from = next;
            grown = true;
            failures = 0;
            step();
            return;
        }
        if (++failures >= MAX_FAILURES) {
            from = -1;
            step();
            return;
        }
        LyricsSession session = shownSession();
        if (session != null && grown) show(session);
        later(RETRY_MS);
    }

    @Nullable
    private LyricsSession shownSession() {
        LyricsSession session = client.getLyricsSession();
        boolean shown = session != null && !card.isClosed() && client.isCurrentTrack(track) && session.isForTrack(track)
                && card.isPresentedBy(session) && session.lyrics().aiGenerated();
        return shown ? session : null;
    }

    private void later(long delayMs) {
        Main.getLuffia().getMusicPlayerController().getLyricsScheduler().schedule(
                () -> guarded(() -> TranslationJobs.EXECUTOR.execute(() -> guarded(this::step))), delayMs, TimeUnit.MILLISECONDS);
    }

    private void guarded(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            FOLLOWING.remove(card);
            LOGGER.warn("stopped extending the transcribed lyrics for {}", track.getInfo().title, e);
        }
    }

    private void show(LyricsSession session) {
        Lyrics shown = session.lyrics();
        Lyrics extended = LyricsTranscriber.cached(track);
        grown = false;
        if (extended == null || extended.synced().equals(shown.synced())) return;
        TranslationClient translator = Main.getLuffia().getMusicPlayerController().getTranslationClient();
        if (translator != null && translator.isEnabled()) {
            List<String> before = texts(shown);
            List<String> after = texts(extended);
            Map<Integer, String> carried = carriedTranslations(before, after, translator.cacheFor(TranslationJobs.cacheKey("synced", before)));
            if (!carried.isEmpty()) {
                String key = TranslationJobs.cacheKey("synced", after);
                carried.forEach(translator.cacheFor(key)::putIfAbsent);
                translator.persist(key);
            }
        }
        LyricsPresenter.presentSynced(client, track, card, extended);
    }

    private static List<String> texts(Lyrics lyrics) {
        List<String> texts = new ArrayList<>(lyrics.synced().size());
        for (LyricLine line : lyrics.synced()) texts.add(line.text());
        return texts;
    }

    static Map<Integer, String> carriedTranslations(List<String> before, List<String> after, Map<Integer, String> translated) {
        Map<Integer, String> carried = new LinkedHashMap<>();
        for (int i = 0; i < before.size() && i < after.size() && before.get(i).equals(after.get(i)); i++) {
            String text = translated.get(i);
            if (text != null && !text.isBlank()) carried.put(i, text);
        }
        return carried;
    }
}
