package kr.kro.backas.music;

import com.github.topi314.lavasrc.spotify.SpotifySourceManager;
import kr.kro.backas.config.Config;
import kr.kro.backas.config.LuffiaConfig;
import club.minnced.discord.jdave.interop.JDaveSessionFactory;
import kr.kro.backas.music.ai.AiGuard;
import kr.kro.backas.music.tts.TtsService;
import kr.kro.backas.music.ai.AiSongResolver;
import kr.kro.backas.music.ai.AiTrackTagger;
import kr.kro.backas.music.listening.ListeningStore;
import kr.kro.backas.music.lyrics.LrcLibClient;
import kr.kro.backas.music.lyrics.LyricsConversions;
import kr.kro.backas.music.lyrics.LyricsExpansions;
import kr.kro.backas.music.lyrics.LyricsFeedback;
import kr.kro.backas.music.lyrics.LyricsSources;
import kr.kro.backas.music.lyrics.NoteIcons;
import kr.kro.backas.music.lyrics.SpotifyLyricsClient;
import kr.kro.backas.music.lyrics.TranslationClient;
import kr.kro.backas.music.lyrics.sync.AsrClient;
import kr.kro.backas.music.lyrics.sync.LineAlignClient;
import kr.kro.backas.music.motion.MotionBanners;
import kr.kro.backas.music.source.MusicSourceRegistry;
import kr.kro.backas.util.BotShutdown;
import kr.kro.backas.util.MemberUtil;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Message;
import java.util.concurrent.CompletableFuture;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.ChunkingFilter;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MusicPlayerController extends ListenerAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(MusicPlayerController.class);
    private static final long AI_CACHE_FLUSH_SECONDS = 60;
    private static final long EXPANSION_PRUNE_MINUTES = 10;
    private static final long LISTENER_SAMPLE_SECONDS = 5;

    private final MusicSourceRegistry sourceRegistry;
    private final List<JDA> bots;
    private final List<JDA> ownedBots;
    private final Map<String, MusicPlayerClient> clients;

    private final Map<Long, MusicLoader> searchData;
    private final ScheduledExecutorService scheduler;
    private final LyricsSources lyricsSources;
    private final TranslationClient translationClient;
    private final AsrClient asrClient;
    private final LineAlignClient lineAlignClient;
    private final AiTrackTagger aiTrackTagger;
    private final AiGuard aiGuard = new AiGuard();
    private final ListeningStore listeningStore;
    private final LyricsExpansions lyricsExpansions = new LyricsExpansions();
    private final LyricsConversions lyricsConversions = new LyricsConversions();
    private final LyricsFeedback lyricsFeedback = new LyricsFeedback();
    private final MotionBanners motionBanners;
    private final TtsService tts;
    private final ScheduledExecutorService lyricsScheduler;
    private final java.util.concurrent.atomic.AtomicReference<Thread> schedulerThread = new java.util.concurrent.atomic.AtomicReference<>();
    private volatile long schedulerHeartbeat = System.currentTimeMillis();
    private static final int LYRICS_SCHEDULER_THREADS = Math.max(1, Config.get().scheduler().lyricsThreads());
    private static final long WATCHDOG_INTERVAL_MS = 2_000;
    private static final long WATCHDOG_STALL_MS = Config.get().scheduler().watchdog().stallMs();
    private static final long WATCHDOG_REPORT_GAP_MS = Config.get().scheduler().watchdog().reportGapMs();

    public MusicPlayerController(MusicSourceRegistry sourceRegistry, String translatorUrl, @Nullable String asrUrl) {
        this.sourceRegistry = sourceRegistry;
        this.motionBanners = new MotionBanners(Config.get().musicPlayer().motionBanner(), sourceRegistry);
        this.translationClient = new TranslationClient(translatorUrl);
        this.asrClient = new AsrClient(asrUrl);
        this.tts = TtsService.fromConfig(Config.get().tts(), asrClient);
        this.lineAlignClient = LineAlignClient.fromConfig(Config.get().asr().aligner());
        if (asrClient.isConfigured()) LOGGER.info("가사 자동 보정용 asr 서버 {}개 등록", asrClient.endpoints().size());
        if (lineAlignClient.isConfigured()) LOGGER.info("가사 정밀 보정용 정렬 서버 등록: {}", lineAlignClient.url());
        if (!asrClient.isConfigured() && !lineAlignClient.isConfigured()) {
            LOGGER.info("config.yaml 의 asr.endpoints 와 asr.aligner.url 이 비어 있어 가사 자동 보정을 비활성화합니다.");
        }
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "music-scheduler");
            thread.setDaemon(true);
            schedulerThread.set(thread);
            return thread;
        });
        this.lyricsScheduler = Executors.newScheduledThreadPool(LYRICS_SCHEDULER_THREADS, r -> {
            Thread thread = new Thread(r, "lyrics-scheduler");
            thread.setDaemon(true);
            return thread;
        });
        startSchedulerWatchdog();
        this.translationClient.startEndpointMonitor(this.scheduler);
        this.translationClient.startFallbackManager(this.scheduler);
        this.aiTrackTagger = new AiTrackTagger(this.translationClient);
        this.scheduler.scheduleWithFixedDelay(this::flushAiCaches, AI_CACHE_FLUSH_SECONDS, AI_CACHE_FLUSH_SECONDS, TimeUnit.SECONDS);
        LuffiaConfig.Listening listening = Config.get().listening();
        this.listeningStore = listening != null && listening.enabled()
                ? ListeningStore.open(Path.of(listening.dir()))
                : ListeningStore.disabled();
        if (this.listeningStore.isEnabled()) {
            this.scheduler.scheduleWithFixedDelay(this::sampleListeners, LISTENER_SAMPLE_SECONDS, LISTENER_SAMPLE_SECONDS, TimeUnit.SECONDS);
        }
        this.scheduler.scheduleWithFixedDelay(lyricsExpansions::prune, EXPANSION_PRUNE_MINUTES, EXPANSION_PRUNE_MINUTES, TimeUnit.MINUTES);
        this.scheduler.scheduleWithFixedDelay(lyricsConversions::prune, EXPANSION_PRUNE_MINUTES, EXPANSION_PRUNE_MINUTES, TimeUnit.MINUTES);
        SpotifySourceManager spotify = sourceRegistry.getSpotify();
        String spDc = Config.get().sources().spotify().spDc();
        boolean spotifyLyrics = spotify != null && spDc != null && !spDc.isBlank();
        this.lyricsSources = new LyricsSources(new LrcLibClient(new AiSongResolver(this.translationClient)),
                spotifyLyrics ? new SpotifyLyricsClient(spotify) : null);
        LOGGER.info("가사 출처: LRCLIB{}", spotifyLyrics ? " + Spotify" : "");
        this.bots = new CopyOnWriteArrayList<>();
        this.ownedBots = new CopyOnWriteArrayList<>();
        this.clients = new ConcurrentHashMap<>();
        this.searchData = new ConcurrentHashMap<>();
        sourceRegistry.getSourceQualities().onRecorded(this::onSourceQualityRecorded);
    }

    // 원본 음질은 재생이 시작된 뒤 재생 스레드에서 알게 되므로, 그 곡을 틀고 있는 카드만 다시 그린다.
    private void onSourceQualityRecorded(String videoId) {
        scheduler.execute(() -> {
            for (MusicPlayerClient client : clients.values()) {
                if (videoId.equals(sourceRegistry.getSourceQualities().videoIdOf(client.getAudioPlayer().getPlayingTrack()))) {
                    client.refreshTrackCard();
                }
            }
        });
    }

    public void register(String botToken) throws InterruptedException {
        JDABuilder builder = JDABuilder
                .createDefault(botToken)
                .setChunkingFilter(ChunkingFilter.ALL)
                .setMemberCachePolicy(MemberCachePolicy.ALL)
                .enableIntents(GatewayIntent.MESSAGE_CONTENT, GatewayIntent.GUILD_MEMBERS)
                .enableCache(CacheFlag.ROLE_TAGS)
                .setAudioModuleConfig(new AudioModuleConfig().withDaveSessionFactory(new JDaveSessionFactory()));
        JDA bot = builder.build().awaitReady();
        ownedBots.add(bot);
        bot.addEventListener(lyricsExpansions, lyricsConversions);
        register(bot);
    }

    public void register(JDA discordAPI) {
        bots.add(discordAPI);
        discordAPI.addEventListener(new PresenceListener());
        discordAPI.addEventListener(new TrackCardControls());
        discordAPI.addEventListener(new ControlPanel());
        discordAPI.addEventListener(lyricsFeedback);
        NoteIcons.install(discordAPI);
        LOGGER.info("music bot registered: {} ({} guilds)", discordAPI.getSelfUser().getName(), discordAPI.getGuilds().size());
    }

    public MusicSourceRegistry getSourceRegistry() {
        return sourceRegistry;
    }

    public ScheduledExecutorService getScheduler() {
        return scheduler;
    }

    public ScheduledExecutorService getLyricsScheduler() {
        return lyricsScheduler;
    }

    private void startSchedulerWatchdog() {
        scheduler.scheduleAtFixedRate(() -> schedulerHeartbeat = System.currentTimeMillis(), 1, 1, TimeUnit.SECONDS);
        Thread watchdog = new Thread(() -> {
            long lastReport = 0;
            while (true) {
                try {
                    Thread.sleep(WATCHDOG_INTERVAL_MS);
                } catch (InterruptedException e) {
                    return;
                }
                long stale = System.currentTimeMillis() - schedulerHeartbeat;
                if (stale < WATCHDOG_STALL_MS || System.currentTimeMillis() - lastReport < WATCHDOG_REPORT_GAP_MS) continue;
                lastReport = System.currentTimeMillis();
                Thread blocked = schedulerThread.get();
                StringBuilder trace = new StringBuilder();
                if (blocked != null) {
                    for (StackTraceElement element : blocked.getStackTrace()) trace.append("\n    at ").append(element);
                }
                LOGGER.warn("music scheduler has not ticked for {}ms; it is busy here:{}", stale, trace);
            }
        }, "music-scheduler-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    public LyricsSources getLyricsSources() {
        return lyricsSources;
    }

    public AsrClient getAsrClient() {
        return asrClient;
    }

    public LineAlignClient getLineAlignClient() {
        return lineAlignClient;
    }

    public TranslationClient getTranslationClient() {
        return translationClient;
    }

    public AiTrackTagger getAiTrackTagger() {
        return aiTrackTagger;
    }

    public AiGuard getAiGuard() {
        return aiGuard;
    }

    public ListeningStore getListeningStore() {
        return listeningStore;
    }

    public LyricsConversions getLyricsConversions() {
        return lyricsConversions;
    }

    public LyricsExpansions getLyricsExpansions() {
        return lyricsExpansions;
    }

    public LyricsFeedback getLyricsFeedback() {
        return lyricsFeedback;
    }

    public TtsService getTts() {
        return tts;
    }

    public MotionBanners getMotionBanners() {
        return motionBanners;
    }

    public void search(Identifier id, String query, Member member, IReplyCallback slashEvent) {
        VoiceChannel joinedVoiceChannel = MemberUtil.getJoinedVoiceChannel(member);
        if (joinedVoiceChannel == null) {
            slashEvent.replyEmbeds(MusicEmbeds.error(member,
                    "음악을 검색할 수 없습니다.",
                    "음악을 재생하려면 음성채팅방에 먼저 참여해주세요.").build()).queue();
            return;
        }
        MusicPlayerClient client = findAvailableClient(joinedVoiceChannel);
        if (client == null) {
            slashEvent.replyEmbeds(MusicEmbeds.error(member,
                    "음악을 재생할 수 없습니다.",
                    "이 서버의 모든 노래봇이 다른 음성채팅방에서 재생 중입니다. 나중에 다시 시도해주세요.").build()).queue();
            return;
        }
        MusicLoader loader = new MusicLoader(this, client, new MusicSearchQueryInfo(
                id,
                query,
                member,
                slashEvent
        ));

        searchData.put(member.getIdLong(), loader);
        loader.loadMusic();
    }

    public Collection<MusicPlayerClient> getRegisteredClients() {
        return clients.values();
    }

    @Override
    public void onStringSelectInteraction(@NotNull StringSelectInteractionEvent event) {
        if (!event.getComponentId().equals(MusicLoader.PLAYLIST_STRING_SELECT_MENU_ID)) return;

        Member member = event.getMember();
        if (member == null) return;

        MusicLoader loader = searchData.get(member.getIdLong());
        if (loader == null) {
            event.reply("본인이 검색한 결과만 선택할 수 있습니다. 검색 결과가 만료되었다면 다시 검색해주세요.")
                    .setEphemeral(true)
                    .queue();
            return;
        }
        if (!loader.isTrackLoaded()) {
            event.reply("서버에서 요청하신 음악을 가져오고 있습니다. 잠시만 기다려주세요")
                    .setEphemeral(true)
                    .queue();
            return;
        }
        try {
            CompletableFuture<MusicEmbeds.PlayCard> result = findClientAndEnqueue(new MusicSelection(
                    loader.getQueryInfo(),
                    loader.getLoadedTracks().get(event.getValues().get(0))
            ));
            event.editSelectMenu(event.getComponent().asDisabled()).queue();
            if (result != null) {
                Message message = event.getMessage();
                result.thenAccept(card -> card.replyTo(message).queue());
            }
        } catch (MusicPlayerException e) {
            EmbedBuilder builder = switch (e.getErrorType()) {
                case NOT_IN_VOICE_CHANNEL -> MusicEmbeds.error(member,
                        "음악을 검색할 수 없습니다.",
                        "음악을 재생하려면 음성채팅방에 먼저 참여해주세요.");
                case NO_AVAILABLE_CLIENTS_FOUND -> MusicEmbeds.error(member,
                        "음악을 재생할 수 없습니다.",
                        "이 서버의 모든 노래봇이 다른 음성채팅방에서 재생 중입니다. 나중에 다시 시도해주세요.");
            };
            event.replyEmbeds(builder.build()).queue();
        }
    }

    @Nullable
    public CompletableFuture<MusicEmbeds.PlayCard> findClientAndEnqueue(MusicSelection selection) throws MusicPlayerException {
        Member requestedMember = selection.getRequestedMember();
        AudioChannelUnion joinedAudioChannel = MemberUtil.getJoinedAudioChannel(requestedMember);
        if (joinedAudioChannel == null) {
            throw new MusicPlayerException(MusicPlayerException.Type.NOT_IN_VOICE_CHANNEL);
        }
        VoiceChannel voiceChannel = joinedAudioChannel.asVoiceChannel();
        MusicPlayerClient client = findAvailableClient(voiceChannel);
        if (client == null) {
            throw new MusicPlayerException(MusicPlayerException.Type.NO_AVAILABLE_CLIENTS_FOUND);
        }
        searchData.remove(requestedMember.getIdLong());
        return client.enqueue(selection, voiceChannel);
    }

    public void expireSearchData(long memberId) {
        this.searchData.remove(memberId);
    }

    public void expireSearchData(Member member) {
        this.expireSearchData(member.getIdLong());
    }

    public @Nullable MusicPlayerClient findClient(String botId, String guildId) {
        return clients.get(botId + ":" + guildId);
    }

    public @Nullable MusicPlayerClient findFromVoiceChannel(VoiceChannel channel) {
        for (MusicPlayerClient client : clients.values()) {
            VoiceChannel joined = client.getJoinedVoiceChannel();
            if (joined != null && joined.getIdLong() == channel.getIdLong()) {
                return client;
            }
        }
        return null;
    }

    public @Nullable MusicPlayerClient findAvailableClient(VoiceChannel channel) {
        MusicPlayerClient inChannel = findFromVoiceChannel(channel);
        if (inChannel != null) return inChannel;
        long guildId = channel.getGuild().getIdLong();
        for (JDA bot : bots) {
            Guild guild = bot.getGuildById(guildId);
            if (guild == null) continue;
            MusicPlayerClient client = clientFor(bot, guild);
            if (client.getJoinedVoiceChannel() == null) {
                return client;
            }
        }
        return null;
    }

    enum SpeechSlot { HERE, FREE, BUSY }

    static SpeechSlot speechSlot(long joinedChannelId, long connectingChannelId, long targetChannelId) {
        if (joinedChannelId == targetChannelId) return SpeechSlot.HERE;
        if (joinedChannelId != 0) return SpeechSlot.BUSY;
        if (connectingChannelId == targetChannelId) return SpeechSlot.HERE;
        return connectingChannelId == 0 ? SpeechSlot.FREE : SpeechSlot.BUSY;
    }

    public @Nullable MusicPlayerClient findSpeechClient(VoiceChannel channel) {
        long guildId = channel.getGuild().getIdLong();
        JDA freeBot = null;
        Guild freeGuild = null;
        MusicPlayerClient free = null;
        for (JDA bot : bots) {
            Guild guild = bot.getGuildById(guildId);
            if (guild == null) continue;
            MusicPlayerClient existing = clients.get(clientKey(bot, guild));
            if (existing == null) {
                if (freeBot == null) {
                    freeBot = bot;
                    freeGuild = guild;
                }
                continue;
            }
            VoiceChannel joined = existing.getJoinedVoiceChannel();
            switch (speechSlot(joined == null ? 0 : joined.getIdLong(), existing.getConnectingChannelId(), channel.getIdLong())) {
                case HERE -> {
                    return existing;
                }
                case FREE -> {
                    if (free == null) free = existing;
                }
                case BUSY -> {
                }
            }
        }
        if (free != null) return free;
        return freeBot == null ? null : clientFor(freeBot, freeGuild);
    }

    private static String clientKey(JDA bot, Guild guild) {
        return bot.getSelfUser().getId() + ":" + guild.getId();
    }

    private MusicPlayerClient clientFor(JDA bot, Guild guild) {
        return clients.computeIfAbsent(clientKey(bot, guild), k -> {
            LOGGER.info("music client created for {} in {} ({})", bot.getSelfUser().getName(), guild.getName(), guild.getId());
            return new MusicPlayerClient(bot, guild, sourceRegistry.getAudioPlayerManager(), listeningStore,
                    tts.newPlayback(bot.getSelfUser().getName() + "@" + guild.getId()));
        });
    }

    public void updatePresence(JDA bot) {
        List<AudioChannelUnion> playing = new ArrayList<>();
        for (Guild guild : bot.getGuilds()) {
            GuildVoiceState state = guild.getSelfMember().getVoiceState();
            if (state != null && state.getChannel() != null) playing.add(state.getChannel());
        }
        String activity = switch (playing.size()) {
            case 0 -> Config.get().bot().activity();
            case 1 -> playing.get(0).getName() + "에서 플레이";
            default -> playing.size() + "개 서버에서 플레이";
        };
        bot.getPresence().setActivity(Activity.playing(activity));
    }

    private final class PresenceListener extends ListenerAdapter {
        @Override
        public void onGuildVoiceUpdate(@NotNull GuildVoiceUpdateEvent event) {
            if (event.getMember().getIdLong() != event.getJDA().getSelfUser().getIdLong()) return;
            updatePresence(event.getJDA());
            if (event.getChannelLeft() == null || event.getChannelJoined() != null) return;
            MusicPlayerClient client = clients.get(clientKey(event.getJDA(), event.getGuild()));
            if (client == null) return;
            LOGGER.info("music bot {} left {} in {} ({}), resetting session", event.getJDA().getSelfUser().getName(),
                    event.getChannelLeft().getName(), event.getGuild().getName(), event.getGuild().getId());
            client.onLeftVoiceChannel();
        }
    }

    private void sampleListeners() {
        for (MusicPlayerClient client : clients.values()) {
            try {
                client.sampleListeners();
            } catch (RuntimeException e) {
                LOGGER.debug("failed to sample listeners", e);
            }
        }
    }

    private void flushAiCaches() {
        try {
            aiTrackTagger.flush();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to save ai caches", e);
        }
    }

    public void shutdownGracefully() {
        flushAiCaches();
        translationClient.shutdown();
        for (MusicPlayerClient client : clients.values()) {
            client.shutdownGracefully();
        }
        tts.shutdown();
        listeningStore.close();
        if (!BotShutdown.stopAll(ownedBots)) {
            LOGGER.warn("some owned bots did not stop within the shutdown timeout");
        }
        scheduler.shutdownNow();
        lyricsScheduler.shutdownNow();
        sourceRegistry.shutdown();
    }
}
