package kr.kro.backas.command.music.slash;

import kr.kro.backas.BuildInfo;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.tts.TtsVoiceStore;
import kr.kro.backas.music.tts.VoiceCloning;
import kr.kro.backas.music.tts.VoiceSegments;
import kr.kro.backas.util.MemberUtil;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

import java.util.Locale;

public class TtsVoiceSelectSlashCommand implements SlashCommandSource {
    public static final String COMMAND_NAME = "tts-목소리변경";
    public static final String OPTION_NAME = "목소리";
    public static final String OWN = "내목소리";
    public static final String DEFAULT = "기본";

    @Override
    public String getDescription() {
        return "내 메시지를 읽을 목소리를 고릅니다 (내목소리 / 기본)";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME + " <" + OWN + "|" + DEFAULT + ">";
    }

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription())
                .addOptions(new OptionData(OptionType.STRING, OPTION_NAME, "읽을 목소리", true)
                        .addChoice(OWN, OWN)
                        .addChoice(DEFAULT, DEFAULT));
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        Member member = event.getMember();
        VoiceCloning cloning = Main.getLuffia().getMusicPlayerController().getTts().cloning();
        if (cloning == null) {
            event.replyEmbeds(MusicEmbeds.error(member,
                    "목소리를 바꿀 수 없습니다",
                    "목소리 복제 TTS 서버가 설정되지 않았습니다. config.yaml 의 tts.clone-url 을 확인해주세요.").build())
                    .setEphemeral(true).queue();
            return;
        }
        OptionMapping option = event.getOption(OPTION_NAME);
        String choice = option == null ? "" : option.getAsString();
        long userId = event.getUser().getIdLong();
        TtsVoiceStore store = cloning.store();
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(MusicEmbeds.SUCCESS)
                .setAuthor(member == null ? null : MemberUtil.getName(member))
                .setFooter(BuildInfo.VERSION);
        boolean saved;
        if (DEFAULT.equals(choice)) {
            saved = store.setPrefersOwn(userId, false);
            embed.setTitle("기본 목소리로 바꿨습니다").setDescription("내 메시지를 기본 목소리로 읽습니다.");
        } else if (OWN.equals(choice)) {
            if (!store.isConsenting(userId)) {
                event.replyEmbeds(MusicEmbeds.error(member,
                        "내 목소리를 쓸 수 없습니다",
                        "먼저 `/tts-목소리학습동의` 로 목소리 학습에 동의해주세요.").build())
                        .setEphemeral(true).queue();
                return;
            }
            saved = store.setPrefersOwn(userId, true);
            embed.setTitle("내 목소리로 바꿨습니다");
            if (store.isUsable(userId)) {
                embed.setDescription("이제 내 메시지를 학습한 내 목소리로 읽습니다.");
            } else {
                embed.setDescription(progress(store.learnedSeconds(userId)));
            }
        } else {
            event.replyEmbeds(MusicEmbeds.error(member, "목소리를 바꿀 수 없습니다",
                    "`" + OWN + "` 또는 `" + DEFAULT + "` 중에서 골라주세요.").build()).setEphemeral(true).queue();
            return;
        }
        if (!saved) embed.appendDescription(UNSAVED);
        event.replyEmbeds(embed.build()).setEphemeral(true).queue();
    }

    static final String UNSAVED = "\n\n설정 파일에 저장하지 못해 봇을 다시 켜면 원래대로 돌아갑니다.";

    static String progress(double learnedSeconds) {
        return String.format(Locale.ROOT,
                "아직 내 목소리가 충분히 학습되지 않아 그동안은 기본 목소리로 읽습니다.\n학습된 목소리: %.1f초 / %.0f초 필요 (봇과 같은 음성채널에서 이야기하면 쌓입니다)",
                Math.min(learnedSeconds, VoiceSegments.USABLE_SECONDS), VoiceSegments.USABLE_SECONDS);
    }
}
