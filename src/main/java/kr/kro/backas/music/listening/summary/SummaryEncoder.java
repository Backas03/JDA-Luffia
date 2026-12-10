package kr.kro.backas.music.listening.summary;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class SummaryEncoder {

    private static final Logger LOGGER = LoggerFactory.getLogger(SummaryEncoder.class);
    public static final long MAX_BYTES = 9_500_000L;
    private static final int TIMEOUT_SECONDS = 60;
    private static final int HOLD_FRAMES = SummaryRenderer.FPS;
    private static final Semaphore SLOT = new Semaphore(2);
    private static final ScheduledExecutorService KILLER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "listening-summary-ffmpeg-deadline");
        thread.setDaemon(true);
        return thread;
    });

    public record Encoded(String fileName, byte[] data, boolean animated) {
    }

    private final String ffmpeg;
    private volatile boolean missing;

    public SummaryEncoder(@Nullable String ffmpeg) {
        this.ffmpeg = ffmpeg == null || ffmpeg.isBlank() ? "ffmpeg" : ffmpeg.trim();
    }

    public Encoded encode(SummaryRenderer renderer, SummaryRenderer.Page page) throws InterruptedException {
        if (!missing) {
            SLOT.acquire();
            try {
                byte[] webp = animate(renderer, page);
                if (webp != null && webp.length <= MAX_BYTES) return new Encoded(page.file(), webp, true);
                if (webp != null) LOGGER.info("listening summary page {} was {} bytes, sending a still image", page, webp.length);
            } finally {
                SLOT.release();
            }
        }
        return still(renderer, page);
    }

    public Encoded still(SummaryRenderer renderer, SummaryRenderer.Page page) {
        return new Encoded(page.stillFile(), png(renderer.last(page)), false);
    }

    static List<String> command(String ffmpeg, Path output) {
        String size = SummaryRenderer.WIDTH + "x" + SummaryRenderer.HEIGHT;
        return List.of(ffmpeg, "-hide_banner", "-nostdin", "-nostats", "-loglevel", "error", "-y",
                "-f", "rawvideo", "-pix_fmt", "bgra", "-s", size, "-r", String.valueOf(SummaryRenderer.FPS), "-i", "-",
                "-an", "-c:v", "libwebp_anim", "-pix_fmt", "bgra", "-lossless", "1", "-compression_level", "0",
                "-quality", "0", "-loop", "1", "-f", "webp", output.toString());
    }

    @Nullable
    private byte[] animate(SummaryRenderer renderer, SummaryRenderer.Page page) throws InterruptedException {
        Path output = null;
        Path log = null;
        Process process = null;
        try {
            output = Files.createTempFile("luffia-summary-", ".webp");
            log = Files.createTempFile("luffia-summary-", ".log");
            try {
                process = new ProcessBuilder(command(ffmpeg, output)).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            } catch (IOException e) {
                missing = true;
                LOGGER.warn("ffmpeg 를 실행할 수 없어 청취 요약을 정지 이미지로 보냅니다: {}", e.toString());
                return null;
            }
            Process running = process;
            ScheduledFuture<?> deadline = KILLER.schedule(running::destroyForcibly, TIMEOUT_SECONDS, TimeUnit.SECONDS);
            byte[] buffer = new byte[SummaryRenderer.WIDTH * SummaryRenderer.HEIGHT * 4];
            try (OutputStream in = process.getOutputStream()) {
                BufferedImage frame = null;
                for (int i = 0; i < page.frames(); i++) {
                    frame = renderer.frame(page, i);
                    in.write(bgra(frame, buffer));
                }
                byte[] last = bgra(frame, buffer);
                for (int i = 0; i < HOLD_FRAMES; i++) in.write(last);
            } catch (IOException e) {
                LOGGER.info("ffmpeg stopped reading the listening summary frames: {}", e.toString());
            }
            boolean exited = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            deadline.cancel(false);
            if (!exited) {
                LOGGER.info("ffmpeg took longer than {}s on the listening summary", TIMEOUT_SECONDS);
                return null;
            }
            if (process.exitValue() != 0) {
                LOGGER.info("ffmpeg exited with {} on the listening summary: {}", process.exitValue(),
                        Files.readString(log, StandardCharsets.ISO_8859_1).strip());
                return null;
            }
            byte[] data = Files.readAllBytes(output);
            return data.length == 0 ? null : data;
        } catch (IOException e) {
            LOGGER.info("could not encode the listening summary: {}", e.toString());
            return null;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            delete(output);
            delete(log);
        }
    }

    static byte[] bgra(BufferedImage frame, byte[] buffer) {
        int[] pixels = ((DataBufferInt) frame.getRaster().getDataBuffer()).getData();
        for (int i = 0, o = 0; i < pixels.length; i++) {
            int p = pixels[i];
            buffer[o++] = (byte) p;
            buffer[o++] = (byte) (p >> 8);
            buffer[o++] = (byte) (p >> 16);
            buffer[o++] = (byte) 0xff;
        }
        return buffer;
    }

    static byte[] png(BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("could not write a png", e);
        }
    }

    private static void delete(@Nullable Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.debug("could not delete {}", path, e);
        }
    }
}
