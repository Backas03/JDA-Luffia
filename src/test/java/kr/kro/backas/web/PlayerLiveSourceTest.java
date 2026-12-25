package kr.kro.backas.web;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlayerLiveSourceTest {

    @Test
    void withoutACardLyricsAreAwaitedOnlyForAWhile() {
        assertEquals(LiveSong.Status.WAITING, PlayerLiveSource.statusOf(null, false, 0));
        assertEquals(LiveSong.Status.WAITING, PlayerLiveSource.statusOf(null, false, PlayerLiveSource.LYRICS_PATIENCE_MS - 1));
        assertEquals(LiveSong.Status.NONE, PlayerLiveSource.statusOf(null, false, PlayerLiveSource.LYRICS_PATIENCE_MS));
    }

    @Test
    void untimedLyricsAreShownAsPlainLyrics() {
        assertEquals(LiveSong.Status.PLAIN, PlayerLiveSource.statusOf(null, true, 0));
    }

    @Test
    void unknownLinksShowAndDoNothing() {
        PlayerLiveSource source = new PlayerLiveSource(List::of);
        assertNull(source.snapshot("gone"));
        assertNull(source.act("gone", new LiveCommand("next", null, null)));
    }
}
