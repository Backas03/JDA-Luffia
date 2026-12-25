package kr.kro.backas.music.lyrics.sync;

import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sun.net.httpserver.HttpServer;
import kr.kro.backas.music.lyrics.LyricLine;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricsTranscriberTest {

    private static AsrClient.Segment segment(long start, long end, String text) {
        return new AsrClient.Segment(start, end, text);
    }

    private static AsrClient.Word word(String text, long start, long end) {
        return new AsrClient.Word(text, start, end);
    }

    @Test
    void turnsSegmentsIntoLinesWithRestsBeforeAfterAndBetweenTheSinging() {
        AsrClient.Transcript transcript = new AsrClient.Transcript(
                List.of(word("君", 10_000, 10_200), word("の", 10_200, 10_400), word("声", 10_400, 10_800),
                        word("が", 10_800, 11_000), word("聞", 11_000, 11_400), word("こえる", 11_400, 12_000),
                        word("夜", 21_500, 21_700), word("を", 21_700, 21_900), word("越", 21_900, 22_300), word("えて", 22_300, 23_000)),
                List.of(segment(9_000, 14_000, "君の声が聞こえる"),
                        segment(14_000, 15_000, "ご視聴ありがとうございました"),
                        segment(15_000, 20_000, "♪"),
                        segment(20_000, 21_000, "[音楽]"),
                        segment(21_000, 26_000, "夜を越えて")));
        List<LyricLine> lines = LyricsTranscriber.lines(transcript, 40_000);
        assertEquals(List.of(new LyricLine(0, ""), new LyricLine(9_700, "君の声が聞こえる"), new LyricLine(12_500, ""),
                new LyricLine(21_200, "夜を越えて"), new LyricLine(23_500, "")), lines);
    }

    @Test
    void keepsLinesInOrderAndSkipsTheOutroBlankWhenTheSongEndsRightAfter() {
        AsrClient.Transcript transcript = new AsrClient.Transcript(
                List.of(),
                List.of(segment(2_000, 3_000, "first"), segment(2_000, 4_000, "second")));
        List<LyricLine> lines = LyricsTranscriber.lines(transcript, 5_000);
        assertEquals(List.of(new LyricLine(1_700, "first"), new LyricLine(1_701, "second")), lines);
    }

    @Test
    void startsLinesLateEnoughWhenTheFirstWordIsSnappedToTheSegmentOrStretchedBackwards() {
        AsrClient.Transcript transcript = new AsrClient.Transcript(
                List.of(word("思", 1_000, 1_400), word("い", 1_760, 1_800), word("切", 2_010, 2_200), word("って", 2_400, 3_000),
                        word("また", 3_800, 4_900), word("明", 4_900, 5_300), word("日", 5_300, 5_700), word("の", 5_700, 6_000),
                        word("夜", 6_000, 6_500), word("に", 6_500, 7_000),
                        word("「", 7_000, 7_360), word("今", 7_360, 7_720), word("の", 7_720, 7_900), word("リーダー", 7_900, 9_000)),
                List.of(segment(1_000, 3_000, "思い切って"), segment(3_000, 7_000, "また明日の夜に"), segment(7_000, 9_000, "「今のリーダー」")));
        List<LyricLine> lines = LyricsTranscriber.lines(transcript, 10_000);
        assertEquals(List.of(new LyricLine(1_210, "思い切って"), new LyricLine(4_200, "また明日の夜に"), new LyricLine(7_170, "「今のリーダー」")), lines);
    }

    @Test
    void movesLinesSmearedOverAnInterludeToTheirEndAndCutsSmearedTailsShort() {
        AsrClient.Transcript transcript = new AsrClient.Transcript(
                List.of(word("笑", 53_860, 54_860), word("わ", 54_860, 55_860), word("せて", 55_860, 57_860),
                        word("あれ", 59_650, 63_440), word("から", 63_440, 68_020), word("世界", 68_020, 72_600), word("は", 72_600, 74_890),
                        word("変", 74_890, 77_170), word("わ", 77_180, 79_470), word("った", 79_470, 84_050), word("って", 84_050, 88_640),
                        word("本", 88_900, 89_100), word("気", 89_100, 89_300), word("で", 89_300, 89_500),
                        word("未", 89_600, 93_880), word("来", 93_880, 98_160), word("の", 98_160, 100_000)),
                List.of(segment(52_000, 57_860, "笑わせて"), segment(58_860, 88_640, "あれから世界は変わったって"),
                        segment(88_640, 100_000, "本気で未来の")));
        List<LyricLine> lines = LyricsTranscriber.lines(transcript, 120_000);
        assertEquals(List.of(new LyricLine(0, ""), new LyricLine(54_310, "笑わせて"), new LyricLine(58_360, ""),
                new LyricLine(85_590, "あれから世界は変わったって"), new LyricLine(88_600, "本気で未来の"), new LyricLine(90_850, "")), lines);
    }

    @Test
    void rejectsSubtitleHallucinationsAndBracketedNoise() {
        assertTrue(LyricsTranscriber.isLyric("夜を越えて"));
        assertFalse(LyricsTranscriber.isLyric("Thanks for watching!"));
        assertFalse(LyricsTranscriber.isLyric("작사 작곡 편곡 구독"));
        assertFalse(LyricsTranscriber.isLyric("(音楽)"));
        assertFalse(LyricsTranscriber.isLyric("...♪"));
    }

    @Test
    void rejectsKoreanSignOffsAndBareSoundTagsHeardOverInstrumentals() {
        assertFalse(LyricsTranscriber.isLyric("다음 영상에서 만나요."));
        assertFalse(LyricsTranscriber.isLyric("이 시각 세계였습니다."));
        assertFalse(LyricsTranscriber.isLyric("시청해주셔서 감사합니다"));
        assertFalse(LyricsTranscriber.isLyric("음악"));
        assertFalse(LyricsTranscriber.isLyric("Music."));
        assertFalse(LyricsTranscriber.isLyric("음악 음악"));
        assertFalse(LyricsTranscriber.isLyric("Music, music"));
        assertTrue(LyricsTranscriber.isLyric("음악이 흐르면"));
        assertTrue(LyricsTranscriber.isLyric("Music makes me lose control"));
    }

    private static List<LyricLine> sungLines(String... texts) {
        List<LyricLine> lines = new ArrayList<>();
        for (String text : texts) lines.add(new LyricLine(lines.size() * 4_000L, text));
        return lines;
    }

    @Test
    void lyricsHintedAsAnotherLanguageButHeardAlmostOnlyInLatinLettersWereSungInEnglish() {
        List<LyricLine> carols = sungLines("You will get a sentimental feeling", "", "모집과 전투", "Rockin' around the Christmas tree",
                "Have a happy holiday", "Everyone dancing merrily in the new old fashioned way");
        assertTrue(LyricsTranscriber.sungInEnglish("ko", carols));
        assertTrue(LyricsTranscriber.sungInEnglish("ja", carols));
        assertFalse(LyricsTranscriber.sungInEnglish("en", carols));
        assertFalse(LyricsTranscriber.sungInEnglish(null, carols));
    }

    @Test
    void songsMixingTheirOwnLanguageWithEnglishHooksOrSayingLittleKeepTheirHint() {
        assertFalse(LyricsTranscriber.sungInEnglish("ko", sungLines(
                "너를 처음 본 그 순간부터 내 맘은 온통 너로 가득해",
                "Baby I'm falling in love with you tonight",
                "이 밤이 지나면 다시 볼 수 없을까 봐 잠들지 못해",
                "Hold me tight and never let me go again",
                "말하지 않아도 알 수 있는 우리 둘만의 이야기",
                "Tell me that you feel the same way too",
                "끝나지 않을 노래처럼 계속 너를 부를게",
                "Stay with me until the morning comes around")));
        assertFalse(LyricsTranscriber.sungInEnglish("ko", sungLines("Oh yeah", "Hey")));
        assertFalse(LyricsTranscriber.sungInEnglish("ko", List.of()));
    }

    @Test
    void aSongWithThreeLinesInTenInItsOwnLanguageKeepsItsHintThoughLatinLettersFarOutnumberTheRest() {
        List<LyricLine> hooks = sungLines(
                "I got a feeling that tonight is gonna be the one",
                "Dancing in the moonlight with my heart on fire",
                "너와 함께라면 어디든 좋아",
                "Take my hand and never let it go oh no",
                "Running through the city like we own the night",
                "네가 있어 난 두렵지 않아 이제",
                "이 순간이 영원하길 바라",
                "Say you want me say you need me right now",
                "We can light it up like the stars above",
                "Nothing's gonna stop us now we're on our way");
        int latin = 0;
        int letters = 0;
        for (LyricLine line : hooks) {
            for (char c : line.text().toCharArray()) {
                if (!Character.isLetter(c)) continue;
                letters++;
                if (c < 0x250) latin++;
            }
        }
        assertTrue(latin >= 0.85 * letters);
        assertFalse(LyricsTranscriber.sungInEnglish("ko", hooks));
    }

    private static String transcript(String... texts) {
        StringBuilder json = new StringBuilder("{\"segments\":[");
        for (int i = 0; i < texts.length; i++) {
            if (i > 0) json.append(',');
            json.append("{\"start\":").append(i * 4).append(".0,\"end\":").append(i * 4 + 3).append(".0,\"text\":\"").append(texts[i]).append("\"}");
        }
        return json.append("]}").toString();
    }

    private static HttpServer asr(Map<String, String> answers, List<String> requests) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/audio/transcriptions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
            String language = request.split("name=\"language\"\r\n\r\n", 2)[1].split("\r\n", 2)[0];
            requests.add(language + (request.contains("name=\"prompt\"") ? " prompted" : ""));
            String answer = answers.get(language);
            byte[] body = (answer == null ? "down" : answer).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer == null ? 500 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static final String[] MISHEARD = {"You will get a sentimental feeling", "모집과 전투", "Rockin' around the Christmas tree",
            "Have a happy holiday"};
    private static final String[] ENGLISH = {"You will get a sentimental feeling when you hear", "Voices singing let's be jolly",
            "Rockin' around the Christmas tree", "Have a happy holiday"};

    @Test
    void transcribesAgainAsEnglishWithoutThePromptWhenAHintedLanguageComesOutInEnglish() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = asr(Map.of("ko", transcript(MISHEARD), "en", transcript(ENGLISH)), requests);
        try {
            AsrClient client = new AsrClient("http://127.0.0.1:" + server.getAddress().getPort());
            LyricsTranscriber.Heard heard = LyricsTranscriber.hear(client, LeadingQuietTest.wav(20, 0.3), 20_000, "ko", "노마카세 - 캐롤");
            assertEquals("en", heard.language());
            assertEquals(List.of(ENGLISH), heard.lines().stream().map(LyricLine::text).filter(text -> !text.isEmpty()).toList());
            assertEquals(List.of("ko prompted", "en"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void keepsTheFirstLyricsWhenTheyMatchTheHintOrTheEnglishPassFailsOrHearsFarLess() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer korean = asr(Map.of("ko", transcript("너를 처음 본 그 순간부터", "Baby I'm falling in love")), requests);
        HttpServer failing = asr(Map.of("ko", transcript(MISHEARD)), requests);
        HttpServer quiet = asr(Map.of("ko", transcript(MISHEARD), "en", transcript("Oh")), requests);
        try {
            byte[] wav = LeadingQuietTest.wav(20, 0.3);
            LyricsTranscriber.Heard matching = LyricsTranscriber.hear(new AsrClient("http://127.0.0.1:" + korean.getAddress().getPort()), wav, 20_000, "ko", null);
            assertEquals("ko", matching.language());
            assertEquals(List.of("ko"), requests);
            for (HttpServer server : List.of(failing, quiet)) {
                requests.clear();
                LyricsTranscriber.Heard kept = LyricsTranscriber.hear(new AsrClient("http://127.0.0.1:" + server.getAddress().getPort()), wav, 20_000, "ko", null);
                assertEquals("ko", kept.language());
                assertTrue(kept.lines().stream().anyMatch(line -> line.text().equals("모집과 전투")));
                assertEquals(List.of("ko", "en"), requests);
            }
        } finally {
            korean.stop(0);
            failing.stop(0);
            quiet.stop(0);
        }
    }

    private static final String[] HALF_KOREAN = {"何을 가진다고?", "해탈이 싫다.", "口先だけなら", "生えることしかできないんだ", "야ららら!",
            "もっと着実に", "止められないんだ", "세일이 가운을 못 주 도유도마요!", "고지가 아들어, 고지니이코오!"};
    private static final String[] SUNG_IN_JAPANESE = {"何を言われても", "口先だけなら", "何とでも言えるんだ", "やららら 一歩ずつゆっくり",
            "やららら もっと着実に", "やららら やめられないんだ"};

    @Test
    void koreanHintedLyricsThatCameOutPartlyInKanaWereSungInJapanese() {
        List<LyricLine> heard = sungLines(HALF_KOREAN);
        assertTrue(LyricsTranscriber.sungInJapanese("ko", heard));
        assertFalse(LyricsTranscriber.sungInJapanese("ja", heard));
        assertFalse(LyricsTranscriber.sungInJapanese("en", heard));
        assertFalse(LyricsTranscriber.sungInJapanese(null, heard));
    }

    @Test
    void koreanSongsWithAShortJapanesePhraseOrNoKanaKeepTheirHint() {
        assertFalse(LyricsTranscriber.sungInJapanese("ko", sungLines(
                "너를 처음 본 그 순간부터 내 맘은 온통 너로 가득해",
                "이 밤이 지나면 다시 볼 수 없을까 봐 잠들지 못해",
                "ありがとう さよなら",
                "말하지 않아도 알 수 있는 우리 둘만의 이야기",
                "끝나지 않을 노래처럼 계속 너를 부를게")));
        assertFalse(LyricsTranscriber.sungInJapanese("ko", sungLines("세일이 가운을 못 주 도유도마요!", "고지가 아들어, 고지니이코오!")));
        assertFalse(LyricsTranscriber.sungInJapanese("ko", sungLines("やららら")));
        assertFalse(LyricsTranscriber.sungInJapanese("ko", List.of()));
    }

    @Test
    void transcribesAgainAsJapaneseWithoutThePromptWhenAKoreanHintComesOutPartlyInKana() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = asr(Map.of("ko", transcript(HALF_KOREAN), "ja", transcript(SUNG_IN_JAPANESE)), requests);
        try {
            AsrClient client = new AsrClient("http://127.0.0.1:" + server.getAddress().getPort());
            LyricsTranscriber.Heard heard = LyricsTranscriber.hear(client, LeadingQuietTest.wav(20, 0.3), 20_000, "ko", "아카네 리제 - 야라라라");
            assertEquals("ja", heard.language());
            assertEquals(List.of(SUNG_IN_JAPANESE), heard.lines().stream().map(LyricLine::text).filter(text -> !text.isEmpty()).toList());
            assertEquals(List.of("ko prompted", "ja"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aLineEchoedOverTheIntroDoesNotCountWhenDecidingToKeepTheJapanesePass() throws Exception {
        List<String> heardAsKorean = new ArrayList<>();
        for (int i = 0; i < 6; i++) heardAsKorean.add("-미도의 마음을 사랑합니다.");
        heardAsKorean.addAll(List.of(HALF_KOREAN));
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = asr(Map.of("ko", transcript(heardAsKorean.toArray(String[]::new)), "ja", transcript(SUNG_IN_JAPANESE)), requests);
        try {
            AsrClient client = new AsrClient("http://127.0.0.1:" + server.getAddress().getPort());
            LyricsTranscriber.Heard heard = LyricsTranscriber.hear(client, LeadingQuietTest.wav(20, 0.3), 60_000, "ko", null);
            assertEquals("ja", heard.language());
            assertEquals(List.of("ko", "ja"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void keepsTheKoreanLyricsWhenTheJapanesePassFailsOrHearsFarLess() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer failing = asr(Map.of("ko", transcript(HALF_KOREAN)), requests);
        HttpServer quiet = asr(Map.of("ko", transcript(HALF_KOREAN), "ja", transcript("やららら")), requests);
        try {
            byte[] wav = LeadingQuietTest.wav(20, 0.3);
            for (HttpServer server : List.of(failing, quiet)) {
                requests.clear();
                LyricsTranscriber.Heard kept = LyricsTranscriber.hear(new AsrClient("http://127.0.0.1:" + server.getAddress().getPort()), wav, 40_000, "ko", null);
                assertEquals("ko", kept.language());
                assertTrue(kept.lines().stream().anyMatch(line -> line.text().equals("해탈이 싫다.")));
                assertEquals(List.of("ko", "ja"), requests);
            }
        } finally {
            failing.stop(0);
            quiet.stop(0);
        }
    }

    @Test
    void dropsALineEchoedOverTheIntroAndStartsWithARestInstead() {
        List<LyricLine> heard = List.of(new LyricLine(0, "-미도의 마음을 사랑합니다."), new LyricLine(1_800, "-미도의 마음을 사랑합니다."),
                new LyricLine(3_800, ""), new LyricLine(5_800, "미도의 마음을 사랑합니다"), new LyricLine(7_800, "-미도의 마음을 사랑합니다."),
                new LyricLine(9_500, ""), new LyricLine(27_900, "何を言われても"), new LyricLine(29_500, "口先だけなら"));
        assertEquals(List.of(new LyricLine(0, ""), new LyricLine(27_900, "何を言われても"), new LyricLine(29_500, "口先だけなら")),
                LyricsTranscriber.withoutLeadingEcho(heard));
        List<LyricLine> soon = List.of(new LyricLine(0, "la"), new LyricLine(500, "la"), new LyricLine(1_000, "la"), new LyricLine(1_500, "la"),
                new LyricLine(2_000, "첫 소절"));
        assertEquals(List.of(new LyricLine(2_000, "첫 소절")), LyricsTranscriber.withoutLeadingEcho(soon));
        List<LyricLine> nothingElse = List.of(new LyricLine(0, "la"), new LyricLine(500, "la"), new LyricLine(1_000, "la"), new LyricLine(1_500, "la"));
        assertTrue(LyricsTranscriber.withoutLeadingEcho(nothingElse).isEmpty());
    }

    @Test
    void keepsLinesRepeatedAFewTimesAtTheStartOrManyTimesLaterInTheSong() {
        List<LyricLine> thrice = sungLines("나나나", "나나나", "나나나", "첫 소절");
        assertEquals(thrice, LyricsTranscriber.withoutLeadingEcho(thrice));
        List<LyricLine> hook = sungLines("첫 소절", "나나나", "나나나", "나나나", "나나나", "나나나");
        assertEquals(hook, LyricsTranscriber.withoutLeadingEcho(hook));
        List<LyricLine> rests = List.of(new LyricLine(0, ""), new LyricLine(4_000, ""));
        assertEquals(rests, LyricsTranscriber.withoutLeadingEcho(rests));
        assertTrue(LyricsTranscriber.withoutLeadingEcho(List.of()).isEmpty());
    }

    private static AudioTrackInfo info(String title, String author) {
        return new AudioTrackInfo(title, author, 200_000, "id", false, null);
    }

    @Test
    void hintsTheLanguageFromKanaOrHangulInTheTitleBeforeTheTaggedLanguage() {
        assertEquals("ja", LyricsTranscriber.languageHint(info("ハッピーシンセサイザ", "EasyPop"), "en"));
        assertEquals("ko", LyricsTranscriber.languageHint(info("나는 반딧불", "황가람"), null));
        assertNull(LyricsTranscriber.languageHint(info("Retry Now", "Artist"), null));
    }

    @Test
    void fallsBackToTheTaggedVocalLanguageForLatinTitles() {
        assertEquals("ja", LyricsTranscriber.languageHint(info("Idol", "YOASOBI"), "ja"));
        assertEquals("en", LyricsTranscriber.languageHint(info("Shape of You", "Ed Sheeran"), "en"));
        assertEquals("zh", LyricsTranscriber.languageHint(info("Tian Mi Mi", "Teresa Teng"), "zh"));
        assertNull(LyricsTranscriber.languageHint(info("Nocturne", "Chopin"), "instrumental"));
        assertNull(LyricsTranscriber.languageHint(info("Unknown", "Artist"), "other"));
    }

    @Test
    void promptsWithTheArtistAndTitleStrippedOfVideoNoise() {
        assertEquals("Ayase / YOASOBI - YOASOBI「夜に駆ける」", LyricsTranscriber.prompt(info("YOASOBI「夜に駆ける」 Official Music Video", "Ayase / YOASOBI")));
        assertEquals("Ed Sheeran - Shape of You", LyricsTranscriber.prompt(info("Shape of You [Official Video] (Lyrics)", "Ed Sheeran - Topic")));
        assertEquals("아이유 - 좋은 날", LyricsTranscriber.prompt(info("좋은 날 (Good Day) MV", "아이유 Official")));
        assertEquals("Ayase - YOASOBI - アイドル", LyricsTranscriber.prompt(info("YOASOBI - アイドル (Idol) 【Music Video】", "Ayase")));
        assertEquals("YOASOBI - アイドル", LyricsTranscriber.prompt(info("YOASOBI - アイドル (Idol) 【Music Video】", "YOASOBI")));
        assertEquals("Official髭男dism - Pretender", LyricsTranscriber.prompt(info("Pretender", "Official髭男dism")));
    }

    @Test
    void promptIsCappedAndEmptyTitlesGiveNoPrompt() {
        String prompt = LyricsTranscriber.prompt(info("a".repeat(150), "b".repeat(20)));
        assertEquals(LyricsTranscriber.MAX_PROMPT_LENGTH, prompt.codePointCount(0, prompt.length()));
        assertTrue(prompt.startsWith("bbbb"));
        assertNull(LyricsTranscriber.prompt(info("[Official MV]", "")));
        assertEquals("Artist", LyricsTranscriber.prompt(info("(Audio)", "Artist")));
    }

    private static AiLyricsStore.Line stored(long at, String text) {
        return new AiLyricsStore.Line(at, text);
    }

    @Test
    void joinsALaterStretchOntoTheStoredLinesAtItsOwnStartTime() {
        List<AiLyricsStore.Line> earlier = List.of(stored(0, ""), stored(880_000, "first part"), stored(899_230, ""));
        List<LyricLine> heard = List.of(new LyricLine(0, ""), new LyricLine(4_200, "second part"), new LyricLine(9_000, ""),
                new LyricLine(20_000, "more"));
        assertEquals(List.of(stored(0, ""), stored(880_000, "first part"), stored(899_230, ""), stored(904_200, "second part"),
                stored(909_000, ""), stored(920_000, "more")), LyricsTranscriber.join(earlier, heard, 900_000));
    }

    @Test
    void joinedLinesStayInOrderWhenALaterStretchStartsBeforeTheLastStoredLine() {
        List<AiLyricsStore.Line> earlier = List.of(stored(899_900, "tail"));
        List<LyricLine> heard = List.of(new LyricLine(0, "head"), new LyricLine(0, ""), new LyricLine(5_000, "next"));
        assertEquals(List.of(stored(899_900, "tail"), stored(899_901, "head"), stored(899_902, ""), stored(904_000, "next")),
                LyricsTranscriber.join(earlier, heard, 899_000));
        assertEquals(earlier, LyricsTranscriber.join(earlier, List.of(), 899_000));
    }

    @Test
    void aTranscriptIsUnfinishedUntilItReachesTheLastHalfMinuteOfTheTrack() {
        assertEquals(900_000, LyricsTranscriber.uncoveredFrom(900_000, 7_200_000));
        assertEquals(900_000, LyricsTranscriber.uncoveredFrom(900_000, 930_001));
        assertEquals(-1, LyricsTranscriber.uncoveredFrom(900_000, 930_000));
        assertEquals(-1, LyricsTranscriber.uncoveredFrom(900_000, 240_000));
        assertEquals(-1, LyricsTranscriber.uncoveredFrom(7_200_000, 7_200_000));
    }

    @Test
    void transcriptsStoredBeforeCoverageWasRecordedCountAsOneFullStretch() throws Exception {
        LyricsTranscriber.Stored legacy = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"lines\":[{\"timeMs\":57830,\"text\":\"a\"}],\"at\":1,\"version\":5}", LyricsTranscriber.Stored.class);
        assertEquals(0, legacy.coveredMs());
        assertNull(legacy.language());
        assertEquals(900_000, LyricsTranscriber.coveredMs(legacy.coveredMs(), 900_000));
        assertEquals(1_800_000, LyricsTranscriber.coveredMs(1_800_000, 900_000));
    }

    @Test
    void theNextStretchIsDueOnceLessThanHalfAStretchIsLeftAhead() {
        assertFalse(LyricsTranscriber.extensionDue(900_000, 0, 900_000));
        assertFalse(LyricsTranscriber.extensionDue(900_000, 450_000, 900_000));
        assertTrue(LyricsTranscriber.extensionDue(900_000, 450_001, 900_000));
        assertTrue(LyricsTranscriber.extensionDue(900_000, 5_000_000, 900_000));
        assertFalse(LyricsTranscriber.extensionDue(-1, 5_000_000, 900_000));
    }
}
