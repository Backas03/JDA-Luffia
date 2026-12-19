package kr.kro.backas.music.lyrics.sync;

import com.sedmelluq.discord.lavaplayer.filter.FloatPcmAudioFilter;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PcmCaptureTest {

    private static final class CountingFilter implements FloatPcmAudioFilter {
        int chunks;

        @Override
        public void process(float[][] input, int offset, int length) {
            chunks++;
        }

        @Override
        public void seekPerformed(long requestedTime, long providedTime) {
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private static float[][] chunk(float left, float right) {
        float[][] samples = new float[2][960];
        java.util.Arrays.fill(samples[0], left);
        java.util.Arrays.fill(samples[1], right);
        return samples;
    }

    @Test
    void downmixesDecimatesAndCompletesAWavOnceTheLimitIsReached() throws Exception {
        PcmCapture capture = new PcmCapture(null, 48_000, 1);
        CountingFilter downstream = new CountingFilter();
        FloatPcmAudioFilter tap = capture.tap(downstream);
        for (int i = 0; i < 100; i++) tap.process(chunk(0.5f, -0.5f), 0, 960);
        assertEquals(100, downstream.chunks);
        assertTrue(capture.wav().isDone());
        byte[] wav = capture.wav().get();
        assertNotNull(wav);
        assertEquals(44 + 16_000 * 2, wav.length);
        ByteBuffer header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
        assertEquals(16_000, header.getInt(24));
        assertEquals(1, header.getShort(22));
        assertEquals(16_000 * 2, header.getInt(40));
        assertEquals(0, header.getShort(44));
        assertEquals(1_000, capture.capturedMs());
    }

    @Test
    void finishingEarlyKeepsAtLeastTwentySecondsOrGivesUp() throws Exception {
        PcmCapture tooShort = new PcmCapture(null, 48_000, 60);
        FloatPcmAudioFilter tap = tooShort.tap(new CountingFilter());
        for (int i = 0; i < 250; i++) tap.process(chunk(0.1f, 0.1f), 0, 960);
        assertFalse(tooShort.wav().isDone());
        tooShort.finish();
        assertNull(tooShort.wav().get());

        PcmCapture enough = new PcmCapture(null, 48_000, 60);
        FloatPcmAudioFilter tap2 = enough.tap(new CountingFilter());
        for (int i = 0; i < 50 * 25; i++) tap2.process(chunk(0.1f, 0.1f), 0, 960);
        enough.finish();
        assertNotNull(enough.wav().get());
        assertEquals(25_000, enough.capturedMs());
    }

    private static float[][] ramp(int from, int length) {
        float[][] samples = new float[1][length];
        for (int i = 0; i < length; i++) samples[0][i] = (from + i) / 32767f;
        return samples;
    }

    private static short sample(byte[] wav, int index) {
        return ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getShort(44 + index * 2);
    }

    @Test
    void aCaptureThatStartsLaterWaitsForTheSeekAndDropsWhatComesBeforeTheAskedPosition() throws Exception {
        PcmCapture capture = new PcmCapture(null, 16_000, 1, 900_000);
        FloatPcmAudioFilter tap = capture.tap(new CountingFilter());
        assertFalse(capture.started());
        tap.process(ramp(5_000, 1_600), 0, 1_600);
        assertEquals(0, capture.capturedMs());
        assertFalse(capture.missedSeek());
        tap.seekPerformed(900_000, 899_950);
        assertTrue(capture.started());
        assertEquals(900_000, capture.startMs());
        tap.process(ramp(0, 500), 0, 500);
        assertEquals(0, capture.capturedMs());
        tap.process(ramp(500, 16_500), 0, 16_500);
        byte[] wav = capture.wav().get();
        assertNotNull(wav);
        assertEquals(800, sample(wav, 0));
        assertEquals(801, sample(wav, 1));
        tap.seekPerformed(0, 0);
        assertEquals(900_000, capture.startMs());
    }

    @Test
    void aSeekThatLandsAfterTheAskedPositionMovesTheStartThereAndDropsNothing() throws Exception {
        PcmCapture capture = new PcmCapture(null, 16_000, 1, 900_000);
        FloatPcmAudioFilter tap = capture.tap(new CountingFilter());
        tap.seekPerformed(900_013, 900_013);
        assertEquals(900_013, capture.startMs());
        tap.process(ramp(100, 16_000), 0, 16_000);
        assertEquals(100, sample(capture.wav().get(), 0));
    }

    @Test
    void aCaptureFromTheStartIgnoresSeeks() throws Exception {
        PcmCapture capture = new PcmCapture(null, 16_000, 1);
        FloatPcmAudioFilter tap = capture.tap(new CountingFilter());
        assertTrue(capture.started());
        tap.process(ramp(100, 8_000), 0, 8_000);
        tap.seekPerformed(60_000, 59_000);
        tap.process(ramp(8_100, 8_000), 0, 8_000);
        assertEquals(0, capture.startMs());
        byte[] wav = capture.wav().get();
        assertEquals(100, sample(wav, 0));
        assertEquals(8_100, sample(wav, 8_000));
    }

    @Test
    void audioThatKeepsArrivingWithoutTheSeekMeansTheSeekWasMissed() throws Exception {
        PcmCapture capture = new PcmCapture(null, 16_000, 1, 900_000);
        FloatPcmAudioFilter tap = capture.tap(new CountingFilter());
        for (int i = 0; i < PcmCapture.MISSED_SEEK_SECONDS; i++) tap.process(ramp(0, 16_000), 0, 16_000);
        assertFalse(capture.missedSeek());
        tap.process(ramp(0, 1), 0, 1);
        assertTrue(capture.missedSeek());
        assertEquals(0, capture.capturedMs());
        tap.seekPerformed(900_000, 900_000);
        assertFalse(capture.missedSeek());

        PcmCapture fromTheStart = new PcmCapture(null, 16_000, 60);
        FloatPcmAudioFilter plain = fromTheStart.tap(new CountingFilter());
        for (int i = 0; i < 10; i++) plain.process(ramp(0, 16_000), 0, 16_000);
        assertFalse(fromTheStart.missedSeek());
    }
}
