package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceSegmentsTest {
    private static final int RATE = VoiceSegments.RATE;

    static byte[] stereo48k(double seconds, double amplitude, double leadingSilence) {
        int silent = (int) (leadingSilence * 48000);
        int frames = silent + (int) (seconds * 48000);
        ByteBuffer buffer = ByteBuffer.allocate(frames * 4).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < frames; i++) {
            short value = i < silent ? 0 : (short) Math.round(Math.sin(2 * Math.PI * 220 * i / 48000.0) * amplitude * 32767);
            buffer.putShort(value).putShort(value);
        }
        return buffer.array();
    }

    static short[] tone24k(double seconds, double amplitude) {
        return VoiceSegments.toMono24k(stereo48k(seconds, amplitude, 0));
    }

    static VoiceSegments.Segment segment(double seconds, double score, long addedAt) {
        return new VoiceSegments.Segment(new short[(int) (seconds * RATE)], seconds, score, addedAt);
    }

    @Test
    void convertsBigEndianStereo48kToMono24k() {
        ByteBuffer buffer = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
        buffer.putShort((short) 100).putShort((short) 200).putShort((short) 300).putShort((short) 400);
        buffer.putShort((short) -100).putShort((short) -300).putShort((short) -500).putShort((short) -100);
        assertArrayEquals(new short[]{250, -250}, VoiceSegments.toMono24k(buffer.array()));
        assertEquals(RATE * 3, VoiceSegments.toMono24k(stereo48k(3, 0.3, 0)).length);
    }

    @Test
    void keepsAClearUtteranceAndTrimsSilence() {
        short[] mono = VoiceSegments.toMono24k(stereo48k(4, 0.3, 1.5));
        VoiceSegments.Evaluation evaluation = VoiceSegments.evaluate(mono, 7);
        assertEquals(VoiceSegments.Verdict.KEPT, evaluation.verdict());
        assertNotNull(evaluation.segment());
        assertEquals(4.0, evaluation.segment().seconds(), 0.1, "앞의 무음은 빼고 재야 합니다");
        assertEquals(7, evaluation.segment().addedAt());
    }

    @Test
    void rejectsShortQuietAndClippedUtterances() {
        assertEquals(VoiceSegments.Verdict.TOO_SHORT, VoiceSegments.evaluate(tone24k(1.5, 0.3), 0).verdict());
        assertEquals(VoiceSegments.Verdict.TOO_SHORT, VoiceSegments.evaluate(new short[RATE * 5], 0).verdict());
        assertEquals(VoiceSegments.Verdict.TOO_QUIET, VoiceSegments.evaluate(tone24k(3, 0.012), 0).verdict());
        short[] clipped = new short[RATE * 3];
        for (int i = 0; i < clipped.length; i++) clipped[i] = (short) (i % 48 < 24 ? 32767 : -32768);
        assertEquals(VoiceSegments.Verdict.CLIPPED, VoiceSegments.evaluate(clipped, 0).verdict());
        assertNull(VoiceSegments.evaluate(clipped, 0).segment());
    }

    @Test
    void capsKeptSegmentsAtTenSeconds() {
        VoiceSegments.Segment segment = VoiceSegments.evaluate(tone24k(14, 0.3), 0).segment();
        assertNotNull(segment);
        assertEquals(10.0, segment.seconds(), 1e-9);
        assertEquals(RATE * 10, segment.pcm().length);
    }

    @Test
    void scoreGrowsWithLengthUntilEightSecondsAndPrefersSaneLoudness() {
        assertTrue(VoiceSegments.score(3, 0.1) < VoiceSegments.score(6, 0.1));
        assertEquals(VoiceSegments.score(8, 0.1), VoiceSegments.score(10, 0.1), 1e-9);
        assertEquals(1.0, VoiceSegments.score(8, 0.1), 1e-9);
        assertTrue(VoiceSegments.score(8, 0.015) < VoiceSegments.score(8, 0.1), "너무 작은 소리는 점수가 낮아야 합니다");
        assertTrue(VoiceSegments.score(8, 0.6) < VoiceSegments.score(8, 0.1), "너무 큰 소리는 점수가 낮아야 합니다");
    }

    @Test
    void poolKeepsTheBestSegmentsWithinThirtySeconds() {
        VoiceSegments.Segment a = segment(10, 0.5, 1);
        VoiceSegments.Segment b = segment(10, 0.6, 2);
        VoiceSegments.Segment c = segment(10, 0.7, 3);
        List<VoiceSegments.Segment> full = VoiceSegments.pool(VoiceSegments.pool(List.of(a, b), c), c);
        assertEquals(30, VoiceSegments.totalSeconds(VoiceSegments.pool(List.of(a, b), c)), 1e-9);
        VoiceSegments.Segment better = segment(10, 0.8, 4);
        List<VoiceSegments.Segment> replaced = VoiceSegments.pool(List.of(a, b, c), better);
        assertTrue(replaced.contains(better), "가장 나쁜 조각보다 좋으면 들어가야 합니다");
        assertFalse(replaced.contains(a), "가장 나쁜 조각이 빠져야 합니다");
        VoiceSegments.Segment worse = segment(10, 0.4, 5);
        assertFalse(VoiceSegments.pool(List.of(a, b, c), worse).contains(worse), "자리가 없고 더 나쁘면 버려야 합니다");
        VoiceSegments.Segment small = segment(3, 0.1, 6);
        assertTrue(VoiceSegments.pool(List.of(a, b), small).contains(small), "자리가 있으면 들어가야 합니다");
        assertTrue(full.size() <= 3);
    }

    @Test
    void wavRoundTripsMono24k() {
        short[] pcm = new short[RATE * 3];
        Arrays.fill(pcm, (short) 2);
        pcm[5] = Short.MIN_VALUE;
        byte[] wav = VoiceSegments.wav(pcm);
        assertEquals(44 + pcm.length * 2, wav.length);
        assertEquals(RATE, ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getInt(24));
        assertArrayEquals(pcm, VoiceSegments.readWav(wav));
    }

    @Test
    void usableNeedsSixSeconds() {
        assertFalse(VoiceSegments.usable(5.9));
        assertTrue(VoiceSegments.usable(6.0));
    }

    @Test
    void readWavSurvivesCorruptChunkSizes() {
        byte[] huge = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E', 'L', 'I', 'S', 'T', (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x7F, 0, 0};
        assertNull(VoiceSegments.readWav(huge));
        byte[] negative = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E', 'L', 'I', 'S', 'T', (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0, 0};
        assertNull(VoiceSegments.readWav(negative));
        byte[] truncated = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E', 'd', 'a', 't', 'a', (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x7F, 1, 0, 2, 0};
        assertArrayEquals(new short[]{1, 2}, VoiceSegments.readWav(truncated));
        assertNull(VoiceSegments.readWav(new byte[]{1, 2, 3}));
    }
}
