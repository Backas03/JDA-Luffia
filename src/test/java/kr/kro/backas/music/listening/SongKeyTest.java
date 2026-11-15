package kr.kro.backas.music.listening;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SongKeyTest {

    @Test
    void youtubeUploadAndCatalogTrackShareAKey() {
        String youtube = SongKey.of("IU - Blueming (Official MV)", "1theK", false);
        String spotify = SongKey.of("Blueming", "IU", true);
        assertEquals("iu|blueming", youtube);
        assertEquals(youtube, spotify);
    }

    @Test
    void japaneseBracketTitleNamesTheSong() {
        assertEquals("yoasobi|アイドル", SongKey.of("YOASOBI「アイドル」 Official Music Video", "Ayase / YOASOBI", false));
    }

    @Test
    void catalogTitleWithDashIsNotSplit() {
        assertEquals("queen|bohemianrhapsodyremastered2011", SongKey.of("Bohemian Rhapsody - Remastered 2011", "Queen", true));
    }

    @Test
    void topicChannelIsTreatedAsCatalog() {
        assertEquals("queen|bohemianrhapsodyremastered2011",
                SongKey.of("Bohemian Rhapsody - Remastered 2011", "Queen - Topic", false));
    }

    @Test
    void featuringAndParentheticalsAreDropped() {
        assertEquals("zedd|stay", SongKey.of("Zedd - Stay (Lyrics) ft. Alessia Cara", "Zedd", false));
        assertEquals("iu|blueming", SongKey.of("Blueming", "IU(아이유), Someone", true));
    }

    @Test
    void untitledTrackStillHasAKey() {
        assertEquals("|", SongKey.of(null, null, false));
    }
}
