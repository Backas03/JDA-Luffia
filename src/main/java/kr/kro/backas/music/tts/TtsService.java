package kr.kro.backas.music.tts;

import kr.kro.backas.config.LuffiaConfig;
import kr.kro.backas.music.audio.SpeechMixer;
import kr.kro.backas.music.lyrics.sync.AsrClient;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Duration;

public final class TtsService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsService.class);
    static final String DEFAULT_STORE = "data/tts-channels.json";
    static final String DEFAULT_VOICES_DIR = "data/tts-voices";

    @Nullable
    private final TtsPlayback.Synthesizer client;
    @Nullable
    private final VoiceCloning cloning;
    @Nullable
    private final TtsChannelStore store;
    private final int maxChars;
    private final int maxQueue;
    private final float gain;

    private TtsService(@Nullable TtsPlayback.Synthesizer client, @Nullable VoiceCloning cloning, @Nullable TtsChannelStore store,
                       int maxChars, int maxQueue, float gain) {
        this.client = client;
        this.cloning = cloning;
        this.store = store;
        this.maxChars = maxChars;
        this.maxQueue = maxQueue;
        this.gain = gain;
    }

    public static TtsService fromConfig(@Nullable LuffiaConfig.Tts config, @Nullable AsrClient asr) {
        if (config == null || !config.enabled()) {
            LOGGER.info("config.yaml 의 tts.url 이 비어 있어 TTS 를 비활성화합니다.");
            return disabled();
        }
        if (!SpeechMixer.available()) {
            LOGGER.warn("opus 네이티브를 불러오지 못해 TTS 를 비활성화합니다. 음악 재생은 그대로 동작합니다.");
            return disabled();
        }
        Duration timeout = Duration.ofSeconds(Math.max(1, config.timeoutSeconds()));
        TtsClient preset = new TtsClient(config.url(), config.voice(), config.language(), timeout);
        TtsClient clone = null;
        VoiceCloning cloning = null;
        if (config.cloningEnabled()) {
            clone = new TtsClient(config.cloneUrl(), config.voice(), config.language(), timeout);
            VoiceCloning.Transcriber transcriber = asr != null && asr.isConfigured()
                    ? (wav, language) -> VoiceTranscripts.text(asr.transcribeDetailed(wav, language, null))
                    : null;
            cloning = VoiceCloning.start(TtsVoiceStore.open(voicesDir(config.voicesDir())), clone,
                    transcriber, VoiceTranscripts.language(config.language()));
            LOGGER.info("목소리 복제 TTS 서버: {} (받아쓰기 {})", config.cloneUrl().trim(), transcriber != null ? "사용" : "없음");
        }
        TtsChannelStore store = TtsChannelStore.open(storePath(config.store()));
        LOGGER.info("TTS 서버: {} (목소리 {})", config.url().trim(), config.voice());
        return new TtsService(new TtsVoiceRouter(preset, clone, cloning), cloning, store,
                Math.max(1, config.maxChars()), Math.max(1, config.maxQueue()), (float) config.gain());
    }

    static Path storePath(@Nullable String configured) {
        return Path.of(configured == null || configured.isBlank() ? DEFAULT_STORE : configured.trim());
    }

    static Path voicesDir(@Nullable String configured) {
        return Path.of(configured == null || configured.isBlank() ? DEFAULT_VOICES_DIR : configured.trim());
    }

    public static TtsService disabled() {
        return new TtsService(null, null, null, 1, 1, 1f);
    }

    public boolean isEnabled() {
        return client != null && store != null;
    }

    public TtsPlayback newPlayback(String name) {
        if (client == null) return TtsPlayback.disabled();
        TtsPlayback playback = new TtsPlayback(client, name, maxQueue, gain);
        if (cloning != null) playback.attach(cloning.newLearner());
        return playback;
    }

    @Nullable
    public VoiceCloning cloning() {
        return cloning;
    }

    public void shutdown() {
        if (cloning != null) cloning.shutdown();
    }

    public TtsVoice voiceFor(long userId) {
        if (cloning == null) return TtsVoice.DEFAULT;
        TtsVoiceStore voices = cloning.store();
        return TtsVoice.choose(userId, true, voices.isConsenting(userId), voices.prefersOwn(userId), voices.isUsable(userId));
    }

    @Nullable
    public TtsChannelStore store() {
        return store;
    }

    public int maxChars() {
        return maxChars;
    }
}
