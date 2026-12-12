package kr.kro.backas.music.listening;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListeningStoreTest {

    private static final TrackRef TRACK = new TrackRef("youtube", "abc", "IU - Blueming", "1theK", 200_000, "https://youtu.be/abc", null);
    private static final long GUILD = 7L;

    @TempDir
    Path directory;

    private static PlayRecord play(Long requester, Outcome outcome, Long endedBy, Map<Long, Long> listeners) {
        return new PlayRecord(TRACK, GUILD, Origin.REQUEST, requester, 1_000, 120_000, outcome, endedBy, listeners.size(), listeners);
    }

    private long count(String sql) throws SQLException {
        String url = "jdbc:sqlite:" + directory.resolve(ListeningStore.FILE_NAME).toString().replace('\\', '/');
        try (Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(sql)) {
            row.next();
            return row.getLong(1);
        }
    }

    @Test
    void requestsAndPlaysArePersisted() throws SQLException {
        ListeningStore store = ListeningStore.open(directory);
        assertTrue(store.isEnabled());
        store.recordRequest(TRACK, GUILD, 1L, Origin.REQUEST, 500);
        store.recordPlay(play(1L, Outcome.FINISHED, null, Map.of(1L, 120_000L, 2L, 60_000L)));
        store.recordPlay(play(1L, Outcome.SKIPPED, 2L, Map.of(1L, 5_000L)));
        ListeningStore.Summary summary = store.summary(1L).join();
        store.close();

        assertEquals(new ListeningStore.Summary(false, 1, 2, 125_000), summary);
        assertEquals(1, count("SELECT COUNT(*) FROM track"));
        assertEquals(1, count("SELECT COUNT(*) FROM track WHERE song_key = 'iu|blueming'"));
        assertEquals(2, count("SELECT COUNT(*) FROM play"));
        assertEquals(1, count("SELECT COUNT(*) FROM play WHERE outcome = 'skipped' AND ended_by = 2"));
        assertEquals(3, count("SELECT COUNT(*) FROM play_listener"));
    }

    @Test
    void optedOutUserIsNeverStored() throws SQLException {
        ListeningStore store = ListeningStore.open(directory);
        store.setOptedOut(1L, true, 100).join();
        store.recordRequest(TRACK, GUILD, 1L, Origin.REQUEST, 500);
        store.recordPlay(play(1L, Outcome.SKIPPED, 1L, Map.of(1L, 120_000L, 2L, 60_000L)));
        store.summary(2L).join();
        store.close();

        assertEquals(0, count("SELECT COUNT(*) FROM request"));
        assertEquals(1, count("SELECT COUNT(*) FROM play WHERE requester_id IS NULL AND ended_by IS NULL"));
        assertEquals(1, count("SELECT COUNT(*) FROM play_listener"));
        assertEquals(1, count("SELECT COUNT(*) FROM play_listener WHERE user_id = 2"));
    }

    @Test
    void optOutSurvivesARestartAndCanBeUndone() {
        ListeningStore first = ListeningStore.open(directory);
        first.setOptedOut(1L, true, 100).join();
        first.close();

        ListeningStore second = ListeningStore.open(directory);
        assertTrue(second.isOptedOut(1L));
        assertTrue(second.summary(1L).join().optedOut());
        second.setOptedOut(1L, false, 200).join();
        second.close();

        ListeningStore third = ListeningStore.open(directory);
        assertFalse(third.isOptedOut(1L));
        third.close();
    }

    @Test
    void deletingAUserKeepsOtherListeners() throws SQLException {
        ListeningStore store = ListeningStore.open(directory);
        store.recordRequest(TRACK, GUILD, 1L, Origin.PLAYLIST, 500);
        store.recordPlay(play(1L, Outcome.SKIPPED, 1L, Map.of(1L, 120_000L, 2L, 60_000L)));
        int removed = store.deleteUser(1L).join();
        ListeningStore.Summary summary = store.summary(1L).join();
        store.close();

        assertEquals(4, removed);
        assertEquals(new ListeningStore.Summary(false, 0, 0, 0), summary);
        assertEquals(1, count("SELECT COUNT(*) FROM play WHERE requester_id IS NULL AND ended_by IS NULL"));
        assertEquals(1, count("SELECT COUNT(*) FROM play_listener WHERE user_id = 2"));
    }

    @Test
    void disabledStoreAcceptsEverythingAndStoresNothing() {
        ListeningStore store = ListeningStore.disabled();
        assertFalse(store.isEnabled());
        store.recordRequest(TRACK, GUILD, 1L, Origin.REQUEST, 500);
        store.recordPlay(play(1L, Outcome.FINISHED, null, Map.of(1L, 120_000L)));
        assertEquals(0, store.deleteUser(1L).join());
        assertEquals(new ListeningStore.Summary(false, 0, 0, 0), store.summary(1L).join());
        store.close();
    }

    @Test
    void reportCollectsMyRowsAndRanksPerGuild() {
        ListeningStore store = ListeningStore.open(directory);
        TrackRef art = new TrackRef("spotify", "s1", "Song", "Artist", 200_000, null, null, "https://img/s1.jpg");
        store.recordRequest(art, GUILD, 1L, Origin.REQUEST, 1_500);
        store.recordRequest(art, GUILD, 1L, Origin.PLAYLIST, 1_600);
        store.recordPlay(new PlayRecord(art, GUILD, Origin.REQUEST, 1L, 1_000, 200_000, Outcome.FINISHED, null, 2,
                Map.of(1L, 200_000L, 2L, 300_000L)));
        store.recordPlay(new PlayRecord(art, 8L, Origin.REQUEST, 1L, 2_000, 200_000, Outcome.SKIPPED, 1L, 1,
                Map.of(3L, 900_000L)));
        store.recordPlay(new PlayRecord(TRACK, GUILD, Origin.REQUEST, 1L, 50_000, 200_000, Outcome.FINISHED, null, 1,
                Map.of(1L, 10_000L)));
        ListeningStore.ReportSource source = store.report(1L, GUILD, 1, 10_000).join();
        store.close();

        assertEquals(1, source.rows().size());
        assertEquals("https://img/s1.jpg", source.rows().get(0).artworkUrl());
        assertEquals(1, source.requests());
        assertTrue(source.newSongKeys().contains(art.songKey()));
        assertEquals(java.util.List.of(new ListeningStore.Total(2L, 300_000), new ListeningStore.Total(1L, 200_000)), source.guild());
        assertEquals(3L, source.global().get(0).userId());
        assertEquals(3, source.global().size());
    }
}
