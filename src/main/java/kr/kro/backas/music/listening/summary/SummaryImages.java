package kr.kro.backas.music.listening.summary;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

public final class SummaryImages {

    private static final Logger LOGGER = LoggerFactory.getLogger(SummaryImages.class);
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int PLACEHOLDER_MAX = 120;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private SummaryImages() {
    }

    @Nullable
    public static BufferedImage firstSquare(List<String> urls) {
        for (String url : urls) {
            BufferedImage image = download(url);
            if (image != null) return square(image);
        }
        return null;
    }

    @Nullable
    public static BufferedImage download(@Nullable String url) {
        if (url == null || url.isBlank() || !url.startsWith("http")) return null;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6)).GET().build();
            HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length == 0 || response.body().length > MAX_BYTES) return null;
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.body()));
            if (image == null || image.getWidth() <= PLACEHOLDER_MAX && image.getHeight() <= PLACEHOLDER_MAX) return null;
            return image;
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.debug("could not download {}: {}", url, e.toString());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static BufferedImage square(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        int top = 0;
        int height = h;
        if (Math.abs(w * 3 - h * 4) <= 4) {
            height = w * 9 / 16;
            top = (h - height) / 2;
        }
        int side = Math.min(w, height);
        int x = (w - side) / 2;
        int y = top + (height - side) / 2;
        BufferedImage out = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(image, 0, 0, side, side, x, y, x + side, y + side, null);
        g.dispose();
        return out;
    }

    static BufferedImage scaled(BufferedImage image, int width, int height) {
        BufferedImage current = image;
        int cw = image.getWidth();
        int ch = image.getHeight();
        while (cw / 2 >= width && ch / 2 >= height) {
            cw /= 2;
            ch /= 2;
            current = draw(current, cw, ch);
        }
        return draw(current, width, height);
    }

    static BufferedImage rounded(BufferedImage image, int size, int radius) {
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(java.awt.Color.WHITE);
        if (radius >= size / 2) g.fill(new Ellipse2D.Double(0, 0, size, size));
        else g.fill(new RoundRectangle2D.Double(0, 0, size, size, radius * 2.0, radius * 2.0));
        g.setComposite(AlphaComposite.SrcIn);
        g.drawImage(scaled(image, size, size), 0, 0, null);
        g.dispose();
        return out;
    }

    private static BufferedImage draw(BufferedImage image, int width, int height) {
        BufferedImage out = new BufferedImage(Math.max(1, width), Math.max(1, height), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(image, 0, 0, out.getWidth(), out.getHeight(), null);
        g.dispose();
        return out;
    }
}
