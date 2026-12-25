package kr.kro.backas.web;

import kr.kro.backas.music.lyrics.SungLine;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public record LiveSong(Status status,
                       @Nullable String note,
                       @Nullable String title,
                       @Nullable String author,
                       @Nullable String artwork,
                       @Nullable String color,
                       long lengthMs,
                       boolean aiGenerated,
                       List<SungLine> lines) {

    public enum Status { IDLE, WAITING, NONE, PLAIN, LYRICS }

    public static final LiveSong IDLE = new LiveSong(Status.IDLE, null, null, null, null, null, 0, false, List.of());
}
