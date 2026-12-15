package kr.kro.backas.music.lyrics;

import kr.kro.backas.config.Config;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class EditLatency {

    public static final long INITIAL_LEAD_MS = Config.get().lyrics().lead().initialMs();
    public static final long MIN_LEAD_MS = Config.get().lyrics().lead().minMs();
    public static final long MAX_LEAD_MS = Config.get().lyrics().lead().maxMs();
    public static final long RENDER_MARGIN_MS = Config.get().lyrics().lead().renderMarginMs();
    static final long MAX_SAMPLE_MS = 5000;
    static final double ALPHA = 0.3;
    static final int SETTLE_SAMPLES = 7;
    static final long SHIFT_STEP_MS = 60;
    private static final int MAX_CHANNELS = 2000;

    private record Estimate(double average, int steady, int drift) {
        Estimate plus(long sample) {
            double step = ALPHA * (sample - average);
            int direction = Math.abs(step) >= SHIFT_STEP_MS ? (int) Math.signum(step) : 0;
            boolean shifted = direction != 0 && direction == drift;
            return new Estimate(average + step, shifted ? 1 : Math.min(SETTLE_SAMPLES, steady + 1), direction);
        }
    }

    private static final Map<Long, Estimate> ESTIMATES = new ConcurrentHashMap<>();

    private EditLatency() {
    }

    public static void record(long channelId, long latencyMs) {
        if (latencyMs < 0 || latencyMs > MAX_SAMPLE_MS) return;
        if (ESTIMATES.size() >= MAX_CHANNELS && !ESTIMATES.containsKey(channelId)) ESTIMATES.clear();
        ESTIMATES.merge(channelId, new Estimate(latencyMs, 1, 0), (old, first) -> old.plus(latencyMs));
    }

    public static long leadMs(long channelId) {
        Estimate estimate = ESTIMATES.get(channelId);
        if (estimate == null) return INITIAL_LEAD_MS;
        return Math.max(MIN_LEAD_MS, Math.min(MAX_LEAD_MS, Math.round(estimate.average()) + RENDER_MARGIN_MS));
    }

    public static boolean isSettling(long channelId) {
        Estimate estimate = ESTIMATES.get(channelId);
        return estimate == null || estimate.steady() < SETTLE_SAMPLES;
    }

    static void reset() {
        ESTIMATES.clear();
    }
}
