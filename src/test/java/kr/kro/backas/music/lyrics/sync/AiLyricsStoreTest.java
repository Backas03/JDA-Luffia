package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.cache.DiskCache;
import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.Lyrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiLyricsStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void storesTimestampedLinesAndAttachesThemToPlainLyrics() {
        AiLyricsStore store = new AiLyricsStore(new DiskCache(tempDir));
        assertNull(store.get("abc"));
        List<LyricLine> lines = List.of(new LyricLine(1_000, "first"), new LyricLine(4_500, "second"));
        store.put("abc", new LyricsTimestamper.Result(lines, 2, 2), AiLyricsStore.SOURCE_ALIGNER);
        assertEquals(lines, store.get("abc"));

        Lyrics plain = new Lyrics("song", "artist", "first\nsecond", List.of(), false);
        Lyrics enriched = store.enrich("abc", plain);
        assertTrue(enriched.aiTimed());
        assertEquals(lines, enriched.synced());
        assertFalse(store.enrich("other", plain).aiTimed());
        Lyrics synced = new Lyrics("song", "artist", null, lines, false);
        assertFalse(store.enrich("abc", synced).aiTimed());
    }

    @Test
    void remembersTheSourceAtTheCurrentVersion() {
        DiskCache cache = new DiskCache(tempDir);
        AiLyricsStore store = new AiLyricsStore(cache, () -> Long.MAX_VALUE, System::currentTimeMillis);
        List<LyricLine> lines = List.of(new LyricLine(1_000, "first"));
        store.put("abc", new LyricsTimestamper.Result(lines, 1, 1), AiLyricsStore.SOURCE_ASR);
        AiLyricsStore.Stored stored = cache.read("ai-lyrics/abc.json", AiLyricsStore.Stored.class);
        assertNotNull(stored);
        assertEquals(8, stored.version());
        assertEquals(AiLyricsStore.SOURCE_ASR, stored.source());
        assertEquals(lines, store.get("abc"));
    }

    @Test
    void retriesConversionsMadeWhileTheAlignerWasDownOnlyAfterASuccessAndAnHour() {
        AtomicLong succeededAt = new AtomicLong();
        AtomicLong now = new AtomicLong(1_000_000);
        AiLyricsStore store = new AiLyricsStore(new DiskCache(tempDir), succeededAt::get, now::get);
        List<LyricLine> lines = List.of(new LyricLine(1_000, "first"), new LyricLine(4_500, "second"));
        store.put("down", new LyricsTimestamper.Result(lines, 2, 2), AiLyricsStore.SOURCE_ALIGNER_DOWN);
        store.put("asr", new LyricsTimestamper.Result(lines, 2, 2), AiLyricsStore.SOURCE_ASR);
        Lyrics plain = new Lyrics("song", "artist", "first\nsecond", List.of(), false);

        now.set(1_000_000 + AiLyricsStore.RETRY_AFTER_MS * 5);
        assertEquals(lines, store.get("down"));
        assertFalse(store.retryDue("down"));

        now.set(1_000_000 + AiLyricsStore.RETRY_AFTER_MS - 1);
        succeededAt.set(1_000_500);
        assertEquals(lines, store.get("down"));
        assertFalse(store.retryDue("down"));

        now.set(1_000_000 + AiLyricsStore.RETRY_AFTER_MS);
        assertTrue(store.retryDue("down"));
        assertNull(store.get("down"));
        assertEquals(lines, store.getAny("down"));
        assertTrue(store.enrich("down", plain).aiTimed());
        assertEquals(lines, store.get("asr"));
        assertFalse(store.retryDue("asr"));

        store.touch("down");
        assertFalse(store.retryDue("down"));
        assertEquals(lines, store.get("down"));
    }

    @Test
    void aSuccessBeforeTheEntryWasWrittenDoesNotTriggerARetry() {
        AtomicLong now = new AtomicLong(5_000_000);
        AiLyricsStore store = new AiLyricsStore(new DiskCache(tempDir), () -> 4_000_000, now::get);
        List<LyricLine> lines = List.of(new LyricLine(1_000, "first"));
        store.put("down", new LyricsTimestamper.Result(lines, 1, 1), AiLyricsStore.SOURCE_ALIGNER_DOWN);
        now.set(5_000_000 + AiLyricsStore.RETRY_AFTER_MS * 2);
        assertEquals(lines, store.get("down"));
    }

    @Test
    void ignoresConversionsFromOlderVersions() {
        DiskCache cache = new DiskCache(tempDir);
        AiLyricsStore store = new AiLyricsStore(cache);
        cache.write("ai-lyrics/old.json", new AiLyricsStore.Stored(List.of(new AiLyricsStore.Line(1_000, "first")), 1, 1,
                System.currentTimeMillis(), 7, null));
        assertNull(store.get("old"));
    }

    @Test
    void readsFilesWrittenBeforeTheSourceFieldExisted() throws Exception {
        Files.createDirectories(tempDir.resolve("ai-lyrics"));
        Files.writeString(tempDir.resolve("ai-lyrics/legacy.json"),
                "{\"lines\":[{\"timeMs\":1000,\"text\":\"first\"}],\"matched\":1,\"total\":1,\"at\":1,\"version\":7}");
        AiLyricsStore.Stored stored = new DiskCache(tempDir).read("ai-lyrics/legacy.json", AiLyricsStore.Stored.class);
        assertNotNull(stored);
        assertNull(stored.source());
        assertNull(new AiLyricsStore(new DiskCache(tempDir)).get("legacy"));
    }
}
