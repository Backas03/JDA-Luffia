package kr.kro.backas.music.lyrics;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.emoji.ApplicationEmoji;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class NoteIcons {

    enum Kind {
        AI(64),
        PING(30),
        GENERATED(1);

        final int frames;

        Kind(int frames) {
            this.frames = frames;
        }

        boolean animated() {
            return frames > 1;
        }

        String emojiName() {
            return "luffia_note_" + name().toLowerCase(Locale.ROOT) + "_v" + VERSION;
        }
    }

    static final int VERSION = 1;
    static final int SIZE = 128;
    static final int FRAME_CENTISECONDS = 4;
    static final String SEPARATOR = "\u2003";
    private static final Color QUIET = new Color(0x86, 0x8B, 0x94);
    private static final Color MATCHED = new Color(0x6D, 0x78, 0xF2);
    private static final Color SIGNAL = new Color(0x23, 0xA5, 0x5A);
    private static final Color CHIME = new Color(0x3B, 0xD6, 0x71);
    private static final Color[] PALETTE = {Color.BLACK, QUIET, MATCHED, SIGNAL, CHIME};
    private static final double[][] SLIDING_LINES = {{22, 78, 30}, {55, 54, 46}, {88, 66, 16}};
    private static final double[][] WRITTEN_LINES = {{40, 56}, {70, 86}, {100, 62}};
    private static final double[] DOTS = {26, 64, 102};
    private static final Logger LOGGER = LoggerFactory.getLogger(NoteIcons.class);
    private static final Map<Long, Map<Kind, String>> INSTALLED = new ConcurrentHashMap<>();

    private NoteIcons() {
    }

    static String label(long bot, Kind kind, String text) {
        return label(bot, kind, text, text);
    }

    static String label(long bot, Kind kind, String text, String plain) {
        String icon = INSTALLED.getOrDefault(bot, Map.of()).get(kind);
        return icon == null ? plain : icon + " " + text;
    }

    static boolean installed(long bot, Kind kind) {
        return INSTALLED.getOrDefault(bot, Map.of()).containsKey(kind);
    }

    static void remember(long bot, Kind kind, String mention) {
        INSTALLED.computeIfAbsent(bot, key -> new ConcurrentHashMap<>()).put(kind, mention);
    }

    static void forget() {
        INSTALLED.clear();
    }

    public static void install(JDA jda) {
        long bot = jda.getSelfUser().getIdLong();
        jda.retrieveApplicationEmojis().queue(existing -> {
            for (Kind kind : Kind.values()) {
                ApplicationEmoji found = existing.stream()
                        .filter(emoji -> emoji.getName().equals(kind.emojiName()))
                        .findFirst().orElse(null);
                if (found != null) {
                    remember(bot, kind, found.getFormatted());
                    continue;
                }
                Icon icon = Icon.from(image(kind), kind.animated() ? Icon.IconType.GIF : Icon.IconType.PNG);
                jda.createApplicationEmoji(kind.emojiName(), icon).queue(
                        created -> remember(bot, kind, created.getFormatted()),
                        error -> LOGGER.warn("failed to upload the {} note icon, its note stays plain text", kind, error));
            }
        }, error -> LOGGER.warn("failed to read the bot's emojis, lyric notes stay plain text", error));
    }

    static byte[] image(Kind kind) {
        return kind.animated() ? gif(kind) : png(kind);
    }

    private static byte[] png(Kind kind) {
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            draw(g, kind, 0);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "png", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static byte[] gif(Kind kind) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);
            for (int index = 0; index < kind.frames; index++) {
                BufferedImage frame = frame(kind, index);
                writer.writeToSequence(new IIOImage(frame, null, metadata(writer, frame, index == 0)), null);
            }
            writer.endWriteSequence();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static IIOMetadata metadata(ImageWriter writer, BufferedImage frame, boolean first) throws IOException {
        IIOMetadata metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(frame), null);
        String format = metadata.getNativeMetadataFormatName();
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(format);
        IIOMetadataNode control = child(root, "GraphicControlExtension");
        control.setAttribute("disposalMethod", "restoreToBackgroundColor");
        control.setAttribute("userInputFlag", "FALSE");
        control.setAttribute("transparentColorFlag", "TRUE");
        control.setAttribute("transparentColorIndex", "0");
        control.setAttribute("delayTime", String.valueOf(FRAME_CENTISECONDS));
        if (first) {
            IIOMetadataNode loop = new IIOMetadataNode("ApplicationExtension");
            loop.setAttribute("applicationID", "NETSCAPE");
            loop.setAttribute("authenticationCode", "2.0");
            loop.setUserObject(new byte[] {1, 0, 0});
            child(root, "ApplicationExtensions").appendChild(loop);
        }
        metadata.setFromTree(format, root);
        return metadata;
    }

    private static IIOMetadataNode child(IIOMetadataNode root, String name) {
        for (int index = 0; index < root.getLength(); index++) {
            if (root.item(index).getNodeName().equals(name)) return (IIOMetadataNode) root.item(index);
        }
        IIOMetadataNode node = new IIOMetadataNode(name);
        root.appendChild(node);
        return node;
    }

    static BufferedImage frame(Kind kind, int index) {
        byte[] red = new byte[PALETTE.length];
        byte[] green = new byte[PALETTE.length];
        byte[] blue = new byte[PALETTE.length];
        for (int color = 0; color < PALETTE.length; color++) {
            red[color] = (byte) PALETTE[color].getRed();
            green[color] = (byte) PALETTE[color].getGreen();
            blue[color] = (byte) PALETTE[color].getBlue();
        }
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_BYTE_INDEXED,
                new IndexColorModel(4, PALETTE.length, red, green, blue, 0));
        Graphics2D g = image.createGraphics();
        try {
            draw(g, kind, index);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void draw(Graphics2D g, Kind kind, int index) {
        switch (kind) {
            case AI -> drawAligning(g, index);
            case PING -> drawBouncing(g, index);
            case GENERATED -> drawWritten(g);
        }
    }

    private static void drawAligning(Graphics2D g, int index) {
        for (int line = 0; line < SLIDING_LINES.length; line++) {
            int slideFrom = 8 + line * 11;
            double away;
            if (index < slideFrom) away = 1;
            else if (index < slideFrom + 9) away = 1 - easeOut((index - slideFrom) / 9.0);
            else if (index < 52) away = 0;
            else away = easeInOut((index - 52) / 12.0);
            g.setColor(index >= slideFrom + 7 && index < 54 ? MATCHED : QUIET);
            g.fill(new RoundRectangle2D.Double(18 + SLIDING_LINES[line][2] * away, SLIDING_LINES[line][0],
                    SLIDING_LINES[line][1], 18, 18, 18));
        }
    }

    private static void drawBouncing(Graphics2D g, int index) {
        for (int dot = 0; dot < DOTS.length; dot++) {
            int since = index - dot * 4;
            double lift = since > 0 && since < 10 ? Math.sin(Math.PI * since / 10) : 0;
            g.setColor(lift > 0.35 ? CHIME : lift > 0 ? SIGNAL : QUIET);
            g.fill(new Ellipse2D.Double(DOTS[dot] - 15, 63 - 30 * lift, 30, 30));
        }
    }

    private static void drawWritten(Graphics2D g) {
        g.setColor(QUIET);
        for (double[] line : WRITTEN_LINES) {
            g.fill(new RoundRectangle2D.Double(12, line[0], line[1], 18, 18, 18));
        }
        g.setColor(MATCHED);
        Path2D star = new Path2D.Double();
        for (int point = 0; point < 8; point++) {
            double radius = point % 2 == 0 ? 28 : 28 * 0.36;
            double angle = point * Math.PI / 4;
            double x = 98 + radius * Math.sin(angle);
            double y = 30 - radius * Math.cos(angle);
            if (point == 0) star.moveTo(x, y);
            else star.lineTo(x, y);
        }
        star.closePath();
        g.fill(star);
    }

    private static double easeOut(double x) {
        return 1 - Math.pow(1 - x, 3);
    }

    private static double easeInOut(double x) {
        return x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
    }
}
