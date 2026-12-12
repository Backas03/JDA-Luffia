package kr.kro.backas.music.tts;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

final class TtsTake {
    static final int MAX_ATTEMPTS = 3;
    static final double BASE_SECONDS = 2.0;
    static final double SECONDS_PER_CHAR = 0.4;
    static final double SILENCE_ALLOWANCE_SECONDS = 2.5;
    static final double TOKENS_PER_SECOND = 12.5;

    private final double limitSeconds;
    private final int limitSamples;
    @Nullable
    private float[] shortest;

    TtsTake(String chunk) {
        this.limitSeconds = limitSeconds(chunk);
        this.limitSamples = (int) Math.round(limitSeconds * TtsAudio.SOURCE_RATE);
    }

    static double limitSeconds(String chunk) {
        return BASE_SECONDS + SECONDS_PER_CHAR * chunk.codePointCount(0, chunk.length());
    }

    static int maxNewTokens(String chunk) {
        return (int) Math.ceil((limitSeconds(chunk) + SILENCE_ALLOWANCE_SECONDS) * TOKENS_PER_SECOND);
    }

    double limitSeconds() {
        return limitSeconds;
    }

    @Nullable
    float[] accept(short[] pcm) {
        float[] voiced = TtsAudio.trim(TtsAudio.toFloat(pcm));
        if (voiced.length == 0) return null;
        if (shortest == null || voiced.length < shortest.length) shortest = voiced;
        return voiced.length <= limitSamples ? voiced : null;
    }

    @Nullable
    float[] fallback() {
        if (shortest == null) return null;
        return shortest.length <= limitSamples ? shortest : Arrays.copyOf(shortest, limitSamples);
    }
}
