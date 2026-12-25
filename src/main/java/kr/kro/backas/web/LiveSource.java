package kr.kro.backas.web;

import org.jetbrains.annotations.Nullable;

public interface LiveSource {

    @Nullable
    LiveSnapshot snapshot(String token);

    @Nullable
    LiveReply act(String token, LiveCommand command);
}
