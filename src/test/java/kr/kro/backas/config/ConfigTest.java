package kr.kro.backas.config;

import com.fasterxml.jackson.databind.node.ObjectNode;
import kr.kro.backas.music.lyrics.sync.LineAlignClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void reset() {
        Config.reset();
    }

    @Test
    void defaultsLoadWithKebabCaseKeysAndEmptySecrets() {
        LuffiaConfig config = Config.load(null);
        assertEquals("", config.discord().token());
        assertEquals(10, config.musicPlayer().defaultVolume());
        assertEquals(256, config.musicPlayer().opusBitrateKbps());
        assertTrue(config.musicPlayer().motionBanner().enabled());
        assertEquals("ffmpeg", config.musicPlayer().motionBanner().ffmpeg());
        assertEquals("webp", config.musicPlayer().motionBanner().format());
        assertEquals(9, config.musicPlayer().motionBanner().clipSeconds());
        assertEquals(3, config.musicPlayer().motionBanner().scenes());
        assertEquals(1200, config.lyrics().display().minEditIntervalMs());
        assertEquals(450, config.lyrics().lead().renderMarginMs());
        assertEquals("KR", config.sources().spotify().country());
        assertTrue(config.llm().endpoints().isEmpty());
        assertEquals("", config.llm().endpointSpec());
        assertEquals(List.of("discord.token"), Config.missingRequired(config));
    }

    @Test
    void websiteIsOffByDefaultAndNeedsAPublicAddress() {
        LuffiaConfig.Web web = Config.load(null).web();
        assertFalse(web.enabled());
        assertEquals("127.0.0.1", web.host());
        assertEquals(8090, web.port());
        assertNull(web.baseUrl());
        assertEquals("https://luffia.example", new LuffiaConfig.Web(true, "0.0.0.0", 80, " https://luffia.example// ").baseUrl());
        assertNull(new LuffiaConfig.Web(true, "0.0.0.0", 80, "luffia.example").baseUrl());
        assertNull(new LuffiaConfig.Web(true, "0.0.0.0", 80, null).baseUrl());
        assertNull(new LuffiaConfig.Web(true, "0.0.0.0", 80, "https://luffia example").baseUrl());
        assertNull(new LuffiaConfig.Web(true, "0.0.0.0", 80, "https://").baseUrl());
    }

    @Test
    void lineAlignerIsDisabledByDefault() {
        LuffiaConfig config = Config.load(null);
        assertEquals("", config.asr().aligner().url());
        assertEquals(60, config.asr().aligner().timeoutSeconds());
        assertFalse(LineAlignClient.fromConfig(config.asr().aligner()).isConfigured());
    }

    @Test
    void externalFileIsDeepMergedOverDefaults() throws Exception {
        Path external = tempDir.resolve("config.yaml");
        Files.writeString(external, String.join("\n",
                "discord:",
                "  token: abc",
                "  service-guilds: [42]",
                "music-player:",
                "  default-volume: 25",
                "llm:",
                "  endpoints:",
                "    - url: http://gpu:11434/",
                "      label: GPU",
                "      model: gemma",
                "      slots: 4",
                "  fallback:",
                "    url: http://127.0.0.1:8765",
                "    label: CPU",
                "asr:",
                "  endpoints:",
                "    - url: http://gpu:8000",
                "      label: W",
                ""));
        LuffiaConfig config = Config.load(external);
        assertEquals("abc", config.discord().token());
        assertEquals(List.of(42L), config.discord().serviceGuilds());
        assertTrue(config.isServiceGuild(42));
        assertFalse(config.isServiceGuild(43));
        assertEquals(25, config.musicPlayer().defaultVolume());
        assertEquals(0.30, config.musicPlayer().karaoke().echoSeconds(), 1e-9);
        assertEquals("http://gpu:11434/|GPU|gemma|4,http://127.0.0.1:8765|CPU||fallback", config.llm().endpointSpec());
        assertEquals("http://gpu:8000|W", config.asr().endpointSpec());
        assertTrue(config.asr().transcribe().enabled());
        assertEquals(30, config.asr().transcribe().minLetters());
        assertTrue(Config.missingRequired(config).isEmpty());
        assertTrue(Config.load(null).isServiceGuild(999));
    }

    @Test
    void legacyWhisperKeyStillFeedsAsrAndExplicitAsrWins() throws Exception {
        Path external = tempDir.resolve("config.yaml");
        Files.writeString(external, String.join("\n",
                "whisper:",
                "  endpoints:",
                "    - url: http://old:8178",
                "      label: old",
                "  retry-failed-seconds: 7",
                "  transcribe:",
                "    min-letters: 12",
                "asr:",
                "  transcribe:",
                "    min-letters: 50",
                ""));
        LuffiaConfig config = Config.load(external);
        assertEquals("http://old:8178|old", config.asr().endpointSpec());
        assertEquals(7, config.asr().retryFailedSeconds());
        assertEquals(50, config.asr().transcribe().minLetters());
        assertTrue(config.asr().autoSync().enabled());
    }

    @Test
    void legacyWhisperEnvironmentVariablesMapToAsr() {
        ObjectNode tree = Config.defaults();
        Config.applyEnvironment(tree, Map.of(
                "LUFFIA_WHISPER_RETRY_FAILED_SECONDS", "9",
                "LUFFIA_ASR_TRANSCRIBE_MIN_LETTERS", "40"));
        LuffiaConfig config = Config.convert(tree);
        assertEquals(9, config.asr().retryFailedSeconds());
        assertEquals(40, config.asr().transcribe().minLetters());
    }

    @Test
    void environmentVariablesOverrideNestedKeysAndLists() {
        ObjectNode tree = Config.defaults();
        Config.applyEnvironment(tree, Map.of(
                "LUFFIA_DISCORD_DEV_TOKEN", "dev-secret",
                "LUFFIA_DISCORD_MUSIC_BOT_TOKENS", "one, two",
                "LUFFIA_BOT_DEV", "true",
                "LUFFIA_LYRICS_LEAD_RENDER_MARGIN_MS", "600",
                "LUFFIA_UNKNOWN_KEY", "x"));
        LuffiaConfig config = Config.convert(tree);
        assertEquals("dev-secret", config.discord().devToken());
        assertEquals(List.of("one", "two"), config.discord().musicBotTokens());
        assertTrue(config.bot().dev());
        assertEquals(600, config.lyrics().lead().renderMarginMs());
        assertEquals(List.of("discord.dev-token").get(0), "discord.dev-token");
        assertFalse(Config.missingRequired(config).contains("discord.dev-token"));
    }

    @Test
    void writesTheDefaultFileOnlyWhenMissing() throws Exception {
        Path external = tempDir.resolve("fresh.yaml");
        assertTrue(Config.writeDefaultsIfMissing(external));
        assertTrue(Files.size(external) > 100);
        assertFalse(Config.writeDefaultsIfMissing(external));
    }
}
