package kr.kro.backas.music.tts;

import java.io.IOException;

public final class TtsHttpException extends IOException {
    private final int status;
    private final String body;

    public TtsHttpException(int status, String body) {
        super("TTS 서버가 " + status + " 으로 응답했습니다: " + body);
        this.status = status;
        this.body = body;
    }

    public int status() {
        return status;
    }

    public boolean isUnknownVoice() {
        return status == 400 && body.contains("unknown voice");
    }
}
