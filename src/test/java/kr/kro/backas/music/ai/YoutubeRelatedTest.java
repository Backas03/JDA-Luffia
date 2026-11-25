package kr.kro.backas.music.ai;

import com.sedmelluq.discord.lavaplayer.tools.JsonBrowser;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import dev.lavalink.youtube.AllClientsFailedException;
import dev.lavalink.youtube.ClientException;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.Web;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YoutubeRelatedTest {

    private static String lockup(String type, String id, String title, String author, String badge) {
        return """
                {"lockupViewModel": {
                  "contentType": "%s", "contentId": "%s",
                  "contentImage": {"thumbnailViewModel": {"overlays": [
                    {"thumbnailBottomOverlayViewModel": {"badges": [{"thumbnailBadgeViewModel": {"text": "%s"}}]}}]}},
                  "metadata": {"lockupMetadataViewModel": {
                    "title": {"content": "%s"},
                    "metadata": {"contentMetadataViewModel": {"metadataRows": [
                      {"metadataParts": [{"text": {"content": "%s"}}]}]}}}}}}
                """.formatted(type, id, badge, title, author);
    }

    @Test
    void readsOnlyVideoCardsFromTheWatchPage() throws IOException {
        String page = """
                {"contents": {"twoColumnWatchNextResults": {"secondaryResults": {"secondaryResults": {"results": [%s, %s, %s, %s,
                  {"continuationItemRenderer": {}}]}}}}}
                """.formatted(
                lockup("LOCKUP_CONTENT_TYPE_VIDEO", "uBHEDttHZ48", "best of awawa/hyrax compilation #2", "The wise awawa", "4:21"),
                lockup("LOCKUP_CONTENT_TYPE_SHORT", "PXo8gvBSOwo", "Top 10 AWAWA's", "Darrin Williams", "Shorts"),
                lockup("LOCKUP_CONTENT_TYPE_VIDEO", "jfKfPfyJRdk", "lofi hip hop radio", "Lofi Girl", "LIVE"),
                lockup("LOCKUP_CONTENT_TYPE_VIDEO", "LcOv1DNKw1I", "Dudes Taking W's", "VaazkL", "26:56"));

        List<AudioTrack> tracks = YoutubeRelated.parse(JsonBrowser.parse(page), new YoutubeAudioSourceManager());

        assertEquals(List.of("uBHEDttHZ48", "LcOv1DNKw1I"), tracks.stream().map(AudioTrack::getIdentifier).toList());
        AudioTrackInfo first = tracks.get(0).getInfo();
        assertEquals("best of awawa/hyrax compilation #2", first.title);
        assertEquals("The wise awawa", first.author);
        assertEquals(261_000, first.length);
        assertEquals("youtube", tracks.get(0).getSourceManager().getSourceName());
        assertTrue(YoutubeLookup.isPlayableLength(first));
        assertFalse(YoutubeLookup.isPlayableLength(tracks.get(1).getInfo()));
    }

    @Test
    void emptyWhenThereAreNoRelatedVideos() throws IOException {
        assertTrue(YoutubeRelated.parse(JsonBrowser.parse("{\"contents\": {}}"), new YoutubeAudioSourceManager()).isEmpty());
    }

    private static ClientException failure(String message) {
        return new ClientException(message, new Web(), new RuntimeException(message));
    }

    @Test
    void tellsAMissingMixApartFromOtherFailures() {
        String noMix = "Could not find tracks from mix.";
        assertTrue(YoutubeLookup.isMissingMix(new AllClientsFailedException(List.of(failure(noMix), failure(noMix)))));
        assertFalse(YoutubeLookup.isMissingMix(new AllClientsFailedException(List.of(failure(noMix), failure("Connection reset")))));
        assertFalse(YoutubeLookup.isMissingMix(new AllClientsFailedException(List.of())));
        assertFalse(YoutubeLookup.isMissingMix(new IllegalStateException(noMix)));
    }
}
