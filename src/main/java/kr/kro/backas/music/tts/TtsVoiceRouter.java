package kr.kro.backas.music.tts;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class TtsVoiceRouter implements TtsPlayback.Synthesizer {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsVoiceRouter.class);

    private final TtsClient preset;
    @Nullable
    private final TtsClient clone;
    @Nullable
    private final VoiceCloning cloning;
    private final AtomicBoolean failing = new AtomicBoolean();

    public TtsVoiceRouter(TtsClient preset, @Nullable TtsClient clone, @Nullable VoiceCloning cloning) {
        this.preset = preset;
        this.clone = clone;
        this.cloning = cloning;
    }

    @Override
    public short[] synthesize(String text, TtsVoice voice, BooleanSupplier cancelled) throws IOException {
        if (!voice.isCloned() || clone == null || cloning == null || !cloning.mayUseOwnVoice(voice.userId())) {
            return preset.synthesize(text, cancelled);
        }
        try {
            short[] pcm = cloned(text, voice, cancelled);
            if (failing.compareAndSet(true, false)) LOGGER.info("목소리 복제 TTS 가 다시 동작합니다");
            return pcm;
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException e) {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("TTS 합성이 취소되었습니다");
            if (failing.compareAndSet(false, true)) {
                LOGGER.warn("사용자 목소리로 읽지 못해 기본 목소리로 읽습니다: {}", e.toString());
            } else {
                LOGGER.debug("사용자 목소리 합성 실패: {}", e.toString());
            }
            return preset.synthesize(text, cancelled);
        }
    }

    private short[] cloned(String text, TtsVoice voice, BooleanSupplier cancelled) throws IOException {
        try {
            return clone.synthesize(text, voice.registeredName(), cancelled);
        } catch (TtsHttpException e) {
            if (!e.isUnknownVoice()) throw e;
            if (!cloning.registerAndWait(voice.userId())) throw new IOException("복제 서버에 목소리를 다시 등록하지 못했습니다", e);
            return clone.synthesize(text, voice.registeredName(), cancelled);
        }
    }
}
