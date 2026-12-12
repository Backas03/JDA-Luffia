package kr.kro.backas.music.listening.summary;

import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class SummaryRenderer {

    public static final int WIDTH = 1200;
    public static final int HEIGHT = 675;
    public static final int FPS = 20;
    static final int M = 56;
    private static final int HERO = 290;
    private static final int TOP_ART = 76;
    private static final int AVATAR = 64;
    private static final float AI_SIZE = 30;
    private static final float AI_SIZE_SMALL = 26;
    private static final int AI_LINES = 4;
    private static final double[][] BAYER = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};
    private static final int BLUR_SIZE = 150;
    private static final int BLUR_RADIUS = 5;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일");

    public enum Page {
        SUMMARY("요약", 2.6), PATTERN("패턴", 3.4), RECORDS("기록", 2.4), RANKING("랭킹", 2.6);

        private final String label;
        private final double seconds;

        Page(String label, double seconds) {
            this.label = label;
            this.seconds = seconds;
        }

        public String label() {
            return label;
        }

        public int frames() {
            return (int) Math.round(seconds * FPS) + 1;
        }

        public String file() {
            return "listening-" + name().toLowerCase(Locale.ROOT) + ".webp";
        }

        public String stillFile() {
            return "listening-" + name().toLowerCase(Locale.ROOT) + ".png";
        }
    }

    public record Ranker(String name, @Nullable BufferedImage avatar) {
    }

    public record Input(ListeningReport report, SummaryCopy copy, SummaryStyle style, String userName,
                        @Nullable BufferedImage hero, List<BufferedImage> topArts, List<Ranker> rankers) {
    }

    private final Input input;
    private final ListeningReport report;
    private final SummaryStyle style;
    private final BufferedImage hero;
    private final List<BufferedImage> topArts = new ArrayList<>();
    private final List<BufferedImage> avatars = new ArrayList<>();
    private final List<String> aiLines;
    private final float aiSize;
    private final BufferedImage[] backgrounds = new BufferedImage[Page.values().length];

    public SummaryRenderer(Input input) {
        this.input = input;
        this.report = input.report();
        this.style = input.style();
        BufferedImage art = input.hero() != null ? input.hero() : placeholder(0);
        this.hero = SummaryImages.rounded(art, HERO, 26);
        for (int i = 0; i < report.top().size(); i++) {
            BufferedImage source = i < input.topArts().size() ? input.topArts().get(i) : null;
            topArts.add(SummaryImages.rounded(source != null ? source : placeholder(i + 1), TOP_ART, 12));
        }
        List<ListeningReport.RankEntry> entries = report.guild().entries();
        for (int i = 0; i < entries.size(); i++) {
            Ranker ranker = i < input.rankers().size() ? input.rankers().get(i) : null;
            BufferedImage avatar = ranker != null && ranker.avatar() != null ? ranker.avatar() : letterAvatar(nameAt(i), i);
            avatars.add(SummaryImages.rounded(avatar, AVATAR, AVATAR));
        }
        List<String> lines = SummaryCanvas.wrap(input.copy().text(), AI_SIZE, false, WIDTH - 400 - M, Integer.MAX_VALUE);
        this.aiSize = lines.size() <= AI_LINES ? AI_SIZE : AI_SIZE_SMALL;
        this.aiLines = lines.size() <= AI_LINES ? lines : SummaryCanvas.wrap(input.copy().text(), AI_SIZE_SMALL, false, WIDTH - 400 - M, AI_LINES + 1);
    }

    public BufferedImage frame(Page page, int index) {
        double t = index / (double) FPS;
        SummaryCanvas canvas = new SummaryCanvas(background(page));
        switch (page) {
            case SUMMARY -> summary(canvas, t);
            case PATTERN -> pattern(canvas, t);
            case RECORDS -> records(canvas, t);
            case RANKING -> ranking(canvas, t);
        }
        return canvas.finish();
    }

    public BufferedImage last(Page page) {
        return frame(page, page.frames() - 1);
    }

    private void summary(SummaryCanvas c, double t) {
        double hp = SummaryCanvas.back(t / 0.6);
        double ha = SummaryCanvas.ease(t / 0.35);
        double size = Math.max(2, HERO * hp);
        c.glow(M, 52, M + HERO, 52 + HERO, style.accent(), 0.45 * ha, 24, 26);
        c.image(hero, M + HERO / 2.0 - size / 2, 52 + HERO / 2.0 - size / 2, size, size, ha);
        double tx = M + HERO + 44;
        double a = SummaryCanvas.ease((t - 0.15) / 0.4);
        String subtitle = SummaryCanvas.fit(report.range().title() + " · " + input.userName() + " 님", 24, false, WIDTH - M - tx);
        c.text(subtitle, tx, 50 + 10 * (1 - a), 24, false, SummaryCanvas.alpha(SummaryStyle.SUB, a));
        double pa = SummaryCanvas.ease((t - 0.3) / 0.4);
        float personaSize = SummaryCanvas.shrink(input.copy().persona(), 46, 30, true, WIDTH - M - tx);
        c.text(input.copy().persona(), tx + 16 * (1 - pa), 88, personaSize, true, SummaryCanvas.alpha(style.accent(), pa));
        for (int i = 0; i < aiLines.size(); i++) {
            double la = SummaryCanvas.ease((t - 0.45 - i * 0.12) / 0.4);
            c.text(aiLines.get(i), tx + 16 * (1 - la), 162 + i * (aiSize + 14), aiSize, false, SummaryCanvas.alpha(SummaryStyle.BODY, la));
        }
        String[] labels = {"총 청취", "들은 곡", "직접 신청"};
        long[] values = {report.totalMs() / 60_000, report.plays(), report.requests()};
        double sy = 400;
        double tw = (WIDTH - M * 2 - 40) / 3.0;
        for (int i = 0; i < 3; i++) {
            double st = 0.6 + i * 0.12;
            double p = SummaryCanvas.ease((t - st) / 1.0);
            double pop = SummaryCanvas.back((t - st) / 0.45);
            double x = M + i * (tw + 20);
            double lift = 16 * (1 - pop);
            c.panel(x, sy + lift, x + tw, sy + 210 + lift, Math.min(1, pop), 22);
            c.text(labels[i], x + 30, sy + 30 + lift, 26, false, SummaryCanvas.alpha(SummaryStyle.SUB, pop));
            long shown = Math.round(values[i] * p);
            String value = i == 0 ? minutes(shown) : Formats.count(shown) + "곡";
            Color color = t >= st + 1.0 && t < st + 1.3 ? SummaryStyle.GOLD : SummaryStyle.TEXT;
            float valueSize = SummaryCanvas.shrink(i == 0 ? minutes(values[i]) : Formats.count(values[i]) + "곡", 56, 36, true, tw - 60);
            c.text(value, x + 30, sy + 84 + lift, valueSize, true, SummaryCanvas.alpha(color, pop));
        }
    }

    private void pattern(SummaryCanvas c, double t) {
        double a = SummaryCanvas.ease(t / 0.3);
        c.text("시간대별 청취", M, 40, 30, true, SummaryCanvas.alpha(SummaryStyle.TEXT, a));
        long[] hours = report.hourly();
        int peak = report.peakHour();
        long max = Math.max(1, hours[peak]);
        double left = M;
        double right = WIDTH - M;
        double bottom = 400;
        double top = 130;
        double bw = (right - left) / 24;
        double[] peakBox = null;
        for (int k = 0; k < 24; k++) {
            double p = SummaryCanvas.back((t - 0.15 - k * 0.03) / 0.5);
            double h = (bottom - top) * hours[k] / (double) max * Math.max(0, p);
            double x0 = left + k * bw + 5;
            double x1 = left + (k + 1) * bw - 5;
            if (h <= 1) continue;
            if (k == peak) {
                peakBox = new double[]{x0, bottom - h, x1, bottom};
            } else {
                c.roundRect(x0, bottom - h, x1, bottom, 7, SummaryCanvas.alpha(style.accentSoft(), 175 / 255.0));
                c.roundRect(x0, bottom - h, x1, bottom - h + 6, 4, SummaryCanvas.alpha(style.accentHigh(), 210 / 255.0));
            }
        }
        if (peakBox != null) {
            double settle = SummaryCanvas.ease((t - 2.4) / 0.8);
            double pulse = t > 1.0 ? (0.6 + 0.4 * Math.sin((t - 1.0) * 6)) * (1 - settle) + 0.55 * settle : 0.4;
            c.glow(peakBox[0], peakBox[1], peakBox[2], peakBox[3], style.accent(), pulse, 12, 10);
            c.roundRect(peakBox[0], peakBox[1], peakBox[2], peakBox[3], 7, style.accent());
            sweep(c, peakBox, (t - 2.6) / 0.6);
            double la = SummaryCanvas.ease((t - 0.9) / 0.4);
            String label = Formats.hour(peak);
            double lw = SummaryCanvas.width(label, 26, true);
            double lx = Math.max(M, Math.min(WIDTH - M - lw, peakBox[2] - lw));
            c.text(label, lx, top - 46 + 8 * (1 - la), 26, true, SummaryCanvas.alpha(style.accent(), la));
        }
        for (int hour : new int[]{0, 6, 12, 18}) {
            c.text(hour + "시", left + hour * bw + 6, bottom + 12, 22, false, SummaryCanvas.alpha(SummaryStyle.DIM, a));
        }
        double gy = 500;
        double ga = SummaryCanvas.ease((t - 0.6) / 0.3);
        c.text("장르", M, gy, 30, true, SummaryCanvas.alpha(SummaryStyle.TEXT, ga));
        double gx0 = M + 110;
        double gx1 = WIDTH - M;
        if (report.genres().isEmpty()) {
            c.text("장르 정보가 아직 없어요", gx0, gy + 4, 24, false, SummaryCanvas.alpha(SummaryStyle.DIM, ga));
            return;
        }
        double p = SummaryCanvas.ease((t - 0.7) / 0.9);
        double total = gx1 - gx0;
        double x = gx0;
        for (int i = 0; i < report.genres().size(); i++) {
            ListeningReport.Share share = report.genres().get(i);
            double seg = total * share.ratio();
            double shown = Math.min(seg, Math.max(0, total * p - (x - gx0)));
            if (shown > 2) c.roundRect(x + 2, gy + 4, x + shown - 2, gy + 40, 9, SummaryCanvas.alpha(style.genre(i), 240 / 255.0));
            double la = SummaryCanvas.ease((t - 0.9 - i * 0.1) / 0.3);
            if (seg > 60) {
                int percent = (int) Math.round(share.ratio() * 100);
                boolean first = i == 0;
                float size = first ? 22 : 20;
                String label = share.label() + " " + percent + "%";
                if (SummaryCanvas.width(label, size, first) > seg - 12) label = percent + "%";
                c.text(label, x + 6, gy + 56, size, first, SummaryCanvas.alpha(first ? SummaryStyle.TEXT : SummaryStyle.SUB, la));
            }
            x += seg;
        }
    }

    private static void sweep(SummaryCanvas c, double[] box, double progress) {
        if (progress <= 0 || progress >= 1) return;
        double center = box[3] + 30 - (box[3] - box[1] + 60) * SummaryCanvas.ease(progress);
        Graphics2D g = c.g;
        g.setStroke(new java.awt.BasicStroke(2f));
        for (int k = -28; k <= 28; k += 2) {
            double y = center + k;
            if (y < box[1] || y > box[3]) continue;
            double alpha = Math.pow(1 - Math.abs(k) / 28.0, 2) * 0.75;
            g.setColor(SummaryCanvas.alpha(Color.WHITE, alpha));
            g.draw(new Line2D.Double(box[0] + 1, y, box[2] - 1, y));
        }
    }

    private void records(SummaryCanvas c, double t) {
        double colw = 520;
        String[][] tiles = highlights();
        for (int i = 0; i < 4; i++) {
            double st = 0.1 + i * 0.12;
            double p = SummaryCanvas.back((t - st) / 0.5);
            double ia = SummaryCanvas.ease((t - st) / 0.3);
            double bw = (colw - 18) / 2;
            double x = M + (i % 2) * (bw + 18);
            double y = 44 + (i / 2) * 300 + 20 * (1 - p);
            c.panel(x, y, x + bw, y + 282, ia, 22);
            c.text(tiles[i][0], x + 24, y + 26, 23, false, SummaryCanvas.alpha(SummaryStyle.SUB, ia));
            float size = SummaryCanvas.shrink(tiles[i][1], 40, 32, true, bw - 48);
            Color big = SummaryCanvas.alpha(SummaryStyle.TEXT, ia);
            if (SummaryCanvas.width(tiles[i][1], size, true) <= bw - 48) {
                c.text(tiles[i][1], x + 24, y + 120, size, true, big);
            } else {
                List<String> lines = SummaryCanvas.wrap(tiles[i][1], 32, true, bw - 48, 2);
                for (int l = 0; l < lines.size(); l++) c.text(lines.get(l), x + 24, y + 94 + l * 44, 32, true, big);
            }
            List<String> small = SummaryCanvas.wrap(tiles[i][2], 24, false, bw - 48, 2);
            for (int l = 0; l < small.size(); l++) {
                c.text(small.get(l), x + 24, y + (small.size() > 1 ? 190 : 200) + l * 32, 24, false, SummaryCanvas.alpha(style.accent(), ia));
            }
        }
        double lx = M + colw + 44;
        double ta = SummaryCanvas.ease((t - 0.3) / 0.3);
        c.text("많이 들은 곡", lx, 44, 30, true, SummaryCanvas.alpha(SummaryStyle.TEXT, ta));
        List<ListeningReport.Track> top = report.top();
        for (int i = 0; i < top.size(); i++) {
            ListeningReport.Track track = top.get(i);
            double st = 0.45 + i * 0.12;
            double p = SummaryCanvas.back((t - st) / 0.5);
            double ra = SummaryCanvas.ease((t - st) / 0.3);
            if (ra <= 0) continue;
            double y = 112 + i * 108;
            double x = lx + 30 * (1 - p);
            if (i == 0) c.glow(x + 40, y, x + 40 + TOP_ART, y + TOP_ART, style.accent(), 0.5 * ra, 14, 12);
            c.image(topArts.get(i), x + 40, y, TOP_ART, TOP_ART, ra);
            c.text(String.valueOf(i + 1), x, y + 20, 30, true, SummaryCanvas.alpha(i == 0 ? style.accent() : SummaryStyle.DIM, ra));
            double tx = x + 40 + TOP_ART + 20;
            double bp = SummaryCanvas.ease((t - st - 0.15) / 0.6);
            String count = Math.round(track.count() * bp) + "회";
            double countWidth = SummaryCanvas.width(track.count() + "회", 28, true);
            double textWidth = WIDTH - M - countWidth - 20 - tx;
            c.text(SummaryCanvas.fit(track.title(), 30, true, textWidth), tx, y + 4, 30, true, SummaryCanvas.alpha(SummaryStyle.TEXT, ra));
            c.text(SummaryCanvas.fit(track.author(), 22, false, textWidth), tx, y + 46, 22, false, SummaryCanvas.alpha(SummaryStyle.SUB, ra));
            c.textRight(count, WIDTH - M, y + 20, 28, true, SummaryCanvas.alpha(i == 0 ? style.accent() : SummaryStyle.TEXT, ra));
        }
    }

    String[][] highlights() {
        ListeningReport.Day day = report.bestDay();
        ListeningReport.Session session = report.longestSession();
        ListeningReport.Track topNew = report.topNew();
        ListeningReport.Skip skip = report.fastestSkip();
        return new String[][]{
                {"가장 많이 들은 날", day == null ? "-" : day.date().format(DAY), day == null ? "" : Formats.duration(day.ms())},
                {"최장 연속 청취", session == null ? "-" : Formats.duration(session.ms()),
                        session == null ? "" : session.start().format(DAY) + " " + Formats.timeOfDay(session.start().getHour())},
                report.range().from() <= 0
                        ? new String[]{"들은 곡 수", Formats.count(report.tracks()) + "곡", "재생 " + Formats.count(report.plays()) + "번"}
                        : new String[]{"새로 만난 곡", report.newTracks() + "곡", topNew == null ? "" : ListeningReport.shortTitle(topNew.title()) + " " + topNew.count() + "번"},
                {"제일 빨리 넘긴 곡", skip == null ? "없음" : skip.title(), skip == null ? "넘긴 곡이 없어요" : "평균 " + Formats.seconds(skip.averageMs())}
        };
    }

    private void ranking(SummaryCanvas c, double t) {
        ListeningReport.Ranking guild = report.guild();
        ListeningReport.Ranking global = report.global();
        double a = SummaryCanvas.ease(t / 0.35);
        c.text("서버 청취 랭킹", M, 44, 30, true, SummaryCanvas.alpha(SummaryStyle.TEXT, a));
        c.text(report.range().title() + " · 청취 시간 기준", M, 88, 22, false, SummaryCanvas.alpha(SummaryStyle.SUB, a));
        double p = SummaryCanvas.back((t - 0.2) / 0.6);
        double ra = SummaryCanvas.ease((t - 0.2) / 0.3);
        String big = guild.ranked() ? guild.rank() + "위" : "-";
        float bigSize = (float) (150 * Math.max(0.2, p));
        bigSize = Math.min(bigSize, SummaryCanvas.shrink(big, 150, 80, true, 380));
        c.glow(M, 170, M + 300, 330, style.accent(), 0.35 * ra, 40, 60);
        c.text(big, M, 150 + 20 * (1 - p), bigSize, true, SummaryCanvas.alpha(style.accent(), ra));
        c.text(guild.ranked() ? Formats.count(guild.size()) + "명 중" : "이 서버에서 들은 기록이 없어요", M + 6, 340, 28, false,
                SummaryCanvas.alpha(SummaryStyle.SUB, ra));
        if (guild.ranked() && guild.size() > 1) {
            double ga = SummaryCanvas.ease((t - 0.9) / 0.4);
            String label = guild.rank() == 1 ? "2위와의 차이" : (guild.rank() - 1) + "위까지";
            c.text(label, M + 6, 430, 24, false, SummaryCanvas.alpha(SummaryStyle.SUB, ga));
            c.text(Formats.duration(guild.gapMs()), M + 6, 466, 40, true, SummaryCanvas.alpha(SummaryStyle.TEXT, ga));
        }
        if (global.ranked()) {
            double wa = SummaryCanvas.ease((t - 1.2) / 0.4);
            c.text("전체 서버", M + 6, 548, 24, false, SummaryCanvas.alpha(SummaryStyle.SUB, wa));
            long shown = Math.max(1, Math.round(global.rank() * SummaryCanvas.ease((t - 1.2) / 0.8)));
            String rank = Formats.count(shown) + "위";
            double end = c.text(rank, M + 6, 582, 40, true, SummaryCanvas.alpha(SummaryStyle.GOLD, wa));
            c.text(Formats.count(global.size()) + "명 중 · 상위 " + global.topPercent() + "%", end + 12, 596, 22, false,
                    SummaryCanvas.alpha(SummaryStyle.SUB, wa));
        }
        double lx = 470;
        List<ListeningReport.RankEntry> entries = guild.entries();
        long topMs = entries.isEmpty() ? 1 : Math.max(1, entries.get(0).ms());
        for (int i = 0; i < entries.size(); i++) {
            ListeningReport.RankEntry entry = entries.get(i);
            double st = 0.35 + i * 0.1;
            double rp = SummaryCanvas.back((t - st) / 0.5);
            double rr = SummaryCanvas.ease((t - st) / 0.3);
            if (rr <= 0) continue;
            double y = 56 + i * 98;
            double x = lx + 30 * (1 - rp);
            if (entry.me()) {
                c.roundRect(lx - 18, y - 12, WIDTH - M + 14, y + 80, 18, SummaryCanvas.alpha(style.accent(), 40 / 255.0 * rr));
                c.g.setStroke(new java.awt.BasicStroke(2f));
                c.g.setColor(SummaryCanvas.alpha(style.accent(), 160 / 255.0 * rr));
                c.g.draw(new java.awt.geom.RoundRectangle2D.Double(lx - 18, y - 12, WIDTH - M + 14 - (lx - 18), 92, 36, 36));
            }
            String rank = String.valueOf(entry.rank());
            float rankSize = SummaryCanvas.shrink(rank, 30, 18, true, 40);
            c.text(rank, x, y + 16, rankSize, true, SummaryCanvas.alpha(entry.me() ? style.accent() : SummaryStyle.DIM, rr));
            c.image(avatars.get(i), x + 44, y, AVATAR, AVATAR, rr);
            double bp = SummaryCanvas.ease((t - st - 0.1) / 0.7);
            double bx0 = x + 128;
            double bx1 = WIDTH - M - 170;
            c.text(SummaryCanvas.fit(nameAt(i), 26, true, bx1 - bx0), bx0, y + 2, 26, true, SummaryCanvas.alpha(SummaryStyle.TEXT, rr));
            c.roundRect(bx0, y + 46, bx1, y + 58, 6, new Color(255, 255, 255, (int) Math.round(20 * rr)));
            c.roundRect(bx0, y + 46, bx0 + (bx1 - bx0) * entry.ms() / (double) topMs * bp, y + 58, 6,
                    SummaryCanvas.alpha(entry.me() ? style.accent() : style.accentSoft(), rr));
            c.textRight(minutes(Math.round(entry.ms() / 60_000.0 * bp)), WIDTH - M, y + 28, 24, true, SummaryCanvas.alpha(SummaryStyle.TEXT, rr));
        }
    }

    private String nameAt(int index) {
        if (index < input.rankers().size()) {
            String name = input.rankers().get(index).name();
            if (name != null && !name.isBlank()) return name;
        }
        return "알 수 없음";
    }

    private static String minutes(long minutes) {
        return minutes < 60 ? minutes + "분" : minutes / 60 + "시간 " + String.format("%02d", minutes % 60) + "분";
    }

    private BufferedImage background(Page page) {
        BufferedImage cached = backgrounds[page.ordinal()];
        if (cached != null) return cached;
        BufferedImage built = switch (page) {
            case SUMMARY -> buildBackground(true, new double[][]{{800, 380, 1400, 900, 0, 0.24}});
            case PATTERN -> buildBackground(false, new double[][]{{-200, -250, 500, 350, 0, 0.22}, {800, 400, 1400, 900, -0.06, 0.22}});
            case RECORDS -> buildBackground(false, new double[][]{{700, -300, 1400, 300, 0, 0.22}, {-250, 350, 450, 950, -0.06, 0.24}});
            case RANKING -> buildBackground(false, new double[][]{{-250, -300, 500, 400, 0, 0.24}, {750, 300, 1450, 950, -0.06, 0.22}});
        };
        backgrounds[page.ordinal()] = built;
        return built;
    }

    private BufferedImage buildBackground(boolean withArt, double[][] glows) {
        float[] r = new float[WIDTH * HEIGHT];
        float[] g = new float[WIDTH * HEIGHT];
        float[] b = new float[WIDTH * HEIGHT];
        Color base = style.base();
        java.util.Arrays.fill(r, base.getRed());
        java.util.Arrays.fill(g, base.getGreen());
        java.util.Arrays.fill(b, base.getBlue());
        if (withArt) {
            BufferedImage blurred = blurredArt();
            int[] art = ((DataBufferInt) blurred.getRaster().getDataBuffer()).getData();
            int offset = (WIDTH - HEIGHT) / 2;
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    double fade = Math.pow(Math.max(0, 1 - x / (WIDTH * 0.85)), 1.3);
                    if (fade <= 0) continue;
                    int px = art[(y + offset) * WIDTH + x];
                    int i = y * WIDTH + x;
                    r[i] = (float) (r[i] * (1 - fade) + ((px >> 16) & 0xff) * 0.5 * fade);
                    g[i] = (float) (g[i] * (1 - fade) + ((px >> 8) & 0xff) * 0.5 * fade);
                    b[i] = (float) (b[i] * (1 - fade) + (px & 0xff) * 0.5 * fade);
                }
            }
        }
        for (double[] glow : glows) {
            Color color = style.glow((float) glow[4], (float) glow[5]);
            double cx = (glow[0] + glow[2]) / 2;
            double cy = (glow[1] + glow[3]) / 2;
            double rx = (glow[2] - glow[0]) / 2;
            double ry = (glow[3] - glow[1]) / 2;
            for (int y = 0; y < HEIGHT; y++) {
                double dy = (y - cy) / ry;
                for (int x = 0; x < WIDTH; x++) {
                    double dx = (x - cx) / rx;
                    double d = Math.sqrt(dx * dx + dy * dy);
                    double f = SummaryCanvas.clamp((1.45 - d) / 0.95);
                    if (f <= 0) continue;
                    f = f * f * (3 - 2 * f) * 0.45;
                    int i = y * WIDTH + x;
                    r[i] += (float) (color.getRed() * f);
                    g[i] += (float) (color.getGreen() * f);
                    b[i] += (float) (color.getBlue() * f);
                }
            }
        }
        BufferedImage out = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = y * WIDTH + x;
                double noise = BAYER[y & 3][x & 3] / 16 - 0.5;
                pixels[i] = (channel(r[i] + noise) << 16) | (channel(g[i] + noise) << 8) | channel(b[i] + noise);
            }
        }
        return out;
    }

    private BufferedImage blurredArt() {
        BufferedImage source = input.hero() != null ? input.hero() : placeholder(0);
        int size = BLUR_SIZE;
        BufferedImage current = blur(SummaryImages.scaled(source, size, size));
        while (size < WIDTH) {
            size = Math.min(WIDTH, size * 2);
            BufferedImage next = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = next.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(current, 0, 0, size, size, null);
            g.dispose();
            current = next;
        }
        return current;
    }

    private static BufferedImage blur(BufferedImage image) {
        int size = image.getWidth();
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        float[][] channels = new float[3][pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            channels[0][i] = (pixels[i] >> 16) & 0xff;
            channels[1][i] = (pixels[i] >> 8) & 0xff;
            channels[2][i] = pixels[i] & 0xff;
        }
        for (float[] channel : channels) {
            for (int pass = 0; pass < 3; pass++) {
                SummaryCanvas.boxBlur(channel, size, size, BLUR_RADIUS, true);
                SummaryCanvas.boxBlur(channel, size, size, BLUR_RADIUS, false);
            }
        }
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        int[] blurred = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < blurred.length; i++) {
            blurred[i] = (channel(channels[0][i]) << 16) | (channel(channels[1][i]) << 8) | channel(channels[2][i]);
        }
        return out;
    }

    private static int channel(double value) {
        return (int) Math.max(0, Math.min(255, Math.round(value)));
    }

    private BufferedImage placeholder(int index) {
        int size = 64;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        float hue = style.hue() + 0.12f * index;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                image.setRGB(x, y, SummaryStyle.tone(hue + (x + y) / 900f, 0.35f + y / 260f, 0.55f).getRGB());
            }
        }
        return image;
    }

    private BufferedImage letterAvatar(String name, int index) {
        BufferedImage image = new BufferedImage(AVATAR * 2, AVATAR * 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(SummaryStyle.tone(style.hue() + 0.17f * index, 0.45f, 0.45f));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        String letter = name.isEmpty() ? "?" : new String(Character.toChars(name.codePointAt(0)));
        float size = AVATAR * 0.9f;
        java.awt.Font font = SummaryCanvas.runs(letter, size, true).get(0).font();
        g.setFont(font);
        java.awt.FontMetrics metrics = g.getFontMetrics();
        g.setColor(Color.WHITE);
        g.drawString(letter, (image.getWidth() - metrics.stringWidth(letter)) / 2f,
                (image.getHeight() - metrics.getHeight()) / 2f + metrics.getAscent());
        g.dispose();
        return image;
    }
}
