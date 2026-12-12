package kr.kro.backas.music.tts;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsPlaybackTest {
    private static final long WAIT_MS = 5_000;

    private static final class FakeSynthesizer implements TtsPlayback.Synthesizer {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1);
        volatile CountDownLatch gate = new CountDownLatch(0);
        volatile boolean failing;

        @Override
        public short[] synthesize(String text, TtsVoice voice, BooleanSupplier cancelled) throws IOException {
            calls.add(text);
            entered.countDown();
            try {
                gate.await(WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (failing) throw new IOException("서버 꺼짐");
            return TtsAudioTest.speech(0.2, text.length() * 0.1, 0.2, 0.3);
        }
    }

    private static int framesFor(String text) {
        return TtsAudio.frames(TtsAudioTest.speech(0.2, text.length() * 0.1, 0.2, 0.3), 1f).size();
    }

    private static int drain(TtsPlayback playback, int expected) throws InterruptedException {
        int count = 0;
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            float[] frame = playback.pollFrame();
            if (frame == null) {
                if (count >= expected && !playback.isActive()) break;
                Thread.sleep(5);
                continue;
            }
            assertEquals(TtsAudio.FRAME_LENGTH, frame.length);
            count++;
        }
        return count;
    }

    @Test
    void synthesizesUtterancesAndSentencesInOrder() throws Exception {
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 5, 1f);
        String first = "첫 번째 문장은 충분히 깁니다. 두 번째 문장도 충분히 깁니다.";
        String second = "다음 메시지입니다";
        assertTrue(playback.speak(first));
        assertTrue(playback.speak(second));
        int expected = framesFor("첫 번째 문장은 충분히 깁니다.") + framesFor("두 번째 문장도 충분히 깁니다.") + framesFor(second);
        assertEquals(expected, drain(playback, expected));
        assertEquals(List.of("첫 번째 문장은 충분히 깁니다.", "두 번째 문장도 충분히 깁니다.", second), synthesizer.calls);
        assertFalse(playback.isActive());
        assertNull(playback.pollFrame());
    }

    @Test
    void dropsRequestsBeyondTheQueueLimit() throws Exception {
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        synthesizer.gate = new CountDownLatch(1);
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 2, 1f);
        assertTrue(playback.speak("하나입니다"));
        assertTrue(synthesizer.entered.await(WAIT_MS, TimeUnit.MILLISECONDS));
        assertTrue(playback.speak("둘입니다"));
        assertTrue(playback.speak("셋입니다"));
        assertFalse(playback.speak("넷입니다"), "대기열이 가득 차면 버려야 합니다");
        assertEquals(2, playback.waiting());
        synthesizer.gate.countDown();
        int expected = framesFor("하나입니다") + framesFor("둘입니다") + framesFor("셋입니다");
        assertEquals(expected, drain(playback, expected));
        assertEquals(List.of("하나입니다", "둘입니다", "셋입니다"), synthesizer.calls);
    }

    @Test
    void clearDiscardsPendingAndInFlightSpeech() throws Exception {
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        synthesizer.gate = new CountDownLatch(1);
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 5, 1f);
        playback.speak("지금 합성 중인 문장");
        assertTrue(synthesizer.entered.await(WAIT_MS, TimeUnit.MILLISECONDS));
        playback.speak("기다리는 문장");
        playback.clear();
        synthesizer.gate.countDown();
        Thread.sleep(200);
        assertNull(playback.pollFrame(), "지운 뒤에는 옛 음성이 나오면 안 됩니다");
        assertFalse(playback.isActive());
        assertEquals(List.of("지금 합성 중인 문장"), synthesizer.calls);
        assertTrue(playback.speak("새 문장입니다"));
        int expected = framesFor("새 문장입니다");
        assertEquals(expected, drain(playback, expected));
    }

    @Test
    void failuresDoNotStopLaterMessages() throws Exception {
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        synthesizer.failing = true;
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 5, 1f);
        playback.speak("실패하는 문장");
        assertTrue(synthesizer.entered.await(WAIT_MS, TimeUnit.MILLISECONDS));
        Thread.sleep(100);
        assertNull(playback.pollFrame());
        synthesizer.failing = false;
        playback.speak("성공하는 문장");
        int expected = framesFor("성공하는 문장");
        assertEquals(expected, drain(playback, expected));
    }

    @Test
    void disabledPlaybackIgnoresEverything() {
        TtsPlayback playback = TtsPlayback.disabled();
        assertFalse(playback.isEnabled());
        assertFalse(playback.speak("안녕"));
        assertNull(playback.pollFrame());
        assertFalse(playback.isActive());
    }

    private static TtsPlayback.Synthesizer scripted(List<short[]> results, AtomicInteger calls) {
        return (text, voice, cancelled) -> {
            int call = calls.getAndIncrement();
            return results.get(Math.min(call, results.size() - 1));
        };
    }

    @Test
    void retriesSilentOrOverlongResultsUntilOneFits() throws Exception {
        String text = "링크 이거 봐봐";
        short[] good = TtsAudioTest.speech(0.8, 1.5, 0.8, 0.3);
        short[] silent = new short[TtsAudio.SOURCE_RATE * 2];
        short[] overlong = TtsAudioTest.speech(0.5, 22.6, 0.5, 0.3);
        AtomicInteger calls = new AtomicInteger();
        TtsPlayback playback = new TtsPlayback(scripted(List.of(silent, overlong, good), calls), "test", 5, 1f);
        assertTrue(playback.speak(text));
        int expected = TtsAudio.frames(good, 1f).size();
        assertEquals(expected, drain(playback, expected));
        assertEquals(3, calls.get(), "무음과 너무 긴 결과는 다시 합성해야 합니다");
    }

    @Test
    void alwaysOverlongResultIsCutToTheLimit() throws Exception {
        String text = "링크 이거 봐봐";
        AtomicInteger calls = new AtomicInteger();
        short[] overlong = TtsAudioTest.speech(0.5, 20, 0.5, 0.3);
        TtsPlayback playback = new TtsPlayback(scripted(List.of(overlong), calls), "test", 5, 1f);
        assertTrue(playback.speak(text));
        int limitSamples = (int) Math.round(TtsTake.limitSeconds(text) * TtsAudio.SOURCE_RATE);
        int expected = (limitSamples * 2 + TtsAudio.FRAME_SAMPLES - 1) / TtsAudio.FRAME_SAMPLES;
        assertEquals(expected, drain(playback, expected));
        assertEquals(TtsTake.MAX_ATTEMPTS, calls.get());
    }

    @Test
    void alwaysSilentChunkIsSkipped() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        TtsPlayback playback = new TtsPlayback(scripted(List.of(new short[TtsAudio.SOURCE_RATE]), calls), "test", 5, 1f);
        assertTrue(playback.speak("크크"));
        assertEquals(0, drain(playback, 0));
        Thread.sleep(200);
        assertEquals(TtsTake.MAX_ATTEMPTS, calls.get());
        assertNull(playback.pollFrame());
    }

    @Test
    void framesOlderThanFifteenSecondsAreDropped() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000_000L);
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 5, 1f, now::get);
        String text = "오래된 음성입니다";
        playback.speak(text);
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (!playback.isActive()) {
            assertTrue(System.currentTimeMillis() < deadline, "음성이 준비되어야 합니다");
            Thread.sleep(10);
        }
        Thread.sleep(200);
        now.addAndGet(TtsPlayback.MAX_FRAME_AGE_NANOS - 1);
        assertNotNull(playback.pollFrame(), "15초 안의 음성은 재생해야 합니다");
        now.addAndGet(2);
        assertNull(playback.pollFrame(), "15초가 지난 음성은 버려야 합니다");
    }

    @Test
    void requestsQueuedBeforeClearAreSkipped() throws Exception {
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        synthesizer.gate = new CountDownLatch(1);
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 5, 1f);
        playback.speak("첫 번째 메시지입니다");
        assertTrue(synthesizer.entered.await(WAIT_MS, TimeUnit.MILLISECONDS));
        playback.clear();
        playback.speak("지운 뒤 메시지입니다");
        synthesizer.gate.countDown();
        int expected = framesFor("지운 뒤 메시지입니다");
        assertEquals(expected, drain(playback, expected));
        assertEquals(List.of("첫 번째 메시지입니다", "지운 뒤 메시지입니다"), synthesizer.calls);
    }

    @Test
    void shutdownStopsTheWorker() throws Exception {
        FakeSynthesizer synthesizer = new FakeSynthesizer();
        TtsPlayback playback = new TtsPlayback(synthesizer, "test", 5, 1f);
        playback.speak("종료 전 메시지입니다");
        assertTrue(synthesizer.entered.await(WAIT_MS, TimeUnit.MILLISECONDS));
        playback.shutdown();
        Thread.sleep(200);
        assertNull(playback.pollFrame());
        assertFalse(playback.isActive());
    }

    @Test
    void passesTheChosenVoiceToTheSynthesizer() throws Exception {
        List<TtsVoice> voices = new CopyOnWriteArrayList<>();
        TtsPlayback playback = new TtsPlayback((text, voice, cancelled) -> {
            voices.add(voice);
            return TtsAudioTest.speech(0.2, 1, 0.2, 0.3);
        }, "test", 5, 1f);
        playback.speak("내 목소리로 읽어 줘", TtsVoice.cloned(42));
        playback.speak("기본 목소리로 읽어 줘");
        int expected = 2 * TtsAudio.frames(TtsAudioTest.speech(0.2, 1, 0.2, 0.3), 1f).size();
        assertEquals(expected, drain(playback, expected));
        assertEquals(List.of(TtsVoice.cloned(42), TtsVoice.DEFAULT), voices);
    }
}
