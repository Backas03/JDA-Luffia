package kr.kro.backas.music.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import kr.kro.backas.music.listening.SongKey;
import kr.kro.backas.music.listening.TrackRef;
import kr.kro.backas.music.llm.LlmPriority;
import kr.kro.backas.music.lyrics.TranslationClient;
import kr.kro.backas.music.lyrics.TranslationJobs;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

public final class AiForYou {

    private static final Logger LOGGER = LoggerFactory.getLogger(AiForYou.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final int SEEDS = 3;
    static final int MIX_LIMIT = 25;
    static final int MAX_CANDIDATES = 45;
    static final int SHORTLIST = 5;
    static final int FALLBACK_POOL = 8;
    static final int PROMPT_PROFILE = 15;
    static final int PROFILE_ATTEMPTS = 3;
    static final long LOAD_TIMEOUT_MS = 15_000;
    static final long ASK_TIMEOUT_MS = 40_000;
    private static final String SCHEMA_NAME = "for_you_picks";
    private static final String SYSTEM_PROMPT = String.join("\n",
            "You pick songs for one Korean listener based on their listening history.",
            "You get the songs this person listens to most, favourite first, and numbered candidate tracks taken from YouTube's related mixes.",
            "Pick the candidates this person would enjoy most: the same genres, languages, music scenes, eras and moods as their favourites."
                    + " Prefer songs they do not have in their list yet.",
            "Prefer original songs. Avoid covers, live or concert versions, remixes, sped up or nightcore edits, compilations, playlists, reaction or non-music videos.",
            "Never pick the same song twice.",
            TrackHints.HINT_GUIDE,
            "Output JSON only: {\"picks\": [candidate numbers, best first]}");

    public record Pick(AudioTrack track, List<TasteProfile.Song> seeds, boolean fromProfile, boolean aiChosen) {
    }

    private AiForYou() {
    }

    @Nullable
    public static Pick pick(TasteProfile profile, AudioPlayerManager manager, TranslationClient translator,
                            Collection<AudioTrack> playing, Random random) {
        List<TasteProfile.Song> seeds = sample(profile.songs(), TasteProfile.Song::score, SEEDS, random);
        Set<String> excludedKeys = new HashSet<>(profile.recentLookupKeys());
        Set<String> excludedSongKeys = new HashSet<>(profile.recentSongKeys());
        for (AudioTrack track : playing) {
            excludedKeys.addAll(YoutubeLookup.keys(track.getInfo()));
            excludedSongKeys.addAll(playingSongKeys(TrackRef.of(track)));
        }
        Set<String> playingSongKeys = Set.copyOf(excludedSongKeys);
        for (TasteProfile.Song seed : seeds) {
            excludedKeys.addAll(YoutubeLookup.keys(seed.info()));
            excludedSongKeys.add(seed.songKey());
        }
        List<CompletableFuture<List<AudioTrack>>> loads = new ArrayList<>();
        for (TasteProfile.Song seed : seeds) {
            Set<String> seen = new HashSet<>(excludedKeys);
            loads.add(CompletableFuture.supplyAsync(() -> mixOf(manager, seed, seen), TranslationJobs.EXECUTOR));
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LOAD_TIMEOUT_MS);
        List<List<AudioTrack>> mixes = new ArrayList<>();
        for (CompletableFuture<List<AudioTrack>> load : loads) {
            long remaining = Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            mixes.add(await(load, remaining, List.of(), "mix load"));
        }
        List<AudioTrack> candidates = filter(interleave(mixes), AudioTrack::getInfo, excludedKeys, excludedSongKeys, MAX_CANDIDATES);
        LOGGER.info("ai for-you found {} candidate(s) from {} seed(s)", candidates.size(), seeds.size());
        if (candidates.isEmpty()) return fromProfile(profile, manager, playingSongKeys, random);
        List<Integer> picks = picks(ask(profile, candidates, translator), candidates.size(), SHORTLIST);
        return new Pick(choose(shortlist(picks, candidates), random), seeds, false, !picks.isEmpty());
    }

    private static List<AudioTrack> mixOf(AudioPlayerManager manager, TasteProfile.Song seed, Set<String> seen) {
        List<AudioTrack> mix = new ArrayList<>();
        try {
            TrackRef track = seed.track();
            String videoId = track.identifier();
            if (!"youtube".equals(track.source())) {
                AudioTrack found = YoutubeLookup.searchFirst(manager, track.author() + " " + track.title());
                videoId = found == null ? null : found.getIdentifier();
            }
            if (videoId != null && !videoId.isBlank()) YoutubeLookup.collectMix(manager, videoId, seen, mix, MIX_LIMIT, false);
        } catch (RuntimeException e) {
            LOGGER.warn("ai for-you failed to load the mix of {}: {}", seed.track().title(), e.toString());
        }
        return mix;
    }

    @Nullable
    private static Pick fromProfile(TasteProfile profile, AudioPlayerManager manager, Set<String> playingSongKeys, Random random) {
        List<TasteProfile.Song> pool = new ArrayList<>();
        for (TasteProfile.Song song : profile.songs()) {
            if (!profile.recentSongKeys().contains(song.songKey()) && !playingSongKeys.contains(song.songKey())) pool.add(song);
        }
        for (TasteProfile.Song song : sample(pool, TasteProfile.Song::score, PROFILE_ATTEMPTS, random)) {
            AudioTrack track = await(CompletableFuture.supplyAsync(() -> load(manager, song.track()), TranslationJobs.EXECUTOR),
                    LOAD_TIMEOUT_MS, null, "profile song load");
            if (track != null) return new Pick(track, List.of(song), true, false);
        }
        return null;
    }

    @Nullable
    private static AudioTrack load(AudioPlayerManager manager, TrackRef track) {
        if (track.uri() != null) {
            try {
                AudioItem item = manager.loadItemSync(track.uri());
                if (item instanceof AudioTrack loaded) return loaded;
                if (item instanceof AudioPlaylist playlist && !playlist.getTracks().isEmpty()) {
                    return playlist.getSelectedTrack() != null ? playlist.getSelectedTrack() : playlist.getTracks().get(0);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("ai for-you failed to load {}: {}", track.uri(), e.toString());
            }
        }
        return YoutubeLookup.searchFirst(manager, track.author() + " " + track.title());
    }

    @Nullable
    private static JsonNode ask(TasteProfile profile, List<AudioTrack> candidates, TranslationClient translator) {
        if (!translator.isAvailable()) return null;
        List<AudioTrackInfo> infos = candidates.stream().map(AudioTrack::getInfo).toList();
        return await(CompletableFuture.supplyAsync(() -> {
            try {
                return translator.requestJson(SYSTEM_PROMPT, prompt(profile, infos), SCHEMA_NAME, schema(candidates.size()),
                        16 * SHORTLIST + 32, LlmPriority.INTERACTIVE);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, TranslationJobs.EXECUTOR), ASK_TIMEOUT_MS, null, "selection");
    }

    public static <T> T await(CompletableFuture<T> future, long timeoutMs, T fallback, String what) {
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            LOGGER.warn("ai for-you {} did not finish within {}ms", what, timeoutMs);
        } catch (ExecutionException e) {
            LOGGER.warn("ai for-you {} failed: {}", what, String.valueOf(e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return fallback;
    }

    static List<String> playingSongKeys(TrackRef track) {
        String catalog = track.songKey();
        String upload = SongKey.of(track.title(), track.author(), false);
        return catalog.equals(upload) ? List.of(catalog) : List.of(catalog, upload);
    }

    static String prompt(TasteProfile profile, List<AudioTrackInfo> candidates) {
        StringBuilder user = new StringBuilder("What this person listens to most, favourite first:\n<tracks>\n");
        for (TasteProfile.Song song : profile.songs().subList(0, Math.min(PROMPT_PROFILE, profile.songs().size()))) {
            user.append("- ").append(TrackHints.describe(song.info())).append('\n');
        }
        user.append("</tracks>\nCandidates:\n<candidates>\n");
        for (int i = 0; i < candidates.size(); i++) {
            user.append(i + 1).append(". ").append(TrackHints.describe(candidates.get(i))).append('\n');
        }
        return user.append("</candidates>\nPick the ").append(SHORTLIST).append(" candidates that fit this person best.").toString();
    }

    static ObjectNode schema(int candidates) {
        ObjectNode schema = MAPPER.createObjectNode();
        schema.put("type", "object");
        ObjectNode picks = schema.putObject("properties").putObject("picks");
        picks.put("type", "array");
        picks.put("minItems", 1);
        picks.put("maxItems", SHORTLIST);
        ObjectNode item = picks.putObject("items");
        item.put("type", "integer");
        item.put("minimum", 1);
        item.put("maximum", candidates);
        schema.putArray("required").add("picks");
        return schema;
    }

    static <T> List<T> sample(List<T> items, ToDoubleFunction<T> weight, int count, Random random) {
        List<T> pool = new ArrayList<>(items);
        List<T> chosen = new ArrayList<>();
        while (chosen.size() < count && !pool.isEmpty()) {
            double total = 0;
            for (T item : pool) total += Math.max(0, weight.applyAsDouble(item));
            int index = pool.size() - 1;
            if (total > 0) {
                double target = random.nextDouble() * total;
                for (int i = 0; i < pool.size(); i++) {
                    target -= Math.max(0, weight.applyAsDouble(pool.get(i)));
                    if (target < 0) {
                        index = i;
                        break;
                    }
                }
            } else {
                index = random.nextInt(pool.size());
            }
            chosen.add(pool.remove(index));
        }
        return chosen;
    }

    static <T> List<T> interleave(List<List<T>> lists) {
        List<T> merged = new ArrayList<>();
        int longest = lists.stream().mapToInt(List::size).max().orElse(0);
        for (int i = 0; i < longest; i++) {
            for (List<T> list : lists) {
                if (i < list.size()) merged.add(list.get(i));
            }
        }
        return merged;
    }

    static <T> List<T> filter(List<T> candidates, Function<T, AudioTrackInfo> info, Set<String> excludedKeys,
                              Set<String> excludedSongKeys, int limit) {
        Set<String> seen = new HashSet<>(excludedKeys);
        Set<String> songs = new HashSet<>(excludedSongKeys);
        List<T> kept = new ArrayList<>();
        for (T candidate : candidates) {
            if (kept.size() >= limit) break;
            AudioTrackInfo track = info.apply(candidate);
            if (!YoutubeLookup.isPlayableLength(track) || YoutubeLookup.isVariant(track)) continue;
            String songKey = SongKey.of(track.title, track.author, false);
            if (songs.contains(songKey) || !YoutubeLookup.markSeen(seen, track)) continue;
            songs.add(songKey);
            kept.add(candidate);
        }
        return kept;
    }

    static List<Integer> picks(@Nullable JsonNode answer, int candidates, int limit) {
        List<Integer> picked = new ArrayList<>();
        if (answer == null) return picked;
        Set<Integer> used = new HashSet<>();
        for (JsonNode pick : answer.path("picks")) {
            int n = pick.asInt(-1);
            if (n < 1 || n > candidates || !used.add(n)) continue;
            picked.add(n - 1);
            if (picked.size() >= limit) break;
        }
        return picked;
    }

    static <T> List<T> shortlist(List<Integer> picks, List<T> candidates) {
        if (picks.isEmpty()) return candidates.subList(0, Math.min(FALLBACK_POOL, candidates.size()));
        return picks.stream().map(candidates::get).toList();
    }

    static <T> T choose(List<T> shortlist, Random random) {
        return shortlist.get(random.nextInt(shortlist.size()));
    }
}
