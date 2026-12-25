package kr.kro.backas.music;

import kr.kro.backas.BuildInfo;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import kr.kro.backas.Main;
import kr.kro.backas.music.ai.AiAutoplay;
import kr.kro.backas.music.lyrics.SungLine;
import kr.kro.backas.music.lyrics.EditRateLimiter;
import kr.kro.backas.music.lyrics.LyricsFeedback;
import kr.kro.backas.music.lyrics.TranslationJobs;
import kr.kro.backas.music.motion.MotionBanners;
import kr.kro.backas.music.motion.MotionClip;
import kr.kro.backas.music.source.SourceQuality;
import kr.kro.backas.util.DiscordSafe;
import kr.kro.backas.util.DurationUtil;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.container.ContainerChildComponent;
import net.dv8tion.jda.api.components.mediagallery.MediaGallery;
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem;
import net.dv8tion.jda.api.components.section.Section;
import net.dv8tion.jda.api.components.separator.Separator;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.components.thumbnail.Thumbnail;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction;
import net.dv8tion.jda.api.utils.FileUpload;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class TrackCard {

    private static final Logger LOGGER = LoggerFactory.getLogger(TrackCard.class);
    static final String LOOKING_UP = "가사를 찾고 있습니다";
    static final String PLAYED_NOTE = "재생 완료됨";
    static final String BANNER_FILE = "banner.jpg";
    private static final int MAX_AUTHOR_LENGTH = 80;
    private static final long RECOLLAPSE_SECONDS = 3;

    static final long BANNER_WAIT_MS = 3000;

    private final MusicPlayerClient client;
    private final AudioTrack track;
    private final long channelId;
    private final long botId;
    private final MessageChannel recordChannel;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile AgingMessage message = new AgingMessage(new CompletableFuture<>());
    private volatile CompletableFuture<Message> initialSend = new CompletableFuture<>();
    private volatile boolean bannerAttached;
    @Nullable
    private volatile MotionClip motion;
    private volatile List<? extends ContainerChildComponent> lastBody = List.of();
    private volatile boolean lyricsExpanded;
    private volatile Object presenter;
    private volatile long finishedAt;
    @Nullable
    private volatile String lyricsSource;
    @Nullable
    private volatile String note;
    private volatile boolean lyricless;
    private volatile Supplier<List<SungLine>> plainLines = List::of;

    private TrackCard(MusicPlayerClient client, AudioTrack track, long channelId, long botId, @Nullable MessageChannel recordChannel) {
        this.client = client;
        this.track = track;
        this.channelId = channelId;
        this.botId = botId;
        this.recordChannel = recordChannel;
    }

    public static TrackCard send(MusicPlayerClient client, AudioTrack track, MessageChannel channel, @Nullable InteractionHook hook) {
        return send(client, track, channel, hook, null);
    }

    public static TrackCard sendMirror(MusicPlayerClient client, AudioTrack track, MessageChannel channel, @Nullable MessageChannel recordChannel) {
        return send(client, track, channel, null, recordChannel == null || recordChannel.getIdLong() == channel.getIdLong()
                ? null : recordChannel);
    }

    private static TrackCard send(MusicPlayerClient client, AudioTrack track, MessageChannel channel, @Nullable InteractionHook hook,
                                  @Nullable MessageChannel recordChannel) {
        List<TextDisplay> body = List.of(TextDisplay.of("-# " + LOOKING_UP));
        long botId = (hook != null ? hook.getJDA() : channel.getJDA()).getSelfUser().getIdLong();
        TrackCard card = new TrackCard(client, track, channel.getIdLong(), botId, recordChannel);
        card.lastBody = body;
        String bannerUrl = MusicEmbeds.bannerOf(track);
        CompletableFuture<Message> sent = CompletableFuture
                .supplyAsync(() -> ArtworkColors.await(bannerUrl, BANNER_WAIT_MS), TranslationJobs.EXECUTOR)
                .thenCompose(banner -> {
                    boolean attach = banner != null && banner.isFile();
                    MotionClip ready = motionBanners().cached(track);
                    card.bannerAttached = attach;
                    card.motion = ready;
                    Container initial = frame(client, track, body, 0, attach, ready == null ? null : ready.fileName(), null);
                    List<FileUpload> files = new ArrayList<>();
                    if (attach) files.add(bannerFile(banner));
                    if (ready != null) files.add(ready.upload());
                    if (hook != null) {
                        WebhookMessageEditAction<Message> action = hook.editOriginalComponents(initial).useComponentsV2(true);
                        if (!files.isEmpty()) action = action.setFiles(files);
                        return action.submit();
                    }
                    MessageCreateAction action = channel.sendMessageComponents(initial).useComponentsV2(true);
                    if (!files.isEmpty()) action = action.addFiles(files);
                    return action.submit();
                });
        card.initialSend = sent;
        card.message = new AgingMessage(sent, card::repostFiles);
        sent.whenComplete((message, error) -> {
            if (error != null) {
                LOGGER.warn("failed to send track card for {}", track.getInfo().title, error);
                return;
            }
            card.watch();
            card.startMotion();
        });
        return card;
    }

    private static MotionBanners motionBanners() {
        return Main.getLuffia().getMusicPlayerController().getMotionBanners();
    }

    private void startMotion() {
        if (motion != null) return;
        motionBanners().prepare(track).thenAccept(clip -> {
            if (clip != null) attachMotion(clip);
        }).whenComplete((result, error) -> {
            if (error != null) LOGGER.warn("failed to put the motion banner on the track card for {}", track.getInfo().title, error);
        });
    }

    private void attachMotion(MotionClip clip) {
        List<? extends ContainerChildComponent> body = lastBody;
        if (closed.get() || !client.isCurrentTrack(track) || body.isEmpty()) {
            LOGGER.info("the motion banner for {} came after its track card was done, keeping it for the next time", track.getInfo().title);
            return;
        }
        List<FileUpload> uploads = new ArrayList<>(stillFiles());
        uploads.add(clip.upload());
        CompletableFuture<Message> swapped = message.replaceFiles(
                frame(client, track, body, 0, bannerAttached, clip.fileName(), lyricsSource), uploads);
        motion = clip;
        if (closed.get()) motion = null;
        swapped.whenComplete((result, error) -> {
            if (error == null) {
                LOGGER.info("put the {} byte motion banner on the track card for {}", clip.data().length, track.getInfo().title);
                return;
            }
            motion = null;
            LOGGER.warn("discord refused the motion banner on the track card for {}: {}", track.getInfo().title, error.toString());
            if (isGone(error)) onGone();
            else refresh();
        });
    }

    private List<FileUpload> stillFiles() {
        if (!bannerAttached) return List.of();
        ArtworkColors.Banner banner = ArtworkColors.bannerFor(MusicEmbeds.bannerOf(track));
        return banner != null && banner.isFile() ? List.of(bannerFile(banner)) : List.of();
    }

    public AudioTrack track() {
        return track;
    }

    public boolean isLyricsExpanded() {
        return lyricsExpanded;
    }

    public void setLyricsExpanded(boolean expanded) {
        this.lyricsExpanded = expanded;
    }

    public void setLyricsSource(@Nullable String source) {
        this.lyricsSource = source;
    }

    public void claim(Object owner) {
        this.presenter = owner;
        this.note = null;
        this.plainLines = List::of;
    }

    public void offerPlainLines(Supplier<List<SungLine>> lines) {
        this.plainLines = lines;
    }

    public List<SungLine> plainLines() {
        return plainLines.get();
    }

    public boolean isLookingForLyrics() {
        return presenter == null && !lyricless;
    }

    public boolean isPresentedBy(Object owner) {
        Object current = presenter;
        return current == null || current == owner;
    }

    public long channelId() {
        return channelId;
    }

    public long botId() {
        return botId;
    }

    public CompletableFuture<Message> sent() {
        return initialSend.copy();
    }

    public boolean isClosed() {
        return closed.get();
    }

    public Container frame(List<? extends ContainerChildComponent> body) {
        lastBody = body;
        MotionClip clip = motion;
        return frame(client, track, body, finishedAt, bannerAttached, clip == null ? null : clip.fileName(), lyricsSource);
    }

    public static FileUpload bannerFile(ArtworkColors.Banner banner) {
        return FileUpload.fromData(banner.data(), BANNER_FILE);
    }

    public static ArtworkColors.Banner awaitBanner(AudioTrack track) {
        return ArtworkColors.await(MusicEmbeds.bannerOf(track), BANNER_WAIT_MS);
    }

    @Nullable
    public static MediaGallery banner(AudioTrack track, boolean bannerAttached) {
        ArtworkColors.Banner banner = ArtworkColors.bannerFor(MusicEmbeds.bannerOf(track));
        String bannerUrl = banner == null ? null : banner.url() != null ? banner.url() : bannerAttached ? "attachment://" + BANNER_FILE : null;
        return bannerUrl == null ? null : MediaGallery.of(MediaGalleryItem.fromUrl(bannerUrl));
    }

    public CompletableFuture<?> edit(Container view, long deadlineAt) {
        if (closed.get()) return CompletableFuture.completedFuture(null);
        return submitEdit(view, deadlineAt);
    }

    private CompletableFuture<?> submitEdit(Container view, long deadlineAt) {
        return message.edit(view, Math.max(deadlineAt, System.currentTimeMillis() + EditRateLimiter.EDIT_DEADLINE_MS))
                .whenComplete((result, error) -> {
                    if (error != null && isGone(error)) onGone();
                });
    }

    private List<FileUpload> repostFiles() {
        List<FileUpload> files = new ArrayList<>(stillFiles());
        MotionClip clip = motion;
        if (clip != null) files.add(clip.upload());
        return files;
    }

    private void onGone() {
        if (!closed.compareAndSet(false, true)) return;
        LOGGER.info("track card for {} was deleted, leaving it alone until the next track", track.getInfo().title);
        client.onTrackCardGone(this);
    }

    public static boolean isGone(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof ErrorResponseException response && response.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    public String currentNote() {
        return note;
    }

    public void noteMissingLyrics(String text) {
        lyricless = true;
        note(text);
    }

    public void note(String text) {
        if (closed.get()) return;
        note = text;
        edit(frame(List.of(TextDisplay.of("-# " + text))), System.currentTimeMillis() + EditRateLimiter.EDIT_DEADLINE_MS)
                .whenComplete((result, error) -> {
                    if (error != null) LOGGER.debug("failed to note on track card for {}", track.getInfo().title, error);
                });
    }

    public void refresh() {
        if (closed.get()) return;
        List<? extends ContainerChildComponent> body = lastBody;
        if (body.isEmpty()) return;
        edit(frame(body), System.currentTimeMillis() + EditRateLimiter.EDIT_DEADLINE_MS)
                .whenComplete((result, error) -> {
                    if (error != null) LOGGER.debug("failed to refresh track card for {}", track.getInfo().title, error);
                });
    }

    @Nullable
    public MessageChannel recordChannel() {
        return recordChannel;
    }

    public void delete() {
        closed.set(true);
        remove();
    }

    private void remove() {
        message.current().thenAccept(current -> current.delete().queue(null,
                error -> LOGGER.debug("failed to delete track card for {}", track.getInfo().title, error)));
    }

    public boolean close() {
        if (!closed.compareAndSet(false, true)) return false;
        motion = null;
        finishedAt = System.currentTimeMillis();
        if (LyricsFeedback.asksAbout(lyricsSource)) openFeedback();
        if (recordChannel != null) {
            remove();
            ArtworkColors.Banner banner = ArtworkColors.bannerFor(MusicEmbeds.bannerOf(track));
            boolean attach = banner != null && banner.isFile();
            MessageCreateAction record = recordChannel.sendMessageComponents(frame(client, track, List.of(), finishedAt, attach, lyricsSource))
                    .useComponentsV2(true);
            if (attach) record = record.addFiles(bannerFile(banner));
            record.queue(null, error -> LOGGER.debug("failed to leave a play record for {}", track.getInfo().title, error));
            return true;
        }
        collapse();
        scheduler().schedule(this::collapse, RECOLLAPSE_SECONDS, TimeUnit.SECONDS);
        return true;
    }

    private void openFeedback() {
        long at = finishedAt;
        Main.getLuffia().getMusicPlayerController().getLyricsFeedback().forget(track);
        TranslationJobs.EXECUTOR.execute(() -> {
            try {
                MusicPlayerController controller = Main.getLuffia().getMusicPlayerController();
                controller.getLyricsFeedback().open(track, client.getGuild().getId(),
                        controller.getTranslationClient().getModelName(), at);
            } catch (RuntimeException e) {
                LOGGER.warn("failed to open lyrics feedback for {}", track.getInfo().title, e);
            }
        });
    }

    private void collapse() {
        submitEdit(frame(List.of()), System.currentTimeMillis() + EditRateLimiter.EDIT_DEADLINE_MS)
                .whenComplete((result, error) -> {
                    if (error != null) LOGGER.debug("failed to collapse track card for {}", track.getInfo().title, error);
                });
    }

    private void watch() {
        AtomicReference<ScheduledFuture<?>> watcher = new AtomicReference<>();
        watcher.set(scheduler().scheduleAtFixedRate(() -> {
            if (!closed.get() && client.isCurrentTrack(track)) return;
            ScheduledFuture<?> self = watcher.get();
            if (self != null) self.cancel(false);
            close();
        }, 1, 1, TimeUnit.SECONDS));
    }

    private static ScheduledExecutorService scheduler() {
        return Main.getLuffia().getMusicPlayerController().getScheduler();
    }

    public static Container frame(MusicPlayerClient client, AudioTrack track, List<? extends ContainerChildComponent> body, long finishedAt,
                                  boolean bannerAttached, @Nullable String lyricsSource) {
        return frame(client, track, body, finishedAt, bannerAttached, null, lyricsSource);
    }

    static Container frame(MusicPlayerClient client, AudioTrack track, List<? extends ContainerChildComponent> body, long finishedAt,
                           boolean bannerAttached, @Nullable String motionFile, @Nullable String lyricsSource) {
        boolean playing = !body.isEmpty();
        List<ContainerChildComponent> children = new ArrayList<>();
        MediaGallery banner = motionFile == null ? banner(track, bannerAttached)
                : MediaGallery.of(MediaGalleryItem.fromUrl("attachment://" + motionFile));
        if (banner != null) {
            children.add(banner);
            children.add(headerText(client, track, playing, lyricsSource));
        } else {
            children.add(header(client, track, playing, lyricsSource));
        }
        if (playing) {
            children.add(Separator.createDivider(Separator.Spacing.SMALL));
            children.addAll(body);
        }
        children.add(Separator.createDivider(Separator.Spacing.SMALL));
        if (!playing && finishedAt > 0 && LyricsFeedback.asksAbout(lyricsSource)) {
            children.add(TextDisplay.of("**" + LyricsFeedback.QUESTION + "**"));
            children.add(Main.getLuffia().getMusicPlayerController().getLyricsFeedback().buttons(track));
        }
        TextDisplay footer = TextDisplay.of(footerText(MusicEmbeds.botName(client.getGuild()), playing ? 0 : finishedAt));
        children.add(playing ? Section.of(ControlPanel.openButton(client), footer) : footer);
        return Container.of(children).withAccentColor(ArtworkColors.of(MusicEmbeds.thumbnailOf(track)));
    }

    private static ContainerChildComponent header(MusicPlayerClient client, AudioTrack track, boolean playing, @Nullable String lyricsSource) {
        TextDisplay text = headerText(client, track, playing, lyricsSource);
        String artwork = MusicEmbeds.thumbnailOf(track);
        return artwork == null ? text : Section.of(Thumbnail.fromUrl(artwork), text);
    }

    private static TextDisplay headerText(MusicPlayerClient client, AudioTrack track, boolean playing, @Nullable String lyricsSource) {
        return TextDisplay.of(headerText(track.getInfo(), MusicEmbeds.sourceLabel(track),
                playing ? lyricsSource : null, playing ? qualityLine(track) : null, playing ? settingsLine(client) : null));
    }

    static String headerText(AudioTrackInfo info, String source, @Nullable String settings) {
        return headerText(info, source, null, null, settings);
    }

    static String headerText(AudioTrackInfo info, String source, @Nullable String lyricsSource,
                             @Nullable String quality, @Nullable String settings) {
        StringBuilder text = new StringBuilder("### ").append(MusicEmbeds.titleLink(info)).append('\n');
        if (info.author != null && !info.author.isBlank()) {
            text.append("-# ").append(DiscordSafe.escaped(info.author, MAX_AUTHOR_LENGTH)).append('\n');
        }
        text.append("-# ").append(info.isStream ? "라이브" : DurationUtil.formatClock(info.length / 1000))
                .append(" · ").append(sourceWithLyrics(source, lyricsSource));
        if (quality != null) text.append("\n-# ").append(quality);
        if (settings != null) text.append("\n-# ").append(settings);
        return text.toString();
    }

    static String sourceWithLyrics(String source, @Nullable String lyricsSource) {
        if (lyricsSource == null) return source;
        if (lyricsSource.equals(source)) return source + " (가사 포함)";
        return source + " · " + lyricsSource;
    }

    /** 재생 중인 원본 스트림의 음질. 재생 직후 포맷을 고르기 전에는 null 이라 줄이 빠진다. */
    @Nullable
    static String qualityLine(AudioTrack track) {
        SourceQuality quality = Main.getLuffia().getMusicPlayerController().getSourceRegistry().getSourceQualities().of(track);
        return quality == null ? null : quality.label();
    }

    static String footerText(String botName, long finishedAt) {
        String first = finishedAt > 0 ? botName + " <t:" + finishedAt / 1000 + ":t> " + PLAYED_NOTE : botName;
        return "-# " + first + "\n-# " + BuildInfo.versionLink();
    }

    public static String settingsLine(MusicPlayerClient client) {
        List<String> settings = new ArrayList<>();
        settings.add("볼륨 " + client.getVolume() + "%");
        settings.add(client.getRepeatModeName());
        if (Math.abs(client.getCurrentPlaySpeed() - 1.0) > 0.001) settings.add(client.getCurrentPlaySpeed() + "배속");
        if (client.getKaraokeMode().isActive()) settings.add("노래방 " + client.getKaraokeMode().getName());
        if (!client.getCurrentEqualizer().isFlat()) settings.add("이퀄라이저 " + client.getCurrentEqualizer().getName());
        if (client.isShowingPronunciation()) settings.add("가사 발음");
        settings.add("AI 추천 " + autoplayStatus(client));
        return String.join(" · ", settings);
    }

    public static String autoplayStatus(MusicPlayerClient client) {
        AiAutoplay autoplay = client.getAutoplay();
        if (!autoplay.isEnabled()) return "꺼짐";
        if (!Main.getLuffia().getMusicPlayerController().getTranslationClient().isAvailable()) return "켜짐 (AI 서버 연결 안 됨)";
        String criteria = autoplay.getCriteria();
        return criteria.isBlank() ? "켜짐" : "켜짐 (" + criteria + ")";
    }
}
