package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmCompareToolTest {

    @TempDir
    Path directory;

    @Test
    void splitsASongLineOnTheFirstSeparator() {
        assertEquals(new LlmCompareTool.Song("YOASOBI - 夜に駆ける", "YOASOBI", "夜に駆ける"),
                LlmCompareTool.parseSong("  YOASOBI - 夜に駆ける  "));
        LlmCompareTool.Song song = LlmCompareTool.parseSong("Daft Punk - One More Time - Radio Edit");
        assertEquals("Daft Punk", song.artist());
        assertEquals("One More Time - Radio Edit", song.title());
        assertEquals("AC-DC", LlmCompareTool.parseSong("AC-DC - Thunderstruck").artist());
    }

    @Test
    void ignoresCommentsAndBlankLinesAndRejectsLinesWithoutASeparator() {
        assertNull(LlmCompareTool.parseSong("# J-pop"));
        assertNull(LlmCompareTool.parseSong("   "));
        assertNull(LlmCompareTool.parseSong("﻿"));
        assertThrows(IllegalArgumentException.class, () -> LlmCompareTool.parseSong("YOASOBI-夜に駆ける"));
        assertThrows(IllegalArgumentException.class, () -> LlmCompareTool.parseSong("YOASOBI -  "));
    }

    @Test
    void stripsLrcTimestampsStandardMetadataAndSectionHeaders() {
        assertEquals("夜に駆ける", LlmCompareTool.stripLrc("[00:12.34]夜に駆ける"));
        assertEquals("沈むように", LlmCompareTool.stripLrc("[00:12.34][01:02.00] 沈むように"));
        assertEquals("Hold my hand", LlmCompareTool.stripLrc("[1:02]Hold <01:02.50>my <01:03.10>hand"));
        assertEquals("", LlmCompareTool.stripLrc("[ar:YOASOBI]"));
        assertEquals("", LlmCompareTool.stripLrc("[Ti: 夜に駆ける]"));
        assertEquals("", LlmCompareTool.stripLrc("[offset:+250]"));
        assertEquals("", LlmCompareTool.stripLrc("[length: 04:21]"));
        assertEquals("", LlmCompareTool.stripLrc("[Chorus: Ed Sheeran]"));
        assertEquals("", LlmCompareTool.stripLrc("[Verse 1]"));
        assertEquals("", LlmCompareTool.stripLrc("[00:10.00][Chorus]"));
        assertEquals("[Chorus] la la", LlmCompareTool.stripLrc("[Chorus] la la"));
        assertEquals(List.of("夜に駆ける", "Hold my hand"),
                LlmCompareTool.fileLines("﻿[ti:夜に駆ける]\r\n[Verse 1]\r\n[00:01.00]夜に駆ける\r\n[00:02.00]\n\n[00:03.00]Hold my hand\n"));
    }

    @Test
    void replacesCharactersThatCannotBeInAFileName() {
        assertEquals("DECO_27 - ヴァンパイア", LlmCompareTool.safeFileName("DECO*27 - ヴァンパイア"));
        assertEquals("AC_DC - What_ _Me_ _x_", LlmCompareTool.safeFileName("AC/DC - What? \"Me\" <x>"));
        assertEquals("a_b_c_d", LlmCompareTool.safeFileName("a\\b:c|d"));
    }

    @Test
    void escapesMarkdownInTableCells() {
        assertEquals("a \\| b", LlmCompareTool.escape("a | b"));
        assertEquals("one<br>two<br>three", LlmCompareTool.escape("one\r\ntwo\nthree"));
        assertEquals("\\*b\\* \\_i\\_ \\`c\\` \\~s\\~ \\<b\\> \\[l\\] a\\\\b",
                LlmCompareTool.escape("*b* _i_ `c` ~s~ <b> [l] a\\b"));
        assertEquals("", LlmCompareTool.escape(null));
    }

    @Test
    void collapsesAndTruncatesErrorMessages() {
        String message = LlmCompareTool.message(new IOException("translator 502: <html>\n<body>" + "x".repeat(500)));
        assertFalse(message.contains("\n"));
        assertTrue(message.startsWith("translator 502: <html> <body>"));
        assertEquals(201, message.length());
        assertEquals("IOException", LlmCompareTool.message(new IOException()));
    }

    @Test
    void rejectsAnOutputPathThatIsADirectoryOrUnderAFile() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> LlmCompareTool.checkOut(directory));
        Path file = Files.writeString(directory.resolve("file.txt"), "x");
        assertThrows(IllegalArgumentException.class, () -> LlmCompareTool.checkOut(file.resolve("report.md")));
        assertDoesNotThrow(() -> LlmCompareTool.checkOut(directory.resolve("a/b/report.md")));
        assertDoesNotThrow(() -> LlmCompareTool.checkOut(file));
    }

    @Test
    void readsAModelSpecWithAModelIdThatHasAColon() {
        LlmCompareTool.ModelSpec spec = LlmCompareTool.parseModel("gemma12=http://gpu-pc-2:11434/|gemma4:12b");
        assertEquals(new LlmCompareTool.ModelSpec("gemma12", "http://gpu-pc-2:11434", "gemma4:12b"), spec);
        assertThrows(IllegalArgumentException.class, () -> LlmCompareTool.parseModel("http://gpu-pc-2:11434|gemma4:12b"));
        assertThrows(IllegalArgumentException.class, () -> LlmCompareTool.parseModel("a=http://x:1|m,b=http://y:2|n"));
    }
}
