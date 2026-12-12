package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsChannelStoreTest {

    @TempDir
    Path directory;

    @Test
    void setToggleAndClear() {
        TtsChannelStore store = TtsChannelStore.open(directory.resolve("tts.json"));
        assertEquals(Optional.empty(), store.channelOf(1));
        assertEquals(new TtsChannelStore.Change(true, true), store.toggle(1, 10), "처음 쓰면 지정되어야 합니다");
        assertEquals(Optional.of(10L), store.channelOf(1));
        assertTrue(store.toggle(1, 20).enabled(), "다른 채널에서 쓰면 옮겨져야 합니다");
        assertEquals(Optional.of(20L), store.channelOf(1));
        assertFalse(store.toggle(1, 20).enabled(), "같은 채널에서 다시 쓰면 해제되어야 합니다");
        assertEquals(Optional.empty(), store.channelOf(1));
        assertTrue(store.set(2, 30));
        assertTrue(store.clear(2));
        assertFalse(store.clear(2));
    }

    @Test
    void persistsAcrossRestartsAndCreatesParentDirectories() {
        Path file = directory.resolve("nested/data/tts.json");
        TtsChannelStore store = TtsChannelStore.open(file);
        store.set(1, 10);
        store.set(2, 20);
        store.clear(1);
        assertTrue(Files.isRegularFile(file));
        assertFalse(Files.exists(file.resolveSibling("tts.json.tmp")), "임시 파일이 남으면 안 됩니다");
        TtsChannelStore reopened = TtsChannelStore.open(file);
        assertEquals(Optional.empty(), reopened.channelOf(1));
        assertEquals(Optional.of(20L), reopened.channelOf(2));
    }

    @Test
    void corruptFileStartsEmptyAndIsOverwritten() throws Exception {
        Path file = directory.resolve("tts.json");
        Files.writeString(file, "{ 이건 json 이 아님");
        TtsChannelStore store = TtsChannelStore.open(file);
        assertEquals(Optional.empty(), store.channelOf(1));
        store.set(1, 10);
        assertEquals(Optional.of(10L), TtsChannelStore.open(file).channelOf(1));
    }

    @Test
    void reportsWhenTheChangeCouldNotBeSaved() throws Exception {
        Path blocker = directory.resolve("blocker");
        Files.writeString(blocker, "파일");
        TtsChannelStore store = TtsChannelStore.open(blocker.resolve("tts.json"));
        TtsChannelStore.Change change = store.toggle(1, 10);
        assertTrue(change.enabled(), "저장에 실패해도 지금은 동작해야 합니다");
        assertFalse(change.saved(), "저장 실패를 알려야 합니다");
        assertEquals(Optional.of(10L), store.channelOf(1));
        assertFalse(store.set(1, 20));
    }
}
