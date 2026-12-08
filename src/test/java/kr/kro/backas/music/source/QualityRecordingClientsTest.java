package kr.kro.backas.music.source;

import dev.lavalink.youtube.track.format.StreamFormat;
import dev.lavalink.youtube.track.format.TrackFormats;
import org.apache.http.entity.ContentType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QualityRecordingClientsTest {

    private static final ContentType OPUS = ContentType.parse("audio/webm; codecs=\"opus\"");

    @Test
    void playsSabrOnlyWithAPoToken() throws IOException {
        TrackFormats withToken = formats(null, "pot");
        assertSame(withToken, QualityRecordingClients.fullStream(withToken, true));

        assertThrows(IOException.class, () -> QualityRecordingClients.fullStream(formats(null, null), true));
        assertThrows(IOException.class, () -> QualityRecordingClients.fullStream(formats(null, " "), true));
        assertThrows(IOException.class, () -> QualityRecordingClients.fullStream(withToken, false));
    }

    @Test
    void passesDirectStreamsThroughUntouched() throws IOException {
        TrackFormats direct = formats("https://example.invalid/videoplayback", null);
        assertSame(direct, QualityRecordingClients.fullStream(direct, false));
        assertSame(direct, QualityRecordingClients.fullStream(direct, true));
    }

    private static TrackFormats formats(String url, String poToken) {
        StreamFormat format = new StreamFormat(OPUS, 251, 160_000, 1_000_000, 2, url, null, null, null, true, false);
        return new TrackFormats(List.of(format), null, "https://example.invalid/sabr", "config", poToken);
    }
}
