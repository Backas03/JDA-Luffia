package kr.kro.backas.command.music.slash;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.Main;
import kr.kro.backas.command.api.SlashCommandSource;
import kr.kro.backas.music.MusicEmbeds;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.MusicPlayerController;
import kr.kro.backas.music.MusicSelection;
import kr.kro.backas.music.ai.AiForYou;
import kr.kro.backas.music.ai.TasteProfile;
import kr.kro.backas.music.listening.ListeningHistory;
import kr.kro.backas.music.listening.ListeningStore;
import kr.kro.backas.music.lyrics.TranslationJobs;
import kr.kro.backas.util.DiscordSafe;
import kr.kro.backas.util.MemberUtil;
import kr.kro.backas.util.OwnerUtil;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public class AiForYouSlashCommand implements SlashCommandSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiForYouSlashCommand.class);
    public static final String COMMAND_NAME = "ai맞춤재생";
    private static final String STATUS_TITLE = "AI 가 맞춤 곡을 고르고 있습니다";
    private static final String REJECT_TITLE = "맞춤 곡을 재생할 수 없습니다.";
    private static final String NO_BOT = "이 서버의 모든 노래봇이 다른 음성채팅방에서 재생 중입니다. 나중에 다시 시도해주세요.";
    private static final int HISTORY_LIMIT = 3000;
    private static final int MIN_SONGS = 3;
    private static final long HISTORY_TIMEOUT_MS = 2_000;
    private static final long PICK_TIMEOUT_MS = 75_000;
    private static final int SEED_TITLE_LENGTH = 40;
    private static final Set<Long> RUNNING = ConcurrentHashMap.newKeySet();

    @Override
    public SlashCommandData buildCommand() {
        return Commands.slash(COMMAND_NAME, getDescription());
    }

    @Override
    public void onTriggered(SlashCommandInteractionEvent event) {
        Member member = event.getMember();
        if (member == null) return;
        VoiceChannel voiceChannel = MemberUtil.getJoinedVoiceChannel(member);
        if (voiceChannel == null) {
            reject(event, member, "맞춤 곡을 재생하려면 음성채팅방에 먼저 참여해주세요.", false);
            return;
        }
        MusicPlayerController controller = Main.getLuffia().getMusicPlayerController();
        MusicPlayerClient client = controller.findAvailableClient(voiceChannel);
        if (client == null) {
            reject(event, member, NO_BOT, false);
            return;
        }
        ListeningStore store = controller.getListeningStore();
        if (!store.isEnabled()) {
            reject(event, member, "청취 기록 기능이 꺼져 있어 맞춤 곡을 고를 수 없습니다.", false);
            return;
        }
        long userId = member.getIdLong();
        if (store.isOptedOut(userId)) {
            reject(event, member, "청취 기록 수집을 꺼 두셔서 맞춤 곡을 고를 수 없습니다. ``/" + ListeningSlashCommand.COMMAND_NAME
                    + "`` 으로 수집을 다시 켤 수 있습니다.", true);
            return;
        }
        if (!RUNNING.add(userId)) {
            reject(event, member, "이미 AI 가 맞춤 곡을 고르고 있습니다. 잠시 후 다시 시도해주세요.", true);
            return;
        }
        store.history(userId, HISTORY_LIMIT)
                .orTimeout(HISTORY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .whenCompleteAsync((history, error) -> start(event, member, voiceChannel, client, controller, history, error),
                        TranslationJobs.EXECUTOR);
    }

    private void start(IReplyCallback event, Member member, VoiceChannel voiceChannel, MusicPlayerClient client,
                       MusicPlayerController controller, ListeningHistory history, Throwable error) {
        long userId = member.getIdLong();
        try {
            if (error != null) {
                LOGGER.warn("ai for-you could not read the listening history", error);
                RUNNING.remove(userId);
                reject(event, member, "청취 기록을 불러오지 못했습니다. 잠시 후 다시 시도해주세요.", true);
                return;
            }
            TasteProfile profile = TasteProfile.build(history, System.currentTimeMillis());
            if (profile.songs().size() < MIN_SONGS) {
                RUNNING.remove(userId);
                reject(event, member, "청취 기록이 아직 부족합니다. 노래를 몇 곡 더 들은 뒤 다시 시도해주세요. (기록된 곡 "
                        + profile.songs().size() + "곡, " + MIN_SONGS + "곡 이상 필요)", true);
                return;
            }
            String denied = controller.getAiGuard().tryAcquire(userId, voiceChannel.getGuild().getIdLong(), OwnerUtil.isOwner(member));
            if (denied != null) {
                RUNNING.remove(userId);
                reject(event, member, denied, true);
                return;
            }
            event.replyComponents(AiCards.status(member, STATUS_TITLE, "청취 기록에 어울리는 곡을 찾고 있습니다...", null))
                    .useComponentsV2(true).queue(
                            hook -> TranslationJobs.EXECUTOR.execute(() -> handle(hook, event, member, client, controller, profile)),
                            failure -> RUNNING.remove(userId));
        } catch (RuntimeException e) {
            LOGGER.warn("ai for-you failed to start", e);
            RUNNING.remove(userId);
        }
    }

    private static void reject(IReplyCallback event, Member member, String reason, boolean ephemeral) {
        event.replyComponents(AiCards.error(member, REJECT_TITLE, reason)).useComponentsV2(true).setEphemeral(ephemeral).queue();
    }

    private void handle(InteractionHook hook, IReplyCallback event, Member member, MusicPlayerClient client,
                        MusicPlayerController controller, TasteProfile profile) {
        SequentialHookEditor editor = new SequentialHookEditor(hook);
        long startedAt = System.currentTimeMillis();
        try {
            List<AudioTrack> playing = new ArrayList<>(client.getTrackQueue());
            AudioTrack current = client.getCurrentPlaying();
            if (current != null) playing.add(current);
            AiForYou.Pick pick = AiForYou.await(CompletableFuture.supplyAsync(() -> AiForYou.pick(profile,
                    client.getAudioPlayerManager(), controller.getTranslationClient(), playing, ThreadLocalRandom.current()),
                    TranslationJobs.EXECUTOR), PICK_TIMEOUT_MS, null, "pick");
            LOGGER.info("ai for-you picked {} in {}ms", pick == null ? "nothing" : pick.track().getInfo().title,
                    System.currentTimeMillis() - startedAt);
            if (pick == null) {
                editor.finish(AiCards.error(member, "추천할 곡을 찾지 못했습니다.",
                        "청취 기록에 어울리는 곡을 불러오지 못했습니다. 잠시 후 다시 시도해주세요."));
                return;
            }
            Member fresh = member.getGuild().getMemberById(member.getIdLong());
            VoiceChannel channel = MemberUtil.getJoinedVoiceChannel(fresh == null ? member : fresh);
            if (channel == null) {
                editor.finish(AiCards.error(member, REJECT_TITLE, "음성채팅방을 나가셔서 고른 곡을 재생하지 않았습니다."));
                return;
            }
            MusicPlayerClient target = controller.findAvailableClient(channel);
            if (target == null) {
                editor.finish(AiCards.error(member, REJECT_TITLE, NO_BOT));
                return;
            }
            AudioTrack track = pick.track();
            boolean queued = target.enqueueOrPlay(new MusicSelection(fresh == null ? member : fresh, event, track, true), channel);
            int position = target.getTrackQueue().indexOf(track) + 1;
            String title = queued ? "AI 맞춤 곡을 대기열에 추가했습니다" : "AI 맞춤 곡을 재생합니다";
            editor.finish(AiCards.done(member, target, title, body(pick, queued, position), MusicEmbeds.SUCCESS));
        } catch (RuntimeException e) {
            LOGGER.warn("ai for-you failed", e);
            editor.finish(AiCards.error(member, "맞춤 곡을 고르지 못했습니다.",
                    "처리 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."));
            AiShuffleSlashCommand.sendReasonToOwner(hook, member, e);
        } finally {
            RUNNING.remove(member.getIdLong());
        }
    }

    static String body(AiForYou.Pick pick, boolean queued, int position) {
        StringBuilder body = new StringBuilder("**").append(MusicEmbeds.titleLink(pick.track().getInfo())).append("**");
        if (!queued) body.append(" 을(를) 바로 재생합니다.");
        else if (position > 0) body.append(" 을(를) 대기열 ").append(position).append("번째에 추가했습니다.");
        else body.append(" 을(를) 대기열에 추가했습니다.");
        List<String> seeds = new ArrayList<>();
        for (TasteProfile.Song seed : pick.seeds()) seeds.add(DiscordSafe.escaped(seed.track().title(), SEED_TITLE_LENGTH));
        if (pick.fromProfile()) {
            body.append("\n-# 비슷한 새 곡을 찾지 못해 한동안 듣지 않은 내 곡 중에서 골랐습니다.");
        } else {
            body.append("\n-# 내 청취 기록의 ").append(String.join(", ", seeds)).append(" 을(를) 바탕으로 골랐습니다.");
            if (!pick.aiChosen()) body.append("\n-# AI 의 답을 받지 못해 추천 후보 중에서 무작위로 골랐습니다.");
        }
        return body.toString();
    }

    @Override
    public String getDescription() {
        return "내 청취 기록에 어울리는 노래 한 곡을 AI 가 골라 재생합니다";
    }

    @Override
    public String getUsage() {
        return "/" + COMMAND_NAME;
    }
}
