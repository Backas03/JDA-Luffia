package kr.kro.backas.command.music.slash;

import kr.kro.backas.BuildInfo;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.tts.TtsChannelStore;
import kr.kro.backas.music.tts.TtsService;
import kr.kro.backas.util.MemberUtil;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

public class TtsChannelSlashCommand implements SlashCommandSource {
    public static final String COMMAND_NAME = "tts-채널지정";

    @Override
    public String getDescription() {
        return "이 채널에 올라오는 메시지를 작성자가 있는 음성채널에서 읽어 줍니다 (다시 쓰면 해제)";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME;
    }

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription())
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_CHANNEL));
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        Member member = event.getMember();
        TtsService tts = Main.getLuffia().getMusicPlayerController().getTts();
        TtsChannelStore store = tts.store();
        if (!tts.isEnabled() || store == null) {
            event.replyEmbeds(MusicEmbeds.error(member,
                    "TTS 채널을 지정할 수 없습니다",
                    "TTS 서버가 설정되지 않았습니다. config.yaml 의 tts.url 을 확인해주세요.").build()).queue();
            return;
        }
        if (event.getGuild() == null) {
            event.replyEmbeds(MusicEmbeds.error(member,
                    "TTS 채널을 지정할 수 없습니다",
                    "서버의 채팅 채널에서만 사용할 수 있습니다.").build()).queue();
            return;
        }
        long guildId = event.getGuild().getIdLong();
        long channelId = event.getChannel().getIdLong();
        TtsChannelStore.Change change = store.toggle(guildId, channelId);
        boolean reading = change.enabled();
        String channel = event.getChannel().getAsMention();
        String unsaved = change.saved() ? "" : "\n\n설정 파일에 저장하지 못해 봇을 다시 켜면 원래대로 돌아갑니다.";
        event.replyEmbeds(new EmbedBuilder()
                .setColor(MusicEmbeds.SUCCESS)
                .setAuthor(member == null ? null : MemberUtil.getName(member))
                .setTitle(reading ? "이 채널의 메시지를 읽어 줍니다" : "메시지 읽기를 껐습니다")
                .setDescription(reading
                        ? channel + " 에 올라오는 메시지를 작성자가 들어가 있는 음성채널에서 읽어 줍니다.\n작성자가 음성채널에 들어가 있어야 읽어 주고, 노래가 나오는 중이면 노래와 함께 들립니다." + unsaved
                        : channel + " 의 메시지를 더 이상 읽지 않습니다." + unsaved)
                .setFooter(BuildInfo.VERSION)
                .build()
        ).queue();
    }
}
