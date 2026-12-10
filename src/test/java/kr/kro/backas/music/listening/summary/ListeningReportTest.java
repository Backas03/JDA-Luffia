package kr.kro.backas.music.listening.summary;

import kr.kro.backas.music.listening.ListeningStore;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListeningReportTest {

    private static final long ME = 1L;
    private static final Period.Range RANGE = new Period.Range(0, Long.MAX_VALUE, "11월", "");

    private static long at(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 11, day, hour, minute).atZone(Period.ZONE).toInstant().toEpochMilli();
    }

    private static ListeningStore.ListenRow row(long startedAt, long ms, String title, String outcome, Long endedBy) {
        return new ListeningStore.ListenRow(startedAt, ms, ms, outcome, endedBy, title.toLowerCase(), title, "artist",
                "youtube", "id-" + title, "https://www.youtube.com/watch?v=id-" + title, null);
    }

    private static ListeningStore.ReportSource source(List<ListeningStore.ListenRow> rows, List<ListeningStore.Total> guild) {
        return new ListeningStore.ReportSource(rows, 3, Set.of("b"), guild, guild);
    }

    @Test
    void aggregatesHoursDaysSessionsAndTopTracks() {
        List<ListeningStore.ListenRow> rows = List.of(
                row(at(14, 22, 0), 200_000, "A", "finished", null),
                row(at(14, 22, 4), 200_000, "A", "finished", null),
                row(at(14, 22, 8), 30_000, "B", "skipped", ME),
                row(at(20, 9, 0), 100_000, "B", "skipped", 99L));
        ListeningReport report = ListeningReport.build(source(rows, List.of()), ME, RANGE, id -> id.equals("id-A") ? "j-pop" : null);

        assertEquals(530_000, report.totalMs());
        assertEquals(2, report.tracks());
        assertEquals(4, report.plays());
        assertEquals(22, report.peakHour());
        assertEquals(LocalDate.of(2026, 11, 14), report.bestDay().date());
        assertEquals(430_000, report.longestSession().ms());
        assertEquals("A", report.top().get(0).title());
        assertEquals(2, report.top().get(0).count());
        assertEquals(1, report.newTracks());
        assertEquals("B", report.topNew().title());
        assertEquals("B", report.fastestSkip().title());
        assertEquals(30_000, report.fastestSkip().averageMs());
        assertEquals(List.of(new ListeningReport.Share("J-pop", 1.0)), report.genres());
        assertTrue(report.top().get(0).artwork().get(0).contains("i.ytimg.com/vi/id-A/"));
    }

    @Test
    void gapsLongerThanTenMinutesStartANewSession() {
        List<ListeningStore.ListenRow> rows = List.of(
                row(at(1, 10, 0), 60_000, "A", "finished", null),
                row(at(1, 10, 30), 120_000, "A", "finished", null));
        ListeningReport report = ListeningReport.build(source(rows, List.of()), ME, RANGE, id -> null);
        assertEquals(120_000, report.longestSession().ms());
        assertTrue(report.genres().isEmpty());
    }

    @Test
    void genresBeyondFourSlotsAreGroupedAsOther() {
        Map<String, Long> ms = Map.of("J-pop", 50L, "K-pop", 20L, "록", 10L, "팝", 8L, "재즈", 7L, "기타", 5L);
        List<ListeningReport.Share> shares = ListeningReport.shares(ms);
        assertEquals(5, shares.size());
        assertEquals("J-pop", shares.get(0).label());
        assertEquals("기타", shares.get(4).label());
        assertEquals(0.12, shares.get(4).ratio(), 1e-9);
    }

    @Test
    void rankingShowsTheTopAndTheNeighboursOfALowRank() {
        List<ListeningStore.Total> totals = new ArrayList<>();
        for (int i = 0; i < 20; i++) totals.add(new ListeningStore.Total(100 + i, 1_000_000 - i * 1_000L));
        totals.set(11, new ListeningStore.Total(ME, totals.get(11).listenedMs()));
        ListeningReport.Ranking ranking = ListeningReport.ranking(totals, ME, true);

        assertEquals(12, ranking.rank());
        assertEquals(20, ranking.size());
        assertEquals(1_000, ranking.gapMs());
        assertEquals(List.of(1, 2, 3, 11, 12, 13), ranking.entries().stream().map(ListeningReport.RankEntry::rank).toList());
        assertTrue(ranking.entries().get(4).me());
        assertEquals(60, ranking.topPercent());
    }

    @Test
    void firstPlaceGapIsTheLeadOverSecond() {
        List<ListeningStore.Total> totals = List.of(new ListeningStore.Total(ME, 5_000), new ListeningStore.Total(2, 3_000));
        ListeningReport.Ranking ranking = ListeningReport.ranking(totals, ME, false);
        assertEquals(1, ranking.rank());
        assertEquals(2_000, ranking.gapMs());
        assertTrue(ranking.entries().isEmpty());
    }

    @Test
    void absentUserIsNotRanked() {
        ListeningReport.Ranking ranking = ListeningReport.ranking(List.of(new ListeningStore.Total(2, 3_000)), ME, true);
        assertFalse(ranking.ranked());
        assertEquals(0, ranking.topPercent());
        assertNotNull(ranking.entries());
    }

    @Test
    void videoNotesAreStrippedFromTitles() {
        assertEquals("Supernova", ListeningReport.displayTitle("Supernova [MV]"));
        assertEquals("アイドル", ListeningReport.displayTitle("アイドル (Official Music Video)"));
        assertEquals("[MV]", ListeningReport.displayTitle("[MV]"));
    }
}
