package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsVoiceTest {

    @Test
    void ownVoiceOnlyWhenEveryConditionHolds() {
        assertEquals(TtsVoice.cloned(5), TtsVoice.choose(5, true, true, true, true));
        assertEquals("u5", TtsVoice.choose(5, true, true, true, true).registeredName());
        assertEquals(TtsVoice.DEFAULT, TtsVoice.choose(5, false, true, true, true), "복제가 꺼져 있으면 기본 목소리");
        assertEquals(TtsVoice.DEFAULT, TtsVoice.choose(5, true, false, true, true), "동의하지 않았으면 기본 목소리");
        assertEquals(TtsVoice.DEFAULT, TtsVoice.choose(5, true, true, false, true), "내 목소리를 고르지 않았으면 기본 목소리");
        assertEquals(TtsVoice.DEFAULT, TtsVoice.choose(5, true, true, true, false), "학습이 덜 됐으면 기본 목소리");
        assertEquals(TtsVoice.DEFAULT, TtsVoice.choose(0, true, true, true, true));
    }

    @Test
    void clonedVoiceBelongsToItsUser() {
        assertTrue(TtsVoice.cloned(5).isCloned());
        assertFalse(TtsVoice.DEFAULT.isCloned());
        assertEquals(5, TtsVoice.choose(5, true, true, true, true).userId(), "다른 사람의 목소리로 읽으면 안 됩니다");
        assertThrows(IllegalArgumentException.class, () -> TtsVoice.cloned(0));
    }

    @Test
    void disabledServiceAndVoicesDirFallback() {
        assertEquals(TtsVoice.DEFAULT, TtsService.disabled().voiceFor(5));
        assertEquals(Path.of("data/tts-voices"), TtsService.voicesDir(""));
        assertEquals(Path.of("data/tts-voices"), TtsService.voicesDir(null));
        assertEquals(Path.of("v"), TtsService.voicesDir(" v "));
    }
}
