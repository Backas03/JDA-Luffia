package kr.kro.backas.music.listening.summary;

import kr.kro.backas.music.listening.ListeningStore;
import kr.kro.backas.music.service.youtube.YoutubeService;
import org.jetbrains.annotations.Nullable;

import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

public record ListeningReport(Period.Range range, long totalMs, int tracks, int plays, int requests, long[] hourly,
                              List<Share> genres, @Nullable Day bestDay, @Nullable Session longestSession,
                              int newTracks, @Nullable Track topNew, @Nullable Skip fastestSkip, List<Track> top,
                              Ranking guild, Ranking global) {

    static final long SESSION_GAP_MS = 10 * 60_000L;
    static final int TOP_TRACKS = 5;
    static final int RANK_ROWS = 6;
    static final int GENRE_SLOTS = 5;
    private static final Pattern NOTE = Pattern.compile(
            "\\s*[\\[(【（][^\\])】）]*(?i:mv|m/v|official|music video|lyric|audio|teaser|가사|visualizer|live|full ver)[^\\])】）]*[\\])】）]");
    private static final Map<String, String> GENRE_LABELS = Map.ofEntries(
            Map.entry("vocaloid", "보컬로이드"), Map.entry("anime", "애니메이션"), Map.entry("j-pop", "J-pop"),
            Map.entry("j-rock", "J-rock"), Map.entry("k-pop", "K-pop"), Map.entry("k-ballad", "K-발라드"),
            Map.entry("hip-hop", "힙합"), Map.entry("r&b", "R&B"), Map.entry("pop", "팝"), Map.entry("rock", "록"),
            Map.entry("ballad", "발라드"), Map.entry("edm", "EDM"), Map.entry("jazz", "재즈"),
            Map.entry("classical", "클래식"), Map.entry("ost", "OST"), Map.entry("game", "게임"));
    static final String OTHER = "기타";
    private static final List<String> SEPARATORS = List.of(" | ", "｜", " / ", " // ");
    private static final int SHORT_TITLE = 24;

    public record Share(String label, double ratio) {
    }

    public record Day(LocalDate date, long ms) {
    }

    public record Session(LocalDateTime start, long ms) {
    }

    public record Track(String songKey, String title, String author, int count, long ms, List<String> artwork) {
    }

    public record Skip(String title, long averageMs) {
    }

    public record RankEntry(int rank, long userId, long ms, boolean me) {
    }

    public record Ranking(int rank, int size, long myMs, long gapMs, List<RankEntry> entries) {

        public boolean ranked() {
            return rank > 0;
        }

        public int topPercent() {
            return size == 0 || rank == 0 ? 0 : Math.max(1, (int) Math.ceil(rank * 100.0 / size));
        }
    }

    public boolean isEmpty() {
        return plays == 0 || totalMs <= 0;
    }

    public int peakHour() {
        int peak = 0;
        for (int hour = 1; hour < hourly.length; hour++) if (hourly[hour] > hourly[peak]) peak = hour;
        return peak;
    }

    public static ListeningReport build(ListeningStore.ReportSource source, long userId, Period.Range range,
                                        Function<String, String> genreOf) {
        List<ListeningStore.ListenRow> rows = source.rows();
        long total = 0;
        long[] hourly = new long[24];
        Map<LocalDate, Long> days = new HashMap<>();
        Map<String, TrackAcc> tracks = new LinkedHashMap<>();
        Map<String, long[]> skips = new HashMap<>();
        Map<String, String> skipTitles = new HashMap<>();
        Map<String, Long> genreMs = new HashMap<>();
        Session longest = null;
        long sessionStart = 0;
        long sessionMs = 0;
        long sessionEnd = Long.MIN_VALUE;
        for (ListeningStore.ListenRow row : rows) {
            long ms = Math.max(0, row.listenedMs());
            total += ms;
            LocalDateTime at = LocalDateTime.ofInstant(Instant.ofEpochMilli(row.startedAt()), Period.ZONE);
            hourly[at.getHour()] += ms;
            days.merge(at.toLocalDate(), ms, Long::sum);
            TrackAcc track = tracks.computeIfAbsent(row.songKey(), key -> new TrackAcc());
            track.count++;
            track.ms += ms;
            track.title = displayTitle(row.title());
            track.author = row.author();
            addArtwork(track.artwork, row);
            if ("skipped".equals(row.outcome()) && row.endedBy() != null && row.endedBy() == userId) {
                long[] acc = skips.computeIfAbsent(row.songKey(), key -> new long[2]);
                acc[0] += Math.max(0, row.playedMs());
                acc[1]++;
                skipTitles.put(row.songKey(), displayTitle(row.title()));
            }
            String genre = genreOf.apply(row.identifier());
            if (genre != null) genreMs.merge(GENRE_LABELS.getOrDefault(genre, OTHER), ms, Long::sum);
            if (sessionEnd == Long.MIN_VALUE || row.startedAt() - sessionEnd > SESSION_GAP_MS) {
                sessionStart = row.startedAt();
                sessionMs = 0;
            }
            sessionMs += ms;
            sessionEnd = Math.max(sessionEnd, row.startedAt() + ms);
            if (longest == null || sessionMs > longest.ms()) {
                longest = new Session(LocalDateTime.ofInstant(Instant.ofEpochMilli(sessionStart), Period.ZONE), sessionMs);
            }
        }
        Day bestDay = null;
        for (Map.Entry<LocalDate, Long> day : days.entrySet()) {
            if (bestDay == null || day.getValue() > bestDay.ms()
                    || day.getValue() == bestDay.ms() && day.getKey().isBefore(bestDay.date())) {
                bestDay = new Day(day.getKey(), day.getValue());
            }
        }
        List<Track> ranked = new ArrayList<>();
        tracks.forEach((key, acc) -> ranked.add(new Track(key, acc.title, acc.author, acc.count, acc.ms, List.copyOf(acc.artwork))));
        ranked.sort(Comparator.comparingInt(Track::count).reversed().thenComparing(Comparator.comparingLong(Track::ms).reversed()));
        int newTracks = 0;
        Track topNew = null;
        for (Track track : ranked) {
            if (!source.newSongKeys().contains(track.songKey())) continue;
            newTracks++;
            if (topNew == null) topNew = track;
        }
        Skip fastest = null;
        for (Map.Entry<String, long[]> skip : skips.entrySet()) {
            long average = skip.getValue()[0] / skip.getValue()[1];
            if (fastest == null || average < fastest.averageMs()) fastest = new Skip(skipTitles.get(skip.getKey()), average);
        }
        return new ListeningReport(range, total, tracks.size(), rows.size(), source.requests(), hourly,
                shares(genreMs), bestDay, longest == null || longest.ms() <= 0 ? null : longest, newTracks, topNew,
                fastest, ranked.subList(0, Math.min(TOP_TRACKS, ranked.size())), ranking(source.guild(), userId, true),
                ranking(source.global(), userId, false));
    }

    static List<Share> shares(Map<String, Long> genreMs) {
        long total = genreMs.values().stream().mapToLong(Long::longValue).sum();
        if (total <= 0) return List.of();
        List<Map.Entry<String, Long>> entries = new ArrayList<>(genreMs.entrySet());
        entries.sort(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        List<Share> shares = new ArrayList<>();
        long other = 0;
        for (Map.Entry<String, Long> entry : entries) {
            if (!OTHER.equals(entry.getKey()) && shares.size() < GENRE_SLOTS - 1) {
                shares.add(new Share(entry.getKey(), entry.getValue() / (double) total));
            } else {
                other += entry.getValue();
            }
        }
        if (other > 0) shares.add(new Share(OTHER, other / (double) total));
        return List.copyOf(shares);
    }

    static Ranking ranking(List<ListeningStore.Total> totals, long userId, boolean withEntries) {
        int index = -1;
        for (int i = 0; i < totals.size(); i++) {
            if (totals.get(i).userId() == userId) {
                index = i;
                break;
            }
        }
        long mine = index < 0 ? 0 : totals.get(index).listenedMs();
        long gap = 0;
        if (index > 0) gap = totals.get(index - 1).listenedMs() - mine;
        else if (index == 0 && totals.size() > 1) gap = mine - totals.get(1).listenedMs();
        List<RankEntry> entries = new ArrayList<>();
        if (withEntries) {
            List<Integer> shown = new ArrayList<>();
            if (totals.size() <= RANK_ROWS || index < RANK_ROWS) {
                for (int i = 0; i < Math.min(RANK_ROWS, totals.size()); i++) shown.add(i);
            } else {
                for (int i = 0; i < RANK_ROWS - 3; i++) shown.add(i);
                shown.add(index - 1);
                shown.add(index);
                if (index + 1 < totals.size()) shown.add(index + 1);
            }
            for (int i : shown) {
                ListeningStore.Total total = totals.get(i);
                entries.add(new RankEntry(i + 1, total.userId(), total.listenedMs(), i == index));
            }
        }
        return new Ranking(index + 1, totals.size(), mine, gap, List.copyOf(entries));
    }

    static String displayTitle(String title) {
        String normalized = Normalizer.normalize(title, Normalizer.Form.NFKC).replaceAll("\s+", " ");
        String cleaned = NOTE.matcher(normalized).replaceAll("").strip();
        return cleaned.isEmpty() ? normalized.strip() : cleaned;
    }

    static String shortTitle(String title) {
        String shortened = title;
        for (String separator : SEPARATORS) {
            int at = shortened.indexOf(separator);
            if (at > 0) shortened = shortened.substring(0, at).strip();
        }
        if (shortened.codePointCount(0, shortened.length()) <= SHORT_TITLE) return shortened;
        return shortened.substring(0, shortened.offsetByCodePoints(0, SHORT_TITLE)).strip() + "…";
    }

    private static void addArtwork(List<String> artwork, ListeningStore.ListenRow row) {
        if (row.artworkUrl() != null && !row.artworkUrl().isBlank() && !artwork.contains(row.artworkUrl())) {
            artwork.add(0, row.artworkUrl());
        }
        String videoId = YoutubeService.extractVideoId(row.uri());
        if (videoId == null && "youtube".equals(row.source())) videoId = row.identifier();
        if (videoId == null || videoId.isBlank()) return;
        for (String size : List.of("maxresdefault", "sddefault", "hqdefault")) {
            String url = "https://i.ytimg.com/vi/" + videoId + "/" + size + ".jpg";
            if (!artwork.contains(url)) artwork.add(url);
        }
    }

    private static final class TrackAcc {
        int count;
        long ms;
        String title = "";
        String author = "";
        final List<String> artwork = new ArrayList<>();
    }
}
