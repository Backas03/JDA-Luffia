package kr.kro.backas.music.listening.summary;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class SummaryFonts {

    private static final Logger LOGGER = LoggerFactory.getLogger(SummaryFonts.class);
    private static final List<String> INSTALLED = List.of("Pretendard JP", "Pretendard", "Noto Sans CJK KR", "Noto Sans KR",
            "Malgun Gothic", "맑은 고딕", "NanumGothic", "나눔고딕", "Apple SD Gothic Neo");
    private static final Font REGULAR = load("/fonts/PretendardJP-Regular.otf", Font.PLAIN);
    private static final Font BOLD = load("/fonts/PretendardJP-Bold.otf", Font.BOLD);
    private static final Map<Long, Font> SIZED = new ConcurrentHashMap<>();

    private SummaryFonts() {
    }

    static Font of(float size, boolean bold) {
        long key = ((long) Float.floatToIntBits(size) << 1) | (bold ? 1 : 0);
        return SIZED.computeIfAbsent(key, k -> (bold ? BOLD : REGULAR).deriveFont(size));
    }

    static Font fallback(float size, boolean bold) {
        long key = ((long) Float.floatToIntBits(size) << 1) | (bold ? 1 : 0) | (1L << 40);
        return SIZED.computeIfAbsent(key, k -> new Font(Font.SANS_SERIF, bold ? Font.BOLD : Font.PLAIN, 1).deriveFont(size));
    }

    private static Font load(String path, int style) {
        try (InputStream in = SummaryFonts.class.getResourceAsStream(path)) {
            if (in != null) return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (IOException | FontFormatException e) {
            LOGGER.warn("청취 요약 폰트 {} 를 읽지 못했습니다: {}", path, e.toString());
        }
        Set<String> families = new HashSet<>(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        for (String family : INSTALLED) {
            if (families.contains(family)) {
                LOGGER.info("청취 요약 폰트 {} 가 없어 설치된 {} 로 그립니다", path, family);
                return new Font(family, style, 1);
            }
        }
        LOGGER.warn("청취 요약에 쓸 한글 폰트가 없습니다. {} 를 넣거나 Noto Sans CJK 를 설치해 주세요", path);
        return new Font(Font.SANS_SERIF, style, 1);
    }
}
