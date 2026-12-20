package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EditTimingsTest {

    @Test
    void saysNothingUntilALineHasBeenSentAndAnswered() {
        EditTimings timings = new EditTimings();
        assertNull(timings.summary());
        timings.sent(120, 800);
        assertNull(timings.summary());
        timings.answered(300, false);
        assertNull(timings.summary());
    }

    @Test
    void summarisesHowLateLinesWentOutAndHowLongEditsTook() {
        EditTimings timings = new EditTimings();
        long[] late = {40, 180, 90, 1_300, 120};
        long[] took = {250, 310, 280, 2_100, 260};
        for (int i = 0; i < late.length; i++) {
            timings.sent(late[i], i == 3 ? 1_500 : 800);
            timings.answered(took[i], true);
        }
        timings.answered(200, false);
        timings.answered(400, false);
        timings.failed();
        assertEquals("5 lines sent median 120ms, p90 1300ms, max 1300ms after they were due with a lead of 800..1500ms; "
                + "5 line edits took median 280ms, p90 2100ms, max 2100ms; 2 other edits took median 400ms, p90 400ms, max 400ms; 1 failed",
                timings.summary());
    }

    @Test
    void picksThePercentileFromTheSortedValues() {
        List<Long> sorted = List.of(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 100L, 110L);
        assertEquals(60, EditTimings.at(sorted, 0.5));
        assertEquals(100, EditTimings.at(sorted, 0.9));
        assertEquals(10, EditTimings.at(List.of(10L), 0.9));
        assertEquals("median 20ms, p90 30ms, max 30ms", EditTimings.spread(List.of(30L, 10L, 20L)));
    }
}
