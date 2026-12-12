package kr.kro.backas.music;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MusicPlayerControllerSpeechSlotTest {

    @Test
    void neverPicksABotThatIsConnectingElsewhere() {
        assertEquals(MusicPlayerController.SpeechSlot.HERE, MusicPlayerController.speechSlot(10, 0, 10));
        assertEquals(MusicPlayerController.SpeechSlot.HERE, MusicPlayerController.speechSlot(0, 10, 10));
        assertEquals(MusicPlayerController.SpeechSlot.FREE, MusicPlayerController.speechSlot(0, 0, 10));
        assertEquals(MusicPlayerController.SpeechSlot.BUSY, MusicPlayerController.speechSlot(0, 20, 10));
        assertEquals(MusicPlayerController.SpeechSlot.BUSY, MusicPlayerController.speechSlot(20, 0, 10));
        assertEquals(MusicPlayerController.SpeechSlot.BUSY, MusicPlayerController.speechSlot(20, 10, 10));
    }
}
