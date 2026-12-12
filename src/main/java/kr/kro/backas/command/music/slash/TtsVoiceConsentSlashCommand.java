package kr.kro.backas.command.music.slash;

import kr.kro.backas.BuildInfo;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.tts.VoiceCloning;
import kr.kro.backas.util.MemberUtil;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

public class TtsVoiceConsentSlashCommand implements SlashCommandSource {
    public static final String COMMAND_NAME = "tts-목소리학습동의";

    @Override
    public String getDescription() {
        return "음성채널에서 내 목소리를 학습해 내 메시지를 내 목소리로 읽도록 동의합니다 (다시 쓰면 철회·삭제)";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME;
    }

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription());
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        Member member = event.getMember();
        VoiceCloning cloning = Main.getLuffia().getMusicPlayerController().getTts().cloning();
        if (cloning == null) {
            event.replyEmbeds(MusicEmbeds.error(member,
                    "목소리 학습을 설정할 수 없습니다",
                    "목소리 복제 TTS 서버가 설정되지 않았습니다. config.yaml 의 tts.clone-url 을 확인해주세요.").build())
                    .setEphemeral(true).queue();
            return;
        }
        long userId = event.getUser().getIdLong();
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(MusicEmbeds.SUCCESS)
                .setAuthor(member == null ? null : MemberUtil.getName(member))
                .setFooter(BuildInfo.VERSION);
        if (cloning.store().isConsenting(userId)) {
            embed.setTitle("목소리 학습 동의를 철회했습니다").setDescription(withdrawnText(cloning.withdraw(userId)));
        } else {
            if (!cloning.consent(userId)) {
                event.replyEmbeds(MusicEmbeds.error(member,
                        "목소리 학습 동의를 저장하지 못했습니다",
                        "동의를 저장하지 못해 목소리를 학습하지 않습니다. 잠시 뒤 다시 시도해주세요.").build())
                        .setEphemeral(true).queue();
                return;
            }
            embed.setTitle("목소리 학습에 동의했습니다").setDescription(CONSENT_TEXT);
        }
        event.replyEmbeds(embed.build()).setEphemeral(true).queue();
    }

    static final String CONSENT_TEXT = """
            - 수집하는 것: 봇과 같은 음성채널에 있을 때 들리는 내 목소리만
            - 보관하는 곳: 봇이 돌아가는 서버에 저장하고, 목소리를 만들기 위해 봇이 쓰는 TTS 서버(다른 컴퓨터일 수 있음)에도 올립니다
            - 받아쓰기: 목소리를 만들기 위해 녹음된 말을 봇의 음성 인식 서버에서 글로 옮깁니다. 이 글은 목소리와 함께 지워집니다
            - 쓰는 곳: 내가 보낸 메시지를 내 목소리로 읽을 때만 (다른 사람은 쓸 수 없음)
            - 그만두기: 이 명령어를 한 번 더 쓰면 학습을 멈추고 저장된 목소리와 TTS 서버에 올린 목소리를 지웁니다

            충분히 학습되면 `/tts-목소리변경 내목소리` 로 내 목소리를 켤 수 있습니다.""";

    static String withdrawnText(boolean localDeleted) {
        String local = localDeleted
                ? "목소리 학습을 멈추고 봇 서버에 저장해 둔 목소리를 지웠습니다."
                : "목소리 학습을 멈췄지만 봇 서버의 파일 일부를 지우지 못했습니다. 다음에 봇이 켜질 때 마저 지웁니다.";
        return local + "\nTTS 서버에 올린 목소리는 곧바로 지우고, 그 서버에 연결할 수 없으면 연결되는 대로 지웁니다."
                + "\n메시지는 이제 기본 목소리로 읽습니다.";
    }
}
