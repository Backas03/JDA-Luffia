package kr.kro.backas.web;

import org.jetbrains.annotations.Nullable;

import java.util.List;

public record LiveReply(boolean done, @Nullable String notice, @Nullable List<LiveTrack> found) {

    static final LiveReply DONE = new LiveReply(true, null, null);

    static LiveReply done(String notice) {
        return new LiveReply(true, notice, null);
    }

    static LiveReply refused(String notice) {
        return new LiveReply(false, notice, null);
    }

    static LiveReply of(String problem) {
        return problem.isEmpty() ? DONE : refused(problem);
    }
}
