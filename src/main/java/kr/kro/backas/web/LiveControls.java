package kr.kro.backas.web;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.Main;
import kr.kro.backas.command.music.slash.AiShuffleSlashCommand;
import kr.kro.backas.command.music.slash.VolumeSlashCommand;
import kr.kro.backas.music.ControlPanel;
import kr.kro.backas.music.MusicLoader;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.MusicQueryParser;
import kr.kro.backas.music.MusicSelection;
import kr.kro.backas.music.RepeatMode;
import kr.kro.backas.music.ai.AiAutoplay;
import kr.kro.backas.music.lyrics.LyricsJumps;
import kr.kro.backas.music.lyrics.TranslationJobs;
import kr.kro.backas.util.MemberUtil;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class LiveControls {

    private static final Logger LOGGER = LoggerFactory.getLogger(LiveControls.class);
    static final String ELSEWHERE = "노래 봇과 같은 음성채널에 있어야 조작할 수 있어요";
    static final String SILENT = "지금 재생 중인 곡이 없어요";
    static final String UNSEEKABLE = "이 곡은 위치를 옮길 수 없어요";
    static final String TOO_FAST = "너무 빨라요. 잠시 후 다시 눌러 주세요";
    static final int RESULTS = 8;
    static final int MAX_QUEUE = 1000;
    private static final String SHUFFLE_FAILED = "AI 셔플을 하지 못했어요. 잠시 후 다시 눌러 주세요";
    private static final long SHUFFLE_SECONDS = 15;
    private static final int MAX_QUERY_LENGTH = 300;
    private static final double SEARCH_COST = 6;
    private static final long LOAD_SECONDS = 20;
    private static final Set<String> NEEDS_NO_SONG = Set.of("search", "add", "leave", "repeat", "autoplay");

    private record Loaded(@Nullable AudioTrack track, @Nullable AudioPlaylist playlist, @Nullable String problem) {
    }

    private LiveControls() {
    }

    @Nullable
    static Member allowed(MusicPlayerClient client, LivePass pass) {
        Guild guild = client.getGuild();
        Member member = guild == null ? null : guild.getMemberById(pass.memberId());
        if (member == null) return null;
        VoiceChannel joined = client.getJoinedVoiceChannel();
        AudioChannel listening = MemberUtil.getJoinedAudioChannel(member);
        return joined != null && listening != null && joined.getIdLong() == listening.getIdLong() ? member : null;
    }

    static LiveReply act(MusicPlayerClient client, LivePass pass, LiveCommand command) {
        String action = command.action() == null ? "" : command.action();
        if (!pass.spend(action.equals("search") ? SEARCH_COST : 1)) return LiveReply.refused(TOO_FAST);
        Member member = allowed(client, pass);
        if (member == null) return LiveReply.refused(ELSEWHERE);
        if (client.getCurrentPlaying() == null && !NEEDS_NO_SONG.contains(action)) return LiveReply.refused(SILENT);
        return switch (action) {
            case "toggle" -> {
                if (!client.pause()) client.resume();
                yield LiveReply.DONE;
            }
            case "previous" -> client.playPrevious() ? LiveReply.DONE : LiveReply.refused("이전에 재생한 곡이 없어요");
            case "next" -> {
                client.skip(1, member);
                yield LiveReply.DONE;
            }
            case "seek" -> client.seekTo((long) command.number(0, Long.MAX_VALUE)) ? LiveReply.DONE : LiveReply.refused(UNSEEKABLE);
            case "back" -> client.seekBy(-ControlPanel.JUMP_MS) ? LiveReply.DONE : LiveReply.refused(UNSEEKABLE);
            case "forward" -> client.seekBy(ControlPanel.JUMP_MS) ? LiveReply.DONE : LiveReply.refused(UNSEEKABLE);
            case "previous-line" -> LiveReply.of(ControlPanel.jump(client, LyricsJumps.Jump.PREVIOUS_LINE, "이전 줄이 없어요"));
            case "next-line" -> LiveReply.of(ControlPanel.jump(client, LyricsJumps.Jump.NEXT_LINE, "다음 줄이 없어요"));
            case "interlude" -> LiveReply.of(ControlPanel.jump(client, LyricsJumps.Jump.INTERLUDE, "지금은 간주가 아니에요"));
            case "volume" -> {
                client.setVolume((int) Math.round(command.number(VolumeSlashCommand.MIN_VOLUME, VolumeSlashCommand.MAX_VOLUME)));
                yield LiveReply.DONE;
            }
            case "speed" -> effect(client, "speed:" + command.number(ControlPanel.SPEEDS[0], ControlPanel.SPEEDS[ControlPanel.SPEEDS.length - 1]));
            case "equalizer" -> effect(client, "eq:" + command.requiredText());
            case "karaoke" -> effect(client, "karaoke:" + command.requiredText());
            case "lyrics-later" -> LiveReply.of(ControlPanel.shiftLyrics(client, -ControlPanel.LYRICS_STEP_MS));
            case "lyrics-earlier" -> LiveReply.of(ControlPanel.shiftLyrics(client, ControlPanel.LYRICS_STEP_MS));
            case "shuffle" -> {
                int shuffled = client.shuffleQueue();
                yield shuffled < 2 ? LiveReply.refused(ControlPanel.TOO_FEW_TO_SHUFFLE) : LiveReply.done("대기열 " + shuffled + "곡을 섞었어요");
            }
            case "ai-shuffle" -> aiShuffle(client, pass, member);
            case "repeat" -> {
                client.setRepeatMode(RepeatMode.valueOf(command.requiredText()));
                yield LiveReply.DONE;
            }
            case "autoplay" -> {
                AiAutoplay autoplay = client.getAutoplay();
                if (autoplay.isEnabled()) autoplay.stop();
                else autoplay.start(autoplay.getCriteria(), false, member, pass.interaction());
                yield LiveReply.DONE;
            }
            case "search" -> search(client, pass, member, command.requiredText());
            case "add" -> add(client, pass, member, command.requiredText());
            case "remove" -> remove(client, command.requiredText());
            case "leave" -> {
                client.disconnectFromVoiceChannelAndResetTrack();
                yield LiveReply.DONE;
            }
            default -> throw new IllegalArgumentException("unknown action");
        };
    }

    private static LiveReply effect(MusicPlayerClient client, String value) {
        String problem = ControlPanel.applyEffect(client, value);
        return problem == null ? LiveReply.DONE : LiveReply.refused(problem);
    }

    private static LiveReply aiShuffle(MusicPlayerClient client, LivePass pass, Member member) {
        pass.report(null);
        CompletableFuture<AiShuffleSlashCommand.Outcome> job = CompletableFuture.supplyAsync(
                () -> AiShuffleSlashCommand.shuffleNow(client, member), TranslationJobs.EXECUTOR);
        try {
            AiShuffleSlashCommand.Outcome outcome = job.get(SHUFFLE_SECONDS, TimeUnit.SECONDS);
            return new LiveReply(outcome.done(), outcome.message(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.warn("ai shuffle from the web broke", e);
            return LiveReply.refused(SHUFFLE_FAILED);
        } catch (TimeoutException e) {
            LOGGER.debug("ai shuffle from the web goes on in the background", e);
        }
        job.whenComplete((outcome, error) -> pass.report(outcome == null ? SHUFFLE_FAILED : outcome.message()));
        return LiveReply.done("AI가 섞고 있어요. 다 되면 알려 드릴게요");
    }

    private static LiveReply search(MusicPlayerClient client, LivePass pass, Member member, String text) {
        if (text.length() > MAX_QUERY_LENGTH) return LiveReply.refused("검색어가 너무 길어요");
        MusicQueryParser.ParsedQuery query = MusicQueryParser.parse(text, null);
        if (query.requiresSpotify() && !Main.getLuffia().getMusicPlayerController().getSourceRegistry().isSpotifyEnabled()) {
            return LiveReply.refused("이 봇에는 스포티파이가 연결되어 있지 않아요. 곡 제목이나 유튜브 링크로 찾아 주세요");
        }
        Loaded loaded = load(client, query.identifier().getId() + query.query());
        if (loaded.problem() != null) return LiveReply.refused(loaded.problem());
        if (loaded.track() != null) return enqueue(client, pass, member, List.of(loaded.track()), false);
        AudioPlaylist playlist = loaded.playlist();
        if (playlist == null || playlist.getTracks().isEmpty()) return LiveReply.refused("찾은 곡이 없어요. 다른 검색어로 해 보세요");
        if (!playlist.isSearchResult()) {
            AudioTrack selected = playlist.getSelectedTrack();
            if (selected != null) return enqueue(client, pass, member, List.of(selected), false);
            List<AudioTrack> tracks = playlist.getTracks();
            return enqueue(client, pass, member, tracks.subList(0, Math.min(tracks.size(), MusicLoader.MAX_PLAYLIST_ENQUEUE)), true);
        }
        List<AudioTrack> best = playlist.getTracks().subList(0, Math.min(playlist.getTracks().size(), RESULTS));
        pass.remember(best);
        List<LiveTrack> found = new ArrayList<>(best.size());
        for (AudioTrack track : best) found.add(LiveTrack.of(LiveTrack.queueId(track), track, false));
        return new LiveReply(true, null, found);
    }

    private static LiveReply add(MusicPlayerClient client, LivePass pass, Member member, String id) {
        AudioTrack track = pass.found(id);
        if (track == null) return LiveReply.refused("검색한 지 오래된 곡이에요. 다시 검색해 주세요");
        return enqueue(client, pass, member, List.of(track.makeClone()), false);
    }

    private static LiveReply enqueue(MusicPlayerClient client, LivePass pass, Member member, List<AudioTrack> tracks, boolean playlist) {
        VoiceChannel channel = client.getJoinedVoiceChannel();
        if (channel == null || allowed(client, pass) == null || client.livePasses().find(pass.token()) != pass) return LiveReply.refused(ELSEWHERE);
        boolean waiting = true;
        synchronized (client.livePasses()) {
            int room = MAX_QUEUE - client.getTrackQueue().size();
            if (room <= 0) return LiveReply.refused("대기열이 가득 찼어요. 웹에서는 " + MAX_QUEUE + "곡까지 넣을 수 있어요");
            if (tracks.size() > room) tracks = tracks.subList(0, room);
            for (AudioTrack track : tracks) {
                MusicSelection selection = new MusicSelection(member, pass.interaction(), track);
                waiting &= client.enqueueOrPlay(playlist ? selection.asPlaylistEntry() : selection, channel);
            }
        }
        if (playlist) return LiveReply.done(tracks.size() + "곡을 대기열에 넣었어요");
        return LiveReply.done(waiting ? "대기열에 넣었어요" : "바로 틀었어요");
    }

    private static LiveReply remove(MusicPlayerClient client, String id) {
        for (AudioTrack track : client.getUpcomingTracks()) {
            if (LiveTrack.queueId(track).equals(id)) {
                return client.removeFromQueue(Set.of(track)) > 0 ? LiveReply.DONE : LiveReply.refused("이미 대기열에 없는 곡이에요");
            }
        }
        return LiveReply.refused("이미 대기열에 없는 곡이에요");
    }

    private static Loaded load(MusicPlayerClient client, String identifier) {
        CompletableFuture<Loaded> result = new CompletableFuture<>();
        client.getAudioPlayerManager().loadItem(identifier, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                result.complete(new Loaded(track, null, null));
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                result.complete(new Loaded(null, playlist, null));
            }

            @Override
            public void noMatches() {
                result.complete(new Loaded(null, null, "찾은 곡이 없어요. 다른 검색어로 해 보세요"));
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                LOGGER.warn("could not load {} for the web panel", identifier, exception);
                result.complete(new Loaded(null, null, "곡을 불러오지 못했어요. 잠시 후 다시 찾아 주세요"));
            }
        });
        try {
            return result.get(LOAD_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Loaded(null, null, "검색이 중단됐어요");
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.warn("loading {} for the web panel took too long", identifier, e);
            return new Loaded(null, null, "찾는 데 너무 오래 걸려요. 잠시 후 다시 찾아 주세요");
        }
    }
}
