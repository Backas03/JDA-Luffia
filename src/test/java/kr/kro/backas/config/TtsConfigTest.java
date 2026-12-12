package kr.kro.backas.config;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsConfigTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void reset() {
        Config.reset();
    }

    @Test
    void defaultsKeepTtsOff() {
        LuffiaConfig.Tts tts = Config.convert(Config.defaults()).tts();
        assertEquals("", tts.url());
        assertFalse(tts.enabled());
        assertEquals("sohee", tts.voice());
        assertEquals("Korean", tts.language());
        assertEquals(200, tts.maxChars());
        assertEquals(5, tts.maxQueue());
        assertEquals(1.0, tts.gain(), 1e-9);
        assertEquals(0.5, tts.musicGain(), 1e-9);
        assertEquals(30, tts.timeoutSeconds());
        assertEquals("data/tts-channels.json", tts.store());
        assertEquals("", tts.cloneUrl());
        assertEquals("data/tts-voices", tts.voicesDir());
        assertFalse(tts.cloningEnabled());
    }

    @Test
    void externalFileOverridesTtsKeys() throws Exception {
        Path external = tempDir.resolve("config.yaml");
        Files.writeString(external, String.join("\n",
                "tts:",
                "  url: http://gpu:8880",
                "  music-gain: 0.3",
                "  max-chars: 120",
                ""));
        LuffiaConfig.Tts tts = Config.load(external).tts();
        assertTrue(tts.enabled());
        assertEquals("http://gpu:8880", tts.url());
        assertEquals(0.3, tts.musicGain(), 1e-9);
        assertEquals(120, tts.maxChars());
        assertEquals("sohee", tts.voice());
    }

    @Test
    void environmentVariablesOverrideTtsKeys() {
        ObjectNode tree = Config.defaults();
        Config.applyEnvironment(tree, Map.of(
                "LUFFIA_TTS_URL", "http://127.0.0.1:8880",
                "LUFFIA_TTS_MUSIC_GAIN", "0.25",
                "LUFFIA_TTS_MAX_QUEUE", "9",
                "LUFFIA_TTS_VOICE", "vivian",
                "LUFFIA_TTS_CLONE_URL", "http://127.0.0.1:8181",
                "LUFFIA_TTS_VOICES_DIR", "voices"));
        LuffiaConfig.Tts tts = Config.convert(tree).tts();
        assertEquals("http://127.0.0.1:8880", tts.url());
        assertEquals(0.25, tts.musicGain(), 1e-9);
        assertEquals(9, tts.maxQueue());
        assertEquals("vivian", tts.voice());
        assertEquals("http://127.0.0.1:8181", tts.cloneUrl());
        assertEquals("voices", tts.voicesDir());
        assertTrue(tts.cloningEnabled());
    }
}
