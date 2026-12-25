package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoSyncNoteTest {

    @AfterEach
    void forgetIcons() {
        NoteIcons.forget();
    }

    private static String render(AutoSyncNote notes, long now) {
        String note = notes.note(now);
        notes.shown(note, now);
        return note;
    }

    @Test
    void syncIsPendingOnlyUntilItFinishes() {
        AutoSyncNote notes = new AutoSyncNote(7);
        assertFalse(notes.isPending());
        notes.start(true);
        assertTrue(notes.isPending());
        notes.fellBack();
        assertTrue(notes.isPending());
        notes.finish(true);
        assertFalse(notes.isPending());
    }

    @Test
    void precisePathRunsThenShowsPoweredByForThreeSecondsThenNothing() {
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(true);
        assertEquals("AI 정밀 보정 중", render(notes, 1_000));
        assertEquals("AI 정밀 보정 중", render(notes, 30_000));
        notes.finish(true);
        assertEquals("powered by VocaLRC™", render(notes, 40_000));
        assertEquals("powered by VocaLRC™", render(notes, 42_999));
        assertNull(render(notes, 43_000));
        assertNull(render(notes, 120_000));
    }

    @Test
    void poweredByLastsFromWhenItWasFirstShown() {
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(true);
        notes.finish(true);
        assertEquals("powered by VocaLRC™", notes.note(10_000));
        assertEquals("powered by VocaLRC™", notes.note(20_000));
        notes.shown("AI 정밀 보정 중", 20_000);
        assertEquals("powered by VocaLRC™", notes.note(30_000));
        notes.shown("powered by VocaLRC™", 31_000);
        notes.shown("powered by VocaLRC™", 33_000);
        assertEquals("powered by VocaLRC™", notes.note(33_999));
        assertNull(notes.note(34_000));
    }

    @Test
    void aFallbackSwitchesToTheLegacyNoteAndEndsWithoutCompletionNotes() {
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(true);
        assertEquals("AI 정밀 보정 중", render(notes, 1_000));
        notes.fellBack();
        assertEquals(LyricsSession.AUTO_PENDING_NOTE, render(notes, 2_000));
        notes.finish(false);
        assertNull(render(notes, 3_000));
        assertNull(render(notes, 10_000));
    }

    @Test
    void legacyPathShowsOnlyThePendingNote() {
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(false);
        assertEquals("AI 보정 중", render(notes, 1_000));
        notes.fellBack();
        assertEquals("AI 보정 중", render(notes, 2_000));
        notes.finish(false);
        assertNull(render(notes, 3_000));
    }

    @Test
    void preciseAttemptWithoutAResultShowsNoCompletionNotes() {
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(true);
        notes.finish(false);
        assertNull(render(notes, 1_000));
    }

    @Test
    void theUploadedIconLeadsEveryStageAndPoweredByStillLastsThreeSeconds() {
        NoteIcons.remember(7, NoteIcons.Kind.AI, "<a:ai:1>");
        AutoSyncNote notes = new AutoSyncNote(7);
        notes.start(true);
        assertEquals("<a:ai:1> AI 정밀 보정", render(notes, 1_000));
        notes.fellBack();
        assertEquals("<a:ai:1> AI 보정", render(notes, 2_000));
        notes.start(true);
        notes.finish(true);
        assertEquals("<a:ai:1> powered by VocaLRC™", render(notes, 40_000));
        assertEquals("<a:ai:1> powered by VocaLRC™", render(notes, 42_999));
        assertNull(render(notes, 43_000));
    }

    @Test
    void poweredByIsRecognisedWithOrWithoutItsIcon() {
        assertTrue(AutoSyncNote.isPoweredBy("powered by VocaLRC™"));
        assertTrue(AutoSyncNote.isPoweredBy("<a:ai:1> powered by VocaLRC™"));
        assertFalse(AutoSyncNote.isPoweredBy("<a:ai:1> AI 정밀 보정"));
        assertFalse(AutoSyncNote.isPoweredBy(null));
    }

    @Test
    void cachedOffsetsNeverStartAndShowNothing() {
        AutoSyncNote notes = new AutoSyncNote(7);
        assertNull(render(notes, 0));
        assertNull(render(notes, 60_000));
    }
}
