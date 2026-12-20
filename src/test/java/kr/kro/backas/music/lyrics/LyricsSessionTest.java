package kr.kro.backas.music.lyrics;

import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.container.ContainerChildComponent;
import net.dv8tion.jda.api.components.section.Section;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricsSessionTest {

    @AfterEach
    void forgetIcons() {
        NoteIcons.forget();
    }

    @Test
    void aiNoteTakesTheBlankLineAboveTheClockSoTheClockNeverMoves() {
        LyricsSession.Body withNote = new LyricsSession.Body("lyrics", "-# filler", "1:38 — 4:22", LyricsSession.AUTO_PENDING_NOTE, "");
        LyricsSession.Body withoutNote = new LyricsSession.Body("lyrics", "-# filler", "1:38 — 4:22", null, "");

        assertEquals("-# AI 보정 중\n-# 1:38 — 4:22", withNote.block());
        assertEquals("-# " + LyricsSession.SLOT_BLANK + "\n-# 1:38 — 4:22", withoutNote.block());
        assertEquals(withNote.block().split("\n")[1], withoutNote.block().split("\n")[1]);
        assertEquals(withNote.block().split("\n").length, withoutNote.block().split("\n").length);
        assertEquals("lyrics\n-# filler\n-# 1:38 — 4:22\n-# AI 보정 중", withNote.whole());
    }

    @Test
    void pingNoteSharesTheAiNoteLineSoTheCardStaysTwoLines() {
        assertEquals("AI 정밀 보정 중 | 서버 핑 보정 중", LyricsSession.withPingNote(AutoSyncNote.PRECISE_PENDING_NOTE, true, 7));
        assertEquals("서버 핑 보정 중", LyricsSession.withPingNote(null, true, 7));
        assertEquals(AutoSyncNote.POWERED_BY_NOTE, LyricsSession.withPingNote(AutoSyncNote.POWERED_BY_NOTE, false, 7));
        assertNull(LyricsSession.withPingNote(null, false, 7));

        LyricsSession.Body both = new LyricsSession.Body("lyrics", "-# filler", "0:13 — 4:22",
                LyricsSession.withPingNote(AutoSyncNote.POWERED_BY_NOTE, true, 7), "");
        LyricsSession.Body alone = new LyricsSession.Body("lyrics", "-# filler", "0:14 — 4:22",
                LyricsSession.withPingNote(null, true, 7), "");

        LyricsSession.Body none = new LyricsSession.Body("lyrics", "-# filler", "0:21 — 4:22", null, "");

        assertEquals("-# powered by VocaLRC™ | 서버 핑 보정 중\n-# 0:13 — 4:22", both.block());
        assertEquals("lyrics\n-# filler\n-# 0:13 — 4:22\n-# powered by VocaLRC™ | 서버 핑 보정 중", both.whole());
        assertEquals("-# 서버 핑 보정 중\n-# 0:14 — 4:22", alone.block());
        assertEquals(2, both.block().split("\n").length);
        assertEquals(2, alone.block().split("\n").length);
        assertEquals(2, none.block().split("\n").length);
    }

    @Test
    void uploadedIconsReplaceTheWordingAndTheDivider() {
        NoteIcons.remember(7, NoteIcons.Kind.AI, "<a:ai:1>");
        NoteIcons.remember(7, NoteIcons.Kind.PING, "<a:ping:2>");
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(true);

        assertEquals("<a:ai:1> AI 정밀 보정" + NoteIcons.SEPARATOR + "<a:ping:2> 핑 보정", LyricsSession.withPingNote(notes.note(1_000), true, 7));
        assertEquals("<a:ping:2> 핑 보정", LyricsSession.withPingNote(null, true, 7));
        assertEquals("<a:ai:1> AI 정밀 보정", LyricsSession.withPingNote(notes.note(1_000), false, 7));
        AutoSyncNote otherBot = new AutoSyncNote(8);
        otherBot.start(true);
        assertEquals("AI 정밀 보정 중 | 서버 핑 보정 중", LyricsSession.withPingNote(otherBot.note(1_000), true, 8));

        LyricsSession.Body card = new LyricsSession.Body("lyrics", "-# filler", "0:30 — 3:27",
                LyricsSession.withPingNote(notes.note(1_000), true, 7), "");
        assertEquals("-# <a:ai:1> AI 정밀 보정" + NoteIcons.SEPARATOR + "<a:ping:2> 핑 보정\n-# 0:30 — 3:27", card.block());
    }

    @Test
    void aPingIconAloneStillDropsTheDividerAfterAPlainNote() {
        NoteIcons.remember(7, NoteIcons.Kind.PING, "<a:ping:2>");

        assertEquals("AI 정밀 보정 중" + NoteIcons.SEPARATOR + "<a:ping:2> 핑 보정", LyricsSession.withPingNote(AutoSyncNote.PRECISE_PENDING_NOTE, true, 7));
    }

    @Test
    void lowerLeadWaitsUntilItNoLongerPullsTheShownLineBack() {
        List<LyricLine> lines = List.of(new LyricLine(0, "first"), new LyricLine(10_000, "second"), new LyricLine(20_000, "third"));

        assertEquals(900, LyricsSession.adoptLead(lines, 9_500, 1.0, 0, 600, 900));
        assertEquals(600, LyricsSession.adoptLead(lines, 9_500, 1.0, 0, 600, 400));
        assertEquals(400, LyricsSession.adoptLead(lines, 9_700, 1.0, 0, 600, 400));
        assertEquals(400, LyricsSession.adoptLead(lines, 5_000, 1.0, 0, 600, 400));
        assertEquals(600, LyricsSession.adoptLead(lines, 9_000, 1.0, 500, 600, 400));
        assertEquals(2_700, LyricsSession.adoptLead(lines, 4_800, 2.0, 0, 2_700, 2_500));
    }

    @Test
    void gapButtonSpansTheBlankLineAndTheClockWithoutAddingLines() {
        Lyrics lyrics = new Lyrics("t", "a", null,
                List.of(new LyricLine(0, "first"), new LyricLine(1000, "second"), new LyricLine(2000, "third")), false);
        LyricsSession.Body parts = LyricsSession.parts(null, null, lyrics, 1, null, null, "1:38 — 4:22", null, false, false, null);

        List<ContainerChildComponent> plain = LyricsSession.cardComponents(parts, null);
        List<ContainerChildComponent> withJump = LyricsSession.cardComponents(parts, Button.primary("card:gap:1:2", "간주 점프"));

        assertEquals(2, plain.size());
        assertEquals(2, withJump.size());
        String block = ((TextDisplay) plain.get(1)).getContent();
        Section section = assertInstanceOf(Section.class, withJump.get(1));
        assertEquals(block, ((TextDisplay) section.getContentComponents().get(0)).getContent());
        assertEquals("-# " + LyricsSession.SLOT_BLANK + "\n-# 1:38 — 4:22", block);
        assertTrue(((TextDisplay) plain.get(0)).getContent().endsWith("*third*\n-# " + LyricsSession.CARD_FILLER));
    }

    @Test
    void untranslatedLineKeepsAnEmptyRowWhereTheTranslationWouldGo() {
        Lyrics lyrics = new Lyrics("t", "a", null,
                List.of(new LyricLine(0, "first"), new LyricLine(1000, "second"), new LyricLine(2000, "third")), false);
        String text = LyricsSession.body(null, null, lyrics, 1, null, null, "footer", null, false, false, null).getContent();
        assertTrue(text.startsWith("*first*\n## second\n​\n*third*\n"), text);
    }

    @Test
    void pronunciationSitsInItalicsBetweenTheLineAndItsTranslation() {
        Lyrics lyrics = new Lyrics("t", "a", null,
                List.of(new LyricLine(0, "君の声"), new LyricLine(1000, "あー恋の"), new LyricLine(2000, "夜の街")), false);
        String text = LyricsSession.body(null, null, lyrics, 1, "아, 사랑의", "아아 코이노", "footer", null, false, false, null)
                .getContent();
        assertTrue(text.startsWith("*君の声*\n## あー恋の\n-# *아아 코이노*\n-# 아, 사랑의\n​\n*夜の街*\n"), text);
    }

    @Test
    void restLineKeepsThePronunciationRowAsADash() {
        Lyrics lyrics = new Lyrics("t", "a", null,
                List.of(new LyricLine(0, "君の声"), new LyricLine(1000, ""), new LyricLine(2000, "夜の街")), false);
        String text = LyricsSession.body(null, null, lyrics, 1, LyricsSession.REST, LyricsSession.NO_PRONUNCIATION,
                "footer", null, false, false, null).getContent();
        assertTrue(text.startsWith("*君の声*\n## ♪\n-# -\n-# ♪\n"), text);
    }

    @Test
    void pronunciationStillBeingBuiltShowsAPlainNote() {
        Lyrics lyrics = new Lyrics("t", "a", null,
                List.of(new LyricLine(0, "君の声"), new LyricLine(1000, "ごまかして笑っていくよ"), new LyricLine(2000, "夜の街")), false);
        String text = LyricsSession.body(null, null, lyrics, 1, "속이며 웃어 나갈게", LyricsSession.PRONOUNCING_NOTE,
                "footer", null, false, false, null).getContent();
        assertTrue(text.startsWith("*君の声*\n## ごまかして笑っていくよ\n-# 해석 중\n-# 속이며 웃어 나갈게\n"), text);
    }

    @Test
    void testModePutsTheGeneratedLineUnderTheCurrentLineAndTheScoreAtTheBottom() {
        List<LyricLine> original = List.of(new LyricLine(0, "가나다"), new LyricLine(1000, "라마바사"), new LyricLine(2000, "아자차"));
        Lyrics lyrics = new Lyrics("t", "a", null, original, false);
        LyricsComparison comparison = LyricsComparison.of(original,
                List.of(new LyricLine(0, "가나다 라마하사"), new LyricLine(2000, "아자차")));

        LyricsSession.TestView test = LyricsSession.testView(comparison, LyricsSession.TEST_PENDING_NOTE, 1);
        String text = LyricsSession.parts(null, null, lyrics, 1, null, null, "footer", null, false, false, null, test).lyrics();

        assertEquals("*가나다*\n## 라마바사\n라마__**하**__사\n​\n*아자차*\n-# CER 25.0% · 누적 14.3%", text);
    }

    @Test
    void testModeKeepsItsRowsWhileTheGeneratedLyricsAreStillComing() {
        LyricsSession.TestView pending = LyricsSession.testView(null, LyricsSession.TEST_PENDING_NOTE, 1);
        LyricsComparison comparison = LyricsComparison.of(
                List.of(new LyricLine(0, "가나다"), new LyricLine(1000, "")), List.of(new LyricLine(0, "가나다")));

        assertEquals(new LyricsSession.TestView("-# AI 가사 생성 중", "CER -"), pending);
        assertEquals(new LyricsSession.TestView(LyricsSession.SLOT_BLANK, "CER -"), LyricsSession.testView(comparison, "", -1));
        assertEquals(new LyricsSession.TestView(LyricsSession.SLOT_BLANK, "CER - · 누적 0.0%"),
                LyricsSession.testView(comparison, "", 1));
    }

    @Test
    void withoutTestModeTheLyricsLookTheSame() {
        Lyrics lyrics = new Lyrics("t", "a", null,
                List.of(new LyricLine(0, "first"), new LyricLine(1000, "second"), new LyricLine(2000, "third")), false);

        assertEquals(LyricsSession.parts(null, null, lyrics, 1, null, null, "footer", null, false, false, null),
                LyricsSession.parts(null, null, lyrics, 1, null, null, "footer", null, false, false, null, null));
    }
}
