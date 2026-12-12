package kr.kro.backas.music.tts;

import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class VoiceSegments {
    public static final int RATE = 24000;
    static final double MIN_SECONDS = 2.0;
    static final double MAX_SECONDS = 10.0;
    static final double POOL_SECONDS = 30.0;
    public static final double USABLE_SECONDS = 6.0;
    static final double FULL_LENGTH_SECONDS = 8.0;
    static final double MIN_RMS = 0.01;
    static final double QUIET_RMS = 0.03;
    static final double LOUD_RMS = 0.3;
    static final double MAX_CLIPPED_RATIO = 0.01;
    static final int CLIP_LEVEL = 32700;
    static final double TRIM_RATIO = 0.05;
    static final int TRIM_FLOOR = 300;
    static final int PADDING_SAMPLES = RATE * 40 / 1000;
    private static final int WAV_HEADER = 44;

    public enum Verdict { KEPT, TOO_SHORT, TOO_QUIET, CLIPPED }

    public record Segment(short[] pcm, double seconds, double score, long addedAt) {
    }

    public record Evaluation(Verdict verdict, @Nullable Segment segment) {
    }

    private VoiceSegments() {
    }

    public static short[] toMono24k(byte[] stereo48kBigEndian) {
        int frames = stereo48kBigEndian.length / 4;
        short[] out = new short[frames / 2];
        for (int i = 0; i < out.length; i++) {
            int base = i * 8;
            int sum = sample(stereo48kBigEndian, base) + sample(stereo48kBigEndian, base + 2)
                    + sample(stereo48kBigEndian, base + 4) + sample(stereo48kBigEndian, base + 6);
            out[i] = (short) Math.round(sum / 4.0);
        }
        return out;
    }

    private static int sample(byte[] data, int offset) {
        return (short) ((data[offset] << 8) | (data[offset + 1] & 0xFF));
    }

    static short[] trim(short[] pcm) {
        int peak = 0;
        for (short value : pcm) peak = Math.max(peak, Math.abs(value));
        int threshold = Math.max(TRIM_FLOOR, (int) (peak * TRIM_RATIO));
        if (peak < threshold) return new short[0];
        int first = 0;
        while (first < pcm.length && Math.abs(pcm[first]) < threshold) first++;
        int last = pcm.length - 1;
        while (last > first && Math.abs(pcm[last]) < threshold) last--;
        int from = Math.max(0, first - PADDING_SAMPLES);
        int to = Math.min(pcm.length, last + 1 + PADDING_SAMPLES);
        short[] out = new short[to - from];
        System.arraycopy(pcm, from, out, 0, out.length);
        return out;
    }

    static double rms(short[] pcm) {
        if (pcm.length == 0) return 0;
        double sum = 0;
        for (short value : pcm) sum += (double) value * value;
        return Math.sqrt(sum / pcm.length) / 32768.0;
    }

    static double clippedRatio(short[] pcm) {
        if (pcm.length == 0) return 0;
        int clipped = 0;
        for (short value : pcm) if (Math.abs(value) >= CLIP_LEVEL) clipped++;
        return (double) clipped / pcm.length;
    }

    static double score(double seconds, double rms) {
        double length = Math.min(seconds, FULL_LENGTH_SECONDS) / FULL_LENGTH_SECONDS;
        double loudness = rms < QUIET_RMS ? rms / QUIET_RMS : rms > LOUD_RMS ? LOUD_RMS / rms : 1.0;
        return length * loudness;
    }

    public static Evaluation evaluate(short[] mono24k, long now) {
        short[] voiced = trim(mono24k);
        if (voiced.length < MIN_SECONDS * RATE) return new Evaluation(Verdict.TOO_SHORT, null);
        if (voiced.length > MAX_SECONDS * RATE) {
            short[] capped = new short[(int) (MAX_SECONDS * RATE)];
            System.arraycopy(voiced, 0, capped, 0, capped.length);
            voiced = capped;
        }
        double rms = rms(voiced);
        if (rms < MIN_RMS) return new Evaluation(Verdict.TOO_QUIET, null);
        if (clippedRatio(voiced) > MAX_CLIPPED_RATIO) return new Evaluation(Verdict.CLIPPED, null);
        double seconds = (double) voiced.length / RATE;
        return new Evaluation(Verdict.KEPT, new Segment(voiced, seconds, score(seconds, rms), now));
    }

    public static List<Segment> pool(List<Segment> kept, Segment candidate) {
        List<Segment> ranked = new ArrayList<>(kept);
        ranked.add(candidate);
        ranked.sort(Comparator.comparingDouble(Segment::score).reversed().thenComparingLong(Segment::addedAt));
        List<Segment> result = new ArrayList<>();
        double total = 0;
        for (Segment segment : ranked) {
            if (total + segment.seconds() > POOL_SECONDS + 1e-9) continue;
            result.add(segment);
            total += segment.seconds();
        }
        return result;
    }

    public static double totalSeconds(List<Segment> segments) {
        double total = 0;
        for (Segment segment : segments) total += segment.seconds();
        return total;
    }

    public static boolean usable(double seconds) {
        return seconds >= USABLE_SECONDS;
    }

    public static byte[] wav(short[] pcm) {
        int dataBytes = pcm.length * 2;
        ByteBuffer buffer = ByteBuffer.allocate(WAV_HEADER + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[]{'R', 'I', 'F', 'F'}).putInt(36 + dataBytes).put(new byte[]{'W', 'A', 'V', 'E'});
        buffer.put(new byte[]{'f', 'm', 't', ' '}).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        buffer.put(new byte[]{'d', 'a', 't', 'a'}).putInt(dataBytes);
        for (short value : pcm) buffer.putShort(value);
        return buffer.array();
    }

    @Nullable
    public static short[] readWav(byte[] wav) {
        if (wav.length < 12 || wav[0] != 'R' || wav[1] != 'I' || wav[2] != 'F' || wav[3] != 'F') return null;
        ByteBuffer buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        long at = 12;
        while (at + 8 <= wav.length) {
            int offset = (int) at;
            String id = new String(wav, offset, 4, StandardCharsets.US_ASCII);
            long size = buffer.getInt(offset + 4) & 0xFFFFFFFFL;
            if (id.equals("data")) {
                long bytes = Math.min(size, wav.length - at - 8);
                short[] pcm = new short[(int) (bytes / 2)];
                for (int i = 0; i < pcm.length; i++) pcm[i] = buffer.getShort(offset + 8 + i * 2);
                return pcm;
            }
            at += 8 + size + (size & 1);
        }
        return null;
    }
}
