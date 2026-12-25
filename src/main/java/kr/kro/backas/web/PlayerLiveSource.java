package kr.kro.backas.web;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.music.ArtworkColors;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.TrackCard;
import kr.kro.backas.music.lyrics.LyricsSession;
import kr.kro.backas.music.lyrics.SungLine;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

public final class PlayerLiveSource implements LiveSource {

    static final long LYRICS_PATIENCE_MS = 15_000;

    private record Found(MusicPlayerClient client, LivePass pass) {
    }

    private final Supplier<Collection<MusicPlayerClient>> clients;

    public PlayerLiveSource(Supplier<Collection<MusicPlayerClient>> clients) {
        this.clients = clients;
    }

    @Nullable
    private Found find(String token) {
        for (MusicPlayerClient client : clients.get()) {
            LivePass pass = client.livePasses().find(token);
            if (pass != null) return new Found(client, pass);
        }
        return null;
    }

    @Override
    @Nullable
    public LiveReply act(String token, LiveCommand command) {
        Found found = find(token);
        return found == null ? null : LiveControls.act(found.client(), found.pass(), command);
    }

    @Override
    @Nullable
    public LiveSnapshot snapshot(String token) {
        Found found = find(token);
        if (found == null) return null;
        MusicPlayerClient client = found.client();
        AudioTrack track = client.getCurrentPlaying();
        LivePanel panel = panelOf(client, found.pass());
        if (track == null) return new LiveSnapshot(LiveSong.IDLE, LiveClock.STOPPED, panel);
        LyricsSession session = client.getLyricsSession();
        if (session != null && !session.isForTrack(track)) session = null;
        long position = Math.max(0, (long) client.getRealPositionMs());
        LiveClock clock = new LiveClock(position, session == null ? 0 : session.syncShiftMs(), session == null ? 0 : session.getOffsetMs(),
                client.getCurrentPlaySpeed(), client.isPaused());
        return new LiveSnapshot(songOf(track, session, client.getTrackCard(track), position), clock, panel);
    }

    private static LivePanel panelOf(MusicPlayerClient client, LivePass pass) {
        List<AudioTrack> upcoming = client.getUpcomingTracks();
        int requested = client.getTrackQueue().size();
        List<LiveTrack> queue = new ArrayList<>();
        for (int i = 0; i < Math.min(upcoming.size(), LivePanel.QUEUE_SHOWN); i++) {
            queue.add(LiveTrack.of(LiveTrack.queueId(upcoming.get(i)), upcoming.get(i), i >= requested));
        }
        VoiceChannel channel = client.getJoinedVoiceChannel();
        LyricsSession session = client.getLyricsSession();
        return new LivePanel(LiveControls.allowed(client, pass) != null,
                channel == null ? null : channel.getName(),
                client.canSeek(),
                client.hasPreviousTrack(),
                client.getVolume(),
                client.getCurrentEqualizer().name(),
                client.getKaraokeMode().name(),
                client.getRepeatMode().name(),
                client.getAutoplay().isEnabled(),
                session == null ? client.getLyricsOffsetMs() : session.getOffsetMs(),
                upcoming.size(),
                queue,
                pass.news());
    }

    private static LiveSong songOf(AudioTrack track, @Nullable LyricsSession session, @Nullable TrackCard card, long position) {
        String artwork = MusicEmbeds.thumbnailOf(track);
        List<SungLine> lines = session != null ? session.sungLines() : card != null ? card.plainLines() : List.of();
        LiveSong.Status status = session != null ? LiveSong.Status.LYRICS : statusOf(card, !lines.isEmpty(), position);
        return new LiveSong(status,
                card == null || status != LiveSong.Status.WAITING ? null : card.currentNote(),
                track.getInfo().title,
                track.getInfo().author,
                artwork,
                String.format("#%06x", ArtworkColors.of(artwork).getRGB() & 0xFFFFFF),
                track.getInfo().isStream ? 0 : Math.max(0, track.getInfo().length),
                session != null && session.isAiGenerated(),
                lines);
    }

    static LiveSong.Status statusOf(@Nullable TrackCard card, boolean plain, long position) {
        if (plain) return LiveSong.Status.PLAIN;
        boolean looking = card == null ? position < LYRICS_PATIENCE_MS : card.isLookingForLyrics();
        return looking ? LiveSong.Status.WAITING : LiveSong.Status.NONE;
    }
}
