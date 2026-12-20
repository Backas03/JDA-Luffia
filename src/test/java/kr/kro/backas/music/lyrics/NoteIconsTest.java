package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NoteIconsTest {

    @AfterEach
    void forgetIcons() {
        NoteIcons.forget();
    }

    @Test
    void drawsEveryIconAtDiscordSizeWithATransparentBackground() throws IOException {
        for (NoteIcons.Kind kind : NoteIcons.Kind.values()) {
            byte[] bytes = NoteIcons.image(kind);
            assertTrue(bytes.length < 256 * 1024, kind + " is " + bytes.length + " bytes");
            try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                ImageReader reader = ImageIO.getImageReaders(stream).next();
                reader.setInput(stream);
                assertEquals(kind.animated() ? "gif" : "png", reader.getFormatName().toLowerCase());
                assertEquals(kind.frames, reader.getNumImages(true), kind + " frame count");
                for (int index = 0; index < kind.frames; index++) {
                    BufferedImage frame = reader.read(index);
                    assertEquals(NoteIcons.SIZE, frame.getWidth());
                    assertEquals(NoteIcons.SIZE, frame.getHeight());
                    assertTrue(inkPixels(frame) > 0, kind + " frame " + index + " is empty");
                    assertEquals(0, frame.getRGB(0, 0) >>> 24, kind + " frame " + index + " has a filled corner");
                }
                reader.dispose();
            }
        }
    }

    @Test
    void animatedIconsMoveAndEndWhereTheyStartSoTheLoopHasNoJump() {
        for (NoteIcons.Kind kind : NoteIcons.Kind.values()) {
            if (!kind.animated()) continue;
            int[] first = pixels(NoteIcons.frame(kind, 0));
            int[] last = pixels(NoteIcons.frame(kind, kind.frames - 1));
            int[] middle = pixels(NoteIcons.frame(kind, kind.frames / 2));
            assertFalse(Arrays.equals(first, middle), kind + " does not move");
            assertTrue(differing(first, last) < differing(first, middle), kind + " jumps when it loops");
        }
    }

    @Test
    void emojiNamesAreValidForDiscord() {
        for (NoteIcons.Kind kind : NoteIcons.Kind.values()) {
            assertTrue(kind.emojiName().matches("[a-z0-9_]{2,32}"), kind.emojiName());
        }
    }

    @Test
    void notesStayPlainTextUntilTheirIconIsUploaded() {
        assertEquals("AI 보정 중", NoteIcons.label(7, NoteIcons.Kind.AI, "AI 보정", "AI 보정 중"));
        assertEquals("AI 생성 가사", NoteIcons.label(7, NoteIcons.Kind.GENERATED, "AI 생성 가사"));
        assertFalse(NoteIcons.installed(7, NoteIcons.Kind.AI));

        NoteIcons.remember(7, NoteIcons.Kind.AI, "<a:luffia_note_ai_v1:1>");

        assertTrue(NoteIcons.installed(7, NoteIcons.Kind.AI));
        assertEquals("<a:luffia_note_ai_v1:1> AI 보정", NoteIcons.label(7, NoteIcons.Kind.AI, "AI 보정", "AI 보정 중"));
        assertEquals("핑 보정 중", NoteIcons.label(7, NoteIcons.Kind.PING, "핑 보정", "핑 보정 중"));
    }

    @Test
    void anIconBelongsOnlyToTheBotAccountThatUploadedIt() {
        NoteIcons.remember(7, NoteIcons.Kind.AI, "<a:luffia_note_ai_v1:1>");
        NoteIcons.remember(8, NoteIcons.Kind.AI, "<a:luffia_note_ai_v1:2>");

        assertEquals("<a:luffia_note_ai_v1:1> AI 보정", NoteIcons.label(7, NoteIcons.Kind.AI, "AI 보정", "AI 보정 중"));
        assertEquals("<a:luffia_note_ai_v1:2> AI 보정", NoteIcons.label(8, NoteIcons.Kind.AI, "AI 보정", "AI 보정 중"));
        assertEquals("AI 보정 중", NoteIcons.label(9, NoteIcons.Kind.AI, "AI 보정", "AI 보정 중"));
        assertFalse(NoteIcons.installed(9, NoteIcons.Kind.AI));
    }

    private static int[] pixels(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private static int inkPixels(BufferedImage image) {
        int count = 0;
        for (int pixel : pixels(image)) {
            if ((pixel >>> 24) > 0) count++;
        }
        return count;
    }

    private static int differing(int[] left, int[] right) {
        int count = 0;
        for (int index = 0; index < left.length; index++) {
            if (left[index] != right[index]) count++;
        }
        return count;
    }
}
