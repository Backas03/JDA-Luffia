package kr.kro.backas.music.listening.summary;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class SummaryCanvas {

    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);
    private static final Map<String, BufferedImage> GLOWS = new ConcurrentHashMap<>();
    private static final int GLOW_CACHE = 64;
    private static final String ELLIPSIS = "…";

    final Graphics2D g;
    final BufferedImage image;

    SummaryCanvas(BufferedImage background) {
        image = new BufferedImage(background.getWidth(), background.getHeight(), BufferedImage.TYPE_INT_RGB);
        int[] from = ((DataBufferInt) background.getRaster().getDataBuffer()).getData();
        int[] to = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        System.arraycopy(from, 0, to, 0, to.length);
        g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    BufferedImage finish() {
        g.dispose();
        return image;
    }

    static double ease(double t) {
        double c = clamp(t);
        return 1 - Math.pow(1 - c, 3);
    }

    static double back(double t) {
        double c = clamp(t);
        double k = 1.9;
        return 1 + (k + 1) * Math.pow(c - 1, 3) + k * Math.pow(c - 1, 2);
    }

    static double clamp(double t) {
        return Math.max(0, Math.min(1, t));
    }

    static Color alpha(Color color, double alpha) {
        int a = (int) Math.round(color.getAlpha() * clamp(alpha));
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), a);
    }

    void panel(double x0, double y0, double x1, double y1, double alpha, double radius) {
        if (alpha <= 0) return;
        g.setColor(new Color(255, 255, 255, (int) Math.round(17 * clamp(alpha))));
        g.fill(new RoundRectangle2D.Double(x0, y0, x1 - x0, y1 - y0, radius * 2, radius * 2));
    }

    void roundRect(double x0, double y0, double x1, double y1, double radius, Color color) {
        if (x1 - x0 <= 0 || y1 - y0 <= 0 || color.getAlpha() == 0) return;
        double r = Math.min(radius * 2, Math.min(x1 - x0, y1 - y0));
        g.setColor(color);
        g.fill(new RoundRectangle2D.Double(x0, y0, x1 - x0, y1 - y0, r, r));
    }

    void image(BufferedImage source, double x, double y, double width, double height, double alpha) {
        if (alpha <= 0 || width < 1 || height < 1) return;
        Composite old = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) clamp(alpha)));
        if (Math.abs(width - source.getWidth()) < 0.5 && Math.abs(height - source.getHeight()) < 0.5) {
            g.drawImage(source, (int) Math.round(x), (int) Math.round(y), null);
        } else {
            g.drawImage(source, (int) Math.round(x), (int) Math.round(y), (int) Math.round(width), (int) Math.round(height), null);
        }
        g.setComposite(old);
    }

    void glow(double x0, double y0, double x1, double y1, Color color, double alpha, int blur, int radius) {
        if (alpha <= 0) return;
        int w = Math.max(1, (int) Math.round(x1 - x0));
        int h = Math.max(1, (int) Math.round(y1 - y0));
        int pad = blur * 3;
        String key = w + "x" + h + ":" + blur + ":" + radius + ":" + color.getRGB();
        BufferedImage sprite = GLOWS.get(key);
        if (sprite == null) {
            if (GLOWS.size() > GLOW_CACHE) GLOWS.clear();
            sprite = glowSprite(w, h, pad, blur, radius, color);
            GLOWS.put(key, sprite);
        }
        Composite old = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) clamp(alpha)));
        g.drawImage(sprite, (int) Math.round(x0) - pad, (int) Math.round(y0) - pad, null);
        g.setComposite(old);
    }

    private static BufferedImage glowSprite(int w, int h, int pad, int blur, int radius, Color color) {
        int width = w + pad * 2;
        int height = h + pad * 2;
        BufferedImage mask = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D mg = mask.createGraphics();
        mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        mg.setColor(Color.WHITE);
        double r = Math.min(radius * 2.0, Math.min(w, h));
        mg.fill(new RoundRectangle2D.Double(pad, pad, w, h, r, r));
        mg.dispose();
        int[] pixels = ((DataBufferInt) mask.getRaster().getDataBuffer()).getData();
        float[] alpha = new float[pixels.length];
        for (int i = 0; i < pixels.length; i++) alpha[i] = (pixels[i] >>> 24) / 255f;
        int box = Math.max(1, (int) Math.round(blur * 1.15));
        for (int pass = 0; pass < 3; pass++) {
            boxBlur(alpha, width, height, box, true);
            boxBlur(alpha, width, height, box, false);
        }
        int rgb = color.getRGB() & 0xffffff;
        for (int i = 0; i < pixels.length; i++) {
            int a = Math.min(255, Math.round(alpha[i] * 255));
            pixels[i] = (a << 24) | rgb;
        }
        return mask;
    }

    private static void boxBlur(float[] data, int width, int height, int radius, boolean horizontal) {
        int lines = horizontal ? height : width;
        int length = horizontal ? width : height;
        float[] line = new float[length];
        float scale = 1f / (radius * 2 + 1);
        for (int l = 0; l < lines; l++) {
            for (int i = 0; i < length; i++) line[i] = data[horizontal ? l * width + i : i * width + l];
            float sum = 0;
            for (int i = -radius; i <= radius; i++) sum += line[Math.max(0, Math.min(length - 1, i))];
            for (int i = 0; i < length; i++) {
                data[horizontal ? l * width + i : i * width + l] = sum * scale;
                sum += line[Math.min(length - 1, i + radius + 1)] - line[Math.max(0, i - radius)];
            }
        }
    }

    record Run(String text, Font font) {
    }

    static List<Run> runs(String text, float size, boolean bold) {
        Font primary = SummaryFonts.of(size, bold);
        Font fallback = SummaryFonts.fallback(size, bold);
        List<Run> runs = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        Font currentFont = null;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            Font font = primary.canDisplay(cp) || !fallback.canDisplay(cp) ? primary : fallback;
            if (currentFont != null && font != currentFont) {
                runs.add(new Run(current.toString(), currentFont));
                current.setLength(0);
            }
            currentFont = font;
            current.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        if (currentFont != null) runs.add(new Run(current.toString(), currentFont));
        return runs;
    }

    static double width(String text, float size, boolean bold) {
        double width = 0;
        for (Run run : runs(text, size, bold)) width += run.font().getStringBounds(run.text(), FRC).getWidth();
        return width;
    }

    double text(String text, double x, double y, float size, boolean bold, Color color) {
        if (text.isEmpty() || color.getAlpha() == 0) return x;
        Font primary = SummaryFonts.of(size, bold);
        FontMetrics metrics = g.getFontMetrics(primary);
        double baseline = y + metrics.getAscent() * 0.94;
        g.setColor(color);
        double cursor = x;
        for (Run run : runs(text, size, bold)) {
            g.setFont(run.font());
            g.drawString(run.text(), (float) cursor, (float) baseline);
            cursor += run.font().getStringBounds(run.text(), FRC).getWidth();
        }
        return cursor;
    }

    double textRight(String text, double right, double y, float size, boolean bold, Color color) {
        return text(text, right - width(text, size, bold), y, size, bold, color);
    }

    static String fit(String text, float size, boolean bold, double maxWidth) {
        if (width(text, size, bold) <= maxWidth) return text;
        int end = text.length();
        while (end > 0) {
            end = text.offsetByCodePoints(end, -1);
            String candidate = text.substring(0, end).stripTrailing() + ELLIPSIS;
            if (width(candidate, size, bold) <= maxWidth) return candidate;
        }
        return ELLIPSIS;
    }

    static float shrink(String text, float size, float min, boolean bold, double maxWidth) {
        float current = size;
        while (current > min && width(text, current, bold) > maxWidth) current -= 2;
        return current;
    }

    static List<String> wrap(String text, float size, boolean bold, double maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : text.split(" ")) {
            String trial = line.isEmpty() ? word : line + " " + word;
            if (width(trial, size, bold) <= maxWidth) {
                line = trial;
                continue;
            }
            if (!line.isEmpty()) lines.add(line);
            line = "";
            for (int i = 0; i < word.length(); ) {
                int cp = word.codePointAt(i);
                String next = line + new String(Character.toChars(cp));
                if (width(next, size, bold) <= maxWidth || line.isEmpty()) {
                    line = next;
                } else {
                    lines.add(line);
                    line = new String(Character.toChars(cp));
                }
                i += Character.charCount(cp);
            }
        }
        if (!line.isEmpty()) lines.add(line);
        if (lines.size() <= maxLines) return lines;
        List<String> kept = new ArrayList<>(lines.subList(0, maxLines));
        kept.set(maxLines - 1, fit(kept.get(maxLines - 1) + ELLIPSIS, size, bold, maxWidth));
        return kept;
    }
}
