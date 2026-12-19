package kr.kro.backas.music.lyrics.sync;

import kr.kro.backas.music.lyrics.LyricLine;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public final class AlignedTimestamps {

    static final double MIN_PLACED_SHARE = 0.9;
    static final double MIN_MEDIAN_CONFIDENCE = 0.17;
    static final double MAX_PHONE_ERROR_RATE = 0.65;
    static final String KANA_TARGETS = "kana";

    public record Verdict(boolean accepted, int placed, double medianConfidence, @Nullable Double phoneErrorRate,
                          boolean byPhoneErrorRate, @Nullable String reason) {

        public String scores() {
            String median = String.format("median confidence %.2f", medianConfidence);
            if (phoneErrorRate == null) return median;
            String rate = String.format("phone error rate %.2f", phoneErrorRate);
            return byPhoneErrorRate ? rate + ", " + median : median + ", " + rate;
        }
    }

    private AlignedTimestamps() {
    }

    public static Verdict judge(LineAlignClient.Answer answer, int lineCount, long audioMs) {
        List<LineAlignClient.LineResult> results = answer.lines();
        List<Double> confidences = new ArrayList<>();
        for (LineAlignClient.LineResult result : results) {
            if (placed(result, audioMs)) confidences.add(result.confidence());
        }
        int placed = confidences.size();
        double median = median(confidences);
        Double rate = answer.phoneErrorRate();
        boolean byRate = answer.targets() != null && !KANA_TARGETS.equals(answer.targets());
        int total = results.size();
        if (total != lineCount) return new Verdict(false, placed, median, rate, byRate, total + " results for " + lineCount + " lines");
        if (total < LyricsTimestamper.MIN_MATCHED) return new Verdict(false, placed, median, rate, byRate, "only " + total + " lines");
        if (placed < total * MIN_PLACED_SHARE) {
            return new Verdict(false, placed, median, rate, byRate, "only " + placed + " of " + total + " lines placed");
        }
        if (byRate && rate == null) {
            return new Verdict(false, placed, median, null, true, "a non-kana answer came without a phone error rate");
        }
        if (byRate && !(rate >= 0 && rate <= MAX_PHONE_ERROR_RATE)) {
            String problem = rate > MAX_PHONE_ERROR_RATE ? " is too high" : " is invalid";
            return new Verdict(false, placed, median, rate, true, "phone error rate " + String.format("%.2f", rate) + problem);
        }
        if (!byRate && median < MIN_MEDIAN_CONFIDENCE) {
            return new Verdict(false, placed, median, rate, false, "median confidence " + String.format("%.2f", median) + " is too low");
        }
        return new Verdict(true, placed, median, rate, byRate, null);
    }

    public static LyricsTimestamper.Result build(List<String> lines, List<LineAlignClient.LineResult> results, long audioMs) {
        int count = lines.size();
        long[] times = new long[count];
        boolean[] placed = new boolean[count];
        int matched = 0;
        int first = -1;
        int last = -1;
        for (int i = 0; i < count; i++) {
            LineAlignClient.LineResult result = i < results.size() ? results.get(i) : null;
            if (result == null || !placed(result, audioMs)) continue;
            times[i] = result.onsetMs();
            placed[i] = true;
            matched++;
            if (first < 0) first = i;
            last = i;
        }
        long gap = LyricsTimestamper.MIN_GAP_MS;
        if (first < 0) {
            for (int i = 0; i < count; i++) times[i] = Math.min(Math.max(0, audioMs), i * gap);
        } else {
            long from = Math.max(0, times[first] - first * gap);
            for (int i = 0; i < first; i++) times[i] = from + (times[first] - from) * i / first;
            int previous = first;
            for (int i = first + 1; i <= last; i++) {
                if (!placed[i]) continue;
                for (int k = previous + 1; k < i; k++) {
                    times[k] = times[previous] + (times[i] - times[previous]) * (k - previous) / (i - previous);
                }
                previous = i;
            }
            for (int i = first + 1; i <= last; i++) {
                if (times[i] < times[i - 1] + gap) times[i] = times[i - 1] + gap;
            }
            if (times[last] > audioMs) {
                times[last] = Math.max(0, audioMs - LyricsTimestamper.TAIL_MARGIN_MS);
                for (int i = last - 1; i >= 0 && times[i] > times[i + 1] - gap; i--) times[i] = Math.max(0, times[i + 1] - gap);
            }
            long ceiling = Math.max(times[last], Math.min(audioMs, Math.max(times[last] + gap, audioMs - LyricsTimestamper.TAIL_MARGIN_MS)));
            for (int i = last + 1; i < count; i++) times[i] = Math.min(ceiling, times[i - 1] + LyricsTimestamper.FILL_GAP_MS);
        }
        List<LyricLine> timed = new ArrayList<>(count);
        for (int i = 0; i < count; i++) timed.add(new LyricLine(times[i], lines.get(i)));
        return new LyricsTimestamper.Result(timed, matched, count);
    }

    private static boolean placed(LineAlignClient.LineResult result, long audioMs) {
        Long onset = result.onsetMs();
        return onset != null && onset >= 0 && onset <= audioMs;
    }

    private static double median(List<Double> values) {
        if (values.isEmpty()) return 0;
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compare);
        int size = sorted.size();
        return size % 2 == 1 ? sorted.get(size / 2) : (sorted.get(size / 2 - 1) + sorted.get(size / 2)) / 2;
    }
}
