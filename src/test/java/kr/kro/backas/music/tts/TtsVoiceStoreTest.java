package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsVoiceStoreTest {
    private static final int RATE = VoiceSegments.RATE;

    @TempDir
    Path directory;

    static VoiceSegments.Segment voiced(double seconds, double score, long addedAt) {
        short[] pcm = VoiceSegmentsTest.tone24k(seconds, 0.2);
        return new VoiceSegments.Segment(pcm, (double) pcm.length / RATE, score, addedAt);
    }

    @Test
    void consentAndWithdrawRemovesEverythingOnDisk() throws Exception {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        assertFalse(store.hasConsenting());
        assertTrue(store.consent(1));
        assertTrue(store.isConsenting(1));
        assertTrue(store.hasConsenting());
        assertTrue(store.offer(1, store.epoch(1), voiced(4, 0.5, 1)));
        Path folder = store.folder(1);
        assertTrue(Files.isRegularFile(folder.resolve(TtsVoiceStore.PROFILE)));
        assertTrue(store.withdraw(1));
        assertFalse(Files.exists(folder), "철회하면 목소리 자료가 하나도 남으면 안 됩니다");
        assertFalse(store.isConsenting(1));
        assertFalse(store.hasConsenting());
        assertFalse(store.offer(1, 0, voiced(4, 0.5, 2)), "철회한 사용자의 목소리는 받지 않아야 합니다");
        assertFalse(Files.exists(folder));
    }

    @Test
    void registrationIsTheSingleBestSegmentOnceSixSecondsAreLearned() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        assertNull(store.registration(1));
        store.consent(1);
        assertTrue(store.offer(1, store.epoch(1), voiced(4, 0.5, 1)));
        assertFalse(store.isUsable(1));
        assertTrue(store.offer(1, store.epoch(1), voiced(3, 0.6, 2)));
        assertEquals(7, store.learnedSeconds(1), 0.01);
        assertTrue(store.isUsable(1));
        TtsVoiceStore.Registration registration = store.registration(1);
        assertNotNull(registration);
        assertNull(registration.transcript());
        assertEquals(RATE * 3, VoiceSegments.readWav(registration.wav()).length, "이어 붙이지 않고 가장 좋은 조각 하나만 써야 합니다");
        assertFalse(Files.exists(store.folder(1).resolve(TtsVoiceStore.REFERENCE)));
    }

    @Test
    void aTranscribedSegmentBeatsAHigherScoreWithoutOne() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        long epoch = store.epoch(1);
        store.offer(1, epoch, voiced(4, 0.5, 1));
        store.offer(1, epoch, voiced(4, 0.5, 2));
        store.offer(1, epoch, voiced(5, 0.9, 3));
        assertEquals(RATE * 5, VoiceSegments.readWav(store.registration(1).wav()).length);
        String before = store.registration(1).key();
        assertTrue(store.transcribed(1, epoch, "seg-1-0.wav", "안녕하세요 반갑습니다"));
        assertTrue(store.transcribed(1, epoch, "seg-2-1.wav", "오늘 날씨가 좋네요"));
        TtsVoiceStore.Registration registration = store.registration(1);
        assertTrue(!registration.key().equals(before), "선택이 바뀌면 키도 바뀌어야 합니다");
        assertEquals(RATE * 4, VoiceSegments.readWav(registration.wav()).length);
        assertEquals("오늘 날씨가 좋네요", registration.transcript(), "점수가 같으면 새 조각을 골라야 합니다");
        assertFalse(store.transcribed(1, epoch + 1, store.untranscribed(1).file(), "다른 동의 기간의 글입니다"));
    }

    @Test
    void anImplausibleTranscriptIsRetriedOnlyOnce() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        long epoch = store.epoch(1);
        store.offer(1, epoch, voiced(4, 0.5, 1));
        String file = store.untranscribed(1).file();
        assertFalse(store.transcribed(1, epoch, file, " "));
        assertEquals(file, store.untranscribed(1).file());
        assertFalse(store.transcribed(1, epoch, file, "가".repeat(60)));
        assertNull(store.untranscribed(1), "두 번 실패한 조각은 다시 받아쓰지 않아야 합니다");
        assertNull(store.registration(1).transcript());
        assertNull(TtsVoiceStore.open(directory).untranscribed(1), "횟수는 다시 켜도 남아야 합니다");
    }

    @Test
    void transcriptsSurviveARestartAndOldProfilesLoadWithoutThem() throws Exception {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        store.offer(1, store.epoch(1), voiced(4, 0.5, 1));
        store.transcribed(1, store.epoch(1), store.untranscribed(1).file(), "안녕하세요 반갑습니다");
        assertEquals("안녕하세요 반갑습니다", TtsVoiceStore.open(directory).registration(1).transcript());
        Path old = directory.resolve("5");
        Files.createDirectories(old);
        Files.write(old.resolve("seg-1-0.wav"), VoiceSegments.wav(VoiceSegmentsTest.tone24k(4, 0.2)));
        Files.write(old.resolve(TtsVoiceStore.REFERENCE), VoiceSegments.wav(VoiceSegmentsTest.tone24k(4, 0.2)));
        Files.writeString(old.resolve(TtsVoiceStore.PROFILE),
                "{\"consentedAt\":1,\"prefersOwn\":true,\"segments\":[{\"file\":\"seg-1-0.wav\",\"seconds\":4.0,\"score\":0.5,\"addedAt\":1}]}");
        TtsVoiceStore reopened = TtsVoiceStore.open(directory);
        assertTrue(reopened.prefersOwn(5));
        assertEquals(4, reopened.learnedSeconds(5), 0.01);
        assertNull(reopened.registration(5).transcript());
        assertEquals("seg-1-0.wav", reopened.untranscribed(5).file(), "예전 조각도 나중에 받아써야 합니다");
        assertFalse(Files.exists(old.resolve(TtsVoiceStore.REFERENCE)), "쓰지 않는 예전 기준 파일은 지워야 합니다");
    }

    @Test
    void preferencesAndSegmentsSurviveARestart() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        store.consent(2);
        assertTrue(store.setPrefersOwn(1, true));
        store.offer(1, store.epoch(1), voiced(4, 0.5, 1));
        store.offer(1, store.epoch(1), voiced(4, 0.6, 2));
        TtsVoiceStore reopened = TtsVoiceStore.open(directory);
        assertTrue(reopened.isConsenting(1));
        assertTrue(reopened.isConsenting(2));
        assertTrue(reopened.prefersOwn(1));
        assertFalse(reopened.prefersOwn(2));
        assertEquals(8, reopened.learnedSeconds(1), 0.01);
        assertNotNull(reopened.registration(1));
        assertTrue(reopened.setPrefersOwn(1, false));
        assertFalse(TtsVoiceStore.open(directory).prefersOwn(1));
    }

    @Test
    void ownVoiceNeedsConsent() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        assertFalse(store.setPrefersOwn(5, true));
        assertTrue(store.setPrefersOwn(5, false));
        assertFalse(store.prefersOwn(5));
    }

    @Test
    void corruptProfileIsDroppedWithItsAudio() throws Exception {
        Path folder = directory.resolve("123");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(TtsVoiceStore.PROFILE), "{ 망가진");
        Files.write(folder.resolve("seg.wav"), new byte[]{1, 2, 3});
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        assertFalse(store.isConsenting(123));
        assertFalse(Files.exists(folder), "동의 기록을 읽을 수 없는 목소리는 지워야 합니다");
    }

    @Test
    void audioFromAnEarlierConsentIsRejected() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        long before = store.epoch(1);
        store.withdraw(1);
        store.consent(1);
        assertTrue(store.epoch(1) != before);
        assertFalse(store.offer(1, before, voiced(4, 0.5, 1)), "철회 전에 녹음된 목소리는 받지 않아야 합니다");
        assertEquals(0, store.learnedSeconds(1));
    }

    @Test
    void withdrawalSurvivesAFileThatCannotBeDeleted() {
        TtsVoiceStore store = TtsVoiceStore.open(directory, path -> {
            if (path.getFileName().toString().equals("seg-2-1.wav")) throw new IOException("사용 중");
            Files.deleteIfExists(path);
        });
        store.consent(1);
        store.setPrefersOwn(1, true);
        store.offer(1, store.epoch(1), voiced(4, 0.5, 1));
        store.offer(1, store.epoch(1), voiced(4, 0.6, 2));
        assertTrue(Files.exists(store.folder(1).resolve("seg-2-1.wav")));
        assertFalse(store.withdraw(1), "일부를 지우지 못했으면 알려야 합니다");
        assertFalse(Files.exists(store.folder(1).resolve(TtsVoiceStore.PROFILE)), "프로필은 가장 먼저 지워야 합니다");
        assertFalse(Files.exists(store.folder(1).resolve("seg-1-0.wav")), "실패한 파일 뒤의 파일도 계속 지워야 합니다");
        TtsVoiceStore reopened = TtsVoiceStore.open(directory);
        assertFalse(reopened.isConsenting(1), "다시 켜도 동의가 되살아나면 안 됩니다");
        assertFalse(reopened.prefersOwn(1));
        assertFalse(Files.exists(reopened.folder(1)), "다시 켜면 남은 파일을 마저 지워야 합니다");
    }

    @Test
    void unreadableSegmentIsDroppedButTheProfileStays() throws Exception {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        store.offer(1, store.epoch(1), voiced(4, 0.5, 1));
        store.offer(1, store.epoch(1), voiced(3, 0.6, 2));
        Path broken;
        try (var files = Files.list(store.folder(1))) {
            broken = files.filter(f -> f.getFileName().toString().startsWith("seg-")).findFirst().orElseThrow();
        }
        Files.write(broken, new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E', 'd', 'a', 't', 'a', (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x7F});
        TtsVoiceStore reopened = TtsVoiceStore.open(directory);
        assertTrue(reopened.isConsenting(1), "조각 하나가 깨졌다고 동의를 지우면 안 됩니다");
        assertTrue(reopened.learnedSeconds(1) > 2.9 && reopened.learnedSeconds(1) < 4.2, "깨진 조각만 빠져야 합니다: " + reopened.learnedSeconds(1));
        assertFalse(Files.exists(broken));
        assertEquals(reopened.learnedSeconds(1), TtsVoiceStore.open(directory).learnedSeconds(1), 1e-9);
    }

    @Test
    void consentThatCannotBeSavedIsNotRecorded() throws Exception {
        Path blocker = directory.resolve("blocker");
        Files.writeString(blocker, "파일");
        TtsVoiceStore store = TtsVoiceStore.open(blocker);
        assertFalse(store.consent(1));
        assertFalse(store.isConsenting(1));
        assertFalse(store.hasConsenting());
    }

    @Test
    void preferenceReportsWhetherItWasSaved() throws Exception {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        assertTrue(store.setPrefersOwn(1, true));
        Path profile = store.folder(1).resolve(TtsVoiceStore.PROFILE);
        Files.delete(profile);
        Files.createDirectory(profile);
        Files.writeString(profile.resolve("막힘"), "x");
        assertFalse(store.setPrefersOwn(1, false), "저장에 실패하면 알려야 합니다");
    }

    @Test
    void pendingRemoteDeletesArePersisted() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        assertTrue(store.addPendingDelete(3));
        assertTrue(store.addPendingDelete(4));
        store.removePendingDelete(3);
        assertEquals(Set.of(4L), TtsVoiceStore.open(directory).pendingDeletes());
    }

    @Test
    void aShortTranscribedClipDoesNotBeatALongerOneWaitingForAsr() {
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        store.consent(1);
        long epoch = store.epoch(1);
        store.offer(1, epoch, voiced(2, 0.9, 1));
        store.offer(1, epoch, voiced(9, 0.5, 2));
        assertTrue(store.transcribed(1, epoch, "seg-1-0.wav", "안녕하세요"));
        TtsVoiceStore.Registration registration = store.registration(1);
        assertEquals(RATE * 2, VoiceSegments.readWav(registration.wav()).length, "받아쓴 4초 이상 조각이 없으면 점수가 가장 높은 조각을 써야 합니다");
        assertEquals("안녕하세요", registration.transcript());
        store.offer(1, epoch, voiced(3, 0.95, 3));
        assertTrue(store.transcribed(1, epoch, "seg-2-1.wav", "오늘은 날씨가 정말 맑고 따뜻해서 산책하기 좋은 날이네요"));
        registration = store.registration(1);
        assertEquals(RATE * 9, VoiceSegments.readWav(registration.wav()).length, "받아쓴 4초 이상 조각이 있으면 그것을 써야 합니다");
    }

    @Test
    void foldersDroppedAtLoadAreAlsoDeletedRemotely() throws Exception {
        Path withdrawn = directory.resolve("7");
        Files.createDirectories(withdrawn);
        Files.write(withdrawn.resolve(TtsVoiceStore.WITHDRAWN), new byte[0]);
        Path corrupt = directory.resolve("8");
        Files.createDirectories(corrupt);
        Files.writeString(corrupt.resolve(TtsVoiceStore.PROFILE), "{ 망가진");
        TtsVoiceStore store = TtsVoiceStore.open(directory);
        assertEquals(Set.of(7L, 8L), store.pendingDeletes());
        assertFalse(Files.exists(withdrawn));
        assertFalse(Files.exists(corrupt));
    }
}
