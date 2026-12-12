package kr.kro.backas.music.ai;

import kr.kro.backas.music.listening.ListeningHistory;
import kr.kro.backas.music.listening.Origin;
import kr.kro.backas.music.listening.Outcome;
import kr.kro.backas.music.listening.TrackRef;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TasteProfileTest {

    private static final long NOW = 1_000L * 24 * 60 * 60 * 1000;
    private static final long DAY = 24L * 60 * 60 * 1000;

    private static TrackRef track(String id) {
        return new TrackRef("youtube", id, "Song " + id, "Artist", 200_000, "https://youtu.be/" + id, null);
    }

    private static ListeningHistory.Listen listen(String key, String id, long at, long listenedMs, boolean skippedBySelf) {
        return new ListeningHistory.Listen(track(id), key, at, listenedMs,
                skippedBySelf ? Outcome.SKIPPED : Outcome.FINISHED, skippedBySelf);
    }

    private static ListeningHistory.Request request(String key, String id, long at, Origin origin) {
        return new ListeningHistory.Request(track(id), key, at, origin);
    }

    private static TasteProfile build(List<ListeningHistory.Listen> listens, List<ListeningHistory.Request> requests) {
        return TasteProfile.build(new ListeningHistory(listens, requests), NOW);
    }

    private static double score(TasteProfile profile, String key) {
        return profile.songs().stream().filter(s -> s.songKey().equals(key)).findFirst().orElseThrow().score();
    }

    @Test
    void listensCountTheirCompletionRatioCappedAtOne() {
        TasteProfile profile = build(List.of(
                listen("half", "h", NOW, 100_000, false),
                listen("over", "o", NOW, 500_000, false)), List.of());

        assertEquals(0.5, score(profile, "half"), 1e-9);
        assertEquals(1.0, score(profile, "over"), 1e-9);
        assertEquals(List.of("over", "half"), profile.songs().stream().map(TasteProfile.Song::songKey).toList());
    }

    @Test
    void shortListensAreIgnored() {
        TasteProfile profile = build(List.of(listen("short", "s", NOW, 19_000, false)), List.of());

        assertTrue(profile.songs().isEmpty());
        assertEquals(Set.of("short"), profile.recentSongKeys());
    }

    @Test
    void olderListensWeighLessWithAThirtyDayHalfLife() {
        TasteProfile profile = build(List.of(
                listen("old", "o", NOW - 60 * DAY, 200_000, false),
                listen("new", "n", NOW - DAY, 200_000, false)), List.of());

        assertEquals(0.25, score(profile, "old"), 1e-9);
        assertEquals(List.of("new", "old"), profile.songs().stream().map(TasteProfile.Song::songKey).toList());
    }

    @Test
    void explicitRequestsAddABonusButAiPicksDoNot() {
        TasteProfile profile = build(List.of(listen("heard", "h", NOW, 100_000, false)), List.of(
                request("heard", "h", NOW, Origin.REQUEST),
                request("asked", "a", NOW - 30 * DAY, Origin.REQUEST),
                request("ai", "i", NOW, Origin.AI_PICK)));

        assertEquals(1.0, score(profile, "heard"), 1e-9);
        assertEquals(0.25, score(profile, "asked"), 1e-9);
        assertEquals(List.of("heard", "asked"), profile.songs().stream().map(TasteProfile.Song::songKey).toList());
    }

    @Test
    void ownSkipsSubtractAndCanDropASong() {
        TasteProfile profile = build(List.of(
                listen("skipped", "s", NOW, 30_000, true),
                listen("quick", "q", NOW, 5_000, true),
                listen("other", "o", NOW, 30_000, false)), List.of());

        assertEquals(List.of("other"), profile.songs().stream().map(TasteProfile.Song::songKey).toList());
        assertEquals(0.15, score(profile, "other"), 1e-9);
    }

    @Test
    void uploadsOfTheSameSongAreMergedUnderTheMostRecentOne() {
        TasteProfile profile = build(List.of(
                listen("song", "first", NOW - DAY * 2, 200_000, false),
                listen("song", "second", NOW - DAY, 200_000, false),
                listen("other", "x", NOW - DAY * 3, 200_000, false)), List.of());

        assertEquals(2, profile.songs().size());
        TasteProfile.Song top = profile.songs().get(0);
        assertEquals("song", top.songKey());
        assertEquals("second", top.track().identifier());
        assertEquals(TasteProfile.decay(NOW, NOW - DAY * 2) + TasteProfile.decay(NOW, NOW - DAY), top.score(), 1e-9);
    }

    @Test
    void recentlyHeardCoversTheLatestThirtyListens() {
        List<ListeningHistory.Listen> listens = new ArrayList<>();
        for (int i = 0; i < 35; i++) listens.add(listen("k" + i, "id" + i, NOW - (35 - i) * 1000L, 200_000, false));
        TasteProfile profile = build(listens, List.of());

        assertEquals(TasteProfile.RECENT_LISTENS, profile.recentSongKeys().size());
        assertTrue(profile.recentSongKeys().contains("k34"));
        assertTrue(profile.recentSongKeys().contains("k5"));
        assertFalse(profile.recentSongKeys().contains("k4"));
        assertTrue(profile.recentLookupKeys().contains("id:id34"));
        assertFalse(profile.recentLookupKeys().contains("id:id4"));
    }

    @Test
    void keepsOnlyTheTopSongs() {
        List<ListeningHistory.Listen> listens = new ArrayList<>();
        for (int i = 0; i < 50; i++) listens.add(listen("k" + i, "id" + i, NOW - i * DAY, 200_000, false));
        TasteProfile profile = build(listens, List.of());

        assertEquals(TasteProfile.PROFILE_SIZE, profile.songs().size());
        assertEquals("k0", profile.songs().get(0).songKey());
        assertEquals("k39", profile.songs().get(TasteProfile.PROFILE_SIZE - 1).songKey());
    }
}
