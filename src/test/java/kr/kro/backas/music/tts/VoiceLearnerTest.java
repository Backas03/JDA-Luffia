package kr.kro.backas.music.tts;

import net.dv8tion.jda.api.audio.UserAudio;
import net.dv8tion.jda.api.entities.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceLearnerTest {
    static final int FRAME_BYTES = 960 * 2 * 2;
    static final long FRAME_NANOS = TimeUnit.MILLISECONDS.toNanos(20);

    @TempDir
    Path directory;

    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final List<VoiceLearner.Utterance> utterances = new ArrayList<>();
    private TtsVoiceStore store;
    private VoiceLearner learner;

    @BeforeEach
    void setUp() {
        store = TtsVoiceStore.open(directory);
        learner = new VoiceLearner(store, utterances::add, now::get);
    }

    static User user(long id, boolean bot) {
        return (User) Proxy.newProxyInstance(User.class.getClassLoader(), new Class<?>[]{User.class}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "getIdLong" -> id;
                    case "isBot" -> bot;
                    case "getId" -> Long.toString(id);
                    case "hashCode" -> Long.hashCode(id);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "User(" + id + ")";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private void speak(long userId, int frames) {
        for (int i = 0; i < frames; i++) {
            learner.append(userId, new byte[FRAME_BYTES]);
            now.addAndGet(FRAME_NANOS);
        }
    }

    @Test
    void receivesOnlyWhileAConsentingUserIsInTheChannel() {
        AtomicReference<Collection<Long>> members = new AtomicReference<>(List.of(1L, 2L));
        learner.watch(members::get);
        learner.refresh();
        assertFalse(learner.canReceiveUser(), "동의한 사람이 없으면 받지 않아야 합니다");
        store.consent(3);
        learner.refresh();
        assertFalse(learner.canReceiveUser(), "동의한 사람이 다른 채널에 있으면 받지 않아야 합니다");
        store.consent(2);
        learner.refresh();
        assertTrue(learner.canReceiveUser());
        members.set(List.of(1L));
        learner.refresh();
        assertFalse(learner.canReceiveUser());
    }

    @Test
    void anUtteranceEndsAfterSevenHundredMillisecondsOfSilence() {
        store.consent(1);
        long startedAt = now.get();
        speak(1, 50);
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(600));
        learner.sweep();
        assertTrue(utterances.isEmpty(), "700ms 가 지나기 전에는 이어지는 말로 봐야 합니다");
        speak(1, 25);
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(700));
        learner.sweep();
        assertEquals(1, utterances.size());
        VoiceLearner.Utterance first = utterances.get(0);
        assertEquals(75 * FRAME_BYTES, first.audio().length);
        assertEquals(startedAt, first.startedAt());
        assertSame(learner, first.source());
        assertEquals(store.epoch(1), first.epoch());
        speak(1, 10);
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(700));
        learner.sweep();
        assertEquals(2, utterances.size());
        assertEquals(10 * FRAME_BYTES, utterances.get(1).audio().length);
        assertFalse(learner.holds(1));
    }

    @Test
    void theFirstPacketAfterASweepIsKept() {
        store.consent(1);
        speak(1, 5);
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(700));
        learner.sweep();
        long resumedAt = now.get();
        learner.append(1, new byte[FRAME_BYTES]);
        assertEquals(FRAME_BYTES, learner.bufferedBytes(1));
        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(700));
        learner.sweep();
        assertEquals(resumedAt, utterances.get(1).startedAt());
    }

    @Test
    void nonConsentingUsersAndBotsLeaveNothingBehind() {
        store.consent(1);
        learner.handleUserAudio(new UserAudio(user(2, false), new short[1920]));
        learner.handleUserAudio(new UserAudio(user(1, true), new short[1920]));
        assertFalse(learner.holds(2), "동의하지 않은 사용자의 소리는 남기지 않아야 합니다");
        assertFalse(learner.holds(1), "봇의 소리는 남기지 않아야 합니다");
        learner.handleUserAudio(new UserAudio(user(1, false), new short[1920]));
        assertEquals(FRAME_BYTES, learner.bufferedBytes(1));
    }

    @Test
    void aFullBufferFinishesTheUtterance() {
        store.consent(1);
        speak(1, 12 * 50 + 3);
        assertEquals(1, utterances.size(), "12초가 차면 바로 넘겨야 합니다");
        assertEquals(VoiceLearner.MAX_BYTES, utterances.get(0).audio().length);
        assertEquals(3 * FRAME_BYTES, learner.bufferedBytes(1));
    }

    @Test
    void audioFromBeforeAWithdrawalIsNeverHandedOver() {
        store.consent(1);
        speak(1, 20);
        store.withdraw(1);
        store.consent(1);
        now.addAndGet(TimeUnit.SECONDS.toNanos(1));
        learner.sweep();
        assertTrue(utterances.isEmpty(), "동의 기간이 다른 소리는 넘기지 않아야 합니다");
    }

    @Test
    void clearingDropsBufferedAudio() {
        store.consent(1);
        store.consent(2);
        speak(1, 20);
        speak(2, 20);
        learner.clear(1);
        assertFalse(learner.holds(1));
        learner.clearAll();
        assertFalse(learner.holds(2));
        now.addAndGet(TimeUnit.SECONDS.toNanos(1));
        learner.sweep();
        assertTrue(utterances.isEmpty());
    }
}
