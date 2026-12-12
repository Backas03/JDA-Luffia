package kr.kro.backas.music.tts;

import net.dv8tion.jda.api.audio.AudioReceiveHandler;
import net.dv8tion.jda.api.audio.UserAudio;
import net.dv8tion.jda.api.entities.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

public final class VoiceLearner implements AudioReceiveHandler {
    static final long GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(700);
    static final int BYTES_PER_SECOND = 48000 * 2 * 2;
    static final int MAX_BYTES = 12 * BYTES_PER_SECOND;

    public record Utterance(VoiceLearner source, long userId, long epoch, long startedAt, long endedAt, byte[] audio) {
    }

    public interface Sink {
        void utterance(Utterance utterance);
    }

    private static final class Buffer {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(BYTES_PER_SECOND);
        final long epoch;
        long startedAt;
        long lastAt;
        boolean removed;

        Buffer(long epoch, long now) {
            this.epoch = epoch;
            this.startedAt = now;
            this.lastAt = now;
        }
    }

    private final TtsVoiceStore store;
    private final Sink sink;
    private final LongSupplier clock;
    private final Map<Long, Buffer> buffers = new ConcurrentHashMap<>();
    @Nullable
    private volatile Supplier<Collection<Long>> listeners;
    private volatile boolean listening;

    VoiceLearner(TtsVoiceStore store, Sink sink, LongSupplier clock) {
        this.store = store;
        this.sink = sink;
        this.clock = clock;
    }

    void watch(Supplier<Collection<Long>> listeners) {
        this.listeners = listeners;
    }

    void refresh() {
        Supplier<Collection<Long>> present = listeners;
        if (present == null) {
            listening = store.hasConsenting();
            return;
        }
        boolean any = false;
        if (store.hasConsenting()) {
            for (Long userId : present.get()) {
                if (store.isConsenting(userId)) {
                    any = true;
                    break;
                }
            }
        }
        listening = any;
    }

    @Override
    public boolean canReceiveUser() {
        return listening;
    }

    @Override
    public void handleUserAudio(@NotNull UserAudio userAudio) {
        User user = userAudio.getUser();
        if (user.isBot() || !store.isConsenting(user.getIdLong())) return;
        append(user.getIdLong(), userAudio.getAudioData(1.0));
    }

    void append(long userId, byte[] data) {
        long epoch = store.epoch(userId);
        if (epoch == 0) return;
        Utterance finished = null;
        while (true) {
            long now = clock.getAsLong();
            Buffer buffer = buffers.computeIfAbsent(userId, id -> new Buffer(epoch, now));
            synchronized (buffer) {
                if (buffer.removed) continue;
                if (buffer.bytes.size() == 0) buffer.startedAt = now;
                buffer.bytes.write(data, 0, data.length);
                buffer.lastAt = now;
                if (buffer.bytes.size() >= MAX_BYTES) {
                    finished = new Utterance(this, userId, buffer.epoch, buffer.startedAt, now, buffer.bytes.toByteArray());
                    buffer.bytes.reset();
                }
            }
            break;
        }
        if (finished != null) sink.utterance(finished);
    }

    void sweep() {
        long now = clock.getAsLong();
        Iterator<Map.Entry<Long, Buffer>> entries = buffers.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Long, Buffer> entry = entries.next();
            Buffer buffer = entry.getValue();
            Utterance finished;
            synchronized (buffer) {
                if (now - buffer.lastAt < GAP_NANOS) continue;
                buffer.removed = true;
                entries.remove();
                if (buffer.bytes.size() == 0) continue;
                finished = new Utterance(this, entry.getKey(), buffer.epoch, buffer.startedAt, buffer.lastAt, buffer.bytes.toByteArray());
                buffer.bytes.reset();
            }
            if (store.epoch(entry.getKey()) == finished.epoch()) sink.utterance(finished);
        }
    }

    public void clear(long userId) {
        Buffer buffer = buffers.remove(userId);
        if (buffer == null) return;
        synchronized (buffer) {
            buffer.removed = true;
            buffer.bytes.reset();
        }
    }

    public void clearAll() {
        for (Long userId : buffers.keySet()) clear(userId);
    }

    int bufferedBytes(long userId) {
        Buffer buffer = buffers.get(userId);
        if (buffer == null) return 0;
        synchronized (buffer) {
            return buffer.bytes.size();
        }
    }

    boolean holds(long userId) {
        return buffers.containsKey(userId);
    }
}
