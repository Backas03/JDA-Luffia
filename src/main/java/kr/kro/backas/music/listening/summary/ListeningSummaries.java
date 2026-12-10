package kr.kro.backas.music.listening.summary;

import kr.kro.backas.music.ai.AiTrackTagger;
import kr.kro.backas.music.listening.ListeningStore;
import kr.kro.backas.music.lyrics.TranslationClient;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class ListeningSummaries {

    private static final Logger LOGGER = LoggerFactory.getLogger(ListeningSummaries.class);
    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "listening-summary-" + THREADS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });
    private static final ExecutorService HELPERS = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "listening-summary-io-" + THREADS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });
    private static final int AVATAR_SIZE = 128;
    static final long TOTAL_BYTES = 24_000_000L;

    public record Built(Period period, Period.Range range, @Nullable SummaryStyle style, List<SummaryEncoder.Encoded> pages,
                        @Nullable SummaryCopy copy) {

        public boolean isEmpty() {
            return pages.isEmpty();
        }
    }

    private final ListeningStore store;
    private final AiTrackTagger tagger;
    @Nullable
    private final TranslationClient client;
    private final SummaryEncoder encoder;

    public ListeningSummaries(ListeningStore store, AiTrackTagger tagger, @Nullable TranslationClient client, SummaryEncoder encoder) {
        this.store = store;
        this.tagger = tagger;
        this.client = client;
        this.encoder = encoder;
    }

    public CompletableFuture<Built> build(Guild guild, Member member, Period period, Consumer<String> progress) {
        Period.Range range = period.range(ZonedDateTime.now(Period.ZONE));
        long userId = member.getIdLong();
        progress.accept("청취 기록을 모으는 중…");
        return store.report(userId, guild.getIdLong(), range.from(), range.to())
                .thenApplyAsync(source -> render(guild, member, period, range, source, progress), WORKERS);
    }

    private Built render(Guild guild, Member member, Period period, Period.Range range, ListeningStore.ReportSource source,
                         Consumer<String> progress) {
        long started = System.currentTimeMillis();
        ListeningReport report = ListeningReport.build(source, member.getIdLong(), range, identifier -> {
            AiTrackTagger.Tag tag = tagger.cached(identifier);
            return tag == null ? null : tag.genre();
        });
        if (report.isEmpty()) return new Built(period, range, null, List.of(), null);
        progress.accept(client != null && client.isEnabled() && client.isLlm() ? "AI 답변을 받아오는 중…" : "앨범 아트를 가져오는 중…");
        CompletableFuture<SummaryCopy> copy = CompletableFuture.supplyAsync(() -> SummaryCopy.generate(client, report), HELPERS);
        List<CompletableFuture<BufferedImage>> arts = new ArrayList<>();
        for (ListeningReport.Track track : report.top()) {
            arts.add(CompletableFuture.supplyAsync(() -> SummaryImages.firstSquare(track.artwork()), HELPERS));
        }
        List<CompletableFuture<SummaryRenderer.Ranker>> rankers = new ArrayList<>();
        for (ListeningReport.RankEntry entry : report.guild().entries()) {
            rankers.add(CompletableFuture.supplyAsync(() -> ranker(guild, entry.userId()), HELPERS));
        }
        List<BufferedImage> topArts = new ArrayList<>();
        for (CompletableFuture<BufferedImage> art : arts) topArts.add(art.join());
        List<SummaryRenderer.Ranker> rankerList = new ArrayList<>();
        for (CompletableFuture<SummaryRenderer.Ranker> ranker : rankers) rankerList.add(ranker.join());
        BufferedImage hero = topArts.isEmpty() ? null : topArts.get(0);
        SummaryStyle style = SummaryStyle.of(hero);
        SummaryCopy text = copy.join();
        SummaryRenderer renderer = new SummaryRenderer(new SummaryRenderer.Input(report, text, style,
                member.getEffectiveName(), hero, topArts, rankerList));
        List<SummaryEncoder.Encoded> pages = new ArrayList<>();
        try {
            SummaryRenderer.Page[] all = SummaryRenderer.Page.values();
            for (int i = 0; i < all.length; i++) {
                progress.accept("열심히 그리는 중… (" + (i + 1) + "/" + all.length + ")");
                pages.add(encoder.encode(renderer, all[i]));
            }
            long total = pages.stream().mapToLong(p -> p.data().length).sum();
            while (total > TOTAL_BYTES) {
                int largest = -1;
                for (int i = 0; i < pages.size(); i++) {
                    if (pages.get(i).animated() && (largest < 0 || pages.get(i).data().length > pages.get(largest).data().length)) largest = i;
                }
                if (largest < 0) break;
                SummaryEncoder.Encoded still = encoder.still(renderer, SummaryRenderer.Page.values()[largest]);
                total += still.data().length - pages.get(largest).data().length;
                pages.set(largest, still);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while encoding the listening summary", e);
        }
        LOGGER.info("listening summary for {} ({}) took {}ms, ai={}, sizes={}", member.getIdLong(), period.key(),
                System.currentTimeMillis() - started, text.ai(), pages.stream().map(p -> p.data().length).toList());
        return new Built(period, range, style, List.copyOf(pages), text);
    }

    private static SummaryRenderer.Ranker ranker(Guild guild, long userId) {
        Member member = guild.getMemberById(userId);
        if (member == null) {
            try {
                member = guild.retrieveMemberById(userId).complete();
            } catch (RuntimeException e) {
                LOGGER.debug("could not find member {} for the listening ranking: {}", userId, e.toString());
            }
        }
        if (member == null) return new SummaryRenderer.Ranker("알 수 없음", null);
        BufferedImage avatar = SummaryImages.download(member.getEffectiveAvatar().getUrl(AVATAR_SIZE));
        return new SummaryRenderer.Ranker(member.getEffectiveName(), avatar == null ? null : SummaryImages.square(avatar));
    }
}
