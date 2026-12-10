package kr.kro.backas.music.listening.summary;

import kr.kro.backas.music.listening.ListeningStore;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SummaryRendererTest {

    private static SummaryRenderer renderer(List<ListeningStore.Total> guild) {
        ListeningStore.ListenRow row = new ListeningStore.ListenRow(0, 600_000, 600_000, "finished", null, "a",
                "아주 긴 제목 ".repeat(10), "가수", "http", "x", null, null);
        ListeningReport report = ListeningReport.build(new ListeningStore.ReportSource(List.of(row), 0, Set.of("a"), guild, guild), 1,
                new Period.Range(0, Long.MAX_VALUE, "11월", ""), id -> null);
        return new SummaryRenderer(new SummaryRenderer.Input(report, SummaryCopy.fallback(report), SummaryStyle.of(null), "유저",
                null, List.of(), List.of()));
    }

    @Test
    void everyPageRendersAtTheCardSize() {
        SummaryRenderer renderer = renderer(List.of(new ListeningStore.Total(1, 600_000), new ListeningStore.Total(2, 300_000)));
        for (SummaryRenderer.Page page : SummaryRenderer.Page.values()) {
            BufferedImage first = renderer.frame(page, 0);
            BufferedImage last = renderer.last(page);
            assertEquals(SummaryRenderer.WIDTH, last.getWidth());
            assertEquals(SummaryRenderer.HEIGHT, last.getHeight());
            assertTrue(changed(first, last) > 5_000, page.name());
        }
    }

    private static int changed(BufferedImage a, BufferedImage b) {
        int count = 0;
        for (int y = 0; y < a.getHeight(); y += 2) for (int x = 0; x < a.getWidth(); x += 2) if (a.getRGB(x, y) != b.getRGB(x, y)) count++;
        return count;
    }

    @Test
    void rankingWithoutMeStillRenders() {
        BufferedImage image = renderer(List.of(new ListeningStore.Total(2, 300_000))).last(SummaryRenderer.Page.RANKING);
        assertEquals(SummaryRenderer.WIDTH, image.getWidth());
    }

    @Test
    void framesAreSentAsOpaqueBgra() {
        BufferedImage image = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0x112233);
        byte[] bytes = SummaryEncoder.bgra(image, new byte[8]);
        assertEquals(0x33, bytes[0]);
        assertEquals(0x22, bytes[1]);
        assertEquals(0x11, bytes[2]);
        assertEquals((byte) 0xff, bytes[3]);
    }

    @Test
    void ffmpegWritesALosslessWebpThatPlaysOnce() {
        List<String> command = SummaryEncoder.command("ffmpeg", java.nio.file.Path.of("out.webp"));
        String joined = String.join(" ", command);
        assertTrue(joined.contains("-c:v libwebp_anim"));
        assertTrue(joined.contains("-lossless 1"));
        assertTrue(joined.contains("-loop 1"));
        assertTrue(joined.contains("-s 1200x675"));
    }

    @Test
    void stylePicksTheDominantHue() {
        BufferedImage art = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 10; y++) for (int x = 0; x < 10; x++) art.setRGB(x, y, 0x2060e0);
        float hue = SummaryStyle.of(art).hue();
        assertEquals(0.611, hue, 0.02);
    }
}
