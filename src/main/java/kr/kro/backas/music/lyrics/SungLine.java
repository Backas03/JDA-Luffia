package kr.kro.backas.music.lyrics;

import org.jetbrains.annotations.Nullable;

import java.util.List;

public record SungLine(long timeMs, String text, @Nullable String pronunciation, @Nullable String translation, @Nullable List<WordMark> marks) {

    public static final long UNTIMED = -1;

    public SungLine(long timeMs, String text, @Nullable String pronunciation, @Nullable String translation) {
        this(timeMs, text, pronunciation, translation, null);
    }
}
