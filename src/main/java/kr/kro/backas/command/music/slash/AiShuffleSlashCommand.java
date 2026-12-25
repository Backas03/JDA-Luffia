package kr.kro.backas.command.music.slash;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.ControlPanel;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.MusicPlayerController;
import kr.kro.backas.music.ai.AiFlowShuffle;
import kr.kro.backas.music.ai.AiGuard;
import kr.kro.backas.music.ai.AiTrackTagger;
import kr.kro.backas.music.lyrics.TranslationJobs;
import kr.kro.backas.util.MemberUtil;
import kr.kro.backas.util.OwnerUtil;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;

public class AiShuffleSlashCommand implements SlashCommandSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiShuffleSlashCommand.class);
    public static final String COMMAND_NAME = "ai셔플";
    private static final String STATUS_TITLE = "AI 가 대기열을 섞고 있습니다";
    private static final String REJECT_TITLE = "대기열을 섞을 수 없습니다.";
    private static final int MAX_REASON_DEPTH = 4;
    private static final int MAX_REASON_LENGTH = 1500;
    private static final Set<MusicPlayerClient> RUNNING = ConcurrentHashMap.newKeySet();

    public record Outcome(boolean done, String message) {
    }

    private record Arranged(int reordered, int analyzed, int rest, String summary) {
    }

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription());
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        shuffle(event, event.getMember());
    }

    public void shuffle(IReplyCallback event, Member member) {
        VoiceChannel voiceChannel = MemberUtil.getJoinedVoiceChannel(member);
        if (voiceChannel == null) {
            reject(event, member, "대기열을 섞으려면 음성채팅방에 먼저 참여해주세요.", false);
            return;
        }
        MusicPlayerController controller = Main.getLuffia().getMusicPlayerController();
        MusicPlayerClient client = controller.findFromVoiceChannel(voiceChannel);
        if (client == null) {
            reject(event, member, "해당 채널에서 음악을 재생중인 노래 봇이 없습니다.", false);
            return;
        }
        if (!controller.getTranslationClient().isEnabled()) {
            reject(event, member, "AI 서버가 설정되지 않았습니다. config.yaml 의 llm.endpoints 에 LLM 서버를 설정해주세요.", false);
            return;
        }
        int size = client.getTrackQueue().size();
        if (size < 2) {
            reject(event, member, "대기열에 2곡 이상 있어야 섞을 수 있습니다. (현재 " + size + "곡)", false);
            return;
        }
        String denied = controller.getAiGuard().tryAcquire(member.getIdLong(), voiceChannel.getGuild().getIdLong(),
                OwnerUtil.isOwner(member));
        if (denied != null) {
            reject(event, member, denied, true);
            return;
        }
        if (!RUNNING.add(client)) {
            reject(event, member, "이미 AI 가 대기열을 섞고 있습니다. 잠시 후 다시 시도해주세요.", false);
            return;
        }
        event.replyComponents(status(member, "대기열을 분석하고 있습니다...", null)).useComponentsV2(true).queue(
                hook -> TranslationJobs.EXECUTOR.execute(() -> handle(hook, member, client, controller)),
                error -> RUNNING.remove(client));
    }

    public static Outcome shuffleNow(MusicPlayerClient client, Member member) {
        MusicPlayerController controller = Main.getLuffia().getMusicPlayerController();
        if (!controller.getTranslationClient().isEnabled()) return new Outcome(false, "이 봇에는 AI 서버가 연결되어 있지 않아요");
        if (client.getTrackQueue().size() < 2) return new Outcome(false, ControlPanel.TOO_FEW_TO_SHUFFLE);
        String denied = controller.getAiGuard().tryAcquire(member.getIdLong(), member.getGuild().getIdLong(), OwnerUtil.isOwner(member));
        if (denied != null) return new Outcome(false, denied);
        if (!RUNNING.add(client)) return new Outcome(false, "이미 AI가 대기열을 섞고 있어요");
        try {
            Arranged arranged = arrange(client, controller, done -> {
            });
            return new Outcome(true, arranged.reordered() + "곡을 비슷한 곡끼리 이어지게 섞었어요");
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("ai shuffle from the web failed", e);
            return new Outcome(false, "AI 셔플을 하지 못했어요. 잠시 후 다시 눌러 주세요");
        } finally {
            RUNNING.remove(client);
        }
    }

    private static Arranged arrange(MusicPlayerClient client, MusicPlayerController controller, IntConsumer progress) throws IOException {
        long startedAt = System.currentTimeMillis();
        List<AudioTrack> queue = client.getTrackQueue();
        List<AudioTrack> targets = queue.subList(0, analyzed(queue.size(), controller));
        Map<AudioTrack, AiTrackTagger.Tag> tags = controller.getAiTrackTagger().tag(targets, progress);
        LOGGER.info("ai shuffle tagged {} track(s) in {}ms", targets.size(), System.currentTimeMillis() - startedAt);
        List<AudioTrack> order = AiFlowShuffle.arrange(targets, tags, ThreadLocalRandom.current());
        List<AudioTrack> rest = new ArrayList<>(queue.subList(targets.size(), queue.size()));
        Collections.shuffle(rest);
        List<AudioTrack> full = new ArrayList<>(order);
        full.addAll(rest);
        int reordered = client.reorderQueue(full);
        LOGGER.info("ai shuffle reordered {} track(s) in {}ms", reordered, System.currentTimeMillis() - startedAt);
        return new Arranged(reordered, targets.size(), rest.size(), AiFlowShuffle.summarize(order, tags));
    }

    private static int analyzed(int queued, MusicPlayerController controller) {
        return Math.min(queued, AiGuard.maxShuffleTracks(controller.getTranslationClient().liveGpus().size()));
    }

    private static void reject(IReplyCallback event, Member member, String reason, boolean ephemeral) {
        event.replyComponents(AiCards.error(member, REJECT_TITLE, reason)).useComponentsV2(true).setEphemeral(ephemeral).queue();
    }

    private void handle(InteractionHook hook, Member member, MusicPlayerClient client, MusicPlayerController controller) {
        SequentialHookEditor editor = new SequentialHookEditor(hook);
        AiProgressReporter reporter = new AiProgressReporter(editor, controller.getTranslationClient(), controller.getScheduler(),
                "대기열을 분석하고 있습니다...", (message, compute) -> status(member, message, compute));
        try {
            int total = analyzed(client.getTrackQueue().size(), controller);
            Arranged arranged = arrange(client, controller, done -> reporter.progress("대기열을 분석하고 있습니다", done, total));
            StringBuilder body = new StringBuilder()
                    .append(arranged.reordered()).append("곡을 비슷한 곡끼리 이어지도록 섞었습니다.\n")
                    .append(arranged.summary());
            if (arranged.rest() > 0) {
                body.append("\n-# 대기열이 길어 앞 ").append(arranged.analyzed()).append("곡만 분석했습니다. 나머지 ")
                        .append(arranged.rest()).append("곡은 뒤에 무작위로 둡니다.");
            }
            editor.finish(AiCards.done(member, client, "AI 셔플을 완료했습니다", body.toString(), MusicEmbeds.SUCCESS));
        } catch (IOException e) {
            LOGGER.warn("ai shuffle failed", e);
            editor.finish(AiCards.error(member,
                    "AI 서버에 연결할 수 없습니다.",
                    "AI 서버가 꺼져 있거나 응답이 올바르지 않습니다. 잠시 후 다시 시도해주세요."));
            sendReasonToOwner(hook, member, e);
        } catch (RuntimeException e) {
            LOGGER.warn("ai shuffle failed", e);
            editor.finish(AiCards.error(member,
                    "AI 셔플을 처리하지 못했습니다.",
                    "처리 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."));
            sendReasonToOwner(hook, member, e);
        } finally {
            reporter.stop();
            RUNNING.remove(client);
        }
    }

    static void sendReasonToOwner(InteractionHook hook, Member member, Throwable error) {
        if (member == null || !OwnerUtil.isOwner(member)) return;
        StringBuilder reason = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_REASON_DEPTH; depth++, current = current.getCause()) {
            if (depth > 0) reason.append("\n<- ");
            reason.append(current.getClass().getSimpleName());
            if (current.getMessage() != null) reason.append(": ").append(current.getMessage());
        }
        String text = reason.toString().replace("```", "'''");
        if (text.length() > MAX_REASON_LENGTH) text = text.substring(0, MAX_REASON_LENGTH);
        hook.sendMessage("실패 사유 (제작자에게만 보입니다)\n```\n" + text + "\n```")
                .setEphemeral(true)
                .queue(null, e -> LOGGER.debug("failed to send failure reason", e));
    }

    private static Container status(Member member, String message, @Nullable String compute) {
        return AiCards.status(member, STATUS_TITLE, message, compute);
    }

    @Override
    public String getDescription() {
        return "AI 가 대기열 곡의 장르·언어·분위기를 파악해 비슷한 곡끼리 이어지도록 섞습니다";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME;
    }
}
