package kr.kro.backas.music.lyrics;

import org.jetbrains.annotations.Nullable;

final class AutoSyncNote {

    static final String PRECISE_PENDING_NOTE = "AI 정밀 보정 중";
    static final String POWERED_BY_NOTE = "powered by VocaLRC™";
    static final long POWERED_BY_MS = 3_000;

    enum Stage { IDLE, LEGACY, PRECISE, POWERED_BY }

    private Stage stage = Stage.IDLE;
    private long shownAt;

    synchronized void start(boolean precise) {
        stage = precise ? Stage.PRECISE : Stage.LEGACY;
        shownAt = 0;
    }

    synchronized void fellBack() {
        if (stage == Stage.PRECISE) stage = Stage.LEGACY;
    }

    synchronized void finish(boolean precise) {
        stage = precise ? Stage.POWERED_BY : Stage.IDLE;
        shownAt = 0;
    }

    synchronized Stage stage(long now) {
        if (stage == Stage.POWERED_BY && shownAt != 0 && now - shownAt >= POWERED_BY_MS) {
            stage = Stage.IDLE;
            shownAt = 0;
        }
        return stage;
    }

    @Nullable
    synchronized String note(long now) {
        return switch (stage(now)) {
            case IDLE -> null;
            case LEGACY -> LyricsSession.AUTO_PENDING_NOTE;
            case PRECISE -> PRECISE_PENDING_NOTE;
            case POWERED_BY -> POWERED_BY_NOTE;
        };
    }

    synchronized void shown(@Nullable String note, long now) {
        if (shownAt == 0 && stage == Stage.POWERED_BY && POWERED_BY_NOTE.equals(note)) shownAt = now;
    }
}
