package kr.kro.backas.music.source;

import kr.kro.backas.config.Config;
import com.github.topi314.lavasrc.mirror.DefaultMirroringAudioTrackResolver;
import com.github.topi314.lavasrc.spotify.SpotifySourceManager;
import com.sedmelluq.discord.lavaplayer.player.AudioConfiguration;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.YoutubeSourceOptions;
import kr.kro.backas.config.LuffiaConfig;
import kr.kro.backas.music.audio.MusicOpusFormat;
import org.apache.http.client.config.RequestConfig;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MusicSourceRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(MusicSourceRegistry.class);

    public static final String[] SPOTIFY_MIRROR_PROVIDERS = {
            "ytsearch:\"%ISRC%\"",
            "ytmsearch:%QUERY%",
            "ytsearch:%QUERY%"
    };
    public static final String SPOTIFY_COUNTRY_CODE = Config.get().sources().spotify().country();
    public static final int SPOTIFY_PAGE_LIMIT = Config.get().sources().spotify().pageLimit();
    static final int SPOTIFY_READ_TIMEOUT_MS = 15_000;
    public static final int YOUTUBE_PLAYLIST_PAGE_COUNT = Config.get().sources().youtube().playlistPageCount();

    private final AudioPlayerManager audioPlayerManager;
    private final SourceQualities sourceQualities = new SourceQualities();
    private final boolean spotifyEnabled;
    @Nullable
    private final SpotifySourceManager spotify;

    public MusicSourceRegistry(@Nullable String spotifyClientId,
                               @Nullable String spotifyClientSecret,
                               @Nullable String spotifyRefreshToken,
                               @Nullable String spotifySpDc,
                               @Nullable String spotifyTokenEndpoint) {
        DefaultAudioPlayerManager manager = new DefaultAudioPlayerManager();
        AudioConfiguration configuration = manager.getConfiguration();
        configuration.setOpusEncodingQuality(AudioConfiguration.OPUS_QUALITY_MAX);
        configuration.setResamplingQuality(AudioConfiguration.ResamplingQuality.HIGH);
        configuration.setOutputFormat(MusicOpusFormat.discord(Config.get().musicPlayer().opusBitrateKbps()));
        configuration.setFilterHotSwapEnabled(true);

        LuffiaConfig.Youtube youtubeConfig = Config.get().sources().youtube();
        boolean oauth = oauthEnabled(youtubeConfig);
        YoutubeAudioSourceManager youtube = new YoutubeAudioSourceManager(youtubeOptions(youtubeConfig),
                QualityRecordingClients.create(sourceQualities, oauth, poTokenEnabled(youtubeConfig)));
        youtube.setPlaylistPageCount(YOUTUBE_PLAYLIST_PAGE_COUNT);
        if (oauth) useOauth(youtube, youtubeConfig);
        manager.registerSourceManager(youtube);

        this.spotify = registerSpotify(manager, sourceQualities, spotifyClientId, spotifyClientSecret, spotifyRefreshToken, spotifySpDc, spotifyTokenEndpoint);
        this.spotifyEnabled = this.spotify != null;
        this.audioPlayerManager = manager;
    }

    static YoutubeSourceOptions youtubeOptions(LuffiaConfig.Youtube config) {
        YoutubeSourceOptions options = new YoutubeSourceOptions()
                .setAllowSearch(true)
                .setAllowDirectVideoIds(true)
                .setAllowDirectPlaylistIds(true);
        LuffiaConfig.RemoteCipher cipher = config.remoteCipher();
        boolean remoteCipher = cipher != null && !isBlank(cipher.url());
        if (remoteCipher) {
            options.setRemoteCipher(cipher.url().trim(), isBlank(cipher.password()) ? null : cipher.password().trim(), "JDA-Luffia");
            LOGGER.info("유튜브 서명을 원격 cipher 서버 {} 로 풉니다.", cipher.url().trim());
        } else {
            LOGGER.info("sources.youtube.remote-cipher.url 이 비어 있어 유튜브 서명을 직접 풉니다. 풀지 못하면 AAC 만 주는 IOS 클라이언트로 재생됩니다.");
        }
        if (poTokenEnabled(config)) {
            String url = config.poToken().url().trim();
            options.setRemotePoToken(poTokenEndpoint(config.poToken()), null);
            if (remoteCipher) {
                LOGGER.info("PO 토큰을 {} 서버 {} 에서 받아 WEB_EMBEDDED, WEB 클라이언트로 Opus 를 재생합니다. 둘 다 안 되면 IOS(AAC) 로 넘어갑니다.",
                        webpo(config.poToken()) ? "webpo-generator" : "bgutil", url);
            } else {
                LOGGER.warn("PO 토큰 서버는 설정됐지만 sources.youtube.remote-cipher.url 이 비어 있어 WEB 클라이언트가 서명을 풀지 못할 수 있습니다.");
            }
        }
        return options;
    }

    static boolean poTokenEnabled(LuffiaConfig.Youtube config) {
        return config.poToken() != null && !isBlank(config.poToken().url());
    }

    /**
     * youtube-source 는 받은 주소 뒤에 {@code /generate} 를 붙여 부른다. webpo-generator 는 그 경로를 그대로 쓰고,
     * bgutil 은 {@code /get_pot} 이라 쿼리 문자열로 뒤를 흘려보낸다.
     */
    static String poTokenEndpoint(LuffiaConfig.PoToken poToken) {
        String url = poToken.url().trim();
        return webpo(poToken) ? url.replaceAll("/+$", "") : bgutilEndpoint(url);
    }

    static boolean webpo(LuffiaConfig.PoToken poToken) {
        return poToken.provider() != null && poToken.provider().trim().equalsIgnoreCase("webpo");
    }

    static String bgutilEndpoint(String url) {
        return url.trim().replaceAll("/+$", "") + "/get_pot?path=";
    }

    static boolean oauthEnabled(LuffiaConfig.Youtube config) {
        return config.oauth() != null && config.oauth().enabled();
    }

    private static void useOauth(YoutubeAudioSourceManager youtube, LuffiaConfig.Youtube config) {
        String token = isBlank(config.oauth().refreshToken()) ? null : config.oauth().refreshToken().trim();
        if (config.remoteCipher() == null || isBlank(config.remoteCipher().url())) {
            LOGGER.warn("유튜브 OAuth 를 켰지만 sources.youtube.remote-cipher.url 이 비어 있어 Tv 클라이언트도 서명을 풀지 못할 수 있습니다.");
        }
        if (!poTokenEnabled(config)) {
            LOGGER.warn("유튜브 OAuth 를 켰지만 sources.youtube.po-token.url 이 비어 있습니다. Tv 클라이언트가 SABR 만 받으면 PO 토큰 없이는 재생하지 못합니다.");
        }
        if (token == null) {
            LOGGER.info("유튜브 OAuth refresh token 이 없어 계정 연결을 시작합니다. 아래 주소에서 부계정으로 코드를 입력한 뒤, 로그에 찍히는 refresh token 을 sources.youtube.oauth.refresh-token 에 넣으세요.");
        } else {
            LOGGER.info("유튜브 OAuth 를 저장된 refresh token 으로 켭니다.");
        }
        youtube.useOauth2(token, token != null);
    }

    @Nullable
    private static SpotifySourceManager registerSpotify(AudioPlayerManager manager,
                                                        SourceQualities sourceQualities,
                                                        @Nullable String clientId,
                                                        @Nullable String clientSecret,
                                                        @Nullable String refreshToken,
                                                        @Nullable String spDc,
                                                        @Nullable String tokenEndpoint) {
        if (isBlank(clientId) || isBlank(clientSecret)) {
            LOGGER.info("config.yaml 의 sources.spotify.client-id / client-secret 이 비어 있어 스포티파이 소스를 비활성화합니다.");
            return null;
        }
        try {
            SpotifyUserTokenTracker userToken = isBlank(refreshToken)
                    ? null
                    : new SpotifyUserTokenTracker(clientId, clientSecret, refreshToken);
            SpotifySourceManager spotify = new PatchedSpotifySourceManager(
                    clientId,
                    clientSecret,
                    SPOTIFY_COUNTRY_CODE,
                    unused -> manager,
                    sourceQualities.recordingMirrors(new DefaultMirroringAudioTrackResolver(SPOTIFY_MIRROR_PROVIDERS)),
                    userToken,
                    isBlank(spDc) ? null : spDc.trim(),
                    isBlank(tokenEndpoint) ? null : tokenEndpoint.trim()
            );
            spotify.configureRequests(MusicSourceRegistry::spotifyRequestConfig);
            spotify.setResolveArtistsInSearch(false);
            spotify.setPlaylistPageLimit(SPOTIFY_PAGE_LIMIT);
            spotify.setAlbumPageLimit(SPOTIFY_PAGE_LIMIT);
            manager.registerSourceManager(spotify);
            LOGGER.info("스포티파이 소스 등록 완료 (country={}, playlist={}, lyrics={})", SPOTIFY_COUNTRY_CODE, userToken != null, !isBlank(spDc));
            return spotify;
        } catch (RuntimeException e) {
            LOGGER.warn("스포티파이 소스 등록에 실패했습니다. 유튜브만 사용합니다.", e);
            return null;
        }
    }

    static RequestConfig spotifyRequestConfig(RequestConfig config) {
        return RequestConfig.copy(config).setSocketTimeout(SPOTIFY_READ_TIMEOUT_MS).build();
    }

    private static boolean isBlank(@Nullable String s) {
        return s == null || s.isBlank();
    }

    @Nullable
    public SpotifySourceManager getSpotify() {
        return spotify;
    }

    public SourceQualities getSourceQualities() {
        return sourceQualities;
    }

    public AudioPlayerManager getAudioPlayerManager() {
        return audioPlayerManager;
    }

    public boolean isSpotifyEnabled() {
        return spotifyEnabled;
    }

    public void shutdown() {
        audioPlayerManager.shutdown();
    }
}
