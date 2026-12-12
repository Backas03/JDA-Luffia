package kr.kro.backas.music.listening;

import java.util.List;

public record ListeningHistory(List<Listen> listens, List<Request> requests) {

    public static final ListeningHistory EMPTY = new ListeningHistory(List.of(), List.of());

    public record Listen(TrackRef track, String songKey, long startedAt, long listenedMs, Outcome outcome,
                         boolean skippedBySelf) {
    }

    public record Request(TrackRef track, String songKey, long requestedAt, Origin origin) {
    }

    public ListeningHistory {
        listens = List.copyOf(listens);
        requests = List.copyOf(requests);
    }
}
