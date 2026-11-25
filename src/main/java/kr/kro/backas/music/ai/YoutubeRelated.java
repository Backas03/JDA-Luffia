package kr.kro.backas.music.ai;

import com.sedmelluq.discord.lavaplayer.tools.JsonBrowser;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.WebWithThumbnail;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.StringEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 유튜브 시청 페이지 옆의 '다음 동영상' 목록. 유튜브가 믹스를 만들지 않는 영상(음악이 아닌 모음 영상 등)에서 믹스 대신 쓴다.
 * 요청과 영상 카드 해석은 youtube-source 의 WEB 클라이언트 것을 그대로 빌린다. 쇼츠·재생목록 카드는 건너뛴다.
 */
final class YoutubeRelated extends WebWithThumbnail {
    private static final YoutubeRelated CLIENT = new YoutubeRelated();
    private static final String VIDEO_LOCKUP = "LOCKUP_CONTENT_TYPE_VIDEO";

    private YoutubeRelated() {
    }

    static List<AudioTrack> load(YoutubeAudioSourceManager source, String videoId) throws IOException {
        try (HttpInterface http = source.getInterface()) {
            String payload = CLIENT.getBaseClientConfig(http)
                    .withRootField("videoId", videoId)
                    .setAttributes(http)
                    .toJsonString();
            HttpPost request = new HttpPost(NEXT_URL);
            request.setEntity(new StringEntity(payload, StandardCharsets.UTF_8));
            return CLIENT.tracks(CLIENT.loadJsonResponse(http, request, "related videos response"), source);
        }
    }

    static List<AudioTrack> parse(JsonBrowser watchPage, YoutubeAudioSourceManager source) {
        return CLIENT.tracks(watchPage, source);
    }

    private List<AudioTrack> tracks(JsonBrowser watchPage, YoutubeAudioSourceManager source) {
        JsonBrowser results = watchPage.get("contents").get("twoColumnWatchNextResults")
                .get("secondaryResults").get("secondaryResults").get("results");
        List<AudioTrack> tracks = new ArrayList<>();
        for (JsonBrowser result : results.values()) {
            JsonBrowser lockup = result.get("lockupViewModel");
            if (!VIDEO_LOCKUP.equals(lockup.get("contentType").text())) continue;
            try {
                AudioTrack track = extractLockupTrack(lockup, source);
                if (track != null) tracks.add(track);
            } catch (RuntimeException e) {
                // 라이브 방송은 길이 자리에 "LIVE" 가 있어 youtube-source 가 숫자로 읽다 실패한다. 어차피 틀지 않을 카드다.
            }
        }
        return tracks;
    }
}
