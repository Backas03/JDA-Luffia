package kr.kro.backas.music.lyrics.sync;

import java.io.IOException;

public final class AlignerUnreachableException extends IOException {

    public AlignerUnreachableException(String message) {
        super(message);
    }

    public AlignerUnreachableException(String message, Throwable cause) {
        super(message, cause);
    }
}
