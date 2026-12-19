package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.lyrics.LyricLine;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlignedTimestampsTest {

    private static final long AUDIO_MS = 200_000;

    private static List<LineAlignClient.LineResult> results(double confidence, Long... onsets) {
        List<LineAlignClient.LineResult> results = new ArrayList<>();
        for (Long onset : onsets) results.add(new LineAlignClient.LineResult(onset, onset == null ? 0 : confidence));
        return results;
    }

    private static AlignedTimestamps.Verdict judge(List<LineAlignClient.LineResult> results) {
        return judge(results, null, null);
    }

    private static AlignedTimestamps.Verdict judge(List<LineAlignClient.LineResult> results, @Nullable String targets, @Nullable Double phoneErrorRate) {
        return AlignedTimestamps.judge(new LineAlignClient.Answer(results, targets, "ko", phoneErrorRate), results.size(), AUDIO_MS);
    }

    private static List<String> lines(int count) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) lines.add("line " + i);
        return lines;
    }

    private static List<Long> times(LyricsTimestamper.Result result) {
        return result.lines().stream().map(LyricLine::timeMs).toList();
    }

    @Test
    void acceptsConfidentAnswersThatPlaceNearlyEveryLine() {
        List<LineAlignClient.LineResult> answer = new ArrayList<>(results(0.4, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L,
                6_000L, 7_000L, 8_000L, 9_000L));
        answer.add(new LineAlignClient.LineResult(null, 0));
        AlignedTimestamps.Verdict verdict = judge(answer);
        assertTrue(verdict.accepted());
        assertEquals(9, verdict.placed());
        assertEquals(0.4, verdict.medianConfidence(), 1e-9);
    }

    @Test
    void rejectsAnswersThatLeaveTooManyLinesUnplaced() {
        AlignedTimestamps.Verdict verdict = judge(results(0.5, 1_000L, 2_000L, 3_000L, 4_000L, null));
        assertFalse(verdict.accepted());
        assertEquals(4, verdict.placed());
    }

    @Test
    void rejectsOnsetsOutsideTheAudio() {
        assertFalse(judge(results(0.5, 1_000L, 2_000L, 3_000L, 4_000L, 200_001L)).accepted());
        assertFalse(judge(results(0.5, -1L, 2_000L, 3_000L, 4_000L, 5_000L)).accepted());
        assertTrue(judge(results(0.5, 0L, 2_000L, 3_000L, 4_000L, 200_000L)).accepted());
    }

    @Test
    void rejectsALowMedianConfidence() {
        List<LineAlignClient.LineResult> answer = List.of(
                new LineAlignClient.LineResult(1_000L, 0.9),
                new LineAlignClient.LineResult(2_000L, 0.16),
                new LineAlignClient.LineResult(3_000L, 0.1),
                new LineAlignClient.LineResult(4_000L, 0.05),
                new LineAlignClient.LineResult(5_000L, 0.16));
        AlignedTimestamps.Verdict verdict = judge(answer);
        assertFalse(verdict.accepted());
        assertEquals(0.16, verdict.medianConfidence(), 1e-9);
        assertTrue(judge(results(0.17, 1_000L, 2_000L, 3_000L, 4_000L)).accepted());
    }

    @Test
    void rejectsSongsWithTooFewLines() {
        assertFalse(judge(results(0.9, 1_000L, 2_000L, 3_000L)).accepted());
    }

    @Test
    void usesTheOnsetsAsTheyAreWithoutALead() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(4), results(0.5, 10_000L, 14_000L, 18_500L, 25_000L), AUDIO_MS);
        assertEquals(List.of(10_000L, 14_000L, 18_500L, 25_000L), times(result));
        assertEquals(4, result.matched());
        assertEquals(4, result.total());
        assertEquals(List.of("line 0", "line 1", "line 2", "line 3"), result.lines().stream().map(LyricLine::text).toList());
    }

    @Test
    void interpolatesMissingLinesAndPlacesTrailingOnesAFillGapApart() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(6),
                results(0.5, 10_000L, null, null, 22_000L, null, null), AUDIO_MS);
        assertEquals(List.of(10_000L, 14_000L, 18_000L, 22_000L, 25_000L, 28_000L), times(result));
        assertEquals(2, result.matched());
        assertEquals(6, result.total());
    }

    @Test
    void placesLeadingMissingLinesBeforeTheFirstOnset() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(3), results(0.5, null, 5_000L, 9_000L), AUDIO_MS);
        assertEquals(List.of(4_000L, 5_000L, 9_000L), times(result));
    }

    @Test
    void makesTimesIncreaseByAtLeastTheMinimumGap() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(4), results(0.5, 10_000L, 9_000L, 10_500L, 30_000L), AUDIO_MS);
        assertEquals(List.of(10_000L, 11_000L, 12_000L, 30_000L), times(result));
    }

    @Test
    void rejectsAResultCountThatDiffersFromTheLines() {
        AlignedTimestamps.Verdict verdict = AlignedTimestamps.judge(
                new LineAlignClient.Answer(results(0.5, 1_000L, 2_000L, 3_000L, 4_000L), null, null, null), 5, AUDIO_MS);
        assertFalse(verdict.accepted());
    }

    @Test
    void acceptsAPhoneAnswerWhosePhoneErrorRateIsLowEnough() {
        AlignedTimestamps.Verdict verdict = judge(results(0.4, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L), "phone", 0.6);
        assertTrue(verdict.accepted());
        assertTrue(verdict.byPhoneErrorRate());
        assertEquals(0.6, verdict.phoneErrorRate(), 1e-9);
        assertEquals(String.format("phone error rate %.2f, median confidence %.2f", 0.6, 0.4), verdict.scores());
        assertTrue(judge(results(0.4, 1_000L, 2_000L, 3_000L, 4_000L), "phone", 0.0).accepted());
    }

    @Test
    void thePhoneErrorRateLimitIsSixtyFivePercentInclusive() {
        assertEquals(0.65, AlignedTimestamps.MAX_PHONE_ERROR_RATE);
        List<LineAlignClient.LineResult> sung = results(0.4, 1_000L, 2_000L, 3_000L, 4_000L);
        assertTrue(judge(sung, "phone", 0.65).accepted());
        AlignedTimestamps.Verdict over = judge(sung, "phone", 0.66);
        assertFalse(over.accepted());
        assertEquals("phone error rate " + String.format("%.2f", 0.66) + " is too high", over.reason());
    }

    @Test
    void rejectsAPhoneAnswerWhosePhoneErrorRateIsTooHigh() {
        AlignedTimestamps.Verdict verdict = judge(results(0.4, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L), "phone", 0.7);
        assertFalse(verdict.accepted());
        assertTrue(verdict.byPhoneErrorRate());
        assertEquals("phone error rate " + String.format("%.2f", 0.7) + " is too high", verdict.reason());
        assertEquals(String.format("phone error rate %.2f, median confidence %.2f", 0.7, 0.4), verdict.scores());
    }

    @Test
    void rejectsAnImpossiblePhoneErrorRate() {
        List<LineAlignClient.LineResult> sung = results(0.9, 1_000L, 2_000L, 3_000L, 4_000L);
        AlignedTimestamps.Verdict negative = judge(sung, "phone", -0.5);
        assertFalse(negative.accepted());
        assertTrue(negative.byPhoneErrorRate());
        assertEquals("phone error rate " + String.format("%.2f", -0.5) + " is invalid", negative.reason());
        AlignedTimestamps.Verdict nan = judge(sung, "phone", Double.NaN);
        assertFalse(nan.accepted());
        assertTrue(nan.reason().endsWith(" is invalid"));
    }

    @Test
    void rejectsAPhoneAnswerWithoutAPhoneErrorRate() {
        AlignedTimestamps.Verdict verdict = judge(results(0.9, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L), "phone", null);
        assertFalse(verdict.accepted());
        assertTrue(verdict.byPhoneErrorRate());
        assertNull(verdict.phoneErrorRate());
        assertEquals("a non-kana answer came without a phone error rate", verdict.reason());
        assertEquals(String.format("median confidence %.2f", 0.9), verdict.scores());
    }

    @Test
    void anUnknownTargetNeedsAGoodPhoneErrorRateWhateverItsConfidence() {
        List<LineAlignClient.LineResult> sure = results(0.9, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L);
        List<LineAlignClient.LineResult> unsure = results(0.05, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L);
        for (String targets : new String[]{"Phone", "phones", "KANA", "[\"phone\"]", "1", ""}) {
            AlignedTimestamps.Verdict good = judge(unsure, targets, 0.3);
            assertTrue(good.accepted(), targets);
            assertTrue(good.byPhoneErrorRate(), targets);
            AlignedTimestamps.Verdict bad = judge(sure, targets, 0.7);
            assertFalse(bad.accepted(), targets);
            assertTrue(bad.byPhoneErrorRate(), targets);
            assertFalse(judge(sure, targets, null).accepted(), targets);
        }
    }

    @Test
    void thePhoneErrorRateDecidesAPhoneAnswerWhateverItsConfidence() {
        AlignedTimestamps.Verdict unsure = judge(results(0.05, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L), "phone", 0.3);
        assertTrue(unsure.accepted());
        assertEquals(0.05, unsure.medianConfidence(), 1e-9);
        AlignedTimestamps.Verdict sure = judge(results(0.9, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L), "phone", 0.71);
        assertFalse(sure.accepted());
        assertEquals(0.9, sure.medianConfidence(), 1e-9);
        assertTrue(sure.reason().contains("phone error rate"));
    }

    @Test
    void aPhoneAnswerStillNeedsEnoughLinesPlacedInsideTheAudio() {
        AlignedTimestamps.Verdict unplaced = judge(results(0.5, 1_000L, 2_000L, 3_000L, 4_000L, null), "phone", 0.2);
        assertFalse(unplaced.accepted());
        assertEquals("only 4 of 5 lines placed", unplaced.reason());
        assertFalse(judge(results(0.5, 1_000L, 2_000L, 3_000L, 4_000L, 200_001L), "phone", 0.2).accepted());
        assertFalse(judge(results(0.5, 1_000L, 2_000L, 3_000L), "phone", 0.2).accepted());
        assertFalse(AlignedTimestamps.judge(new LineAlignClient.Answer(results(0.5, 1_000L, 2_000L, 3_000L, 4_000L), "phone", "en", 0.2),
                5, AUDIO_MS).accepted());
    }

    @Test
    void kanaAnswersAndAnswersWithoutATargetIgnoreThePhoneErrorRate() {
        List<LineAlignClient.LineResult> unsure = results(0.16, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L);
        List<LineAlignClient.LineResult> sure = results(0.4, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L);
        for (String targets : new String[]{"kana", null}) {
            AlignedTimestamps.Verdict rejected = judge(unsure, targets, 0.1);
            assertFalse(rejected.accepted());
            assertFalse(rejected.byPhoneErrorRate());
            assertEquals("median confidence " + String.format("%.2f", 0.16) + " is too low", rejected.reason());
            assertEquals(String.format("median confidence %.2f, phone error rate %.2f", 0.16, 0.1), rejected.scores());
            AlignedTimestamps.Verdict accepted = judge(sure, targets, 0.9);
            assertTrue(accepted.accepted());
            assertFalse(accepted.byPhoneErrorRate());
            assertEquals(String.format("median confidence %.2f, phone error rate %.2f", 0.4, 0.9), accepted.scores());
            assertEquals(String.format("median confidence %.2f", 0.4), judge(sure, targets, null).scores());
        }
    }

    @Test
    void averagesTheTwoMiddleConfidencesForAnEvenCount() {
        List<LineAlignClient.LineResult> answer = List.of(
                new LineAlignClient.LineResult(1_000L, 0.9),
                new LineAlignClient.LineResult(2_000L, 0.1),
                new LineAlignClient.LineResult(3_000L, 0.3),
                new LineAlignClient.LineResult(4_000L, 0.12));
        AlignedTimestamps.Verdict verdict = judge(answer);
        assertEquals(0.21, verdict.medianConfidence(), 1e-9);
        assertTrue(verdict.accepted());
    }

    @Test
    void leadingMissingLinesNeverMoveTheFirstOnset() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(4), results(0.5, null, null, null, 1_500L), AUDIO_MS);
        List<Long> times = times(result);
        assertEquals(1_500L, times.get(3));
        for (int i = 0; i < 3; i++) {
            assertTrue(times.get(i) >= 0 && times.get(i) < 1_500L);
            if (i > 0) assertTrue(times.get(i) >= times.get(i - 1));
        }
        assertEquals(List.of(0L, 500L, 1_000L, 1_500L), times);
    }

    @Test
    void trailingLinesCrowdAtTheEndInsteadOfMovingAPlacedOnsetEarlier() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(5), results(0.5, 1_000L, 2_000L, 9_500L, null, null), 10_000);
        List<Long> times = times(result);
        assertEquals(9_500L, times.get(2));
        for (int i = 3; i < 5; i++) assertTrue(times.get(i) >= 9_500L && times.get(i) <= 10_000L);
        for (int i = 1; i < times.size(); i++) assertTrue(times.get(i) >= times.get(i - 1));
        assertEquals(List.of(1_000L, 2_000L, 9_500L, 10_000L, 10_000L), times);
    }

    @Test
    void trailingLinesAfterALatePlacedOnsetFollowAFillGapApartUntilTheTailCeiling() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(5), results(0.5, 1_000L, 2_000L, 195_000L, null, null), AUDIO_MS);
        assertEquals(List.of(1_000L, 2_000L, 195_000L, 198_000L, 199_000L), times(result));
    }

    @Test
    void placedOnsetsPushedPastTheEndByCollisionsAreCompressedBackIntoTheAudio() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(4), results(0.5, 1_000L, 9_800L, 9_900L, 10_000L), 10_000);
        assertEquals(List.of(1_000L, 7_000L, 8_000L, 9_000L), times(result));
    }

    @Test
    void placedOnsetsAreNotMovedLaterWithoutACollision() {
        LyricsTimestamper.Result result = AlignedTimestamps.build(lines(5), results(0.5, 2_000L, 5_000L, null, 12_000L, 30_000L), AUDIO_MS);
        assertEquals(List.of(2_000L, 5_000L, 8_500L, 12_000L, 30_000L), times(result));
    }
}
