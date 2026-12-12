package kr.kro.backas.music.tts;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceCloningTest {
    @TempDir
    Path directory;

    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Set<String> registered = ConcurrentHashMap.newKeySet();
    private final List<String> transcripts = new CopyOnWriteArrayList<>();
    private final List<Integer> registeredSamples = new CopyOnWriteArrayList<>();
    private final AtomicBoolean serverDown = new AtomicBoolean();
    private volatile CountDownLatch registerGate = new CountDownLatch(0);
    private final CountDownLatch registerEntered = new CountDownLatch(1);
    private ExecutorService network;
    private TtsVoiceStore store;
    private VoiceCloning cloning;

    @BeforeEach
    void setUp() {
        store = TtsVoiceStore.open(directory);
        network = Executors.newSingleThreadExecutor();
        cloning = new VoiceCloning(store, server(), now::get, Runnable::run, network);
    }

    @AfterEach
    void stop() throws InterruptedException {
        registerGate.countDown();
        network.shutdown();
        network.awaitTermination(10, TimeUnit.SECONDS);
    }

    private VoiceCloning.VoiceServer server() {
        return new VoiceCloning.VoiceServer() {
            @Override
            public void register(String name, byte[] wav, String transcript) throws IOException {
                registerEntered.countDown();
                try {
                    registerGate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (serverDown.get()) throw new IOException("연결 안 됨");
                calls.add("register " + name);
                registered.add(name);
                transcripts.add(transcript == null ? "-" : transcript);
                registeredSamples.add(VoiceSegments.readWav(wav).length);
            }

            @Override
            public void delete(String name) throws IOException {
                if (serverDown.get()) throw new IOException("연결 안 됨");
                calls.add("delete " + name);
                registered.remove(name);
            }
        };
    }

    private void seconds(long value) {
        now.addAndGet(TimeUnit.SECONDS.toNanos(value));
    }

    private void learnUsableVoice(long userId) {
        store.consent(userId);
        store.offer(userId, store.epoch(userId), TtsVoiceStoreTest.voiced(4, 0.5, 1));
        store.offer(userId, store.epoch(userId), TtsVoiceStoreTest.voiced(4, 0.6, 2));
    }

    private VoiceLearner.Utterance utterance(VoiceLearner source, long userId, long startSeconds, long endSeconds) {
        return new VoiceLearner.Utterance(source, userId, store.epoch(userId),
                TimeUnit.SECONDS.toNanos(startSeconds), TimeUnit.SECONDS.toNanos(endSeconds), VoiceSegmentsTest.stereo48k(4, 0.2, 0));
    }

    @Test
    void trainingKeepsAGoodUtteranceAndUploadsOnceUsable() throws Exception {
        store.consent(1);
        cloning.train(1, store.epoch(1), VoiceSegmentsTest.stereo48k(4, 0.2, 0.5));
        assertEquals(4, store.learnedSeconds(1), 0.1);
        cloning.awaitNetwork();
        assertTrue(calls.isEmpty(), "6초가 안 되면 올리지 않아야 합니다");
        cloning.train(1, store.epoch(1), VoiceSegmentsTest.stereo48k(3, 0.2, 0.5));
        cloning.awaitNetwork();
        assertEquals(List.of("register u1"), calls);
        cloning.train(2, 0, VoiceSegmentsTest.stereo48k(4, 0.2, 0));
        assertEquals(0, store.learnedSeconds(2), "동의하지 않은 사용자는 학습하지 않아야 합니다");
    }

    @Test
    void theSameSpeechFromTwoBotsIsLearnedOnce() {
        store.consent(1);
        VoiceLearner first = cloning.newLearner();
        VoiceLearner second = cloning.newLearner();
        cloning.utterance(utterance(first, 1, 10, 14));
        cloning.utterance(utterance(second, 1, 10, 14));
        assertEquals(4, store.learnedSeconds(1), 0.1, "겹치는 같은 말은 한 번만 배워야 합니다");
        cloning.utterance(utterance(first, 1, 20, 24));
        assertEquals(8, store.learnedSeconds(1), 0.1);
    }

    @Test
    void uploadsAtMostOncePerMinuteWithOneTrailingUpload() throws Exception {
        learnUsableVoice(1);
        cloning.changed(1);
        cloning.awaitNetwork();
        assertEquals(1, calls.size());
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.1, 3));
        cloning.changed(1);
        cloning.awaitNetwork();
        assertEquals(1, calls.size(), "등록할 조각이 그대로면 다시 올리지 않아야 합니다");
        seconds(10);
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.7, 4));
        cloning.changed(1);
        seconds(10);
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.8, 5));
        cloning.changed(1);
        cloning.awaitNetwork();
        assertEquals(1, calls.size(), "1분 안에는 다시 올리지 않아야 합니다");
        seconds(39);
        cloning.tick();
        cloning.awaitNetwork();
        assertEquals(1, calls.size());
        seconds(1);
        cloning.tick();
        cloning.awaitNetwork();
        assertEquals(2, calls.size(), "기다리는 동안 바뀐 것은 한 번만 뒤늦게 올려야 합니다");
        seconds(120);
        cloning.tick();
        cloning.awaitNetwork();
        assertEquals(2, calls.size());
    }

    @Test
    void withdrawDuringARegistrationLeavesNothingOnTheServer() throws Exception {
        learnUsableVoice(1);
        registerGate = new CountDownLatch(1);
        CompletableFuture<Boolean> registering = CompletableFuture.supplyAsync(() -> cloning.registerAndWait(1));
        assertTrue(registerEntered.await(5, TimeUnit.SECONDS));
        assertTrue(cloning.withdraw(1));
        registerGate.countDown();
        assertFalse(registering.get(10, TimeUnit.SECONDS), "철회된 목소리는 등록 성공으로 보면 안 됩니다");
        cloning.awaitNetwork();
        assertFalse(registered.contains("u1"), "철회한 목소리가 TTS 서버에 남으면 안 됩니다");
        assertEquals("delete u1", calls.getLast());
        assertTrue(store.pendingDeletes().isEmpty());
    }

    @Test
    void failedRemoteDeleteIsRetriedUntilItSucceeds() throws Exception {
        learnUsableVoice(1);
        cloning.registerAndWait(1);
        serverDown.set(true);
        cloning.withdraw(1);
        cloning.awaitNetwork();
        assertEquals(Set.of(1L), store.pendingDeletes());
        assertEquals(Set.of(1L), TtsVoiceStore.open(directory).pendingDeletes(), "지우지 못한 목록은 다시 켜도 남아야 합니다");
        seconds(10);
        cloning.tick();
        cloning.awaitNetwork();
        assertTrue(registered.contains("u1"));
        serverDown.set(false);
        seconds(30);
        cloning.tick();
        cloning.awaitNetwork();
        assertFalse(registered.contains("u1"));
        assertTrue(store.pendingDeletes().isEmpty());
    }

    @Test
    void pendingDeletesFromAnEarlierRunAreRetriedAtStartAndOnShutdown() throws Exception {
        store.addPendingDelete(7);
        registered.add("u7");
        VoiceCloning restarted = new VoiceCloning(TtsVoiceStore.open(directory), server(), now::get, Runnable::run, network);
        restarted.retryPendingDeletes();
        restarted.awaitNetwork();
        assertFalse(registered.contains("u7"));
        store.addPendingDelete(8);
        registered.add("u8");
        VoiceCloning closing = new VoiceCloning(TtsVoiceStore.open(directory), server(), now::get, Runnable::run, network);
        closing.shutdown();
        assertFalse(registered.contains("u8"));
        assertTrue(network.isShutdown());
    }

    @Test
    void withdrawDeletesLocalAndRemoteVoiceAndCancelsPendingUploads() throws Exception {
        learnUsableVoice(1);
        VoiceLearner learner = cloning.newLearner();
        learner.append(1, new byte[3840]);
        cloning.changed(1);
        cloning.awaitNetwork();
        seconds(5);
        cloning.changed(1);
        Path folder = store.folder(1);
        assertTrue(cloning.withdraw(1));
        assertFalse(Files.exists(folder));
        assertFalse(learner.holds(1));
        cloning.awaitNetwork();
        assertEquals(List.of("register u1", "delete u1"), calls);
        seconds(120);
        cloning.tick();
        cloning.awaitNetwork();
        assertEquals(2, calls.size(), "철회 뒤에는 올리지 않아야 합니다");
        assertFalse(cloning.registerAndWait(1));
    }

    private VoiceCloning withTranscriber(VoiceCloning.Transcriber transcriber) {
        return new VoiceCloning(store, server(), now::get, Runnable::run, network, Runnable::run, transcriber, "ko");
    }

    @Test
    void registersTheTranscribedSegmentWithItsText() throws Exception {
        List<String> languages = new CopyOnWriteArrayList<>();
        List<Integer> asked = new CopyOnWriteArrayList<>();
        VoiceCloning transcribing = withTranscriber((wav, language) -> {
            languages.add(language);
            int samples = VoiceSegments.readWav(wav).length;
            asked.add(samples);
            return samples == 4 * VoiceSegments.RATE ? "안녕하세요 반갑습니다" : "";
        });
        store.consent(1);
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.5, 1));
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(5, 0.9, 2));
        transcribing.scheduleTranscription(1);
        transcribing.awaitNetwork();
        transcribing.awaitNetwork();
        assertEquals(List.of("register u1"), calls);
        assertEquals(List.of("안녕하세요 반갑습니다"), transcripts, "받아쓴 조각을 점수가 더 높은 조각보다 먼저 골라야 합니다");
        assertEquals(List.of(4 * VoiceSegments.RATE), registeredSamples);
        assertTrue(languages.stream().allMatch("ko"::equals));
        assertEquals(1, asked.stream().filter(n -> n == 5 * VoiceSegments.RATE).count(), "엉뚱한 받아쓰기는 같은 묶음에서 바로 다시 하지 않아야 합니다");
        seconds(60);
        transcribing.tick();
        transcribing.awaitNetwork();
        assertEquals(2, asked.stream().filter(n -> n == 5 * VoiceSegments.RATE).count(), "다음 묶음에서 한 번만 다시 해야 합니다");
        seconds(60);
        transcribing.tick();
        transcribing.awaitNetwork();
        assertEquals(3, asked.size());
        assertEquals(1, calls.size());
        assertTrue(transcribing.registerAndWait(1));
        assertEquals("안녕하세요 반갑습니다", transcripts.getLast(), "다시 등록할 때도 같은 조각과 글을 보내야 합니다");
    }

    @Test
    void registersAudioOnlyWhileAsrIsDownAndUpgradesLater() throws Exception {
        AtomicBoolean asrDown = new AtomicBoolean(true);
        VoiceCloning transcribing = withTranscriber((wav, language) -> {
            if (asrDown.get()) throw new IOException("asr 없음");
            return "오늘 날씨가 정말 좋네요";
        });
        store.consent(1);
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.5, 1));
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.6, 2));
        transcribing.scheduleTranscription(1);
        transcribing.changed(1);
        transcribing.awaitNetwork();
        assertEquals(List.of("-"), transcripts, "받아쓰기가 없어도 소리만으로 먼저 등록해야 합니다");
        seconds(30);
        transcribing.tick();
        transcribing.awaitNetwork();
        assertEquals(1, transcripts.size());
        asrDown.set(false);
        seconds(30);
        transcribing.tick();
        transcribing.awaitNetwork();
        transcribing.awaitNetwork();
        assertEquals(List.of("-", "오늘 날씨가 정말 좋네요"), transcripts, "받아쓰기가 생기면 다시 등록해야 합니다");
        assertTrue(Files.readString(store.folder(1).resolve(TtsVoiceStore.PROFILE)).contains("오늘 날씨가 정말 좋네요"));
        transcribing.withdraw(1);
        assertFalse(Files.exists(store.folder(1)), "받아쓴 글도 목소리와 함께 지워야 합니다");
    }

    @Test
    void aSlowAsrNeverHoldsUpRegistrationOrDeletion() throws Exception {
        ExecutorService asr = Executors.newSingleThreadExecutor();
        CountDownLatch asrGate = new CountDownLatch(1);
        CountDownLatch asrEntered = new CountDownLatch(1);
        try {
            VoiceCloning slow = new VoiceCloning(store, server(), now::get, Runnable::run, network, asr, (wav, language) -> {
                asrEntered.countDown();
                try {
                    asrGate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "안녕하세요 반갑습니다";
            }, "ko");
            learnUsableVoice(1);
            slow.scheduleTranscription(1);
            assertTrue(asrEntered.await(5, TimeUnit.SECONDS));
            long started = System.nanoTime();
            assertTrue(slow.registerAndWait(1), "받아쓰기가 멈춰 있어도 등록은 바로 되어야 합니다");
            slow.withdraw(1);
            slow.awaitNetwork();
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) < 5);
            assertEquals(List.of("register u1", "delete u1"), calls, "받아쓰기를 기다리지 않고 지워야 합니다");
        } finally {
            asrGate.countDown();
            asr.shutdown();
            asr.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void concurrentForcedRegistrationsShareOneUploadAndStopWaitingAfterATimeout() throws Exception {
        learnUsableVoice(1);
        registerGate = new CountDownLatch(1);
        cloning.registerWaitMillis = 300;
        CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> cloning.registerAndWait(1));
        assertTrue(registerEntered.await(5, TimeUnit.SECONDS));
        CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(() -> cloning.registerAndWait(1));
        assertFalse(first.get(5, TimeUnit.SECONDS));
        assertFalse(second.get(5, TimeUnit.SECONDS));
        long started = System.nanoTime();
        assertFalse(cloning.registerAndWait(1), "시간이 지난 뒤에는 기다리지 않고 바로 실패해야 합니다");
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 200);
        registerGate.countDown();
        cloning.awaitNetwork();
        assertEquals(List.of("register u1"), calls, "진행 중인 등록이 있으면 더 올리지 않아야 합니다");
        cloning.registerWaitMillis = 5000;
        assertTrue(cloning.registerAndWait(1));
        assertEquals(2, calls.size());
    }

    @Test
    void aLateDeleteRetryDoesNotLeaveTheNewConsentWithoutAVoice() throws Exception {
        learnUsableVoice(1);
        assertTrue(cloning.registerAndWait(1));
        serverDown.set(true);
        cloning.withdraw(1);
        cloning.awaitNetwork();
        serverDown.set(false);
        learnUsableVoice(1);
        seconds(1);
        cloning.changed(1);
        cloning.awaitNetwork();
        assertTrue(registered.contains("u1"));
        seconds(30);
        cloning.tick();
        cloning.awaitNetwork();
        assertFalse(registered.contains("u1"), "늦게 성공한 삭제가 새 목소리를 지운 상황");
        assertTrue(store.pendingDeletes().isEmpty());
        seconds(31);
        cloning.tick();
        cloning.awaitNetwork();
        assertTrue(registered.contains("u1"), "다시 동의한 사용자의 목소리는 다시 올려야 합니다");
    }

    @Test
    void aRegistrationFromAnEarlierConsentIsDeleted() throws Exception {
        learnUsableVoice(1);
        registerGate = new CountDownLatch(1);
        CompletableFuture<Boolean> registering = CompletableFuture.supplyAsync(() -> cloning.registerAndWait(1));
        assertTrue(registerEntered.await(5, TimeUnit.SECONDS));
        store.withdraw(1);
        store.consent(1);
        registerGate.countDown();
        assertFalse(registering.get(10, TimeUnit.SECONDS));
        cloning.awaitNetwork();
        assertFalse(registered.contains("u1"), "이전 동의 기간의 목소리를 남기면 안 됩니다");
        assertEquals(List.of("register u1", "delete u1"), calls);
    }

    @Test
    void speechFromAWithdrawnConsentIsNotTranscribedOrKept() throws Exception {
        List<Integer> asked = new CopyOnWriteArrayList<>();
        VoiceCloning transcribing = withTranscriber((wav, language) -> {
            asked.add(VoiceSegments.readWav(wav).length);
            store.withdraw(1);
            store.consent(1);
            return "안녕하세요 반갑습니다";
        });
        store.consent(1);
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.5, 1));
        store.offer(1, store.epoch(1), TtsVoiceStoreTest.voiced(4, 0.6, 2));
        transcribing.scheduleTranscription(1);
        transcribing.awaitNetwork();
        assertEquals(1, asked.size(), "철회된 조각은 더 받아쓰지 않아야 합니다");
        assertEquals(0, store.learnedSeconds(1));
        assertTrue(calls.isEmpty());
    }
}
