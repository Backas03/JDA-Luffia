package kr.kro.backas.command.music.slash;

import kr.kro.backas.BuildInfo;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.MusicPlayerController;
import kr.kro.backas.music.ai.AiGuard;
import kr.kro.backas.music.llm.LlmScheduler;
import kr.kro.backas.music.lyrics.TranslationClient;
import kr.kro.backas.util.OwnerUtil;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AiAdminSlashCommand implements SlashCommandSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiAdminSlashCommand.class);
    public static final String COMMAND_NAME = "ai관리";
    public static final String ACTION_ARGUMENT = "동작";
    private static final String ENABLE = "켜기";
    private static final String DISABLE = "끄기";
    private static final String STATUS = "상태";
    private static final String DEBUG_ENABLE = "디버그 켜기";
    private static final String DEBUG_DISABLE = "디버그 끄기";
    private static final String LYRICS_TEST = "테스트모드 가사생성";

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription())
                .addOptions(new OptionData(OptionType.STRING, ACTION_ARGUMENT, "켜기, 끄기, 상태, 디버그 켜기, 디버그 끄기, 테스트모드 가사생성", true)
                        .addChoice(ENABLE, ENABLE)
                        .addChoice(DISABLE, DISABLE)
                        .addChoice(STATUS, STATUS)
                        .addChoice(DEBUG_ENABLE, DEBUG_ENABLE)
                        .addChoice(DEBUG_DISABLE, DEBUG_DISABLE)
                        .addChoice(LYRICS_TEST, LYRICS_TEST));
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        if (!OwnerUtil.isOwner(event.getUser())) {
            event.replyEmbeds(MusicEmbeds.error(event.getMember(),
                    "사용할 수 없는 명령어입니다.",
                    "봇 제작자만 AI 기능을 켜고 끌 수 있습니다.").build()).setEphemeral(true).queue();
            return;
        }
        MusicPlayerController controller = Main.getLuffia().getMusicPlayerController();
        AiGuard guard = controller.getAiGuard();
        OptionMapping option = event.getOption(ACTION_ARGUMENT);
        String action = option == null ? STATUS : option.getAsString();
        if (LYRICS_TEST.equals(action)) {
            toggleLyricsTest(event, controller);
            return;
        }
        switch (action) {
            case ENABLE -> guard.setEnabled(true);
            case DISABLE -> guard.setEnabled(false);
            case DEBUG_ENABLE -> guard.setDebug(true);
            case DEBUG_DISABLE -> guard.setDebug(false);
            default -> {
            }
        }
        if (!STATUS.equals(action)) {
            LOGGER.info("ai {}, debug display {} by {}", guard.isEnabled() ? "enabled" : "disabled",
                    guard.isDebug() ? "on" : "off", event.getUser().getId());
        }
        TranslationClient translator = controller.getTranslationClient();
        EmbedBuilder builder = new EmbedBuilder()
                .setColor(guard.isEnabled() ? MusicEmbeds.SUCCESS : MusicEmbeds.ERROR)
                .setTitle("AI 기능: " + (guard.isEnabled() ? "켜짐" : "꺼짐"))
                .addField("사용 제한", "사용자별 " + AiGuard.USER_COOLDOWN_MS / 1000 + "초, 서버별 시간당 "
                        + AiGuard.GUILD_HOURLY_LIMIT + "회, 대기열 " + AiGuard.MAX_QUEUE + "곡, AI 셔플 GPU당 "
                        + AiGuard.SHUFFLE_TRACKS_PER_GPU + "곡 (지금 최대 "
                        + AiGuard.maxShuffleTracks(translator.liveGpus().size()) + "곡)", false)
                .addField("지금", translator.computeSummary(), false);
        for (LlmScheduler.EndpointStatus status : translator.scheduler().snapshot()) {
            builder.addField(status.label() + (status.fallback() ? " (CPU 예비)" : ""), describe(status), false);
        }
        builder.addField("디버그 표시", guard.isDebug() ? "켜짐 (가사 하단에 GPU, token/s, 진행률 표시)" : "꺼짐", false);
        builder.addField("가사 생성 테스트", lyricsTestBots(controller), false);
        event.replyEmbeds(builder.setFooter(BuildInfo.VERSION).build()).setEphemeral(true).queue();
    }

    private static void toggleLyricsTest(SlashCommandInteractionEvent event, MusicPlayerController controller) {
        Member member = event.getMember();
        GuildVoiceState state = member == null ? null : member.getVoiceState();
        if (state == null || !(state.getChannel() instanceof VoiceChannel channel)) {
            event.replyEmbeds(MusicEmbeds.error(member,
                    "음성 채널에서만 사용할 수 있습니다.",
                    "노래봇과 같은 음성 채널에 들어간 뒤 사용해 주세요.").build()).setEphemeral(true).queue();
            return;
        }
        MusicPlayerClient client = controller.findFromVoiceChannel(channel);
        if (client == null) {
            event.replyEmbeds(MusicEmbeds.error(member,
                    "같은 음성 채널에 노래봇이 없습니다.",
                    "노래를 재생 중인 음성 채널에서 사용해 주세요.").build()).setEphemeral(true).queue();
            return;
        }
        boolean testing = !client.isLyricsTestMode();
        client.setLyricsTestMode(testing);
        String bot = client.getMusicBot().getSelfUser().getName();
        LOGGER.info("lyrics test mode {} for {} in {} by {}", testing ? "on" : "off", bot, channel.getId(), event.getUser().getId());
        event.replyEmbeds(new EmbedBuilder()
                .setColor(testing ? MusicEmbeds.SUCCESS : MusicEmbeds.ERROR)
                .setTitle("가사 생성 테스트 모드: " + (testing ? "켜짐" : "꺼짐"))
                .setDescription(testing
                        ? bot + " 의 가사 표시에 원본 가사와 AI 생성 가사를 함께 띄우고 CER 을 표시합니다.\n"
                        + "틀린 글자는 __**굵은 밑줄**__, 빠진 글자는 ~~취소선~~ 으로 나옵니다."
                        : bot + " 의 가사 표시를 원래대로 되돌렸습니다.")
                .setFooter(BuildInfo.VERSION).build()).setEphemeral(true).queue();
    }

    private static String lyricsTestBots(MusicPlayerController controller) {
        StringBuilder bots = new StringBuilder();
        for (MusicPlayerClient client : controller.getRegisteredClients()) {
            if (!client.isLyricsTestMode()) continue;
            if (!bots.isEmpty()) bots.append(", ");
            bots.append(client.getMusicBot().getSelfUser().getName());
        }
        return bots.isEmpty() ? "꺼짐" : "켜짐 (" + bots + ")";
    }

    private static String describe(LlmScheduler.EndpointStatus status) {
        StringBuilder text = new StringBuilder()
                .append(status.available() ? "정상" : "연결 안 됨")
                .append(" | 모델 ").append(status.modelName().isBlank() ? "-" : status.modelName())
                .append(" | 사용 중 ").append(status.inUse()).append("/").append(status.slots())
                .append(" | 현재 ").append(Math.round(status.currentTokensPerSecond())).append(" token/s\n동시 세션별 속도: ");
        for (int i = 0; i < status.speeds().length; i++) {
            if (i > 0) text.append(" · ");
            text.append(i + 1).append("개 ").append(Math.round(status.speeds()[i])).append(" token/s");
            if (!status.measured()[i]) text.append("(추정)");
        }
        return text.toString();
    }

    @Override
    public String getDescription() {
        return "AI 기능을 켜거나 끄고 상태와 디버그 표시를 관리합니다 (봇 제작자 전용)";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME + " <" + ACTION_ARGUMENT + ">";
    }
}
