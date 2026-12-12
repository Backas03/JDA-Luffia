package kr.kro.backas.music.tts;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

public final class VoiceCloning {
    private static final Logger LOGGER = LoggerFactory.getLogger(VoiceCloning.class);
    static final long UPLOAD_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);
    static final long DELETE_RETRY_NANOS = TimeUnit.SECONDS.toNanos(30);
    static final long PRESENCE_NANOS = TimeUnit.SECONDS.toNanos(1);
    static final long TRANSCRIBE_RETRY_NANOS = TimeUnit.SECONDS.toNanos(60);
    private static final int TRANSCRIBE_BATCH = 16;
    static final long REGISTER_WAIT_SECONDS = 20;
    static final long SHUTDOWN_WAIT_SECONDS = 5;
    static final int TRAINING_QUEUE = 8;
    private static final long SWEEP_MS = 100;

    public interface VoiceServer {
        void register(String name, byte[] wav, @Nullable String transcript) throws IOException;

        void delete(String name) throws IOException;
    }

    public interface Transcriber {
        String transcribe(byte[] wav, @Nullable String language) throws IOException;
    }

    private record Accepted(VoiceLearner source, long startedAt, long endedAt) {
    }

    private final TtsVoiceStore store;
    private final VoiceServer server;
    private final LongSupplier clock;
    private final Executor trainer;
    private final ExecutorService network;
    private final Executor asr;
    @Nullable
    private final Transcriber transcriber;
    @Nullable
    private final String language;
    private final Map<Long, String> registered = new ConcurrentHashMap<>();
    private final Set<Long> transcribing = ConcurrentHashMap.newKeySet();
    private final List<VoiceLearner> learners = new CopyOnWriteArrayList<>();
    private final Map<Long, Long> lastUpload = new HashMap<>();
    private final Set<Long> trailing = new HashSet<>();
    private final Map<Long, Accepted> accepted = new HashMap<>();
    private final Set<Long> deleting = new HashSet<>();
    private final Set<Long> warnedDeletes = new HashSet<>();
    private final Map<Long, CompletableFuture<Boolean>> forced = new HashMap<>();
    private final Set<Long> stalled = new HashSet<>();
    @Nullable
    private ScheduledExecutorService ticker;
    private long lastDeleteRetry;
    private long lastPresence;
    private long lastTranscribeRetry;
    volatile long registerWaitMillis = TimeUnit.SECONDS.toMillis(REGISTER_WAIT_SECONDS);

    VoiceCloning(TtsVoiceStore store, VoiceServer server, LongSupplier clock, Executor trainer, ExecutorService network) {
        this(store, server, clock, trainer, network, Runnable::run, null, null);
    }

    VoiceCloning(TtsVoiceStore store, VoiceServer server, LongSupplier clock, Executor trainer, ExecutorService network,
                 Executor asr, @Nullable Transcriber transcriber, @Nullable String language) {
        this.store = store;
        this.server = server;
        this.clock = clock;
        this.trainer = trainer;
        this.network = network;
        this.asr = asr;
        this.transcriber = transcriber;
        this.language = language;
        this.lastDeleteRetry = clock.getAsLong();
        this.lastPresence = clock.getAsLong() - PRESENCE_NANOS;
        this.lastTranscribeRetry = clock.getAsLong();
    }

    static VoiceCloning start(TtsVoiceStore store, VoiceServer server, @Nullable Transcriber transcriber, @Nullable String language) {
        ThreadPoolExecutor trainer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(TRAINING_QUEUE), daemon("tts-voice-learning"), new ThreadPoolExecutor.DiscardOldestPolicy());
        ExecutorService network = Executors.newSingleThreadExecutor(daemon("tts-voice-network"));
        ExecutorService asr = Executors.newSingleThreadExecutor(daemon("tts-voice-asr"));
        VoiceCloning cloning = new VoiceCloning(store, server, System::nanoTime, trainer, network, asr, transcriber, language);
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(daemon("tts-voice-sweep"));
        cloning.ticker = ticker;
        ticker.scheduleWithFixedDelay(() -> {
            try {
                cloning.tick();
            } catch (Throwable e) {
                LOGGER.warn("목소리 학습 정리 중 오류가 났습니다", e);
            }
        }, SWEEP_MS, SWEEP_MS, TimeUnit.MILLISECONDS);
        cloning.retryPendingDeletes();
        cloning.transcribeMissing();
        return cloning;
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread thread = new Thread(r, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    public TtsVoiceStore store() {
        return store;
    }

    VoiceLearner newLearner() {
        VoiceLearner learner = new VoiceLearner(store, this::utterance, clock);
        learners.add(learner);
        return learner;
    }

    public boolean consent(long userId) {
        return store.consent(userId);
    }

    public boolean mayUseOwnVoice(long userId) {
        return store.isConsenting(userId) && store.prefersOwn(userId) && store.isUsable(userId);
    }

    public boolean withdraw(long userId) {
        for (VoiceLearner learner : learners) learner.clear(userId);
        synchronized (this) {
            trailing.remove(userId);
            lastUpload.remove(userId);
            accepted.remove(userId);
        }
        registered.remove(userId);
        store.addPendingDelete(userId);
        boolean deleted = store.withdraw(userId);
        scheduleDelete(userId);
        return deleted;
    }

    public boolean registerAndWait(long userId) {
        CompletableFuture<Boolean> result;
        synchronized (this) {
            result = forced.get(userId);
            if (result != null && stalled.contains(userId)) return false;
            if (result == null) {
                CompletableFuture<Boolean> created = new CompletableFuture<>();
                forced.put(userId, created);
                try {
                    network.execute(() -> {
                        boolean ok = false;
                        try {
                            ok = registerChecked(userId, true);
                        } finally {
                            synchronized (this) {
                                forced.remove(userId);
                                stalled.remove(userId);
                            }
                            created.complete(ok);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    forced.remove(userId);
                    return false;
                }
                result = created;
            }
        }
        try {
            return result.get(registerWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return false;
        } catch (TimeoutException e) {
            synchronized (this) {
                if (forced.get(userId) == result) stalled.add(userId);
            }
            LOGGER.debug("목소리 등록을 기다리지 못했습니다 {}", userId);
            return false;
        }
    }

    boolean registerChecked(long userId, boolean force) {
        if (!store.isConsenting(userId) || !store.isUsable(userId)) return false;
        long epoch = store.epoch(userId);
        TtsVoiceStore.Registration registration = store.registration(userId);
        if (registration == null) return false;
        if (!force && registration.key().equals(registered.get(userId))) return true;
        try {
            server.register(TtsVoice.registeredName(userId), registration.wav(), registration.transcript());
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("복제 서버에 목소리를 등록하지 못했습니다 {}: {}", userId, e.toString());
            return false;
        }
        registered.put(userId, registration.key());
        LOGGER.debug("복제 서버에 목소리를 등록했습니다 {} (받아쓰기 {})", userId, registration.transcript() != null);
        if (store.isConsenting(userId) && store.epoch(userId) == epoch) return true;
        registered.remove(userId);
        LOGGER.info("등록하는 사이 동의가 바뀌어 복제 서버의 목소리를 바로 지웁니다 {}", userId);
        deleteRemote(userId);
        return false;
    }

    private void scheduleDelete(long userId) {
        synchronized (this) {
            if (!deleting.add(userId)) return;
        }
        try {
            network.execute(() -> {
                try {
                    deleteRemote(userId);
                } finally {
                    synchronized (this) {
                        deleting.remove(userId);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            synchronized (this) {
                deleting.remove(userId);
            }
        }
    }

    boolean deleteRemote(long userId) {
        try {
            server.delete(TtsVoice.registeredName(userId));
        } catch (TtsHttpException e) {
            if (e.status() != 404 && !e.isUnknownVoice()) return deleteFailed(userId, e);
        } catch (IOException | RuntimeException e) {
            return deleteFailed(userId, e);
        }
        store.removePendingDelete(userId);
        registered.remove(userId);
        synchronized (this) {
            warnedDeletes.remove(userId);
        }
        return true;
    }

    private boolean deleteFailed(long userId, Exception e) {
        boolean first;
        synchronized (this) {
            first = warnedDeletes.add(userId);
        }
        if (first) LOGGER.warn("TTS 서버에서 목소리를 지우지 못해 연결되는 대로 다시 지웁니다 {}: {}", userId, e.toString());
        else LOGGER.debug("TTS 서버의 목소리 삭제 재시도 실패 {}: {}", userId, e.toString());
        return false;
    }

    void retryPendingDeletes() {
        for (Long userId : store.pendingDeletes()) scheduleDelete(userId);
    }

    void utterance(VoiceLearner.Utterance utterance) {
        synchronized (this) {
            Accepted last = accepted.get(utterance.userId());
            if (last != null && last.source() != utterance.source()
                    && utterance.startedAt() < last.endedAt() && utterance.endedAt() > last.startedAt()) {
                LOGGER.debug("다른 노래봇이 이미 받은 같은 말이라 건너뜁니다 {}", utterance.userId());
                return;
            }
            accepted.put(utterance.userId(), new Accepted(utterance.source(), utterance.startedAt(), utterance.endedAt()));
        }
        try {
            trainer.execute(() -> train(utterance.userId(), utterance.epoch(), utterance.audio()));
        } catch (RejectedExecutionException e) {
            LOGGER.debug("목소리 학습 대기열이 닫혀 있어 건너뜁니다");
        }
    }

    void train(long userId, long epoch, byte[] stereo48kBigEndian) {
        if (store.epoch(userId) != epoch) return;
        VoiceSegments.Evaluation evaluation = VoiceSegments.evaluate(VoiceSegments.toMono24k(stereo48kBigEndian), System.currentTimeMillis());
        if (evaluation.segment() == null) {
            LOGGER.debug("목소리 조각을 버립니다 {}: {}", userId, evaluation.verdict());
            return;
        }
        if (store.offer(userId, epoch, evaluation.segment())) {
            scheduleTranscription(userId);
            changed(userId);
        }
    }

    void scheduleTranscription(long userId) {
        if (transcriber == null || !transcribing.add(userId)) return;
        try {
            asr.execute(() -> {
                try {
                    transcribe(userId);
                } finally {
                    transcribing.remove(userId);
                }
            });
        } catch (RejectedExecutionException e) {
            transcribing.remove(userId);
        }
    }

    private void transcribe(long userId) {
        if (transcriber == null) return;
        boolean any = false;
        Set<String> tried = new HashSet<>();
        for (int i = 0; i < TRANSCRIBE_BATCH; i++) {
            TtsVoiceStore.Untranscribed next = store.untranscribed(userId, tried);
            if (next == null) break;
            if (!store.isConsenting(userId) || store.epoch(userId) != next.epoch()) break;
            tried.add(next.file());
            String text;
            try {
                text = transcriber.transcribe(next.wav(), language);
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("목소리 조각을 받아쓰지 못해 나중에 다시 합니다 {}: {}", userId, e.getClass().getSimpleName());
                break;
            }
            boolean kept = store.transcribed(userId, next.epoch(), next.file(), text);
            LOGGER.debug("목소리 조각 받아쓰기 {}: {}자, {}", userId, text == null ? 0 : text.length(), kept ? "사용" : "버림");
            any |= kept;
        }
        if (any) changed(userId);
    }

    void transcribeMissing() {
        if (transcriber == null) return;
        for (Long userId : store.consentingUsers()) {
            if (store.untranscribed(userId) != null) scheduleTranscription(userId);
        }
    }

    void changed(long userId) {
        if (!store.isUsable(userId)) return;
        TtsVoiceStore.Registration registration = store.registration(userId);
        if (registration == null || registration.key().equals(registered.get(userId))) return;
        synchronized (this) {
            Long last = lastUpload.get(userId);
            if (last != null && clock.getAsLong() - last < UPLOAD_INTERVAL_NANOS) {
                trailing.add(userId);
                return;
            }
            lastUpload.put(userId, clock.getAsLong());
        }
        upload(userId);
    }

    private void upload(long userId) {
        try {
            network.execute(() -> registerChecked(userId, false));
        } catch (RejectedExecutionException e) {
            LOGGER.debug("목소리 업로드 대기열이 닫혀 있어 건너뜁니다 {}", userId);
        }
    }

    void tick() {
        for (VoiceLearner learner : learners) learner.sweep();
        long now = clock.getAsLong();
        List<Long> due = new ArrayList<>();
        boolean retryDeletes;
        boolean refresh;
        boolean transcribeAgain;
        synchronized (this) {
            for (Long userId : trailing) {
                Long last = lastUpload.get(userId);
                if (last == null || now - last >= UPLOAD_INTERVAL_NANOS) due.add(userId);
            }
            for (Long userId : due) {
                trailing.remove(userId);
                lastUpload.put(userId, now);
            }
            retryDeletes = now - lastDeleteRetry >= DELETE_RETRY_NANOS;
            if (retryDeletes) lastDeleteRetry = now;
            refresh = now - lastPresence >= PRESENCE_NANOS;
            if (refresh) lastPresence = now;
            transcribeAgain = now - lastTranscribeRetry >= TRANSCRIBE_RETRY_NANOS;
            if (transcribeAgain) lastTranscribeRetry = now;
        }
        for (Long userId : due) {
            if (store.isConsenting(userId)) upload(userId);
        }
        if (retryDeletes) retryPendingDeletes();
        if (transcribeAgain) transcribeMissing();
        if (refresh) {
            for (VoiceLearner learner : learners) learner.refresh();
            for (Long userId : store.consentingUsers()) {
                if (!registered.containsKey(userId) && store.isUsable(userId)) changed(userId);
            }
        }
    }

    public void shutdown() {
        ScheduledExecutorService running = ticker;
        if (running != null) running.shutdownNow();
        for (VoiceLearner learner : learners) learner.clearAll();
        retryPendingDeletes();
        network.shutdown();
        try {
            if (!network.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn("TTS 서버의 목소리 삭제를 끝내지 못했습니다. 다음 실행 때 다시 지웁니다: {}", store.pendingDeletes());
                network.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            network.shutdownNow();
        }
        if (trainer instanceof ExecutorService service) service.shutdownNow();
        if (asr instanceof ExecutorService service) service.shutdownNow();
    }

    void awaitNetwork() throws Exception {
        network.submit(() -> {
        }).get(10, TimeUnit.SECONDS);
    }
}
