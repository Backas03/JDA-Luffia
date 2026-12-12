package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class TtsTakeTest {
    private static final int RATE = TtsAudio.SOURCE_RATE;

    @Test
    void limitsGrowWithTheTextLength() {
        assertEquals(2.4, TtsTake.limitSeconds("응"), 1e-9);
        assertEquals(5.2, TtsTake.limitSeconds("링크 이거 봐봐"), 1e-9);
        assertEquals(62, TtsTake.maxNewTokens("응"));
        assertEquals(97, TtsTake.maxNewTokens("링크 이거 봐봐"));
    }

    @Test
    void acceptsNormalSpeechAndRejectsSilenceOrOverlong() {
        TtsTake take = new TtsTake("링크 이거 봐봐");
        assertNull(take.accept(new short[RATE * 3]), "무음은 거절해야 합니다");
        assertNull(take.fallback(), "무음뿐이면 대신 쓸 결과가 없어야 합니다");
        assertNull(take.accept(TtsAudioTest.speech(1.0, 22.6, 0.8, 0.3)), "너무 긴 결과는 거절해야 합니다");
        float[] voiced = take.accept(TtsAudioTest.speech(1.0, 1.5, 0.8, 0.3));
        assertNotNull(voiced);
        assertEquals(1.5, voiced.length / (double) RATE, 0.1, "앞뒤 무음을 뺀 길이로 판단해야 합니다");
    }

    @Test
    void fallbackIsTheShortestAttemptCutToTheLimit() {
        TtsTake take = new TtsTake("응");
        take.accept(TtsAudioTest.speech(0.5, 20, 0.5, 0.3));
        take.accept(TtsAudioTest.speech(0.5, 8, 0.5, 0.3));
        take.accept(new short[RATE]);
        float[] fallback = take.fallback();
        assertNotNull(fallback);
        assertEquals((int) Math.round(2.4 * RATE), fallback.length);
    }

    @Test
    void blankStorePathFallsBackToTheDefault() {
        assertEquals(Path.of("data/tts-channels.json"), TtsService.storePath(""));
        assertEquals(Path.of("data/tts-channels.json"), TtsService.storePath(null));
        assertEquals(Path.of("x/y.json"), TtsService.storePath(" x/y.json "));
    }
}
