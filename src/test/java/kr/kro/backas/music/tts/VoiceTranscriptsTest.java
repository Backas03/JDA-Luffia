package kr.kro.backas.music.tts;

import kr.kro.backas.music.lyrics.sync.AsrClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceTranscriptsTest {
    @Test
    void koreanMapsToKoAndEverythingElseIsAutoDetected() {
        assertEquals("ko", VoiceTranscripts.language("Korean"));
        assertEquals("ko", VoiceTranscripts.language(" korean "));
        assertNull(VoiceTranscripts.language("Japanese"));
        assertNull(VoiceTranscripts.language(""));
        assertNull(VoiceTranscripts.language(null));
    }

    @Test
    void transcriptLengthMustFitTheSegment() {
        assertFalse(VoiceTranscripts.plausible(null, 4));
        assertFalse(VoiceTranscripts.plausible("   ", 4));
        assertFalse(VoiceTranscripts.plausible("안녕하세", 4), "초당 2자보다 적으면 버려야 합니다");
        assertTrue(VoiceTranscripts.plausible("안녕하세요 반갑습니다", 4));
        assertTrue(VoiceTranscripts.plausible("가".repeat(48), 4));
        assertFalse(VoiceTranscripts.plausible("가".repeat(49), 4), "초당 12자보다 많으면 버려야 합니다");
        assertFalse(VoiceTranscripts.plausible("안녕", 0));
    }

    @Test
    void textComesFromSegmentsThenWords() {
        AsrClient.Transcript segments = new AsrClient.Transcript(List.of(new AsrClient.Word("무시", 0, 1)),
                List.of(new AsrClient.Segment(0, 1, " 안녕하세요 "), new AsrClient.Segment(1, 2, "반갑습니다")));
        assertEquals("안녕하세요 반갑습니다", VoiceTranscripts.text(segments));
        AsrClient.Transcript words = new AsrClient.Transcript(List.of(new AsrClient.Word("안녕", 0, 1), new AsrClient.Word("하세요", 1, 2)), List.of());
        assertEquals("안녕 하세요", VoiceTranscripts.text(words));
        assertEquals("", VoiceTranscripts.text(new AsrClient.Transcript(List.of(), List.of())));
    }
}
