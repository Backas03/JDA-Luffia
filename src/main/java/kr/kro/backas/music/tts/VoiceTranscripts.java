package kr.kro.backas.music.tts;

import kr.kro.backas.music.lyrics.sync.AsrClient;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public final class VoiceTranscripts {
    static final double MIN_CHARS_PER_SECOND = 2;
    static final double MAX_CHARS_PER_SECOND = 12;

    private VoiceTranscripts() {
    }

    @Nullable
    public static String language(@Nullable String ttsLanguage) {
        return ttsLanguage != null && ttsLanguage.trim().equalsIgnoreCase("Korean") ? "ko" : null;
    }

    public static boolean plausible(@Nullable String text, double seconds) {
        if (text == null || text.isBlank() || seconds <= 0) return false;
        long chars = text.codePoints().filter(c -> !Character.isWhitespace(c)).count();
        double perSecond = chars / seconds;
        return perSecond >= MIN_CHARS_PER_SECOND && perSecond <= MAX_CHARS_PER_SECOND;
    }

    public static String text(AsrClient.Transcript transcript) {
        List<String> parts = new ArrayList<>();
        for (AsrClient.Segment segment : transcript.segments()) {
            if (segment.text() != null && !segment.text().isBlank()) parts.add(segment.text().strip());
        }
        if (parts.isEmpty()) {
            for (AsrClient.Word word : transcript.words()) {
                if (word.text() != null && !word.text().isBlank()) parts.add(word.text().strip());
            }
        }
        return String.join(" ", parts);
    }
}
