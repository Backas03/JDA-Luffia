package kr.kro.backas.config;

import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;

public record LuffiaConfig(Bot bot,
                           Discord discord,
                           Sources sources,
                           MusicPlayer musicPlayer,
                           Autoplay autoplay,
                           Llm llm,
                           Lyrics lyrics,
                           Asr asr,
                           Cache cache,
                           Listening listening,
                           Scheduler scheduler,
                           Logging logging,
                           Tts tts,
                           Web web) {

    public boolean isServiceGuild(long guildId) {
        List<Long> service = discord.serviceGuilds();
        return service == null || service.isEmpty() || service.contains(guildId);
    }

    public record Bot(boolean dev, String zone, String activity, String github, String license, Shutdown shutdown) {
    }

    public record Shutdown(int gracefulSeconds, int forcedSeconds, int haltAfterSeconds) {
    }

    public record Discord(String token, String devToken, List<String> musicBotTokens, List<Long> serviceGuilds) {
        public String activeToken(boolean dev) {
            return dev ? devToken : token;
        }
    }

    public record Sources(Youtube youtube, Spotify spotify) {
    }

    public record Youtube(int playlistPageCount, RemoteCipher remoteCipher, Oauth oauth, PoToken poToken) {
    }

    public record RemoteCipher(String url, String password) {
    }

    public record Oauth(boolean enabled, String refreshToken) {
    }

    public record PoToken(String url, String provider) {
    }

    public record Spotify(String clientId, String clientSecret, String refreshToken, String country, int pageLimit, String spDc,
                          String tokenEndpoint) {
    }

    public record MusicPlayer(int defaultVolume, int connectGraceSeconds, int opusBitrateKbps, Karaoke karaoke, MotionBanner motionBanner) {
    }

    public record MotionBanner(boolean enabled, String ffmpeg, String format, int clipSeconds, int scenes) {
    }

    public record Karaoke(double echoSeconds, double echoDecay, double centerGain) {
    }

    public record Autoplay(boolean enabledByDefault, int queueSize) {
    }

    public record Llm(List<Endpoint> endpoints, Fallback fallback, String modelOverride, int recheckSeconds, int translationCacheSize) {
        public String endpointSpec() {
            List<String> parts = new ArrayList<>();
            if (endpoints != null) {
                for (Endpoint endpoint : endpoints) {
                    if (endpoint.url() == null || endpoint.url().isBlank()) continue;
                    parts.add(endpoint.url().trim() + "|" + nullToEmpty(endpoint.label()) + "|" + nullToEmpty(endpoint.model()) + "|"
                            + Math.max(1, endpoint.slots()));
                }
            }
            if (fallback != null && fallback.url() != null && !fallback.url().isBlank()) {
                parts.add(fallback.url().trim() + "|" + nullToEmpty(fallback.label()) + "||fallback");
            }
            return String.join(",", parts);
        }
    }

    public record Endpoint(String url, String label, String model, int slots) {
    }

    public record Fallback(String url, String label, String startCommand, String stopCommand) {
    }

    public record Lyrics(Display display, Lead lead, RateLimit rateLimit, Prefetch prefetch) {
    }

    public record Display(long tickMs, long minEditIntervalMs, long clockEditIntervalMs, long postEditGapMs, int fullPreviewLines,
                          int cardTextBudget) {
    }

    public record Lead(long initialMs, long minMs, long maxMs, long renderMarginMs) {
    }

    public record RateLimit(int editsPerWindow, long windowMs, long editDeadlineMs, long inFlightTimeoutMs, long extrasPauseMs) {
    }

    public record Prefetch(int count, int countFast, int lookupThreads) {
    }

    public record Asr(List<AsrEndpoint> endpoints, int retryFailedSeconds, AutoSync autoSync, Convert convert, Transcribe transcribe, Aligner aligner) {
        public String endpointSpec() {
            List<String> parts = new ArrayList<>();
            if (endpoints != null) {
                for (AsrEndpoint endpoint : endpoints) {
                    if (endpoint.url() == null || endpoint.url().isBlank()) continue;
                    parts.add(endpoint.url().trim() + "|" + nullToEmpty(endpoint.label()));
                }
            }
            return String.join(",", parts);
        }
    }

    public record AsrEndpoint(String url, String label) {
    }

    public record Aligner(String url, int timeoutSeconds) {
    }

    public record AutoSync(boolean enabled, int captureSeconds, long trustLyricsWithinFineMs, long trustLyricsWithinCoarseMs, int noneRetryHours) {
    }

    public record Convert(boolean auto, int maxSeconds, int firstPassSeconds, int passStepSeconds) {
    }

    public record Transcribe(boolean enabled, int minLetters) {
    }

    public record Cache(String dir) {
    }

    public record Listening(boolean enabled, String dir) {
    }

    public record Scheduler(int lyricsThreads, Watchdog watchdog) {
    }

    public record Watchdog(long stallMs, long reportGapMs) {
    }

    public record Logging(String dir, String level, boolean console) {
        public Logging {
            dir = dir == null || dir.isBlank() ? "logs" : dir.trim();
            level = level == null || level.isBlank() ? "INFO" : level.trim();
        }
    }

    public record Tts(String url, String voice, String language, int maxChars, int maxQueue, double gain, double musicGain,
                      int timeoutSeconds, String store, String cloneUrl, String voicesDir) {
        public boolean enabled() {
            return url != null && !url.isBlank();
        }

        public boolean cloningEnabled() {
            return enabled() && cloneUrl != null && !cloneUrl.isBlank();
        }
    }

    public record Web(boolean enabled, String host, int port, String publicUrl) {
        @Nullable
        public String baseUrl() {
            String url = nullToEmpty(publicUrl);
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            if (!url.startsWith("https://") && !url.startsWith("http://")) return null;
            try {
                return new URI(url).getHost() == null ? null : url;
            } catch (URISyntaxException e) {
                return null;
            }
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
