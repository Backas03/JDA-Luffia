package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.cache.DiskCache;
import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.Lyrics;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

public final class AiLyricsStore {

    public static final int VERSION = 8;
    public static final String SOURCE_ALIGNER = "aligner";
    public static final String SOURCE_ASR = "asr";
    public static final String SOURCE_ALIGNER_DOWN = "asr-aligner-down";

    public record Line(long timeMs, String text) {
    }

    public record Stored(List<Line> lines, int matched, int total, long at, int version, @Nullable String source) {
    }

    static final long RETRY_AFTER_MS = 3_600_000;

    private static final AiLyricsStore DEFAULT = new AiLyricsStore(DiskCache.defaultCache(), LyricsConverter::alignerSucceededAt,
            System::currentTimeMillis);

    private final DiskCache cache;
    private final LongSupplier alignerSucceededAt;
    private final LongSupplier clock;

    public AiLyricsStore(DiskCache cache) {
        this(cache, () -> 0, System::currentTimeMillis);
    }

    public AiLyricsStore(DiskCache cache, LongSupplier alignerSucceededAt, LongSupplier clock) {
        this.cache = cache;
        this.alignerSucceededAt = alignerSucceededAt;
        this.clock = clock;
    }

    public static AiLyricsStore defaultStore() {
        return DEFAULT;
    }

    @Nullable
    private Stored read(String identifier) {
        Stored stored = cache.read(path(identifier), Stored.class);
        if (stored == null || stored.version() != VERSION || stored.lines() == null || stored.lines().isEmpty()) return null;
        return stored;
    }

    private boolean due(Stored stored) {
        return SOURCE_ALIGNER_DOWN.equals(stored.source()) && alignerSucceededAt.getAsLong() > stored.at()
                && clock.getAsLong() - stored.at() >= RETRY_AFTER_MS;
    }

    public boolean retryDue(String identifier) {
        Stored stored = read(identifier);
        return stored != null && due(stored);
    }

    @Nullable
    public List<LyricLine> get(String identifier) {
        Stored stored = read(identifier);
        return stored == null || due(stored) ? null : lines(stored);
    }

    @Nullable
    public List<LyricLine> getAny(String identifier) {
        Stored stored = read(identifier);
        return stored == null ? null : lines(stored);
    }

    public void touch(String identifier) {
        Stored stored = read(identifier);
        if (stored == null) return;
        cache.write(path(identifier), new Stored(stored.lines(), stored.matched(), stored.total(), clock.getAsLong(), VERSION, stored.source()));
    }

    private static List<LyricLine> lines(Stored stored) {
        List<LyricLine> lines = new ArrayList<>(stored.lines().size());
        for (Line line : stored.lines()) lines.add(new LyricLine(line.timeMs(), line.text()));
        return lines;
    }

    public void put(String identifier, LyricsTimestamper.Result result, String source) {
        List<Line> lines = new ArrayList<>(result.lines().size());
        for (LyricLine line : result.lines()) lines.add(new Line(line.timeMs(), line.text()));
        cache.write(path(identifier), new Stored(lines, result.matched(), result.total(), clock.getAsLong(), VERSION, source));
    }

    @Nullable
    public Lyrics enrich(String identifier, @Nullable Lyrics lyrics) {
        if (lyrics == null || lyrics.hasSynced() || !lyrics.hasPlain()) return lyrics;
        List<LyricLine> lines = getAny(identifier);
        return lines == null ? lyrics : lyrics.withAiTimestamps(lines);
    }

    private static String path(String identifier) {
        return "ai-lyrics/" + DiskCache.safeName(identifier) + ".json";
    }
}
