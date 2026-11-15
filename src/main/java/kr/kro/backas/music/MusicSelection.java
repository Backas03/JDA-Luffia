package kr.kro.backas.music;


import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.InteractionHook;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

public class MusicSelection {

    private final Member requestedMember;
    private final IReplyCallback slashCommandInteractionEvent;
    private final AudioTrack selectedTrack;
    private final boolean aiRecommended;
    private final boolean autoplay;
    private final AtomicReference<InteractionHook> replyHook = new AtomicReference<>();
    private volatile boolean playlistEntry;

    public MusicSelection(Member requestedMember, IReplyCallback slashCommandInteractionEvent, AudioTrack selectedTrack) {
        this(requestedMember, slashCommandInteractionEvent, selectedTrack, false, false);
    }

    public MusicSelection(Member requestedMember, IReplyCallback slashCommandInteractionEvent, AudioTrack selectedTrack,
                          boolean aiRecommended) {
        this(requestedMember, slashCommandInteractionEvent, selectedTrack, aiRecommended, false);
    }

    private MusicSelection(Member requestedMember, IReplyCallback slashCommandInteractionEvent, AudioTrack selectedTrack,
                           boolean aiRecommended, boolean autoplay) {
        this.requestedMember = requestedMember;
        this.slashCommandInteractionEvent = slashCommandInteractionEvent;
        this.selectedTrack = selectedTrack;
        this.aiRecommended = aiRecommended;
        this.autoplay = autoplay;
    }

    public MusicSelection(MusicSearchQueryInfo queryInfo, AudioTrack selectedTrack) {
        this(queryInfo.getRequestedMember(), queryInfo.getInteraction(), selectedTrack);
    }

    public static MusicSelection autoplay(Member requestedMember, IReplyCallback slashCommandInteractionEvent,
                                          AudioTrack selectedTrack) {
        return new MusicSelection(requestedMember, slashCommandInteractionEvent, selectedTrack, true, true);
    }

    public Member getRequestedMember() {
        return requestedMember;
    }

    public IReplyCallback getInteraction() {
        return slashCommandInteractionEvent;
    }

    public AudioTrack getSelectedTrack() {
        return selectedTrack;
    }

    public boolean isAiRecommended() {
        return aiRecommended;
    }

    public boolean isAutoplay() {
        return autoplay;
    }

    public boolean isPlaylistEntry() {
        return playlistEntry;
    }

    public MusicSelection asPlaylistEntry() {
        playlistEntry = true;
        return this;
    }

    public MusicSelection withReplyHook(InteractionHook hook) {
        replyHook.set(hook);
        return this;
    }

    @Nullable
    public InteractionHook takeReplyHook() {
        return replyHook.getAndSet(null);
    }
}
