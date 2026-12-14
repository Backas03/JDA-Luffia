package kr.kro.backas.music.lyrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AutoSyncNoteTest {

    private static String render(AutoSyncNote notes, long now) {
        String note = notes.note(now);
        notes.shown(note, now);
        return note;
    }

    @Test
    void precisePathRunsThenShowsPoweredByForThreeSecondsThenNothing() {
        AutoSyncNote notes = new AutoSyncNote();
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
        AutoSyncNote notes = new AutoSyncNote();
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
        AutoSyncNote notes = new AutoSyncNote();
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
        AutoSyncNote notes = new AutoSyncNote();
        notes.start(false);
        assertEquals("AI 보정 중", render(notes, 1_000));
        notes.fellBack();
        assertEquals("AI 보정 중", render(notes, 2_000));
        notes.finish(false);
        assertNull(render(notes, 3_000));
    }

    @Test
    void preciseAttemptWithoutAResultShowsNoCompletionNotes() {
        AutoSyncNote notes = new AutoSyncNote();
        notes.start(true);
        notes.finish(false);
        assertNull(render(notes, 1_000));
    }

    @Test
    void cachedOffsetsNeverStartAndShowNothing() {
        AutoSyncNote notes = new AutoSyncNote();
        assertNull(render(notes, 0));
        assertNull(render(notes, 60_000));
    }
}
