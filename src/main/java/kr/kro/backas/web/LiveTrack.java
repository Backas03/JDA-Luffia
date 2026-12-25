package kr.kro.backas.web;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import kr.kro.backas.music.MusicEmbeds;
import org.jetbrains.annotations.Nullable;

public record LiveTrack(String id, String title, @Nullable String author, @Nullable String artwork, long lengthMs, boolean auto) {

    static LiveTrack of(String id, AudioTrack track, boolean auto) {
        AudioTrackInfo info = track.getInfo();
        return new LiveTrack(id, info.title, info.author, MusicEmbeds.thumbnailOf(track), info.isStream ? 0 : Math.max(0, info.length), auto);
    }

    static String queueId(AudioTrack track) {
        return Integer.toHexString(System.identityHashCode(track)) + "-" + track.getIdentifier();
    }
}
