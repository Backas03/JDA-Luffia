package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TranscriptFollowerTest {

    @Test
    void translationsCarryOverForTheLinesTheLongerLyricsStillStartWith() {
        Map<Integer, String> translated = new HashMap<>(Map.of(0, "하나", 1, " ", 2, "셋", 3, "넷"));
        assertEquals(Map.of(0, "하나", 2, "셋"), TranscriptFollower.carriedTranslations(
                List.of("one", "two", "three", ""), List.of("one", "two", "three", "four", "five"), translated));
    }

    @Test
    void nothingCarriesOverPastTheFirstLineThatChanged() {
        Map<Integer, String> translated = Map.of(0, "하나", 1, "둘", 2, "셋");
        assertEquals(Map.of(0, "하나"), TranscriptFollower.carriedTranslations(
                List.of("one", "two", "three"), List.of("one", "2", "three"), translated));
        assertEquals(Map.of(), TranscriptFollower.carriedTranslations(List.of("one"), List.of(), translated));
    }
}
