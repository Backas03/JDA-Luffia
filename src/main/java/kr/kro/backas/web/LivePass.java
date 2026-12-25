package kr.kro.backas.web;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public final class LivePass {

    static final double BURST = 24;
    static final double PER_SECOND = 8;

    private final String token;
    private final long memberId;
    private volatile IReplyCallback interaction;
    private volatile List<AudioTrack> found = List.of();
    @Nullable
    private volatile String news;
    private double allowance = BURST;
    private long spentAt = System.nanoTime();

    LivePass(String token, long memberId, IReplyCallback interaction) {
        this.token = token;
        this.memberId = memberId;
        this.interaction = interaction;
    }

    public String token() {
        return token;
    }

    public long memberId() {
        return memberId;
    }

    public IReplyCallback interaction() {
        return interaction;
    }

    void reopenedBy(IReplyCallback latest) {
        interaction = latest;
    }

    @Nullable
    String news() {
        return news;
    }

    void report(@Nullable String message) {
        news = message;
    }

    void remember(List<AudioTrack> tracks) {
        found = List.copyOf(tracks);
    }

    @Nullable
    AudioTrack found(String id) {
        return found.stream().filter(track -> LiveTrack.queueId(track).equals(id)).findFirst().orElse(null);
    }

    synchronized boolean spend(double cost) {
        long now = System.nanoTime();
        allowance = Math.min(BURST, allowance + (now - spentAt) / 1e9 * PER_SECOND);
        spentAt = now;
        if (allowance < cost) return false;
        allowance -= cost;
        return true;
    }
}
