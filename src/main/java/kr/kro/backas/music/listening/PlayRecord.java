package kr.kro.backas.music.listening;

import org.jetbrains.annotations.Nullable;

import java.util.Map;

public record PlayRecord(TrackRef track, long guildId, Origin origin, @Nullable Long requesterId, long startedAt,
                         long playedMs, Outcome outcome, @Nullable Long endedBy, int listenerCount,
                         Map<Long, Long> listeners) {
}
