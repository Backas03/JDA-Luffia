package kr.kro.backas.music.audio;

import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import com.sedmelluq.discord.lavaplayer.track.playback.ImmutableAudioFrame;
import net.dv8tion.jda.api.audio.AudioNatives;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SpeechMixerTest {
    private static final int RATE = 48000;
    private static final int FRAME = SpeechMixer.FRAME_LENGTH;
    private static final double MUSIC_HZ = 440;
    private static final double SPEECH_HZ = 1500;

    private static float[] tone(int frameIndex, double hz, double amplitude) {
        float[] out = new float[FRAME];
        for (int sample = 0; sample < SpeechMixer.FRAME_SAMPLES; sample++) {
            long t = (long) frameIndex * SpeechMixer.FRAME_SAMPLES + sample;
            float value = (float) (Math.sin(2 * Math.PI * hz * t / RATE) * amplitude);
            out[sample * 2] = value;
            out[sample * 2 + 1] = value;
        }
        return out;
    }

    private static List<AudioFrame> musicFrames(MusicOpusFormat format, int count, double amplitude) {
        MusicOpusEncoder encoder = new MusicOpusEncoder(format, format.bitrate(), 10);
        try {
            List<AudioFrame> frames = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                frames.add(new ImmutableAudioFrame(i * 20L, encoder.encodeFloat(tone(i, MUSIC_HZ, amplitude), false), 100, format));
            }
            return frames;
        } finally {
            encoder.close();
        }
    }

    private static double magnitude(float[] pcm, int fromFrame, int toFrame, double hz) {
        double real = 0;
        double imaginary = 0;
        int count = 0;
        for (int frame = fromFrame; frame < toFrame; frame++) {
            for (int sample = 0; sample < SpeechMixer.FRAME_SAMPLES; sample++) {
                long t = (long) frame * SpeechMixer.FRAME_SAMPLES + sample;
                double value = pcm[(int) (t * 2)];
                double angle = 2 * Math.PI * hz * t / RATE;
                real += value * Math.cos(angle);
                imaginary += value * Math.sin(angle);
                count++;
            }
        }
        return 2 * Math.hypot(real, imaginary) / count;
    }

    @Test
    void passesThroughWhenThereIsNoSpeech() {
        SpeechMixer mixer = new SpeechMixer(0.5f, 128_000);
        assertNull(mixer.mix(null, false, null));
        assertFalse(mixer.engaged());
    }

    @Test
    void encodesSpeechAloneWhenNothingIsPlaying() {
        assumeTrue(AudioNatives.ensureOpus(), "opus-java 네이티브가 없는 플랫폼");
        MusicOpusFormat format = (MusicOpusFormat) MusicOpusFormat.discord(128);
        SpeechMixer mixer = new SpeechMixer(0.5f, format.bitrate());
        List<byte[]> packets = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            byte[] packet = mixer.mix(tone(i, SPEECH_HZ, 0.5), true, null);
            assertNotNull(packet, "음악이 없어도 음성 프레임은 보내야 합니다");
            packets.add(packet);
        }
        assertNull(mixer.mix(null, false, null), "음성이 끝나면 아무것도 보내지 않아야 합니다");
        assertFalse(mixer.engaged());
        float[] pcm = OpusTestAudio.decodePackets(format, packets);
        assertEquals(0.5, magnitude(pcm, 10, 50, SPEECH_HZ), 0.05);
    }

    @Test
    void mixesSpeechIntoMusicWithoutClipping() {
        assumeTrue(AudioNatives.ensureOpus(), "opus-java 네이티브가 없는 플랫폼");
        MusicOpusFormat format = (MusicOpusFormat) MusicOpusFormat.discord(256);
        List<AudioFrame> music = musicFrames(format, 120, 0.9);
        SpeechMixer mixer = new SpeechMixer(0.5f, format.bitrate());
        List<byte[]> packets = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            boolean speaking = i >= 20 && i < 80;
            byte[] packet = mixer.mix(speaking ? tone(i, SPEECH_HZ, 0.9) : null, speaking, music.get(i));
            if (i < 20) {
                assertNull(packet, "음성이 오기 전에는 원래 패킷을 그대로 보내야 합니다");
                packets.add(music.get(i).getData());
            } else if (packet == null) {
                assertTrue(i >= 85, "덕킹이 풀리기 전에는 계속 섞어야 합니다: " + i);
                packets.add(music.get(i).getData());
            } else {
                packets.add(packet);
            }
        }
        assertFalse(mixer.engaged(), "덕킹이 풀리면 원래 패킷 전달로 돌아가야 합니다");
        float[] pcm = OpusTestAudio.decodePackets(format, packets);
        StringBuilder bad = new StringBuilder();
        for (int i = 0; i < pcm.length; i++) if (Math.abs(pcm[i]) > 1f) bad.append(i / FRAME).append(':').append(pcm[i]).append(' ');
        assertTrue(bad.isEmpty(), "범위를 벗어난 샘플: " + bad);
        assertEquals(0.9, magnitude(pcm, 5, 18, MUSIC_HZ), 0.05, "음성 전 음악 레벨");
        double duckedMusic = magnitude(pcm, 35, 75, MUSIC_HZ);
        double speech = magnitude(pcm, 35, 75, SPEECH_HZ);
        assertTrue(duckedMusic > 0.3 && duckedMusic < 0.5, "음성 중 음악은 줄어든 채 들려야 합니다: " + duckedMusic);
        assertTrue(speech > 0.5, "음성이 들려야 합니다: " + speech);
        assertEquals(0.9, magnitude(pcm, 95, 120, MUSIC_HZ), 0.05, "음성 뒤 음악 레벨 복귀");
    }

    @Test
    void duckingRampsOverAboutOneHundredMilliseconds() {
        assumeTrue(AudioNatives.ensureOpus(), "opus-java 네이티브가 없는 플랫폼");
        MusicOpusFormat format = (MusicOpusFormat) MusicOpusFormat.discord(128);
        List<AudioFrame> music = musicFrames(format, 20, 0.3);
        SpeechMixer mixer = new SpeechMixer(0.5f, format.bitrate());
        float[] silence = new float[FRAME];
        List<Float> gains = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            mixer.mix(silence, true, music.get(i));
            gains.add(mixer.currentGain());
        }
        for (int i = 1; i < gains.size(); i++) assertTrue(gains.get(i) <= gains.get(i - 1), "줄어드는 방향이어야 합니다");
        assertTrue(gains.get(0) > 0.85f, "한 프레임 만에 확 줄면 안 됩니다: " + gains.get(0));
        assertEquals(0.5f, gains.get(4), 1e-4, "100ms 뒤에는 목표 레벨이어야 합니다");
        int releaseFrames = 0;
        for (int i = 6; i < 20 && mixer.engaged(); i++) {
            assertNotNull(mixer.mix(null, false, music.get(i)), "복귀 중에는 계속 섞어서 보내야 합니다");
            releaseFrames++;
        }
        assertEquals(5, releaseFrames, "약 100ms 에 걸쳐 원래 레벨로 돌아와야 합니다");
        assertFalse(mixer.engaged());
    }

    @Test
    void softLimiterStaysWithinFullScale() {
        assertEquals(0.5f, SpeechMixer.limit(0.5f));
        assertEquals(-0.5f, SpeechMixer.limit(-0.5f));
        assertTrue(SpeechMixer.limit(1.6f) <= SpeechMixer.CEILING && SpeechMixer.limit(1.6f) > 0.95f);
        assertTrue(SpeechMixer.limit(-5f) >= -1f);
        assertTrue(SpeechMixer.limit(0.9f) < 0.9f && SpeechMixer.limit(0.9f) > SpeechMixer.limit(0.85f));
    }

    @Test
    void failureBacksOffForThirtySecondsThenRetries() {
        assumeTrue(AudioNatives.ensureOpus(), "opus-java 네이티브가 없는 플랫폼");
        AtomicLong now = new AtomicLong(5_000_000_000L);
        SpeechMixer mixer = new SpeechMixer(0.5f, 128_000, now::get);
        assertNull(mixer.mix(new float[10], true, null), "잘못된 프레임은 실패로 처리해야 합니다");
        assertTrue(mixer.backingOff());
        assertFalse(mixer.engaged());
        assertNull(mixer.mix(tone(0, SPEECH_HZ, 0.5), true, null), "쉬는 동안에는 섞지 않아야 합니다");
        now.addAndGet(SpeechMixer.BACKOFF_NANOS - 1);
        assertTrue(mixer.backingOff());
        now.addAndGet(1);
        assertFalse(mixer.backingOff(), "30초가 지나면 다시 시도해야 합니다");
        assertNotNull(mixer.mix(tone(0, SPEECH_HZ, 0.5), true, null));
        mixer.close();
    }

    @Test
    void undecodableMusicWithoutSpeechIsLeftToPassThrough() {
        assumeTrue(AudioNatives.ensureOpus(), "opus-java 네이티브가 없는 플랫폼");
        MusicOpusFormat format = (MusicOpusFormat) MusicOpusFormat.discord(128);
        List<AudioFrame> music = musicFrames(format, 3, 0.3);
        SpeechMixer mixer = new SpeechMixer(0.5f, format.bitrate());
        assertNotNull(mixer.mix(tone(0, SPEECH_HZ, 0.5), true, music.get(0)));
        AudioFrame broken = new ImmutableAudioFrame(20, new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF}, 100, format);
        assertNull(mixer.mix(null, true, broken), "디코딩할 수 없는 음악은 원래 패킷으로 보내야 합니다");
        assertTrue(mixer.engaged());
        assertNotNull(mixer.mix(tone(2, SPEECH_HZ, 0.5), true, broken), "음성이 있으면 음성만이라도 보내야 합니다");
        mixer.close();
    }

    @Test
    void closedMixerNeverMixes() {
        assumeTrue(AudioNatives.ensureOpus(), "opus-java 네이티브가 없는 플랫폼");
        SpeechMixer mixer = new SpeechMixer(0.5f, 128_000);
        assertNotNull(mixer.mix(tone(0, SPEECH_HZ, 0.5), true, null));
        mixer.close();
        assertFalse(mixer.engaged());
        assertTrue(mixer.backingOff());
        assertNull(mixer.mix(tone(1, SPEECH_HZ, 0.5), true, null));
        mixer.close();
    }
}
