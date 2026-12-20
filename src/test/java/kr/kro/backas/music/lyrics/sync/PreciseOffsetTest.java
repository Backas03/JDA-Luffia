package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.LyricsSession;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreciseOffsetTest {

    private static final long CAPTURED_MS = 90_000;

    private static List<LyricLine> lines(long... times) {
        List<LyricLine> lines = new ArrayList<>();
        for (int i = 0; i < times.length; i++) lines.add(new LyricLine(times[i], "line " + i));
        return lines;
    }

    private static List<LineAlignClient.LineResult> onsets(Long... onsets) {
        List<LineAlignClient.LineResult> results = new ArrayList<>();
        for (Long onset : onsets) results.add(new LineAlignClient.LineResult(onset, onset == null ? 0 : 0.8));
        return results;
    }

    @Test
    void selectsSungLinesThatEndTwentySecondsBeforeTheCaptureDoes() {
        List<LyricLine> all = List.of(
                new LyricLine(5_000, "first"),
                new LyricLine(12_000, ""),
                new LyricLine(18_000, LyricsSession.REST),
                new LyricLine(25_000, "second"),
                new LyricLine(40_000, "third"),
                new LyricLine(69_999, "fourth"),
                new LyricLine(70_000, "too late"),
                new LyricLine(85_000, "far too late"));
        List<LyricLine> selected = PreciseOffset.select(all, CAPTURED_MS);
        assertEquals(List.of("first", "second", "third", "fourth"), selected.stream().map(LyricLine::text).toList());
    }

    @Test
    void keepsOnlyTheFirstSungLineOfLinesSharingATime() {
        List<LyricLine> bilingual = List.of(
                new LyricLine(5_000, ""),
                new LyricLine(5_000, "夜に駆ける"),
                new LyricLine(5_000, "밤을 달리다"),
                new LyricLine(15_000, "沈むように"),
                new LyricLine(15_000, "가라앉듯이"),
                new LyricLine(25_000, "溶けてゆくように"),
                new LyricLine(25_000, "녹아가듯이"));
        assertEquals(List.of("夜に駆ける", "沈むように", "溶けてゆくように"),
                PreciseOffset.select(bilingual, CAPTURED_MS).stream().map(LyricLine::text).toList());
    }

    @Test
    void selectsNothingWhenFewerThanThreeLinesFit() {
        assertTrue(PreciseOffset.select(lines(10_000, 30_000, 75_000), CAPTURED_MS).isEmpty());
        assertTrue(PreciseOffset.select(lines(10_000, 20_000, 30_000), 40_000).isEmpty());
        assertEquals(3, PreciseOffset.select(lines(10_000, 20_000, 30_000), 50_001).size());
    }

    @Test
    void aSongThatStartsSingingEarlyIsHeardFromItsStart() {
        assertEquals(0, PreciseOffset.windowStart(lines(10_000, 30_000, 69_999, 75_000), CAPTURED_MS));
        assertEquals(0, PreciseOffset.windowStart(lines(), CAPTURED_MS));
    }

    @Test
    void aLongIntroMovesTheWindowToFifteenSecondsBeforeTheFirstSungLine() {
        List<LyricLine> late = lines(59_380, 66_930, 74_320, 81_780, 89_280, 96_900);
        assertTrue(PreciseOffset.select(late, CAPTURED_MS).isEmpty());
        assertEquals(44_380, PreciseOffset.windowStart(late, CAPTURED_MS));
        assertEquals(6, PreciseOffset.select(PreciseOffset.shift(late, 44_380), CAPTURED_MS).size());
    }

    @Test
    void theWindowSkipsALoneOpeningLineAndUnsungLines() {
        List<LyricLine> scattered = List.of(
                new LyricLine(5_000, "yeah"),
                new LyricLine(90_000, ""),
                new LyricLine(95_000, LyricsSession.REST),
                new LyricLine(100_000, "one"),
                new LyricLine(105_000, "two"),
                new LyricLine(110_000, "three"));
        assertEquals(85_000, PreciseOffset.windowStart(scattered, CAPTURED_MS));
    }

    @Test
    void lyricsTooSparseForAnyWindowStayAtTheStart() {
        assertEquals(0, PreciseOffset.windowStart(lines(80_000, 160_000, 240_000, 320_000), CAPTURED_MS));
    }

    @Test
    void shiftingDropsLinesBeforeTheWindowAndCountsFromItsStart() {
        List<LyricLine> all = lines(10_000, 44_380, 59_380, 66_930);
        assertSame(all, PreciseOffset.shift(all, 0));
        List<LyricLine> shifted = PreciseOffset.shift(all, 44_380);
        assertEquals(List.of(0L, 15_000L, 22_550L), shifted.stream().map(LyricLine::timeMs).toList());
        assertEquals(List.of("line 1", "line 2", "line 3"), shifted.stream().map(LyricLine::text).toList());
    }

    @Test
    void offsetIsLyricTimeMinusTheSungOnset() {
        List<LyricLine> sent = lines(10_000, 20_000, 30_000, 40_000);
        Optional<LyricsAligner.Alignment> late = PreciseOffset.compute(sent, onsets(12_000L, 22_010L, 31_990L, 42_000L), CAPTURED_MS);
        assertEquals(-2_000, late.orElseThrow().offsetMs());
        assertEquals(4, late.get().matchedLines());
        assertEquals(20, late.get().spreadMs());
        Optional<LyricsAligner.Alignment> early = PreciseOffset.compute(sent, onsets(7_500L, 17_500L, 27_500L, 37_500L), CAPTURED_MS);
        assertEquals(2_500, early.orElseThrow().offsetMs());
    }

    @Test
    void roundsTheMedianToTenMilliseconds() {
        List<LyricLine> sent = lines(10_000, 20_000, 30_000);
        assertEquals(-1_240, PreciseOffset.compute(sent, onsets(11_236L, 21_238L, 31_240L), CAPTURED_MS).orElseThrow().offsetMs());
    }

    @Test
    void dropsOutliersBeyondSevenHundredMilliseconds() {
        List<LyricLine> sent = lines(10_000, 20_000, 30_000, 40_000, 50_000);
        Optional<LyricsAligner.Alignment> result = PreciseOffset.compute(sent,
                onsets(11_000L, 21_100L, 30_900L, 45_000L, null), CAPTURED_MS);
        assertEquals(-1_000, result.orElseThrow().offsetMs());
        assertEquals(3, result.get().matchedLines());
        assertEquals(200, result.get().spreadMs());
    }

    @Test
    void needsAtLeastThreeLinesWithAnOnset() {
        List<LyricLine> sent = lines(10_000, 20_000, 30_000, 40_000);
        assertTrue(PreciseOffset.compute(sent, onsets(11_000L, 21_000L, null, null), CAPTURED_MS).isEmpty());
        assertTrue(PreciseOffset.compute(sent, onsets(11_000L, 21_000L, 31_000L), CAPTURED_MS).isEmpty());
        assertTrue(PreciseOffset.compute(sent, onsets(11_000L, 21_000L, 95_000L, -5L), CAPTURED_MS).isEmpty());
    }

    @Test
    void needsHalfOfThePlacedLinesToAgree() {
        List<LyricLine> sent = lines(10_000, 20_000, 30_000, 40_000, 50_000, 60_000, 70_000);
        Optional<LyricsAligner.Alignment> split = PreciseOffset.compute(sent,
                onsets(11_000L, 21_000L, 31_000L, 45_000L, 47_000L, 64_000L, 79_000L), CAPTURED_MS);
        assertTrue(split.isEmpty());
        Optional<LyricsAligner.Alignment> scattered = PreciseOffset.compute(lines(10_000, 20_000, 30_000, 40_000),
                onsets(11_000L, 23_000L, 35_000L, 47_000L), CAPTURED_MS);
        assertTrue(scattered.isEmpty());
        Optional<LyricsAligner.Alignment> enough = PreciseOffset.compute(lines(10_000, 20_000, 30_000, 40_000, 50_000, 60_000),
                onsets(11_000L, 21_000L, 31_000L, 41_100L, 55_000L, 57_000L), CAPTURED_MS);
        assertEquals(-1_000, enough.orElseThrow().offsetMs());
    }

    @Test
    void trustsTheLyricsWhenTheOffsetIsWithinTheFineBand() {
        assertEquals(0, PreciseOffset.resolve(150));
        assertEquals(0, PreciseOffset.resolve(-199));
        assertEquals(-200, PreciseOffset.resolve(-200));
        assertEquals(1_240, PreciseOffset.resolve(1_240));
    }
}
