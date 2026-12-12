package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsTextTest {

    @Test
    void mapsJamoSlangToWords() {
        assertEquals("크크 진짜 웃기다", TtsText.speakable("ㅋㅋㅋㅋㅋ 진짜 웃기다", 200));
        assertEquals("흐흐", TtsText.speakable("ㅎㅎㅎ", 200));
        assertEquals("응응 오케이", TtsText.speakable("ㅇㅇ ㅇㅋ", 200));
        assertEquals("노노 고고", TtsText.speakable("ㄴㄴ ㄱㄱ", 200));
        assertEquals("감사 죄송 축하 하이 바이 바이", TtsText.speakable("ㄱㅅ ㅈㅅ ㅊㅋ ㅎㅇ ㅂㅂ ㅂㅇ", 200));
        assertEquals("좋아 크크", TtsText.speakable("좋아ㅋㅋ", 200));
    }

    @Test
    void textOfOnlyUnknownJamoIsSkipped() {
        assertEquals("", TtsText.speakable("ㅠㅠㅠ", 200));
        assertEquals("", TtsText.speakable("ㄷㄷ ㅜㅜ", 200));
        assertEquals("", TtsText.speakable("!!! ...", 200));
        assertEquals("", TtsText.speakable("   ", 200));
        assertEquals("", TtsText.speakable("😀😀", 200));
    }

    @Test
    void replacesLinksAndDropsEmojiAndCode() {
        assertEquals("이거 봐 링크", TtsText.speakable("이거 봐 https://youtu.be/abc?t=1", 200));
        assertEquals("안녕", TtsText.speakable("<:pepe:123456789> 안녕 <a:dance:987654321>", 200));
        assertEquals("안녕", TtsText.speakable(":pepe: 안녕", 200));
        assertEquals("코드 봐", TtsText.speakable("코드 ```java\nint x = 1;\n``` 봐", 200));
        assertEquals("굵게 말해", TtsText.speakable("**굵게** 말해", 200));
        assertEquals("10:30:45 에 만나", TtsText.speakable("10:30:45 에 만나", 200));
        assertEquals("정답은 입니다", TtsText.speakable("정답은 ||범인은 집사|| 입니다", 200));
        assertEquals("", TtsText.speakable("||스포일러만||", 200));
    }

    @Test
    void capsRepeatedPunctuationAndCollapsesSpaces() {
        assertEquals("뭐야!!!", TtsText.speakable("뭐야!!!!!!!!", 200));
        assertEquals("아 진짜", TtsText.speakable("아     진짜", 200));
    }

    @Test
    void truncatesAtWordBoundary() {
        String text = TtsText.speakable("가나다 라마바 사아자 차카타", 10);
        assertEquals("가나다 라마바", text);
        String hard = TtsText.speakable("가나다라마바사아자차카타파하", 5);
        assertEquals("가나다라마", hard);
    }

    @Test
    void splitsIntoSentencesWithoutBreakingNumbers() {
        List<String> chunks = TtsText.chunks("오늘 날씨가 정말 좋네요. 원주율은 3.14 입니다! 그리고 이건 세 번째 문장이에요?");
        assertEquals(List.of("오늘 날씨가 정말 좋네요.", "원주율은 3.14 입니다!", "그리고 이건 세 번째 문장이에요?"), chunks);
    }

    @Test
    void mergesShortSentencesAndSplitsOnNewLines() {
        List<String> chunks = TtsText.chunks("네. 아니요. 첫 번째 줄은 충분히 길어요\n두 번째 줄도 충분히 길어요");
        assertEquals(List.of("네. 아니요. 첫 번째 줄은 충분히 길어요", "두 번째 줄도 충분히 길어요"), chunks);
        assertEquals(List.of("응"), TtsText.chunks("응"));
        for (String chunk : TtsText.chunks("하나... 둘... 셋 넷 다섯 여섯 일곱")) assertFalse(chunk.isBlank());
        assertTrue(TtsText.chunks("").isEmpty());
    }
}
