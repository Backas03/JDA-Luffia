package kr.kro.backas.music.listening;

import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import org.jetbrains.annotations.Nullable;

public record TrackRef(String source, String identifier, String title, String author, long durationMs,
                       @Nullable String uri, @Nullable String isrc, @Nullable String artworkUrl) {

    private static final String YOUTUBE = "youtube";

    public TrackRef(String source, String identifier, String title, String author, long durationMs,
                    @Nullable String uri, @Nullable String isrc) {
        this(source, identifier, title, author, durationMs, uri, isrc, null);
    }

    public static TrackRef of(AudioTrack track) {
        AudioTrackInfo info = track.getInfo();
        AudioSourceManager manager = track.getSourceManager();
        return new TrackRef(
                manager == null ? "unknown" : manager.getSourceName(),
                info.identifier == null ? "" : info.identifier,
                info.title == null ? "" : info.title,
                info.author == null ? "" : info.author,
                info.isStream ? 0 : Math.max(0, info.length),
                blankToNull(info.uri),
                blankToNull(info.isrc),
                blankToNull(info.artworkUrl));
    }

    public String songKey() {
        return SongKey.of(title, author, !YOUTUBE.equals(source));
    }

    @Nullable
    private static String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
