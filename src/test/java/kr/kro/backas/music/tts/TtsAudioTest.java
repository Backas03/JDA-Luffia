package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsAudioTest {
    private static final int RATE = TtsAudio.SOURCE_RATE;

    static short[] speech(double leadingSeconds, double toneSeconds, double trailingSeconds, double amplitude) {
        int lead = (int) (leadingSeconds * RATE);
        int tone = (int) (toneSeconds * RATE);
        int tail = (int) (trailingSeconds * RATE);
        short[] pcm = new short[lead + tone + tail];
        for (int i = 0; i < tone; i++) {
            pcm[lead + i] = (short) Math.round(Math.sin(2 * Math.PI * 300 * i / RATE) * amplitude * 32767);
        }
        return pcm;
    }

    @Test
    void trimsLeadingAndTrailingSilenceKeepingPadding() {
        float[] trimmed = TtsAudio.trim(TtsAudio.toFloat(speech(1.0, 0.5, 0.8, 0.3)));
        int expected = (int) (0.5 * RATE) + 2 * TtsAudio.PADDING_SAMPLES;
        assertTrue(Math.abs(trimmed.length - expected) < RATE / 100, "앞뒤 무음이 잘리고 40ms 여유만 남아야 합니다: " + trimmed.length);
    }

    @Test
    void allSilentClipProducesNoFrames() {
        assertEquals(0, TtsAudio.trim(new float[RATE]).length);
        assertTrue(TtsAudio.frames(new short[RATE * 2], 1f).isEmpty(), "무음만 있으면 프레임이 없어야 합니다");
        short[] hiss = new short[RATE];
        for (int i = 0; i < hiss.length; i++) hiss[i] = (short) (i % 2 == 0 ? 50 : -50);
        assertTrue(TtsAudio.frames(hiss, 1f).isEmpty(), "아주 작은 잡음은 키우지 않고 버려야 합니다");
    }

    @Test
    void normalizesPeakWithinBounds() {
        for (double amplitude : new double[]{0.12, 0.35, 0.61}) {
            float[] samples = TtsAudio.trim(TtsAudio.toFloat(speech(0.5, 0.5, 0.5, amplitude)));
            TtsAudio.normalize(samples, 1f);
            assertEquals(TtsAudio.TARGET_PEAK, TtsAudio.peak(samples), 0.01, "봉우리가 목표 레벨로 맞춰져야 합니다: " + amplitude);
        }
        float[] quiet = TtsAudio.toFloat(speech(0, 0.2, 0, 0.02));
        TtsAudio.normalize(quiet, 1f);
        assertTrue(TtsAudio.peak(quiet) <= 0.02f * TtsAudio.MAX_BOOST + 0.001f, "최대 증폭을 넘지 않아야 합니다");
        float[] loud = TtsAudio.toFloat(speech(0, 0.2, 0, 0.5));
        TtsAudio.normalize(loud, 3f);
        assertTrue(TtsAudio.peak(loud) <= 1f, "게인을 높여도 ±1 을 넘지 않아야 합니다");
    }

    @Test
    void upsamplesMonoToStereoAndCutsTwentyMillisecondFrames() {
        float[] mono = {0f, 0.2f, 0.4f};
        float[] stereo = TtsAudio.upsampleToStereo(mono);
        assertEquals(12, stereo.length);
        assertEquals(0.1f, stereo[2], 1e-6);
        assertEquals(stereo[2], stereo[3], 1e-6);
        assertEquals(0.4f, stereo[10], 1e-6);

        short[] pcm = speech(0, 0.5, 0, 0.3);
        List<float[]> frames = TtsAudio.frames(pcm, 1f);
        int stereoSamples = TtsAudio.trim(TtsAudio.toFloat(pcm)).length * 2;
        assertEquals((stereoSamples + TtsAudio.FRAME_SAMPLES - 1) / TtsAudio.FRAME_SAMPLES, frames.size());
        for (float[] frame : frames) assertEquals(1920, frame.length);
    }

    @Test
    void padsTheLastFrameWithZerosAndFades() {
        short[] pcm = new short[RATE / 50 + 100];
        for (int i = 0; i < pcm.length; i++) pcm[i] = 10000;
        List<float[]> frames = TtsAudio.frames(pcm, 1f);
        assertEquals(2, frames.size());
        float[] last = frames.get(1);
        int used = (pcm.length * 2 - TtsAudio.FRAME_SAMPLES) * 2;
        for (int i = used; i < last.length; i++) assertEquals(0f, last[i], "남는 자리는 0 으로 채워야 합니다");
        assertEquals(0f, frames.get(0)[0], 1e-6, "시작은 페이드인으로 0 이어야 합니다");
        assertEquals(TtsAudio.TARGET_PEAK, frames.get(0)[TtsAudio.FRAME_LENGTH / 2], 1e-3);
    }
}
