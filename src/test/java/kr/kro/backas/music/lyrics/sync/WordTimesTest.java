package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.WordMark;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WordTimesTest {

    @Test
    void wordsFillUntilTheNextWordStarts() {
        assertEquals(List.of(mark(0, 1_000), mark(3, 1_500), mark(4, 1_500), mark(9, 2_400)),
                WordTimes.marksOf("The night", List.of(word("The ", 1_000L, 1_300L), word("night", 1_500L, 2_000L))));
    }

    @Test
    void aLongRestBetweenWordsStopsTheFill() {
        List<WordMark> marks = WordTimes.marksOf("君 を", List.of(word("君 ", 1_000L, 1_200L), word("を", 5_000L, 5_300L)));
        assertEquals(List.of(mark(0, 1_000), mark(1, 1_200 + WordTimes.TAIL_MS), mark(2, 5_000), mark(3, 5_300 + WordTimes.TAIL_MS)), marks);
    }

    @Test
    void wordsWithoutATimeOrOutOfOrderAreSkipped() {
        assertEquals(List.of(mark(0, 1_000), mark(1, 2_000), mark(3, 2_000), mark(4, 2_500)), WordTimes.marksOf("abcd",
                List.of(word("a", 1_000L, 1_200L), word("b", null, null), word("c", 500L, 700L), word("d", 2_000L, 2_100L))));
    }

    @Test
    void repeatedWordsAreFoundOneAfterAnother() {
        assertEquals(List.of(0, 2, 3, 5), WordTimes.marksOf("la la", List.of(word("la ", 0L, 100L), word("la", 200L, 300L)))
                .stream().map(WordMark::at).toList());
    }

    @Test
    void wordsThatAreNotInTheLineGiveNothing() {
        assertTrue(WordTimes.marksOf("君を", List.of(word("僕", 1_000L, 1_200L))).isEmpty());
        assertTrue(WordTimes.marksOf("君を", List.of()).isEmpty());
    }

    @Test
    void timesStayWithTheirLineWhenRestsAreInBetween() {
        List<LyricLine> lines = List.of(line(1_000, "a"), line(2_000, ""), line(3_000, "b"));
        List<List<WordMark>> marks = WordTimes.place(lines, List.of(0, 2), List.of(heard("a", 1_200), heard("b", 3_200)));
        assertEquals(3, marks.size());
        assertEquals(1_200, marks.get(0).getFirst().ms());
        assertTrue(marks.get(1).isEmpty());
        assertEquals(3_200, marks.get(2).getFirst().ms());
    }

    @Test
    void aSongThatStartsLateKeepsItsTimesButStrayLinesAreDropped() {
        List<LyricLine> lines = List.of(line(1_000, "a"), line(5_000, "b"), line(9_000, "c"), line(20_000, "d"));
        List<List<WordMark>> marks = WordTimes.place(lines, List.of(0, 1, 2, 3),
                List.of(heard("a", 6_000), heard("b", 10_000), heard("c", 18_500), heard("d", 25_000)));
        assertEquals(List.of(true, true, false, true), marks.stream().map(line -> !line.isEmpty()).toList());
    }

    @Test
    void aLineThatOvertakesTheNextOneIsDropped() {
        List<LyricLine> lines = List.of(line(1_000, "a"), line(2_000, "b"), line(3_000, "c"));
        List<List<WordMark>> marks = WordTimes.place(lines, List.of(0, 1, 2), List.of(heard("a", 1_000), heard("b", 3_100), heard("c", 3_000)));
        assertEquals(List.of(true, false, true), marks.stream().map(line -> !line.isEmpty()).toList());
    }

    @Test
    void aLineIsFullySungBeforeTheNextOneTakesOver() {
        List<LyricLine> lines = List.of(line(1_000, "a"), line(1_600, "b"), line(1_650, "c"));
        List<List<WordMark>> marks = WordTimes.place(lines, List.of(0, 1, 2), List.of(heard("a", 1_000), heard("b", 1_600), heard("c", 1_650)));
        assertEquals(1_600 - WordTimes.LEAD_MS, marks.get(0).getLast().ms());
        assertEquals(1_600, marks.get(1).getLast().ms());
        assertEquals(1_650 + 300 + WordTimes.TAIL_MS, marks.get(2).getLast().ms());
    }

    @Test
    void theSameSongIsWorkedOutOnceAndSongsTakeTurns() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        List<List<WordMark>> found = List.of(List.of(mark(0, 1), mark(1, 2)));
        Supplier<List<List<WordMark>>> work = () -> {
            runs.incrementAndGet();
            try {
                go.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return found;
        };
        CompletableFuture<List<List<WordMark>>> first = WordTimes.share("song", () -> true, work);
        CompletableFuture<List<List<WordMark>>> second = WordTimes.share("song", () -> true, work);
        CompletableFuture<List<List<WordMark>>> other = WordTimes.share("other", () -> true, () -> List.of());
        assertFalse(other.isDone());
        go.countDown();
        assertEquals(found, first.get(5, TimeUnit.SECONDS));
        assertEquals(found, second.get(5, TimeUnit.SECONDS));
        assertEquals(List.of(), other.get(5, TimeUnit.SECONDS));
        assertEquals(1, runs.get());
    }

    @Test
    void aWaitingSongIsDroppedOnlyWhenNobodyPlaysItAnyMore() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<List<WordMark>> found = List.of(List.of(mark(0, 1), mark(1, 2)));
        WordTimes.share("busy", () -> true, () -> {
            try {
                go.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return List.of();
        });
        CompletableFuture<List<List<WordMark>>> skipped = WordTimes.share("skipped by one", () -> false, () -> found);
        CompletableFuture<List<List<WordMark>>> joined = WordTimes.share("skipped by one", () -> true, () -> found);
        CompletableFuture<List<List<WordMark>>> abandoned = WordTimes.share("abandoned", () -> false, () -> found);
        go.countDown();
        assertEquals(found, skipped.get(5, TimeUnit.SECONDS));
        assertEquals(found, joined.get(5, TimeUnit.SECONDS));
        assertEquals(List.of(), abandoned.get(5, TimeUnit.SECONDS));
    }

    @Test
    void audioThatStopsMidwayIsNotTheWholeSong() {
        assertTrue(WordTimes.cutShort(60_000, 200_000));
        assertFalse(WordTimes.cutShort(198_500, 200_000));
        assertFalse(WordTimes.cutShort(60_000, 0));
    }

    @Test
    void rejectedSongsAreTriedAgainOnlyAfterAWhile() {
        long now = 1_000_000_000_000L;
        List<String> texts = List.of("a");
        WordTimes.Stored rejected = new WordTimes.Stored(WordTimes.VERSION, texts, List.of(), now);
        assertTrue(rejected.answers(texts, now + 1));
        assertFalse(rejected.answers(texts, now + WordTimes.REJECTED_RETRY_MS));
        assertFalse(rejected.answers(List.of("b"), now + 1));
        WordTimes.Stored found = new WordTimes.Stored(WordTimes.VERSION, texts, List.of(List.of(mark(0, 1), mark(1, 2))), 0);
        assertTrue(found.answers(texts, now));
        assertFalse(new WordTimes.Stored(WordTimes.VERSION + 1, texts, found.marks(), 0).answers(texts, now));
    }

    private static WordMark mark(int at, long ms) {
        return new WordMark(at, ms);
    }

    private static LyricLine line(long timeMs, String text) {
        return new LyricLine(timeMs, text);
    }

    private static LineAlignClient.WordResult word(String text, Long onsetMs, Long endMs) {
        return new LineAlignClient.WordResult(text, onsetMs, endMs);
    }

    private static LineAlignClient.LineResult heard(String text, long onsetMs) {
        return new LineAlignClient.LineResult(onsetMs, 0.9, List.of(word(text, onsetMs, onsetMs + 300)));
    }
}
