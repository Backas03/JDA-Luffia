package kr.kro.backas.music.tts;

public record TtsVoice(long userId) {
    public static final TtsVoice DEFAULT = new TtsVoice(0);

    public TtsVoice {
        if (userId < 0) throw new IllegalArgumentException("사용자 id 가 올바르지 않습니다: " + userId);
    }

    public static TtsVoice cloned(long userId) {
        if (userId <= 0) throw new IllegalArgumentException("사용자 id 가 올바르지 않습니다: " + userId);
        return new TtsVoice(userId);
    }

    public boolean isCloned() {
        return userId > 0;
    }

    public String registeredName() {
        return registeredName(userId);
    }

    public static String registeredName(long userId) {
        return "u" + userId;
    }

    public static TtsVoice choose(long authorId, boolean cloningEnabled, boolean consenting, boolean prefersOwn, boolean usable) {
        if (authorId > 0 && cloningEnabled && consenting && prefersOwn && usable) return cloned(authorId);
        return DEFAULT;
    }
}
