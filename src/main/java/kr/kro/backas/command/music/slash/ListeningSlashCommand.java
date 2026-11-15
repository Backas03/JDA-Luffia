package kr.kro.backas.command.music.slash;

import kr.kro.backas.BuildInfo;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.listening.ListeningStore;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

public class ListeningSlashCommand implements SlashCommandSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(ListeningSlashCommand.class);
    public static final String COMMAND_NAME = "청취기록";
    public static final String ACTION_ARGUMENT = "동작";
    private static final String STATUS = "상태";
    private static final String DISABLE = "수집 끄기";
    private static final String ENABLE = "수집 켜기";
    private static final String DELETE = "기록 삭제";
    private static final String NOTICE = "맞춤 추천을 위해 신청한 곡, 들은 곡과 들은 시간, 스킵한 곡을 저장합니다. 음성과 채팅 내용은 저장하지 않습니다.";

    @Override
    public String getDescription() {
        return "맞춤 추천에 쓰는 내 청취 기록의 수집을 켜고 끄거나 기록을 삭제합니다";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME + " (" + ACTION_ARGUMENT + ")";
    }

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription())
                .addOptions(new OptionData(OptionType.STRING, ACTION_ARGUMENT, "상태, 수집 끄기, 수집 켜기, 기록 삭제 (기본 상태)", false)
                        .addChoice(STATUS, STATUS)
                        .addChoice(DISABLE, DISABLE)
                        .addChoice(ENABLE, ENABLE)
                        .addChoice(DELETE, DELETE));
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        ListeningStore store = Main.getLuffia().getMusicPlayerController().getListeningStore();
        if (!store.isEnabled()) {
            event.replyEmbeds(MusicEmbeds.error(event.getMember(),
                    "청취 기록을 쓰지 않는 봇입니다",
                    "이 봇은 청취 기록을 수집하지 않습니다.").build()).setEphemeral(true).queue();
            return;
        }
        long userId = event.getUser().getIdLong();
        OptionMapping option = event.getOption(ACTION_ARGUMENT);
        String action = option == null ? STATUS : option.getAsString();
        event.deferReply(true).queue(hook -> {
            CompletableFuture<EmbedBuilder> answer = switch (action) {
                case DISABLE -> store.setOptedOut(userId, true, System.currentTimeMillis())
                        .thenApply(done -> result("청취 기록 수집을 껐습니다",
                                "앞으로 기록을 저장하지 않습니다. 이미 저장된 기록은 `" + DELETE + "` 로 지울 수 있습니다."));
                case ENABLE -> store.setOptedOut(userId, false, System.currentTimeMillis())
                        .thenApply(done -> result("청취 기록 수집을 켰습니다", NOTICE));
                case DELETE -> store.deleteUser(userId)
                        .thenApply(removed -> result("청취 기록 " + removed + "건을 삭제했습니다",
                                store.isOptedOut(userId) ? null : "수집은 켜져 있어 앞으로 듣는 곡은 다시 저장됩니다. 멈추려면 `" + DISABLE + "` 를 선택하세요."));
                default -> store.summary(userId).thenApply(ListeningSlashCommand::status);
            };
            answer.whenComplete((embed, error) -> respond(hook, event, embed, error));
        }, e -> LOGGER.debug("failed to defer the listening command", e));
    }

    private static void respond(InteractionHook hook, SlashCommandInteractionEvent event, EmbedBuilder embed, Throwable error) {
        if (error != null) {
            LOGGER.warn("listening command failed", error);
            embed = MusicEmbeds.error(event.getMember(), "청취 기록을 처리하지 못했습니다", "잠시 후 다시 시도해주세요.");
        }
        hook.editOriginalEmbeds(embed.setFooter(BuildInfo.VERSION).build())
                .queue(null, e -> LOGGER.debug("failed to answer the listening command", e));
    }

    private static EmbedBuilder result(String title, String description) {
        return new EmbedBuilder().setColor(MusicEmbeds.SUCCESS).setTitle(title).setDescription(description);
    }

    private static EmbedBuilder status(ListeningStore.Summary summary) {
        return new EmbedBuilder()
                .setColor(summary.optedOut() ? MusicEmbeds.ERROR : MusicEmbeds.SUCCESS)
                .setTitle("청취 기록 수집: " + (summary.optedOut() ? "꺼짐" : "켜짐"))
                .setDescription(NOTICE)
                .addField("신청한 곡", summary.requests() + "곡", true)
                .addField("들은 곡", summary.listens() + "회 (" + summary.listenedMs() / 60_000 + "분)", true);
    }
}
