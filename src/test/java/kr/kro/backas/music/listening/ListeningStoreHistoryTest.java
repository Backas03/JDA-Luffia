package kr.kro.backas.music.listening;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListeningStoreHistoryTest {

    private static final long GUILD = 7L;

    @TempDir
    Path directory;

    private static TrackRef track(String id, String title) {
        return new TrackRef("youtube", id, title, "Artist", 200_000, "https://youtu.be/" + id, null);
    }

    private static PlayRecord play(TrackRef track, long startedAt, Outcome outcome, Long endedBy, Map<Long, Long> listeners) {
        return new PlayRecord(track, GUILD, Origin.REQUEST, 1L, startedAt, 120_000, outcome, endedBy, listeners.size(), listeners);
    }

    @Test
    void returnsOnlyTheCallersRowsWithSkipAttribution() {
        ListeningStore store = ListeningStore.open(directory);
        store.recordRequest(track("a", "Alpha"), GUILD, 1L, Origin.REQUEST, 100);
        store.recordRequest(track("b", "Beta"), GUILD, 2L, Origin.REQUEST, 200);
        store.recordRequest(track("c", "Gamma"), GUILD, 1L, Origin.AI_PICK, 300);
        store.recordPlay(play(track("a", "Alpha"), 1_000, Outcome.FINISHED, null, Map.of(1L, 200_000L, 2L, 50_000L)));
        store.recordPlay(play(track("b", "Beta"), 2_000, Outcome.SKIPPED, 1L, Map.of(1L, 30_000L, 2L, 30_000L)));
        store.recordPlay(play(track("c", "Gamma"), 3_000, Outcome.SKIPPED, 2L, Map.of(1L, 40_000L, 2L, 40_000L)));
        store.recordPlay(play(track("d", "Delta"), 4_000, Outcome.FINISHED, null, Map.of(2L, 200_000L)));
        ListeningHistory history = store.history(1L, 100).join();
        store.close();

        List<ListeningHistory.Listen> listens = history.listens();
        assertEquals(List.of("c", "b", "a"), listens.stream().map(l -> l.track().identifier()).toList());
        assertEquals(List.of(false, true, false), listens.stream().map(ListeningHistory.Listen::skippedBySelf).toList());
        assertEquals(List.of(3_000L, 2_000L, 1_000L), listens.stream().map(ListeningHistory.Listen::startedAt).toList());
        assertEquals(List.of(40_000L, 30_000L, 200_000L), listens.stream().map(ListeningHistory.Listen::listenedMs).toList());
        assertEquals(Outcome.SKIPPED, listens.get(0).outcome());
        assertEquals("artist|alpha", listens.get(2).songKey());
        assertEquals(track("a", "Alpha"), listens.get(2).track());

        List<ListeningHistory.Request> requests = history.requests();
        assertEquals(List.of("c", "a"), requests.stream().map(r -> r.track().identifier()).toList());
        assertEquals(List.of(Origin.AI_PICK, Origin.REQUEST), requests.stream().map(ListeningHistory.Request::origin).toList());
        assertEquals(List.of(300L, 100L), requests.stream().map(ListeningHistory.Request::requestedAt).toList());
    }

    @Test
    void optedOutOrUnknownUsersGetNothing() {
        ListeningStore store = ListeningStore.open(directory);
        store.recordRequest(track("a", "Alpha"), GUILD, 1L, Origin.REQUEST, 100);
        store.recordPlay(play(track("a", "Alpha"), 1_000, Outcome.FINISHED, null, Map.of(1L, 200_000L)));
        assertFalse(store.history(1L, 100).join().listens().isEmpty());
        store.setOptedOut(1L, true, 500).join();
        ListeningHistory optedOut = store.history(1L, 100).join();
        ListeningHistory unknown = store.history(9L, 100).join();
        store.close();

        assertEquals(ListeningHistory.EMPTY, optedOut);
        assertTrue(unknown.listens().isEmpty());
        assertTrue(unknown.requests().isEmpty());
    }

    @Test
    void disabledStoreGetsNothing() {
        assertEquals(ListeningHistory.EMPTY, ListeningStore.disabled().history(1L, 100).join());
    }

    @Test
    void keepsOnlyTheMostRecentRows() {
        ListeningStore store = ListeningStore.open(directory);
        for (int i = 0; i < 5; i++) {
            TrackRef track = track("t" + i, "Song " + i);
            store.recordRequest(track, GUILD, 1L, Origin.REQUEST, i * 100L);
            store.recordPlay(play(track, i * 1_000L, Outcome.FINISHED, null, Map.of(1L, 100_000L)));
        }
        ListeningHistory history = store.history(1L, 3).join();
        store.close();

        assertEquals(List.of("t4", "t3", "t2"), history.listens().stream().map(l -> l.track().identifier()).toList());
        assertEquals(List.of("t4", "t3", "t2"), history.requests().stream().map(r -> r.track().identifier()).toList());
    }
}
