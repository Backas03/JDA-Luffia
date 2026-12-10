package kr.kro.backas.music.listening.summary;

import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

public record SummaryStyle(float hue, float saturation, Color accent, Color accentSoft, Color accentHigh, Color base) {

    static final Color TEXT = new Color(245, 245, 250);
    static final Color SUB = new Color(168, 168, 182);
    static final Color DIM = new Color(120, 120, 136);
    static final Color GOLD = new Color(253, 224, 140);
    static final Color BODY = new Color(228, 228, 238);
    private static final float DEFAULT_HUE = 0.955f;
    private static final float DEFAULT_SATURATION = 0.85f;
    private static final int SAMPLE = 48;
    private static final int HUE_BINS = 24;

    public static SummaryStyle of(@Nullable BufferedImage art) {
        if (art == null) return from(DEFAULT_HUE, DEFAULT_SATURATION);
        BufferedImage small = new BufferedImage(SAMPLE, SAMPLE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(art, 0, 0, SAMPLE, SAMPLE, null);
        g.dispose();
        double[] score = new double[HUE_BINS];
        double[] sumX = new double[HUE_BINS];
        double[] sumY = new double[HUE_BINS];
        double[] sumSat = new double[HUE_BINS];
        double[] count = new double[HUE_BINS];
        for (int y = 0; y < SAMPLE; y++) {
            for (int x = 0; x < SAMPLE; x++) {
                float[] hls = hls(small.getRGB(x, y));
                float l = hls[1];
                float s = hls[2];
                if (l < 0.08f || l > 0.92f || s < 0.15f) continue;
                int bin = Math.min(HUE_BINS - 1, (int) (hls[0] * HUE_BINS));
                double weight = s * s * (0.3 + Math.min(l, 1 - l));
                score[bin] += weight;
                sumX[bin] += Math.cos(hls[0] * 2 * Math.PI) * weight;
                sumY[bin] += Math.sin(hls[0] * 2 * Math.PI) * weight;
                sumSat[bin] += s;
                count[bin]++;
            }
        }
        int best = -1;
        for (int bin = 0; bin < HUE_BINS; bin++) {
            double total = score[bin] + 0.5 * (score[(bin + 1) % HUE_BINS] + score[(bin + HUE_BINS - 1) % HUE_BINS]);
            if (best < 0 || total > score[best] + 0.5 * (score[(best + 1) % HUE_BINS] + score[(best + HUE_BINS - 1) % HUE_BINS])) best = bin;
        }
        if (best < 0 || score[best] <= 0) return from(DEFAULT_HUE, DEFAULT_SATURATION);
        double angle = Math.atan2(sumY[best], sumX[best]) / (2 * Math.PI);
        float hue = (float) (angle < 0 ? angle + 1 : angle);
        return from(hue, (float) Math.max(0.55, sumSat[best] / count[best]));
    }

    static SummaryStyle from(float hue, float saturation) {
        float s = Math.max(0.55f, Math.min(1f, saturation));
        return new SummaryStyle(hue, s, tone(hue, 0.68f, Math.min(1f, s + 0.2f)), tone(hue, 0.60f, s * 0.8f),
                tone(hue, 0.86f, s * 0.7f), tone(hue, 0.06f, 0.35f));
    }

    Color glow(float hueShift, float lightness) {
        return tone(hue + hueShift, lightness, saturation);
    }

    Color genre(int index) {
        return tone(hue + 0.05f * index, 0.66f - 0.07f * index, saturation * (1 - 0.12f * index));
    }

    static Color tone(float hue, float lightness, float saturation) {
        float h = ((hue % 1f) + 1f) % 1f;
        float l = Math.max(0f, Math.min(1f, lightness));
        float s = Math.max(0f, Math.min(1f, saturation));
        if (s == 0f) return new Color(l, l, l);
        float q = l < 0.5f ? l * (1 + s) : l + s - l * s;
        float p = 2 * l - q;
        return new Color(channel(p, q, h + 1f / 3), channel(p, q, h), channel(p, q, h - 1f / 3));
    }

    private static float channel(float p, float q, float t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        float v;
        if (t < 1f / 6) v = p + (q - p) * 6 * t;
        else if (t < 0.5f) v = q;
        else if (t < 2f / 3) v = p + (q - p) * (2f / 3 - t) * 6;
        else v = p;
        return Math.max(0f, Math.min(1f, v));
    }

    static float[] hls(int rgb) {
        float r = ((rgb >> 16) & 0xff) / 255f;
        float g = ((rgb >> 8) & 0xff) / 255f;
        float b = (rgb & 0xff) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2;
        if (max == min) return new float[]{0, l, 0};
        float d = max - min;
        float s = l > 0.5f ? d / (2 - max - min) : d / (max + min);
        float h;
        if (max == r) h = (g - b) / d + (g < b ? 6 : 0);
        else if (max == g) h = (b - r) / d + 2;
        else h = (r - g) / d + 4;
        return new float[]{h / 6, l, s};
    }
}
