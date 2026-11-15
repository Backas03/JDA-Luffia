package kr.kro.backas.music.listening;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayTrackerTest {

    private static final TrackRef TRACK = new TrackRef("youtube", "abc", "IU - Blueming", "1theK", 200_000, null, null);
    private static final long GUILD = 7L;

    private final List<PlayRecord> records = new ArrayList<>();
    private final Set<Long> present = new HashSet<>();
    private final PlayTracker tracker = new PlayTracker(GUILD, records::add, () -> Set.copyOf(present), () -> 1_000L);

    @Test
    void finishedPlayCreditsEveryoneWhoStayed() {
        present.addAll(Set.of(1L, 2L));
        tracker.start(TRACK, Origin.REQUEST, 1L);
        tracker.advance(200_000);
        tracker.end(new Object(), Outcome.FINISHED);

        PlayRecord record = records.get(0);
        assertEquals(Outcome.FINISHED, record.outcome());
        assertEquals(200_000, record.playedMs());
        assertEquals(1L, record.requesterId());
        assertEquals(1_000L, record.startedAt());
        assertEquals(2, record.listenerCount());
        assertEquals(Map.of(1L, 200_000L, 2L, 200_000L), record.listeners());
    }

    @Test
    void listenerIsCreditedOnlyWhilePresent() {
        present.add(1L);
        tracker.start(TRACK, Origin.AUTOPLAY, null);
        tracker.advance(60_000);
        tracker.sample();
        present.add(2L);
        tracker.advance(30_000);
        tracker.sample();
        present.remove(1L);
        tracker.advance(10_000);
        tracker.end(new Object(), Outcome.FINISHED);

        PlayRecord record = records.get(0);
        assertEquals(Map.of(1L, 90_000L, 2L, 40_000L), record.listeners());
        assertEquals(2, record.listenerCount());
        assertNull(record.requesterId());
    }

    @Test
    void skipIsRecordedWithItsActor() {
        present.add(1L);
        Object playing = new Object();
        tracker.start(TRACK, Origin.AUTOPLAY, null);
        tracker.advance(500);
        tracker.expect(playing, Outcome.SKIPPED, 9L);
        tracker.end(playing, Outcome.STOPPED);

        PlayRecord record = records.get(0);
        assertEquals(Outcome.SKIPPED, record.outcome());
        assertEquals(9L, record.endedBy());
        assertEquals(500, record.playedMs());
        assertTrue(record.listeners().isEmpty());
    }

    @Test
    void expectationForAnotherTrackIsIgnored() {
        tracker.start(TRACK, Origin.REQUEST, 1L);
        tracker.advance(5_000);
        tracker.expect(new Object(), Outcome.SKIPPED, 9L);
        tracker.end(new Object(), Outcome.FINISHED);
        tracker.start(TRACK, Origin.REQUEST, 1L);
        tracker.advance(5_000);
        tracker.end(new Object(), Outcome.FINISHED);

        assertEquals(Outcome.FINISHED, records.get(0).outcome());
        assertNull(records.get(0).endedBy());
        assertEquals(Outcome.FINISHED, records.get(1).outcome());
    }

    @Test
    void barelyStartedPlayIsDropped() {
        tracker.start(TRACK, Origin.REQUEST, 1L);
        tracker.advance(200);
        tracker.end(new Object(), Outcome.STOPPED);
        assertTrue(records.isEmpty());
    }

    @Test
    void nothingIsRecordedWithoutAStartedPlay() {
        tracker.advance(60_000);
        tracker.sample();
        tracker.end(new Object(), Outcome.FINISHED);
        assertTrue(records.isEmpty());
    }

    @Test
    void newStartClosesAnUnfinishedPlay() {
        tracker.start(TRACK, Origin.REQUEST, 1L);
        tracker.advance(30_000);
        tracker.start(TRACK, Origin.REQUEST, 2L);
        tracker.advance(10_000);
        tracker.end(new Object(), Outcome.FINISHED);

        assertEquals(2, records.size());
        assertEquals(Outcome.STOPPED, records.get(0).outcome());
        assertEquals(30_000, records.get(0).playedMs());
        assertEquals(10_000, records.get(1).playedMs());
    }
}
