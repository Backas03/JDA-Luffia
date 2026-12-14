package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.lyrics.LyricLine;
import kr.kro.backas.music.lyrics.LyricsJumps;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class PreciseOffset {

    static final long END_MARGIN_MS = 20_000;
    static final int MIN_LINES = 3;

    private PreciseOffset() {
    }

    public static List<LyricLine> select(List<LyricLine> lines, long capturedMs) {
        List<LyricLine> selected = new ArrayList<>();
        Set<Long> times = new HashSet<>();
        for (LyricLine line : lines) {
            if (line.timeMs() >= capturedMs - END_MARGIN_MS) continue;
            if (LyricsJumps.sung(line) && times.add(line.timeMs())) selected.add(line);
        }
        return selected.size() < MIN_LINES ? List.of() : selected;
    }

    public static Optional<LyricsAligner.Alignment> compute(List<LyricLine> sent, List<LineAlignClient.LineResult> results, long capturedMs) {
        if (sent.size() != results.size()) return Optional.empty();
        List<Long> offsets = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            Long onset = results.get(i).onsetMs();
            if (onset == null || onset < 0 || onset > capturedMs) continue;
            offsets.add(sent.get(i).timeMs() - onset);
        }
        if (offsets.size() < MIN_LINES) return Optional.empty();
        offsets.sort(Long::compare);
        long median = LyricsAligner.median(offsets);
        List<Long> agreeing = new ArrayList<>();
        for (long offset : offsets) {
            if (Math.abs(offset - median) <= LyricsAligner.MAX_DEVIATION_MS) agreeing.add(offset);
        }
        int required = Math.max(MIN_LINES, (int) Math.ceil(offsets.size() / 2.0));
        if (agreeing.size() < required) return Optional.empty();
        long refined = LyricsAligner.median(agreeing);
        long spread = agreeing.get(agreeing.size() - 1) - agreeing.get(0);
        return Optional.of(new LyricsAligner.Alignment(Math.round(refined / 10.0) * 10, agreeing.size(), spread));
    }

    public static long resolve(long offsetMs) {
        return Math.abs(offsetMs) < OffsetPolicy.TRUST_LYRICS_WITHIN_FINE_MS ? 0 : offsetMs;
    }
}
