package kr.kro.backas.music.listening;

import java.util.Locale;

public enum Outcome {
    FINISHED,
    SKIPPED,
    STOPPED,
    FAILED;

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
