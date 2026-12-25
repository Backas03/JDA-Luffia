package kr.kro.backas.web;

import org.jetbrains.annotations.Nullable;

import java.util.List;

public record LivePanel(boolean allowed,
                        @Nullable String channel,
                        boolean seekable,
                        boolean previous,
                        int volume,
                        String equalizer,
                        String karaoke,
                        String repeat,
                        boolean autoplay,
                        long offsetMs,
                        int queued,
                        List<LiveTrack> queue,
                        @Nullable String news) {

    static final int QUEUE_SHOWN = 50;
}
