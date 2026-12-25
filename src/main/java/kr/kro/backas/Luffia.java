package kr.kro.backas;

import kr.kro.backas.config.Config;
import org.slf4j.LoggerFactory;
import kr.kro.backas.command.HelpCommand;
import kr.kro.backas.command.api.CommandManager;
import kr.kro.backas.command.maplestory.MapleUserInfoCommand;
import kr.kro.backas.command.music.HelpSlashCommand;
import kr.kro.backas.command.music.slash.*;
import kr.kro.backas.music.CardIcons;
import kr.kro.backas.music.MusicListener;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.MusicPlayerController;
import kr.kro.backas.music.source.MusicSourceRegistry;
import kr.kro.backas.music.tts.TtsMessageListener;
import kr.kro.backas.config.LuffiaConfig;
import kr.kro.backas.web.PlayerLiveSource;
import kr.kro.backas.web.WebServer;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Map;

public class Luffia {

    private final JDA discordAPI;
    private final CommandManager commandManager;
    private final MusicPlayerController musicPlayerController;
    @Nullable
    private final WebServer webServer;

    public Luffia(JDA discordAPI) throws IOException, InterruptedException {
        this.discordAPI = discordAPI;

        this.commandManager = new CommandManager("!", this);

        this.commandManager.registerSlashCommand(new PlaySlashCommand());
        this.commandManager.registerSlashCommand(new QueueSlashCommand());
        this.commandManager.registerSlashCommand(new QuitSlashCommand());
        this.commandManager.registerSlashCommand(new SetRepeatModeSlashCommand());
        this.commandManager.registerSlashCommand(new PlaySpeedSlashCommand());
        this.commandManager.registerSlashCommand(new VolumeSlashCommand());
        this.commandManager.registerSlashCommand(new LyricsSlashCommand());
        this.commandManager.registerSlashCommand(new PauseOrResumeSlashCommand());
        this.commandManager.registerSlashCommand(new SkipSlashCommand());
        this.commandManager.registerSlashCommand(new ShuffleSlashCommand());
        this.commandManager.registerSlashCommand(new AiShuffleSlashCommand());
        this.commandManager.registerSlashCommand(new AiForYouSlashCommand());
        this.commandManager.registerSlashCommand(new AiAdminSlashCommand());
        this.commandManager.registerSlashCommand(new EqualizerSlashCommand());
        this.commandManager.registerSlashCommand(new KaraokeModeSlashCommand());
        this.commandManager.registerSlashCommand(new PronunciationSlashCommand());
        this.commandManager.registerSlashCommand(new ListeningSlashCommand());
        ListeningSummarySlashCommand listeningSummary = new ListeningSummarySlashCommand();
        this.commandManager.registerSlashCommand(listeningSummary);
        this.discordAPI.addEventListener(listeningSummary);
        this.commandManager.registerSlashCommand(new TtsChannelSlashCommand());
        this.commandManager.registerSlashCommand(new TtsVoiceConsentSlashCommand());
        this.commandManager.registerSlashCommand(new TtsVoiceSelectSlashCommand());
        this.commandManager.registerSlashCommand(new HelpSlashCommand());
        this.commandManager.commitSlashCommands();

        this.commandManager.registerCommand("도움말", new HelpCommand());

        //this.commandManager.registerCommand("재생", new PlayCommand());
        //this.commandManager.registerCommand("나가기", new QuitCommand());
        //this.commandManager.registerCommand("스킵", new SkipCommand());
        //this.commandManager.registerCommand("일시정지", new PauseCommand());
        //this.commandManager.registerCommand("일시정지해제", new ResumeCommand());

        this.commandManager.registerCommand("메이플정보", new MapleUserInfoCommand());

        LuffiaConfig config = Config.get();
        String translatorUrl = config.llm().endpointSpec();
        LoggerFactory.getLogger(Luffia.class).info("번역/AI 서버 주소: {}", translatorUrl);
        LuffiaConfig.Spotify spotify = config.sources().spotify();
        this.musicPlayerController = new MusicPlayerController(
                new MusicSourceRegistry(spotify.clientId(), spotify.clientSecret(), spotify.refreshToken(), spotify.spDc(), spotify.tokenEndpoint()),
                translatorUrl,
                config.asr().endpointSpec());
        this.musicPlayerController.register(discordAPI);
        CardIcons.install(discordAPI);
        for (String token : config.discord().musicBotTokens()) {
            if (token == null || token.isBlank()) continue;
            try {
                this.musicPlayerController.register(token);
            } catch (Exception e) {
                LoggerFactory.getLogger(Luffia.class).warn("추가 노래봇 로그인 실패, 건너뜁니다: {}", e.toString());
            }
        }
        discordAPI.addEventListener(this.musicPlayerController);
        discordAPI.addEventListener(this.musicPlayerController.getLyricsExpansions());
        discordAPI.addEventListener(this.musicPlayerController.getLyricsConversions());
        if (this.musicPlayerController.getTts().isEnabled()) {
            discordAPI.addEventListener(new TtsMessageListener(this.musicPlayerController));
        }

        this.webServer = startWeb(config.web());
        this.discordAPI.addEventListener(new MusicListener());
        this.discordAPI.getPresence().setActivity(Activity.playing("/도움말 또는 !도움말  명령어로 기능 확인"));
    }

    @Nullable
    private WebServer startWeb(@Nullable LuffiaConfig.Web web) {
        if (web == null || !web.enabled()) return null;
        String base = web.baseUrl();
        try {
            WebServer server = new WebServer(web.host(), web.port(), new PlayerLiveSource(musicPlayerController::getRegisteredClients),
                    Map.of("base", base == null ? "" : base, "version", BuildInfo.VERSION));
            LoggerFactory.getLogger(Luffia.class).info("웹 서버 시작: http://{}:{} (공개 주소: {})", web.host(), server.port(), base);
            if (base == null) {
                LoggerFactory.getLogger(Luffia.class).warn("config.yaml 의 web.public-url 이 비어 있거나 http(s):// 로 시작하지 않아 조작판에 웹 조작판 버튼을 넣지 않습니다.");
            }
            return server;
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(Luffia.class).error("웹 서버를 시작하지 못해 웹사이트 없이 계속합니다 ({}:{})", web.host(), web.port(), e);
            return null;
        }
    }

    @Nullable
    public String getSiteUrl() {
        return webServer == null ? null : Config.get().web().baseUrl();
    }

    @Nullable
    public String liveUrl(MusicPlayerClient client, Member member, IReplyCallback interaction) {
        String site = getSiteUrl();
        return site == null ? null : site + "/live/" + client.livePasses().issue(member.getIdLong(), interaction).token();
    }

    public void stopWeb() {
        if (webServer != null) webServer.close();
    }

    public JDA getDiscordAPI() {
        return discordAPI;
    }

    public CommandManager getCommandManager() {
        return commandManager;
    }

    public MusicPlayerController getMusicPlayerController() {
        return musicPlayerController;
    }
}
