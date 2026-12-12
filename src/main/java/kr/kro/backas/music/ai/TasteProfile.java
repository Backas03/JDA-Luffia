package kr.kro.backas.music.ai;

import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import kr.kro.backas.music.listening.ListeningHistory;
import kr.kro.backas.music.listening.Origin;
import kr.kro.backas.music.listening.TrackRef;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record TasteProfile(List<Song> songs, Set<String> recentSongKeys, List<TrackRef> recentTracks) {

    static final long MIN_LISTEN_MS = 20_000;
    static final long HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000;
    static final double REQUEST_BONUS = 0.5;
    static final double SKIP_PENALTY = 0.5;
    static final int PROFILE_SIZE = 40;
    static final int RECENT_LISTENS = 30;

    public record Song(String songKey, TrackRef track, double score) {
        public AudioTrackInfo info() {
            return infoOf(track);
        }
    }

    public TasteProfile {
        songs = List.copyOf(songs);
        recentSongKeys = Set.copyOf(recentSongKeys);
        recentTracks = List.copyOf(recentTracks);
    }

    public static TasteProfile build(ListeningHistory history, long now) {
        Map<String, Double> scores = new HashMap<>();
        Map<String, TrackRef> tracks = new HashMap<>();
        Map<String, Long> latest = new HashMap<>();
        for (ListeningHistory.Listen listen : history.listens()) {
            double weight = decay(now, listen.startedAt());
            double score = 0;
            long duration = listen.track().durationMs();
            if (listen.listenedMs() >= MIN_LISTEN_MS && duration > 0) {
                score += Math.min(1.0, (double) listen.listenedMs() / duration) * weight;
            }
            if (listen.skippedBySelf()) score -= SKIP_PENALTY * weight;
            if (score == 0) continue;
            add(scores, tracks, latest, listen.songKey(), listen.track(), listen.startedAt(), score);
        }
        for (ListeningHistory.Request request : history.requests()) {
            if (request.origin() != Origin.REQUEST) continue;
            add(scores, tracks, latest, request.songKey(), request.track(), request.requestedAt(),
                    REQUEST_BONUS * decay(now, request.requestedAt()));
        }
        List<Song> songs = new ArrayList<>();
        for (Map.Entry<String, Double> entry : scores.entrySet()) {
            if (entry.getValue() > 0) songs.add(new Song(entry.getKey(), tracks.get(entry.getKey()), entry.getValue()));
        }
        songs.sort(Comparator.comparingDouble(Song::score).reversed().thenComparing(Song::songKey));
        List<ListeningHistory.Listen> recent = history.listens().stream()
                .sorted(Comparator.comparingLong(ListeningHistory.Listen::startedAt).reversed())
                .limit(RECENT_LISTENS)
                .toList();
        Set<String> recentKeys = new LinkedHashSet<>();
        List<TrackRef> recentTracks = new ArrayList<>();
        for (ListeningHistory.Listen listen : recent) {
            recentKeys.add(listen.songKey());
            recentTracks.add(listen.track());
        }
        return new TasteProfile(songs.subList(0, Math.min(PROFILE_SIZE, songs.size())), recentKeys, recentTracks);
    }

    private static void add(Map<String, Double> scores, Map<String, TrackRef> tracks, Map<String, Long> latest,
                            String songKey, TrackRef track, long at, double score) {
        scores.merge(songKey, score, Double::sum);
        Long seen = latest.get(songKey);
        if (seen == null || at > seen) {
            latest.put(songKey, at);
            tracks.put(songKey, track);
        }
    }

    static double decay(long now, long at) {
        return Math.pow(0.5, Math.max(0, now - at) / (double) HALF_LIFE_MS);
    }

    public Set<String> recentLookupKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (TrackRef track : recentTracks) keys.addAll(YoutubeLookup.keys(infoOf(track)));
        return keys;
    }

    public static AudioTrackInfo infoOf(TrackRef track) {
        return new AudioTrackInfo(track.title(), track.author(), track.durationMs(), track.identifier(), false, track.uri(),
                null, track.isrc());
    }
}
