package kr.kro.backas.music.audio;

import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import com.sedmelluq.discord.lavaplayer.player.AudioConfiguration;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import com.sun.jna.ptr.PointerByReference;
import kr.kro.backas.config.Config;
import kr.kro.backas.config.LuffiaConfig;
import net.dv8tion.jda.api.audio.AudioNatives;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tomp2p.opuswrapper.Opus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

public final class SpeechMixer {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpeechMixer.class);
    public static final int CHANNELS = 2;
    public static final int FRAME_SAMPLES = 960;
    public static final int FRAME_LENGTH = FRAME_SAMPLES * CHANNELS;
    static final int RAMP_SAMPLES = 4800;
    static final float KNEE = 0.8f;
    static final float CEILING = 0.97f;
    private static final int FALLBACK_BITRATE = Opus.OPUS_AUTO;
    static final long BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(30);

    private final float musicGain;
    private final int bitrate;
    private final LongSupplier clock;
    private final float[] music = new float[FRAME_LENGTH];
    private final float[] mixed = new float[FRAME_LENGTH];
    private FloatBuffer decoded;
    private PointerByReference decoder;
    private MusicOpusEncoder encoder;
    private boolean engaged;
    private boolean firstPacket;
    private boolean decoderInSync;
    private boolean failing;
    private boolean backingOff;
    private long retryAt;
    private boolean closed;
    private int ramp;

    public SpeechMixer(float musicGain, int bitrate) {
        this(musicGain, bitrate, System::nanoTime);
    }

    SpeechMixer(float musicGain, int bitrate, LongSupplier clock) {
        this.musicGain = Math.max(0f, Math.min(1f, musicGain));
        this.bitrate = bitrate;
        this.clock = clock;
    }

    public static SpeechMixer fromConfig() {
        LuffiaConfig config = Config.get();
        float musicGain = config.tts() == null ? 0.5f : (float) config.tts().musicGain();
        return new SpeechMixer(musicGain, bitrateFor(config.musicPlayer().opusBitrateKbps()));
    }

    static int bitrateFor(int kbps) {
        if (MusicOpusFormat.discord(kbps) instanceof MusicOpusFormat format) return format.bitrate();
        return FALLBACK_BITRATE;
    }

    public static boolean available() {
        try {
            return AudioNatives.ensureOpus();
        } catch (Throwable e) {
            LOGGER.debug("opus 네이티브 확인 실패", e);
            return false;
        }
    }

    public boolean engaged() {
        return engaged;
    }

    public boolean backingOff() {
        if (closed) return true;
        if (!backingOff) return false;
        if (clock.getAsLong() - retryAt < 0) return true;
        backingOff = false;
        return false;
    }

    float currentGain() {
        return gainAt(ramp);
    }

    private float gainAt(int position) {
        return 1f - (1f - musicGain) * position / RAMP_SAMPLES;
    }

    @Nullable
    public synchronized byte[] mix(@Nullable float[] speech, boolean speaking, @Nullable AudioFrame musicFrame) {
        if (backingOff() || (!engaged && speech == null)) return null;
        if (speech == null && musicFrame == null) {
            finish();
            return null;
        }
        try {
            if (!engaged) begin();
            boolean hasMusic = musicFrame != null && decode(musicFrame);
            if (musicFrame == null) decoderInSync = false;
            if (musicFrame != null && !hasMusic && speech == null) return null;
            boolean ducking = speaking || speech != null;
            for (int sample = 0; sample < FRAME_SAMPLES; sample++) {
                if (ducking) ramp = Math.min(RAMP_SAMPLES, ramp + 1);
                else ramp = Math.max(0, ramp - 1);
                float gain = gainAt(ramp);
                for (int channel = 0; channel < CHANNELS; channel++) {
                    int index = sample * CHANNELS + channel;
                    float value = hasMusic ? music[index] * gain : 0f;
                    if (speech != null) value += speech[index];
                    mixed[index] = limit(value);
                }
            }
            byte[] packet = encoder.encodeFloat(mixed, firstPacket);
            firstPacket = false;
            if (!ducking && ramp == 0) finish();
            failing = false;
            return packet;
        } catch (Throwable e) {
            backingOff = true;
            retryAt = clock.getAsLong() + BACKOFF_NANOS;
            if (!failing) {
                failing = true;
                LOGGER.warn("TTS 음성을 섞지 못해 {}초 동안 TTS 음성을 건너뜁니다. 음악은 그대로 보냅니다.",
                        TimeUnit.NANOSECONDS.toSeconds(BACKOFF_NANOS), e);
            }
            finish();
            return null;
        }
    }

    public synchronized void close() {
        if (closed) return;
        closed = true;
        finish();
        if (decoder != null) {
            Opus.INSTANCE.opus_decoder_destroy(decoder);
            decoder = null;
        }
    }

    static float limit(float value) {
        float magnitude = Math.abs(value);
        if (magnitude <= KNEE) return value;
        float room = CEILING - KNEE;
        float shaped = KNEE + room * (float) Math.tanh((magnitude - KNEE) / room);
        return Math.copySign(Math.min(shaped, CEILING), value);
    }

    private void begin() {
        if (decoder == null) {
            IntBuffer error = IntBuffer.allocate(1);
            PointerByReference created = Opus.INSTANCE.opus_decoder_create(48000, CHANNELS, error);
            if (error.get(0) != Opus.OPUS_OK || created == null) {
                throw new IllegalStateException("opus 디코더를 만들 수 없습니다: " + Opus.INSTANCE.opus_strerror(error.get(0)));
            }
            decoder = created;
            decoded = ByteBuffer.allocateDirect(FRAME_LENGTH * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        encoder = new MusicOpusEncoder(StandardAudioDataFormats.DISCORD_OPUS, bitrate, AudioConfiguration.OPUS_QUALITY_MAX);
        decoderInSync = false;
        ramp = 0;
        firstPacket = true;
        engaged = true;
    }

    private boolean decode(AudioFrame frame) {
        if (!decoderInSync) Opus.INSTANCE.opus_decoder_ctl(decoder, Opus.OPUS_RESET_STATE);
        int samples = Opus.INSTANCE.opus_decode_float(decoder, frame.getData(), frame.getDataLength(), decoded, FRAME_SAMPLES, 0);
        decoderInSync = samples == FRAME_SAMPLES;
        if (!decoderInSync) return false;
        decoded.get(0, music, 0, FRAME_LENGTH);
        return true;
    }

    private void finish() {
        engaged = false;
        decoderInSync = false;
        ramp = 0;
        if (encoder != null) {
            encoder.close();
            encoder = null;
        }
    }
}
