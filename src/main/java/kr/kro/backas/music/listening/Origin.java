package kr.kro.backas.music.listening;

import java.util.Locale;

public enum Origin {
    REQUEST,
    PLAYLIST,
    AI_PICK,
    AUTOPLAY;

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
