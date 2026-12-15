package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditLatencyTest {

    private static final long CHANNEL = 42L;

    @BeforeEach
    void reset() {
        EditLatency.reset();
    }

    @Test
    void startsFromTheOldFixedLeadUntilSamplesArrive() {
        assertEquals(EditLatency.INITIAL_LEAD_MS, EditLatency.leadMs(CHANNEL));
    }

    @Test
    void leadsByTheMeasuredLatencyPlusARenderMarginAndStaysWithinBounds() {
        for (int i = 0; i < 20; i++) EditLatency.record(CHANNEL, 900);
        long lead = EditLatency.leadMs(CHANNEL);
        assertTrue(lead >= 1300 && lead <= 1400, String.valueOf(lead));

        for (int i = 0; i < 30; i++) EditLatency.record(CHANNEL, 100);
        assertEquals(100 + EditLatency.RENDER_MARGIN_MS, EditLatency.leadMs(CHANNEL));

        for (int i = 0; i < 30; i++) EditLatency.record(CHANNEL, 10);
        assertEquals(10 + EditLatency.RENDER_MARGIN_MS, EditLatency.leadMs(CHANNEL));

        for (int i = 0; i < 30; i++) EditLatency.record(CHANNEL, 4000);
        assertEquals(EditLatency.MAX_LEAD_MS, EditLatency.leadMs(CHANNEL));
    }

    @Test
    void ignoresImpossibleSamplesAndKeepsChannelsApart() {
        EditLatency.record(CHANNEL, 20_000);
        EditLatency.record(CHANNEL, -5);
        assertEquals(EditLatency.INITIAL_LEAD_MS, EditLatency.leadMs(CHANNEL));

        for (int i = 0; i < 20; i++) EditLatency.record(7L, 1200);
        assertEquals(EditLatency.INITIAL_LEAD_MS, EditLatency.leadMs(CHANNEL));
        assertTrue(EditLatency.leadMs(7L) > 1350);
        assertTrue(EditLatency.isSettling(CHANNEL));
        assertFalse(EditLatency.isSettling(7L));
    }

    @Test
    void keepsSettlingUntilEnoughSamplesHaveArrived() {
        assertTrue(EditLatency.isSettling(CHANNEL));
        for (int i = 1; i < EditLatency.SETTLE_SAMPLES; i++) {
            EditLatency.record(CHANNEL, 250);
            assertTrue(EditLatency.isSettling(CHANNEL), String.valueOf(i));
        }
        EditLatency.record(CHANNEL, 250);
        assertFalse(EditLatency.isSettling(CHANNEL));
    }

    @Test
    void ordinaryJitterStaysSettledButAShiftedPingSettlesAgain() {
        for (int i = 0; i < 20; i++) EditLatency.record(CHANNEL, 250);
        for (long sample : new long[] {180, 330, 240, 400, 150}) {
            EditLatency.record(CHANNEL, sample);
            assertFalse(EditLatency.isSettling(CHANNEL), String.valueOf(sample));
        }

        EditLatency.record(CHANNEL, 900);
        assertFalse(EditLatency.isSettling(CHANNEL));
        for (int i = 0; i < 20; i++) {
            EditLatency.record(CHANNEL, 250);
            assertFalse(EditLatency.isSettling(CHANNEL), String.valueOf(i));
        }

        EditLatency.record(CHANNEL, 900);
        assertFalse(EditLatency.isSettling(CHANNEL));
        EditLatency.record(CHANNEL, 900);
        assertTrue(EditLatency.isSettling(CHANNEL));
        int samples = 2;
        while (EditLatency.isSettling(CHANNEL) && samples < 50) {
            EditLatency.record(CHANNEL, 900);
            samples++;
        }
        assertTrue(samples >= EditLatency.SETTLE_SAMPLES && samples <= EditLatency.SETTLE_SAMPLES + 3, String.valueOf(samples));
        long lead = EditLatency.leadMs(CHANNEL);
        assertTrue(lead > 1250 && lead <= 900 + EditLatency.RENDER_MARGIN_MS, String.valueOf(lead));
    }
}
