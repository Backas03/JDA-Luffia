package kr.kro.backas.music;

import kr.kro.backas.config.Config;
import com.github.natanbc.lavadsp.karaoke.KaraokePcmAudioFilter;
import com.github.natanbc.lavadsp.timescale.TimescalePcmAudioFilter;
import com.sedmelluq.discord.lavaplayer.filter.AudioFilter;
import com.sedmelluq.discord.lavaplayer.filter.FloatPcmAudioFilter;
import com.sedmelluq.discord.lavaplayer.filter.UniversalPcmAudioFilter;
import com.sedmelluq.discord.lavaplayer.filter.equalizer.Equalizer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrameBuffer;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import kr.kro.backas.music.ai.AiAutoplay;
import kr.kro.backas.music.audio.EncoderVolume;
import kr.kro.backas.music.filter.ConfiguredEqualizer;
import kr.kro.backas.music.filter.EncoderVolumeFilter;
import kr.kro.backas.music.filter.HeadroomLimiter;
import kr.kro.backas.music.filter.KaraokeMode;
import kr.kro.backas.music.filter.VocalEchoFilter;
import kr.kro.backas.music.listening.ListeningStore;
import kr.kro.backas.music.listening.Origin;
import kr.kro.backas.music.listening.Outcome;
import kr.kro.backas.music.listening.PlayTracker;
import kr.kro.backas.music.listening.TrackRef;
import kr.kro.backas.music.lyrics.LyricsPresenter;
import kr.kro.backas.music.lyrics.LyricsSession;
import kr.kro.backas.music.tts.TtsPlayback;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import kr.kro.backas.web.LivePasses;
import org.jetbrains.annotations.Nullable;
import java.util.concurrent.CompletableFuture;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.audio.hooks.ConnectionListener;
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.managers.AudioManager;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MusicPlayerClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(MusicPlayerClient.class);
    public static final int DEFAULT_VOLUME = Config.get().musicPlayer().defaultVolume();
    public static final float KARAOKE_ECHO_SECONDS = (float) Config.get().musicPlayer().karaoke().echoSeconds();
    public static final float KARAOKE_ECHO_DECAY = (float) Config.get().musicPlayer().karaoke().echoDecay();
    public static final float KARAOKE_CENTER_GAIN = (float) Config.get().musicPlayer().karaoke().centerGain();
    private static final long CONNECT_GRACE_MS = Config.get().musicPlayer().connectGraceSeconds() * 1000L;
    static final long SEEK_END_MARGIN_MS = 1_000;

    private final AudioPlayerManager audioPlayerManager;
    private final JDA musicBot;
    private final long guildId;
    private final MusicTrack musicTrack;
    private final AudioPlayer audioPlayer;
    private final AiAutoplay autoplay;
    private volatile double currentPlaySpeed = 1.0;
    private final Object speedLock = new Object();
    private final Deque<double[]> bufferedSpeeds = new ArrayDeque<>();
    private volatile KaraokeMode karaokeMode = KaraokeMode.OFF;
    private volatile double realPositionMs;
    private volatile int framesSinceSyncCheck;
    private volatile long syncBasePositionMs;
    private volatile double syncBaseRealMs;
    private volatile ConfiguredEqualizer currentEqualizer = ConfiguredEqualizer.NORMAL;
    private volatile LyricsSession lyricsSession;
    private volatile MessageChannel lyricsChannel;
    private volatile long lyricsOffsetMs = LyricsSession.DEFAULT_OFFSET_MS;
    private volatile boolean showingPronunciation;
    private volatile boolean lyricsTestMode;
    private volatile long connectRequestedAt;
    private volatile TrackCard trackCard;
    private volatile MessageChannel sessionHomeChannel;
    private volatile AudioTrack resumingTrack;
    private final RewindGuard rewindGuard = new RewindGuard();
    private final boolean preciseVolume;
    private final EncoderVolume volume;
    private final ListeningStore listeningStore;
    private final PlayTracker playTracker;
    private final TtsPlayback tts;
    private final AudioForwarder forwarder;
    private volatile long connectingChannelId;
    private volatile long listeningChannelId;
    private boolean filterInstalled;
    private final LivePasses livePasses = new LivePasses();

    public MusicPlayerClient(JDA musicBot, Guild guild, AudioPlayerManager sharedAudioPlayerManager, ListeningStore listeningStore,
                             TtsPlayback tts) {
        this.musicBot = musicBot;
        this.tts = tts;
        this.guildId = guild.getIdLong();
        this.listeningStore = listeningStore;
        this.playTracker = new PlayTracker(this.guildId, listeningStore::recordPlay, this::presentListeners);
        this.audioPlayerManager = sharedAudioPlayerManager;

        this.audioPlayer = this.audioPlayerManager.createPlayer();
        this.preciseVolume = EncoderVolume.supported(this.audioPlayerManager.getConfiguration());
        this.volume = new EncoderVolume(this.audioPlayerManager.getConfiguration(), DEFAULT_VOLUME, this::syncFilterPresence);
        this.audioPlayer.setVolume(preciseVolume ? 100 : DEFAULT_VOLUME);
        this.audioPlayer.addListener(new AudioEventAdapter() {
            @Override
            public void onTrackStart(AudioPlayer player, AudioTrack track) {
                synchronized (speedLock) {
                    bufferedSpeeds.clear();
                }
                realPositionMs = track.getPosition();
                markSyncBase(track.getPosition(), realPositionMs);
                rewindGuard.start(track, track.getPosition(), track.isSeekable() && !track.getInfo().isStream);
                if (track == resumingTrack) {
                    resumingTrack = null;
                    return;
                }
                beginPlay(track);
                onTrackStarted(track);
                autoplay.onTrackStarted(track);
            }
        });

        this.musicTrack = new MusicTrack(this, this.audioPlayer);
        this.autoplay = new AiAutoplay(this);
        MusicTrackHandler trackHandler = new MusicTrackHandler(this.musicTrack, this);
        this.audioPlayer.addListener(trackHandler);

        AudioManager audioManager = guild.getAudioManager();
        this.forwarder = new AudioForwarder(this);
        audioManager.setSendingHandler(forwarder);
        tts.install(audioManager);
        audioManager.setConnectionListener(new ConnectionListener() {
            @Override
            public void onStatusChange(@NotNull ConnectionStatus status) {
                if (status != ConnectionStatus.CONNECTED) return;
                connectRequestedAt = 0;
                autoplay.onVoiceConnected();
            }
        });
        updateFilter();
    }

    public AudioPlayer getAudioPlayer() {
        return audioPlayer;
    }

    public JDA getMusicBot() {
        return musicBot;
    }

    public TtsPlayback tts() {
        return tts;
    }

    public long getGuildId() {
        return guildId;
    }

    @Nullable
    public Guild getGuild() {
        return musicBot.getGuildById(guildId);
    }

    @Nullable
    private AudioManager audioManager() {
        Guild guild = getGuild();
        return guild == null ? null : guild.getAudioManager();
    }

    public void setPlaySpeed(double speed) {
        synchronized (speedLock) {
            int buffered = bufferedFrames();
            int pending = 0;
            for (double[] segment : bufferedSpeeds) pending += (int) segment[1];
            if (buffered > pending) bufferedSpeeds.addLast(new double[]{currentPlaySpeed, buffered - pending});
            this.currentPlaySpeed = speed;
        }
        updateFilter();
        AudioTrack playing = audioPlayer.getPlayingTrack();
        if (playing != null) markSyncBase(playing.getPosition(), realPositionMs);
        refreshTrackCard();
    }

    private int bufferedFrames() {
        AudioFrameBuffer buffer = currentBuffer();
        return buffer == null ? 0 : Math.max(0, buffer.getFullCapacity() - buffer.getRemainingCapacity());
    }

    @Nullable
    private AudioFrameBuffer currentBuffer() {
        AudioTrack track = audioPlayer.getPlayingTrack();
        if (track instanceof InternalAudioTrack internal
                && internal.getActiveExecutor() instanceof LocalAudioTrackExecutor executor) {
            return executor.getAudioBuffer();
        }
        return null;
    }

    public void setKaraokeMode(KaraokeMode mode) {
        this.karaokeMode = mode;
        updateFilter();
        refreshTrackCard();
    }

    public void setEqualizer(ConfiguredEqualizer equalizer) {
        this.currentEqualizer = equalizer;
        updateFilter();
        refreshTrackCard();
    }

    public ConfiguredEqualizer getCurrentEqualizer() {
        return currentEqualizer;
    }

    private boolean effectsActive() {
        return Math.abs(currentPlaySpeed - 1.0) > 0.001 || karaokeMode.isActive() || !currentEqualizer.isFlat();
    }

    private boolean volumeFilterNeeded() {
        return preciseVolume && volume.neededFor(currentBuffer());
    }

    private synchronized void syncFilterPresence() {
        if ((effectsActive() || volumeFilterNeeded()) != filterInstalled) updateFilter();
    }

    private synchronized void updateFilter() {
        double speed = currentPlaySpeed;
        KaraokeMode karaoke = karaokeMode;
        ConfiguredEqualizer equalizerPreset = currentEqualizer;
        boolean speedActive = Math.abs(speed - 1.0) > 0.001;
        boolean effects = speedActive || karaoke.isActive() || !equalizerPreset.isFlat();
        if (!effects && !volumeFilterNeeded()) {
            filterInstalled = false;
            this.audioPlayer.setFilterFactory(null);
            return;
        }
        filterInstalled = true;
        this.audioPlayer.setFilterFactory((track, format, output) -> {
            List<AudioFilter> chain = new ArrayList<>();
            UniversalPcmAudioFilter sink = output;
            if (preciseVolume) {
                AudioFrameBuffer buffer = currentBuffer();
                EncoderVolumeFilter volumeFilter = new EncoderVolumeFilter(output, () -> volume.gainFor(buffer));
                chain.add(volumeFilter);
                sink = volumeFilter;
            }
            if (!effects) return chain;
            HeadroomLimiter limiter = new HeadroomLimiter(sink, format.channelCount, format.sampleRate);
            chain.add(0, limiter);
            FloatPcmAudioFilter downstream = limiter;
            if (speedActive) {
                TimescalePcmAudioFilter speedFilter = new TimescalePcmAudioFilter(downstream, format.channelCount, format.sampleRate)
                        .setSpeed(speed);
                chain.add(0, speedFilter);
                downstream = speedFilter;
            }
            if (karaoke == KaraokeMode.ECHO) {
                VocalEchoFilter echoFilter = new VocalEchoFilter(downstream, format.sampleRate, format.channelCount,
                        KARAOKE_ECHO_SECONDS, KARAOKE_ECHO_DECAY, KARAOKE_CENTER_GAIN);
                chain.add(0, echoFilter);
                downstream = echoFilter;
            } else if (karaoke == KaraokeMode.VOCAL_REMOVE) {
                KaraokePcmAudioFilter vocalRemove = new KaraokePcmAudioFilter(downstream, format.channelCount, format.sampleRate)
                        .setLevel(1.0f)
                        .setMonoLevel(1.0f);
                chain.add(0, vocalRemove);
                downstream = vocalRemove;
            }
            if (!equalizerPreset.isFlat()) {
                Equalizer equalizer = new Equalizer(format.channelCount, downstream);
                equalizerPreset.applyTo(equalizer);
                chain.add(0, equalizer);
                downstream = equalizer;
            }
            chain.add(0, new HeadroomLimiter.Attenuator(downstream));
            return chain;
        });
    }

    public @Nullable LyricsSession getLyricsSession() {
        return lyricsSession;
    }

    public void setLyricsSession(@Nullable LyricsSession session) {
        this.lyricsSession = session;
    }

    public boolean stopLyrics(String reason) {
        LyricsSession session = lyricsSession;
        if (session == null) return false;
        lyricsSession = null;
        session.stop(reason);
        return true;
    }

    public void detachLyrics() {
        LyricsSession session = lyricsSession;
        if (session == null) return;
        lyricsSession = null;
        session.detach();
    }

    public void dismissLyrics() {
        LyricsSession session = lyricsSession;
        if (session == null) return;
        lyricsSession = null;
        session.dismiss();
    }

    public void useLyricsChannel(MessageChannel channel, long offsetMs) {
        this.lyricsChannel = channel;
        this.lyricsOffsetMs = offsetMs;
    }

    private void resetLyricsPreferences() {
        lyricsChannel = null;
        lyricsOffsetMs = LyricsSession.DEFAULT_OFFSET_MS;
        showingPronunciation = false;
        lyricsTestMode = false;
    }

    public boolean isLyricsTestMode() {
        return lyricsTestMode;
    }

    public void setLyricsTestMode(boolean testing) {
        this.lyricsTestMode = testing;
    }

    public boolean isShowingPronunciation() {
        return showingPronunciation;
    }

    public void setShowingPronunciation(boolean showing) {
        this.showingPronunciation = showing;
        redrawTrackCard();
    }

    public long getLyricsOffsetMs() {
        return lyricsOffsetMs;
    }

    public void setLyricsOffsetMs(long offsetMs) {
        this.lyricsOffsetMs = offsetMs;
    }

    public boolean isCurrentTrack(AudioTrack track) {
        AudioTrack playing = audioPlayer.getPlayingTrack();
        return playing != null && track != null && playing.getIdentifier().equals(track.getIdentifier());
    }

    @Nullable
    private MessageChannel homeChannelFor(AudioTrack track) {
        MusicSelection selection = track.getUserData(MusicSelection.class);
        if (selection == null || selection.getInteraction() == null) return null;
        MessageChannel session = sessionHomeChannel;
        if (selection.isAiRecommended() && session != null) return session;
        return selection.getInteraction().getMessageChannel();
    }

    private void rememberSessionHome(MusicSelection selection) {
        if (sessionHomeChannel != null || selection.getInteraction() == null) return;
        sessionHomeChannel = selection.getInteraction().getMessageChannel();
    }

    @Nullable
    private MessageChannel viaMusicBot(@Nullable MessageChannel channel) {
        if (channel == null || channel.getJDA() == musicBot) return channel;
        GuildMessageChannel own = musicBot.getChannelById(GuildMessageChannel.class, channel.getIdLong());
        if (own != null && canPostCard(own.canTalk(), own.getGuild().getSelfMember().getPermissions(own),
                own instanceof AudioChannel, own instanceof ThreadChannel thread && thread.isLocked())) {
            return own;
        }
        LOGGER.debug("{} cannot post track cards in {} ({}), leaving them to {}", musicBot.getSelfUser().getName(),
                channel.getName(), channel.getId(), channel.getJDA().getSelfUser().getName());
        return channel;
    }

    static boolean canPostCard(boolean canTalk, Set<Permission> granted, boolean voiceChat, boolean lockedThread) {
        if (!canTalk || !granted.containsAll(List.of(Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ATTACH_FILES))) return false;
        if (voiceChat && !granted.containsAll(List.of(Permission.VIEW_CHANNEL, Permission.VOICE_CONNECT))) return false;
        return !lockedThread || granted.contains(Permission.MANAGE_THREADS);
    }

    private void onTrackStarted(AudioTrack track) {
        MessageChannel home = viaMusicBot(homeChannelFor(track));
        MessageChannel live = lyricsChannel != null ? viaMusicBot(lyricsChannel) : home;
        if (live == null) return;
        LyricsSession current = lyricsSession;
        if (current != null && current.isForTrack(track)) return;
        MusicSelection selection = track.getUserData(MusicSelection.class);
        InteractionHook hook = selection == null ? null : selection.takeReplyHook();
        boolean mirrored = home != null && home.getIdLong() != live.getIdLong();
        if (hook != null && mirrored) answerPlayRequest(track, hook);
        boolean handOff = hook != null && !mirrored && home != null && hook.getJDA() != home.getJDA();
        TrackCard card = mirrored || home == null
                ? TrackCard.sendMirror(this, track, live, home)
                : TrackCard.send(this, track, home, handOff ? null : hook);
        if (handOff) {
            card.sent().whenComplete((message, error) -> {
                if (error != null) answerPlayRequest(track, hook);
                else hook.deleteOriginal().queue(null, e -> {
                    LOGGER.debug("failed to delete the play request reply", e);
                    answerPlayRequest(track, hook);
                });
            });
        }
        trackCard = card;
        LyricsPresenter.presentOnCard(this, track, card, lyricsOffsetMs);
    }

    private void answerPlayRequest(AudioTrack track, InteractionHook hook) {
        MusicEmbeds.playCard(track, getGuild()).thenAccept(card -> card.editReply(hook)
                .queue(null, e -> LOGGER.debug("failed to answer the play request", e)));
    }

    public TrackCard repostTrackCard(AudioTrack track, MessageChannel channel) {
        TrackCard previous = getTrackCard(track);
        MessageChannel target = viaMusicBot(channel);
        MessageChannel home = viaMusicBot(previous != null && previous.recordChannel() != null ? previous.recordChannel() : homeChannelFor(track));
        boolean atHome = home != null && home.getIdLong() == target.getIdLong();
        TrackCard card = atHome ? TrackCard.send(this, track, target, null) : TrackCard.sendMirror(this, track, target, home);
        if (previous != null) {
            card.sent().whenComplete((message, error) -> {
                if (error == null) previous.delete();
                else LOGGER.debug("kept the previous track card for {} because the new one was not sent", track.getInfo().title, error);
            });
        }
        trackCard = card;
        return card;
    }

    public void onTrackCardGone(TrackCard card) {
        LyricsSession session = lyricsSession;
        if (session != null && session.isForTrack(card.track())) detachLyrics();
    }

    public void refreshTrackCard() {
        TrackCard card = trackCard;
        if (card == null || card.isClosed() || !isCurrentTrack(card.track())) return;
        LyricsSession session = lyricsSession;
        if (session != null && session.isForTrack(card.track())) return;
        card.refresh();
    }

    public void redrawTrackCard() {
        TrackCard card = trackCard;
        if (card != null && !card.isClosed() && isCurrentTrack(card.track())) card.refresh();
    }

    @Nullable
    public TrackCard getTrackCard(AudioTrack track) {
        TrackCard card = trackCard;
        if (card == null || card.isClosed() || !isCurrentTrack(track)) return null;
        return card.track().getIdentifier().equals(track.getIdentifier()) ? card : null;
    }

    public int getVolume() {
        return volume.get();
    }

    public void setVolume(int volume) {
        applyVolume(volume);
        refreshTrackCard();
    }

    private void applyVolume(int level) {
        volume.set(level);
        if (preciseVolume) syncFilterPresence();
        else audioPlayer.setVolume(level);
    }

    public KaraokeMode getKaraokeMode() {
        return karaokeMode;
    }

    public double getCurrentPlaySpeed() {
        return currentPlaySpeed;
    }

    public VoiceChannel getJoinedVoiceChannel() {
        AudioManager manager = audioManager();
        if (manager == null) return null;
        AudioChannelUnion audioChannelUnion = manager.getConnectedChannel();
        if (audioChannelUnion == null) return null;
        return audioChannelUnion.asVoiceChannel();
    }

    public boolean isPaused() {
        return audioPlayer.isPaused();
    }

    public double getRealPositionMs() {
        return realPositionMs;
    }

    public boolean hasJoinedToVoiceChannel() {
        return getJoinedVoiceChannel() != null;
    }

    public boolean enqueueOrPlay(MusicSelection selection, @NotNull VoiceChannel memberChannel) {
        if (!hasJoinedToVoiceChannel()) {
            if (!isConnecting()) resetSession();
            connectToVoiceChannel(memberChannel);
        }
        AudioTrack track = selection.getSelectedTrack();
        track.setUserData(selection);
        rememberSessionHome(selection);
        recordRequest(selection, track);
        boolean enqueued;
        if (selection.isAutoplay()) {
            enqueued = musicTrack.enqueueAutoOrPlay(track);
        } else {
            autoplay.onListenerTracksAdded(selection);
            enqueued = musicTrack.enqueueOrPlay(track);
        }
        if (enqueued) LyricsPresenter.prefetchNext(this);
        return enqueued;
    }

    @Nullable
    public CompletableFuture<MusicEmbeds.PlayCard> enqueue(MusicSelection selection, @NotNull VoiceChannel memberChannel) {
        boolean enqueued = enqueueOrPlay(selection, memberChannel);
        if (!enqueued) return null;
        return MusicEmbeds.enqueueCard(selection.getSelectedTrack(), getGuild(), musicTrack.getTrackQueue().size());
    }

    public List<AudioTrack> getTrackQueue() {
        return new ArrayList<>(musicTrack.getTrackQueue());
    }

    public List<AudioTrack> getAutoQueue() {
        return new ArrayList<>(musicTrack.getAutoQueue());
    }

    public List<AudioTrack> getUpcomingTracks() {
        return musicTrack.getUpcoming();
    }

    public int clearAutoQueue() {
        return musicTrack.clearAutoQueue();
    }

    public int shuffleQueue() {
        int shuffled = musicTrack.shuffle();
        if (shuffled > 1) LyricsPresenter.prefetchNext(this);
        return shuffled;
    }

    public int prioritizeQueue(Set<AudioTrack> matched) {
        int prioritized = musicTrack.prioritize(matched);
        if (prioritized > 0) LyricsPresenter.prefetchNext(this);
        return prioritized;
    }

    public int removeFromQueue(Set<AudioTrack> tracks) {
        int removed = musicTrack.remove(tracks);
        if (removed > 0) {
            LyricsPresenter.prefetchNext(this);
            autoplay.onQueueChanged();
        }
        return removed;
    }

    public int reorderQueue(List<AudioTrack> order) {
        int reordered = musicTrack.reorder(order);
        if (reordered > 0) LyricsPresenter.prefetchNext(this);
        return reordered;
    }

    public RepeatMode getRepeatMode() {
        return musicTrack.getRepeatMode();
    }

    public AiAutoplay getAutoplay() {
        return autoplay;
    }

    public boolean isNowPlaying() {
        return musicTrack.isNowPlaying();
    }

    public AudioTrack getCurrentPlaying() {
        return audioPlayer.getPlayingTrack();
    }

    public void resumeTrack(AudioTrack track) {
        resumingTrack = track;
        musicTrack.resume(track);
    }

    public void updatePosition() {
        double speed;
        synchronized (speedLock) {
            double[] head = bufferedSpeeds.peekFirst();
            if (head == null) {
                speed = currentPlaySpeed;
            } else {
                speed = head[0];
                if (--head[1] <= 0) bufferedSpeeds.pollFirst();
            }
        }
        realPositionMs = realPositionMs + 20 * speed;
        playTracker.advance(20 * speed);
        if (++framesSinceSyncCheck >= PositionSync.CHECK_EVERY_FRAMES) resyncPosition();
    }

    private void resyncPosition() {
        AudioTrack track = audioPlayer.getPlayingTrack();
        if (track == null) return;
        long position = track.getPosition();
        double real = realPositionMs;
        double speed;
        boolean steady;
        synchronized (speedLock) {
            speed = currentPlaySpeed;
            steady = bufferedSpeeds.isEmpty();
        }
        if (steady) {
            double correction = PositionSync.correction(real, position, speed, syncBasePositionMs, syncBaseRealMs);
            if (correction != 0) {
                real += correction;
                realPositionMs = real;
                LOGGER.info("resynced playback position by {}ms for {}", Math.round(correction), track.getInfo().title);
            }
        }
        markSyncBase(position, real);
    }

    private void markSyncBase(long positionMs, double realMs) {
        syncBasePositionMs = positionMs;
        syncBaseRealMs = realMs;
        framesSinceSyncCheck = 0;
    }

    public String getRepeatModeName() {
        return musicTrack.getRepeatModeName();
    }

    public void setRepeatMode(RepeatMode mode) {
        musicTrack.setRepeatMode(mode);
        refreshTrackCard();
    }

    public boolean pause() {
        boolean b = !audioPlayer.isPaused();
        audioPlayer.setPaused(true);
        if (b) redrawTrackCard();
        return b;
    }

    public boolean resume() {
        boolean b = audioPlayer.isPaused();
        audioPlayer.setPaused(false);
        if (b) redrawTrackCard();
        return b;
    }

    public boolean hasPreviousTrack() {
        return musicTrack.hasPrevious();
    }

    public boolean playPrevious() {
        return musicTrack.playPrevious();
    }

    public boolean canSeek() {
        AudioTrack track = audioPlayer.getPlayingTrack();
        return track != null && track.isSeekable() && !track.getInfo().isStream;
    }

    public boolean seekTo(long positionMs) {
        AudioTrack track = audioPlayer.getPlayingTrack();
        if (track == null || !track.isSeekable() || track.getInfo().isStream) return false;
        long target = clampSeek(positionMs, track.getDuration());
        track.setPosition(target);
        rewindGuard.seeked(track, target);
        realPositionMs = target;
        markSyncBase(target, target);
        return true;
    }

    boolean acceptFrame(AudioTrack track, long timecode) {
        RewindGuard.Verdict verdict = rewindGuard.onFrame(track, timecode);
        if (verdict.play()) return true;
        long target = verdict.seekTo();
        if (target >= 0) {
            LOGGER.warn("stream restarted at {}ms, seeking {} back to {}ms", timecode, track.getInfo().title, target);
            track.setPosition(target);
            realPositionMs = target;
            markSyncBase(target, target);
        }
        return false;
    }

    long positionOf(AudioTrack track) {
        return rewindGuard.positionOf(track, track.getPosition());
    }

    public boolean seekBy(long deltaMs) {
        return seekTo((long) realPositionMs + deltaMs);
    }

    static long clampSeek(long positionMs, long lengthMs) {
        long upper = lengthMs > 0 ? Math.max(0, lengthMs - SEEK_END_MARGIN_MS) : Long.MAX_VALUE;
        return Math.max(0, Math.min(positionMs, upper));
    }

    public void skipNowPlaying() {
        skip(1, null);
    }

    public int skip(int count) {
        return skip(count, null);
    }

    public int skip(int count, @Nullable Member actor) {
        AudioTrack current = audioPlayer.getPlayingTrack();
        if (current != null) playTracker.expect(current, Outcome.SKIPPED, actor == null ? null : actor.getIdLong());
        return musicTrack.skip(Math.max(1, count));
    }

    private void beginPlay(AudioTrack track) {
        MusicSelection selection = track.getUserData(MusicSelection.class);
        Origin origin = selection == null ? Origin.REQUEST : originOf(selection);
        Member requester = selection == null || origin == Origin.AUTOPLAY ? null : selection.getRequestedMember();
        playTracker.start(TrackRef.of(track), origin, requester == null ? null : requester.getIdLong());
    }

    private void recordRequest(MusicSelection selection, AudioTrack track) {
        Member requester = selection.getRequestedMember();
        if (selection.isAutoplay() || requester == null || !listeningStore.isEnabled()) return;
        listeningStore.recordRequest(TrackRef.of(track), guildId, requester.getIdLong(), originOf(selection),
                System.currentTimeMillis());
    }

    private static Origin originOf(MusicSelection selection) {
        if (selection.isAutoplay()) return Origin.AUTOPLAY;
        if (selection.isAiRecommended()) return Origin.AI_PICK;
        return selection.isPlaylistEntry() ? Origin.PLAYLIST : Origin.REQUEST;
    }

    void onPlayEnded(AudioTrack track, Outcome natural) {
        playTracker.end(track, natural);
    }

    void expectPlayFailure(AudioTrack track) {
        playTracker.expect(track, Outcome.FAILED, null);
    }

    public void sampleListeners() {
        playTracker.sample();
    }

    private Set<Long> presentListeners() {
        VoiceChannel channel = null;
        try {
            channel = getJoinedVoiceChannel();
        } catch (RuntimeException e) {
            LOGGER.debug("failed to read the joined voice channel", e);
        }
        if (channel != null) listeningChannelId = channel.getIdLong();
        else if (listeningChannelId != 0) channel = musicBot.getVoiceChannelById(listeningChannelId);
        if (channel == null) return Set.of();
        Set<Long> present = new HashSet<>();
        for (Member member : channel.getMembers()) {
            if (member.getUser().isBot()) continue;
            GuildVoiceState state = member.getVoiceState();
            if (state != null && state.isDeafened()) continue;
            present.add(member.getIdLong());
        }
        return present;
    }

    public void connectToVoiceChannel(@NotNull VoiceChannel channel) {
        if (channel.getGuild().getIdLong() != guildId) {
            throw new IllegalStateException("이 클라이언트의 서버(" + guildId + ")가 아닌 서버의 음성채팅방입니다: "
                    + channel.getGuild().getName() + "(" + channel.getGuild().getId() + ")");
        }
        AudioManager manager = audioManager();
        if (manager == null) {
            throw new IllegalStateException("노래봇 " + musicBot.getSelfUser().getName() + "이(가) 서버 " + guildId + "에 없습니다");
        }
        VoiceChannel own = musicBot.getVoiceChannelById(channel.getIdLong());
        connectRequestedAt = System.currentTimeMillis();
        connectingChannelId = channel.getIdLong();
        manager.openAudioConnection(own == null ? channel : own);
    }

    public long getConnectingChannelId() {
        return isConnecting() ? connectingChannelId : 0;
    }

    private boolean isConnecting() {
        return System.currentTimeMillis() - connectRequestedAt < CONNECT_GRACE_MS;
    }

    public void disconnectFromVoiceChannelAndResetTrack() {
        AudioManager manager = audioManager();
        if (manager != null && manager.isConnected()) manager.closeAudioConnection();
        resetSession();
    }

    public void onLeftVoiceChannel() {
        if (isConnecting()) return;
        resetSession();
    }

    public LivePasses livePasses() {
        return livePasses;
    }

    public void resetSession() {
        connectRequestedAt = 0;
        livePasses.clear();
        tts.clear();
        trackCard = null;
        sessionHomeChannel = null;
        autoplay.reset();
        musicTrack.reset();
        listeningChannelId = 0;
        resetLyricsPreferences();
        applyVolume(DEFAULT_VOLUME);
        synchronized (speedLock) {
            bufferedSpeeds.clear();
            currentPlaySpeed = 1.0;
        }
        karaokeMode = KaraokeMode.OFF;
        currentEqualizer = ConfiguredEqualizer.NORMAL;
        updateFilter();
    }

    public void shutdownGracefully() {
        tts.shutdown();
        forwarder.close();
        musicTrack.reset();
        audioPlayer.destroy();
    }

    public AudioPlayerManager getAudioPlayerManager() {
        return audioPlayerManager;
    }
}
