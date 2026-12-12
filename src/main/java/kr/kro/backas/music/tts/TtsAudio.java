package kr.kro.backas.music.tts;

import java.util.ArrayList;
import java.util.List;

public final class TtsAudio {
    public static final int SOURCE_RATE = 24000;
    public static final int OUTPUT_RATE = 48000;
    public static final int CHANNELS = 2;
    public static final int FRAME_SAMPLES = 960;
    public static final int FRAME_LENGTH = FRAME_SAMPLES * CHANNELS;
    static final float SILENCE_PEAK = 0.01f;
    static final float TRIM_THRESHOLD = 0.04f;
    static final int PADDING_SAMPLES = SOURCE_RATE * 40 / 1000;
    static final float TARGET_PEAK = 0.7f;
    static final float MAX_BOOST = 8f;
    static final int FADE_SAMPLES = OUTPUT_RATE * 5 / 1000;

    private TtsAudio() {
    }

    public static List<float[]> frames(short[] pcm, float gain) {
        return voicedFrames(trim(toFloat(pcm)), gain);
    }

    static List<float[]> voicedFrames(float[] voiced, float gain) {
        if (voiced.length == 0) return List.of();
        float[] trimmed = voiced.clone();
        normalize(trimmed, gain);
        float[] stereo = upsampleToStereo(trimmed);
        fade(stereo);
        return split(stereo);
    }

    static float[] toFloat(short[] pcm) {
        float[] out = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) out[i] = pcm[i] / 32768f;
        return out;
    }

    static float peak(float[] samples) {
        float peak = 0f;
        for (float sample : samples) peak = Math.max(peak, Math.abs(sample));
        return peak;
    }

    static float[] trim(float[] samples) {
        float peak = peak(samples);
        if (peak < SILENCE_PEAK) return new float[0];
        float threshold = peak * TRIM_THRESHOLD;
        int first = 0;
        while (first < samples.length && Math.abs(samples[first]) < threshold) first++;
        int last = samples.length - 1;
        while (last > first && Math.abs(samples[last]) < threshold) last--;
        int from = Math.max(0, first - PADDING_SAMPLES);
        int to = Math.min(samples.length, last + 1 + PADDING_SAMPLES);
        float[] out = new float[to - from];
        System.arraycopy(samples, from, out, 0, out.length);
        return out;
    }

    static void normalize(float[] samples, float gain) {
        float peak = peak(samples);
        if (peak <= 0f) return;
        float scale = Math.min(TARGET_PEAK / peak, MAX_BOOST) * Math.max(0f, gain);
        for (int i = 0; i < samples.length; i++) samples[i] = Math.max(-1f, Math.min(1f, samples[i] * scale));
    }

    static float[] upsampleToStereo(float[] mono) {
        float[] out = new float[mono.length * 2 * CHANNELS];
        for (int i = 0; i < mono.length; i++) {
            float current = mono[i];
            float next = i + 1 < mono.length ? mono[i + 1] : current;
            float middle = (current + next) * 0.5f;
            int base = i * 2 * CHANNELS;
            out[base] = current;
            out[base + 1] = current;
            out[base + 2] = middle;
            out[base + 3] = middle;
        }
        return out;
    }

    static void fade(float[] stereo) {
        int samples = stereo.length / CHANNELS;
        int length = Math.min(FADE_SAMPLES, samples / 2);
        for (int i = 0; i < length; i++) {
            float scale = (float) i / length;
            for (int c = 0; c < CHANNELS; c++) {
                stereo[i * CHANNELS + c] *= scale;
                stereo[(samples - 1 - i) * CHANNELS + c] *= scale;
            }
        }
    }

    static List<float[]> split(float[] stereo) {
        List<float[]> frames = new ArrayList<>((stereo.length + FRAME_LENGTH - 1) / FRAME_LENGTH);
        for (int from = 0; from < stereo.length; from += FRAME_LENGTH) {
            float[] frame = new float[FRAME_LENGTH];
            System.arraycopy(stereo, from, frame, 0, Math.min(FRAME_LENGTH, stereo.length - from));
            frames.add(frame);
        }
        return frames;
    }
}
