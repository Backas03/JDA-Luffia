package kr.kro.backas.music.tts;

import net.dv8tion.jda.api.audio.AudioReceiveHandler;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.managers.AudioManager;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

public final class TtsPlayback {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsPlayback.class);
    static final int MAX_FRAMES = 500;
    static final long STALL_MS = 10_000;
    static final long MAX_FRAME_AGE_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static final long OFFER_STEP_MS = 100;

    public interface Synthesizer {
        short[] synthesize(String text, TtsVoice voice, BooleanSupplier cancelled) throws IOException;
    }

    private record Request(String text, TtsVoice voice, int generation) {
    }

    private record Frame(float[] samples, long queuedAt) {
    }

    @Nullable
    private final Synthesizer synthesizer;
    private final String name;
    private final int maxQueue;
    private final float gain;
    private final LongSupplier clock;
    private final LinkedBlockingQueue<Frame> frames = new LinkedBlockingQueue<>(MAX_FRAMES);
    private final LinkedBlockingQueue<Request> pending = new LinkedBlockingQueue<>();
    private final AtomicInteger generation = new AtomicInteger();
    private volatile boolean speaking;
    @Nullable
    private volatile VoiceLearner learner;
    private Thread worker;
    private boolean failing;

    public TtsPlayback(@Nullable Synthesizer synthesizer, String name, int maxQueue, float gain) {
        this(synthesizer, name, maxQueue, gain, System::nanoTime);
    }

    TtsPlayback(@Nullable Synthesizer synthesizer, String name, int maxQueue, float gain, LongSupplier clock) {
        this.synthesizer = synthesizer;
        this.name = name;
        this.maxQueue = Math.max(1, maxQueue);
        this.gain = gain;
        this.clock = clock;
    }

    public static TtsPlayback disabled() {
        return new TtsPlayback(null, "disabled", 1, 1f);
    }

    public boolean isEnabled() {
        return synthesizer != null;
    }

    void attach(VoiceLearner learner) {
        this.learner = learner;
    }

    @Nullable
    public AudioReceiveHandler receiver() {
        return learner;
    }

    public void install(AudioManager manager) {
        VoiceLearner attached = learner;
        if (attached == null) return;
        attached.watch(() -> {
            AudioChannelUnion channel = manager.getConnectedChannel();
            if (channel == null) return List.of();
            List<Long> ids = new ArrayList<>();
            for (Member member : channel.getMembers()) {
                if (!member.getUser().isBot()) ids.add(member.getIdLong());
            }
            return ids;
        });
        manager.setReceivingHandler(attached);
    }

    public boolean speak(String text) {
        return speak(text, TtsVoice.DEFAULT);
    }

    public boolean speak(String text, TtsVoice voice) {
        if (synthesizer == null || text == null || text.isBlank()) return false;
        synchronized (pending) {
            if (pending.size() >= maxQueue) {
                LOGGER.debug("TTS 대기열({})이 가득 차 메시지를 버립니다: {}", maxQueue, name);
                return false;
            }
            pending.add(new Request(text, voice == null ? TtsVoice.DEFAULT : voice, generation.get()));
        }
        startWorker();
        return true;
    }

    @Nullable
    public float[] pollFrame() {
        Frame frame;
        while ((frame = frames.poll()) != null) {
            if (clock.getAsLong() - frame.queuedAt() <= MAX_FRAME_AGE_NANOS) return frame.samples();
        }
        return null;
    }

    public boolean isActive() {
        return speaking || !frames.isEmpty();
    }

    public void clear() {
        generation.incrementAndGet();
        synchronized (pending) {
            pending.clear();
        }
        frames.clear();
        speaking = false;
        VoiceLearner attached = learner;
        if (attached != null) attached.clearAll();
    }

    public void shutdown() {
        clear();
        synchronized (this) {
            if (worker != null) worker.interrupt();
        }
    }

    int waiting() {
        return pending.size();
    }

    private synchronized void startWorker() {
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(this::run, "tts-" + name);
        worker.setDaemon(true);
        worker.start();
    }

    private void run() {
        while (!Thread.currentThread().isInterrupted()) {
            Request request;
            try {
                request = pending.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (request.generation() != generation.get()) continue;
            try {
                play(request);
            } catch (RuntimeException e) {
                LOGGER.warn("TTS 재생 준비 중 오류가 났습니다: {}", name, e);
            } finally {
                speaking = false;
            }
        }
    }

    private void play(Request request) {
        int current = request.generation();
        BooleanSupplier cancelled = () -> generation.get() != current;
        for (String chunk : TtsText.chunks(request.text())) {
            float[] voiced;
            try {
                voiced = synthesizeChecked(chunk, request.voice(), cancelled);
            } catch (IOException e) {
                if (!cancelled.getAsBoolean()) fail(e);
                return;
            }
            if (cancelled.getAsBoolean()) return;
            if (voiced == null) continue;
            for (float[] frame : TtsAudio.voicedFrames(voiced, gain)) {
                if (!enqueue(frame, cancelled)) return;
                if (!cancelled.getAsBoolean()) speaking = true;
            }
        }
    }

    @Nullable
    private float[] synthesizeChecked(String chunk, TtsVoice voice, BooleanSupplier cancelled) throws IOException {
        TtsTake take = new TtsTake(chunk);
        for (int attempt = 1; attempt <= TtsTake.MAX_ATTEMPTS; attempt++) {
            if (cancelled.getAsBoolean()) return null;
            short[] pcm = synthesizer.synthesize(chunk, voice, cancelled);
            if (cancelled.getAsBoolean()) return null;
            recovered();
            float[] voiced = take.accept(pcm);
            if (voiced != null) return voiced;
            LOGGER.debug("TTS 결과가 무음이거나 {}초를 넘어 다시 합성합니다 ({}/{}): {}",
                    take.limitSeconds(), attempt, TtsTake.MAX_ATTEMPTS, chunk);
        }
        float[] fallback = take.fallback();
        LOGGER.info("TTS 합성을 {}번 시도했지만 정상 결과가 없어 {}: {}", TtsTake.MAX_ATTEMPTS,
                fallback == null ? "건너뜁니다" : "가장 짧은 결과를 잘라 씁니다", chunk);
        return fallback;
    }

    private boolean enqueue(float[] samples, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return false;
        Frame frame = new Frame(samples, clock.getAsLong());
        long waited = 0;
        try {
            while (!frames.offer(frame, OFFER_STEP_MS, TimeUnit.MILLISECONDS)) {
                if (cancelled.getAsBoolean()) return false;
                waited += OFFER_STEP_MS;
                if (waited >= STALL_MS) {
                    LOGGER.debug("TTS 음성을 {}ms 동안 아무도 가져가지 않아 버립니다: {}", STALL_MS, name);
                    frames.clear();
                    return false;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (cancelled.getAsBoolean()) {
            frames.clear();
            return false;
        }
        return true;
    }

    private void recovered() {
        if (!failing) return;
        failing = false;
        LOGGER.info("TTS 서버가 다시 응답합니다: {}", name);
    }

    private void fail(IOException e) {
        if (failing) {
            LOGGER.debug("TTS 합성 실패: {}", e.toString());
            return;
        }
        failing = true;
        LOGGER.warn("TTS 합성에 실패했습니다 ({}): {}", name, e.toString());
    }
}
