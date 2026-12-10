package kr.kro.backas.music.listening.summary;

import org.junit.jupiter.api.Test;

import java.awt.Font;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SummaryFontsTest {

    @Test
    void bundledPretendardCoversKoreanJapaneseAndLatin() {
        for (boolean bold : new boolean[]{false, true}) {
            Font font = SummaryFonts.of(30, bold);
            assertTrue(font.getFamily().startsWith("Pretendard JP"), font.getFamily());
            assertEquals(-1, font.canDisplayUpTo("청취 요약 アイドル 夜に駆ける Supernova 23회"));
        }
    }
}
