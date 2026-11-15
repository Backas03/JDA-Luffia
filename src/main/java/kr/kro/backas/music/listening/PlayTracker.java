package kr.kro.backas.music.listening;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

public final class PlayTracker {

    static final long MIN_PLAYED_MS = 1_000;

    private final long guildId;
    private final Consumer<PlayRecord> sink;
    private final Supplier<Set<Long>> presentListeners;
    private final LongSupplier clock;
    private final Map<Long, Double> listened = new HashMap<>();

    private TrackRef track;
    private Origin origin;
    private Long requesterId;
    private long startedAt;
    private double playedMs;
    private double creditedMs;
    private int listenerCount;
    private Object expectedToken;
    private Outcome expectedOutcome;
    private Long expectedActor;

    public PlayTracker(long guildId, Consumer<PlayRecord> sink, Supplier<Set<Long>> presentListeners) {
        this(guildId, sink, presentListeners, System::currentTimeMillis);
    }

    PlayTracker(long guildId, Consumer<PlayRecord> sink, Supplier<Set<Long>> presentListeners, LongSupplier clock) {
        this.guildId = guildId;
        this.sink = sink;
        this.presentListeners = presentListeners;
        this.clock = clock;
    }

    public synchronized void start(TrackRef started, Origin startedOrigin, @Nullable Long requester) {
        if (track != null) finish(Outcome.STOPPED, null);
        track = started;
        origin = startedOrigin;
        requesterId = requester;
        startedAt = clock.getAsLong();
        credit();
    }

    public synchronized void advance(double ms) {
        if (track != null) playedMs += ms;
    }

    public synchronized void sample() {
        if (track != null) credit();
    }

    public synchronized void expect(Object token, Outcome outcome, @Nullable Long actorId) {
        expectedToken = token;
        expectedOutcome = outcome;
        expectedActor = actorId;
    }

    public synchronized void end(Object token, Outcome natural) {
        boolean expected = expectedToken != null && expectedToken == token;
        Outcome outcome = expected ? expectedOutcome : natural;
        Long actor = expected ? expectedActor : null;
        expectedToken = null;
        expectedOutcome = null;
        expectedActor = null;
        if (track == null) return;
        credit();
        finish(outcome, actor);
    }

    private void credit() {
        Set<Long> present = presentListeners.get();
        double delta = playedMs - creditedMs;
        creditedMs = playedMs;
        listenerCount = Math.max(listenerCount, present.size());
        for (Long userId : present) listened.merge(userId, delta, Double::sum);
    }

    private void finish(Outcome outcome, @Nullable Long actor) {
        long played = Math.round(playedMs);
        Map<Long, Long> listeners = new HashMap<>();
        for (Map.Entry<Long, Double> entry : listened.entrySet()) {
            long ms = Math.round(entry.getValue());
            if (ms >= MIN_PLAYED_MS) listeners.put(entry.getKey(), ms);
        }
        PlayRecord record = new PlayRecord(track, guildId, origin, requesterId, startedAt, played, outcome, actor,
                listenerCount, listeners);
        track = null;
        origin = null;
        requesterId = null;
        playedMs = 0;
        creditedMs = 0;
        listenerCount = 0;
        listened.clear();
        if (outcome == Outcome.SKIPPED || played >= MIN_PLAYED_MS) sink.accept(record);
    }
}
