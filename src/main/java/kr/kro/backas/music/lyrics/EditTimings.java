package kr.kro.backas.music.lyrics;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

final class EditTimings {

    private final List<Long> late = new ArrayList<>();
    private final List<Long> lineTook = new ArrayList<>();
    private final List<Long> otherTook = new ArrayList<>();
    private long leastLead = Long.MAX_VALUE;
    private long mostLead = Long.MIN_VALUE;
    private int failed;

    synchronized void sent(long lateMs, long leadMs) {
        late.add(lateMs);
        leastLead = Math.min(leastLead, leadMs);
        mostLead = Math.max(mostLead, leadMs);
    }

    synchronized void answered(long tookMs, boolean line) {
        (line ? lineTook : otherTook).add(tookMs);
    }

    synchronized void failed() {
        failed++;
    }

    @Nullable
    synchronized String summary() {
        if (late.isEmpty() || lineTook.isEmpty()) return null;
        return late.size() + " lines sent " + spread(late) + " after they were due with a lead of " + leastLead + ".." + mostLead + "ms; "
                + lineTook.size() + " line edits took " + spread(lineTook) + "; "
                + otherTook.size() + " other edits" + (otherTook.isEmpty() ? "" : " took " + spread(otherTook)) + "; " + failed + " failed";
    }

    static String spread(List<Long> values) {
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(Long::compare);
        return "median " + at(sorted, 0.5) + "ms, p90 " + at(sorted, 0.9) + "ms, max " + sorted.get(sorted.size() - 1) + "ms";
    }

    static long at(List<Long> sorted, double share) {
        return sorted.get((int) Math.min(sorted.size() - 1, Math.round(share * (sorted.size() - 1))));
    }
}
