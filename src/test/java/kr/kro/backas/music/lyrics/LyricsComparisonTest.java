package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class LyricsComparisonTest {

    private static List<LyricLine> lines(String... texts) {
        List<LyricLine> lines = new ArrayList<>();
        for (int i = 0; i < texts.length; i++) lines.add(new LyricLine(i * 1000L, texts[i]));
        return lines;
    }

    @Test
    void identicalLyricsScoreZeroAndCarryNoMarks() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나다 라마", "바사아"), lines("가나다 라마", "바사아"));

        assertNotNull(comparison);
        assertEquals(new LyricsComparison.Line("가나다 라마", 0, 5, 0, 5), comparison.line(0));
        assertEquals(new LyricsComparison.Line("바사아", 0, 3, 0, 8), comparison.line(1));
        assertEquals("CER 0.0% · 누적 0.0%", comparison.line(1).score());
    }

    @Test
    void onlyTheWrongLetterIsMarked() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나다라마바"), lines("가나다사마바"));

        LyricsComparison.Line line = comparison.line(0);
        assertEquals("가나다__**사**__마바", line.marked());
        assertEquals(1, line.errors());
        assertEquals(6, line.length());
        assertEquals("CER 16.7% · 누적 16.7%", line.score());
    }

    @Test
    void lettersTheModelSkippedAreStruckThroughAndExtraOnesAreMarked() {
        LyricsComparison skipped = LyricsComparison.of(lines("가나다라마"), lines("가나마"));
        LyricsComparison extra = LyricsComparison.of(lines("가나마"), lines("가나다라마"));

        assertEquals("가나~~다라~~마", skipped.line(0).marked());
        assertEquals(2, skipped.line(0).errors());
        assertEquals("가나__**다라**__마", extra.line(0).marked());
        assertEquals(2, extra.line(0).errors());
        assertEquals("CER 66.7% · 누적 66.7%", extra.line(0).score());
    }

    @Test
    void generatedLinesAreSplitAlongTheOriginalLinesWhateverTheirOwnBreaks() {
        LyricsComparison comparison = LyricsComparison.of(
                lines("하나 둘 셋", "", "넷 다섯 여섯"),
                lines("하나 둘", "셋 넷 다섯", "여섯"));

        assertEquals("하나 둘 셋", comparison.line(0).marked());
        assertEquals(new LyricsComparison.Line("", 0, 0, 0, 4), comparison.line(1));
        assertEquals("넷 다섯 여섯", comparison.line(2).marked());
        assertEquals(0, comparison.totalErrors());
        assertEquals(9, comparison.totalLength());
    }

    @Test
    void runningScoreAddsUpTheLinesSoFar() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나다라", "마바사아"), lines("가나다라", "마바자차"));

        assertEquals("CER 0.0% · 누적 0.0%", comparison.line(0).score());
        assertEquals("CER 50.0% · 누적 25.0%", comparison.line(1).score());
        assertEquals("25.0%", comparison.total());
    }

    @Test
    void caseWidthAndPunctuationDoNotCountAsMistakes() {
        LyricsComparison comparison = LyricsComparison.of(lines("Don't STOP, (yeah)"), lines("ｄｏｎ't stop yeah!"));

        LyricsComparison.Line line = comparison.line(0);
        assertEquals(0, line.errors());
        assertEquals(12, line.length());
        assertEquals("don't stop yeah!", line.marked());
    }

    @Test
    void markupCharactersFromTheModelNeverReachTheMessage() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나다"), lines("**가** _나_ ~~다~~ <@123> https://a.b"));

        String marked = comparison.line(0).marked();
        assertEquals("가 나 다 __**123**__ __**https**__ __**a**__ __**b**__", marked);
    }

    @Test
    void wordBreaksCloseTheMarkBeforeTheSpace() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나 다라"), lines("가사 자라"));

        assertEquals("가__**사**__ __**자**__라", comparison.line(0).marked());
    }

    @Test
    void lineOutsideTheLyricsHasNoScore() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나다"), lines("가나다"));

        assertNull(comparison.line(-1));
        assertNull(comparison.line(1));
    }

    @Test
    void nothingToCompareWhenTheOriginalHasNoLetters() {
        assertNull(LyricsComparison.of(lines("", "♪"), lines("가나다")));
    }

    @Test
    void lineWithNoRecognisedLettersIsStruckThroughWhole() {
        LyricsComparison comparison = LyricsComparison.of(lines("가나", "다라"), lines("가나"));

        assertEquals("~~다라~~", comparison.line(1).marked());
        assertEquals("CER 100.0% · 누적 50.0%", comparison.line(1).score());
    }

    @Test
    void veryLongLineIsCutWithItsMarkClosed() {
        String wrong = "가".repeat(LyricsComparison.MAX_MARKED + 20);
        LyricsComparison comparison = LyricsComparison.of(lines("나"), lines(wrong));

        String marked = comparison.line(0).marked();
        assertEquals(LyricsComparison.WRONG_OPEN + "가".repeat(LyricsComparison.MAX_MARKED) + LyricsComparison.WRONG_CLOSE
                + LyricsComparison.CUT, marked);
    }

    @Test
    void extraLettersAtALineBreakGoWithTheWordTheyBelongTo() {
        LyricsComparison leading = LyricsComparison.of(lines("가나다", "라마바사"), lines("가나다 그라마바사"));
        LyricsComparison trailing = LyricsComparison.of(lines("가나다", "마바사"), lines("가나다라 마바사"));

        assertEquals("가나다", leading.line(0).marked());
        assertEquals("__**그**__라마바사", leading.line(1).marked());
        assertEquals(1, leading.line(1).errors());
        assertEquals("가나다__**라**__", trailing.line(0).marked());
        assertEquals("마바사", trailing.line(1).marked());
        assertEquals(1, trailing.totalErrors());
    }

    @Test
    void halfWidthKanaAndNumeralSignsCountLikeTheBenchmarkDoes() {
        LyricsComparison kana = LyricsComparison.of(lines("ガール"), lines("ｶﾞｰﾙ"));
        LyricsComparison numeral = LyricsComparison.of(lines("〇と①"), lines("〇と1"));

        assertEquals(0, kana.totalErrors());
        assertEquals(3, kana.totalLength());
        assertEquals(0, numeral.totalErrors());
        assertEquals(3, numeral.totalLength());
    }
}
