package kr.kro.backas.music.listening.summary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kr.kro.backas.music.ai.PromptSafe;
import kr.kro.backas.music.ai.TrackHints;
import kr.kro.backas.music.lyrics.TranslationClient;
import kr.kro.backas.util.DiscordSafe;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

public record SummaryCopy(String persona, String text, boolean ai) {

    private static final Logger LOGGER = LoggerFactory.getLogger(SummaryCopy.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SCHEMA_NAME = "listening_recap";
    static final int MAX_PERSONA = 24;
    static final int MAX_TEXT = 150;
    private static final int MAX_TOKENS = 700;
    private static final String SYSTEM_PROMPT = String.join("\n",
            "You write a short, warm Korean recap of one person's music listening for a stats card.",
            "Use only the facts inside <session>. Never invent numbers, songs, artists or habits that are not there.",
            "- persona: a playful Korean nickname for the listener, at most 14 characters, for example 밤에 깨어나는 J-pop 러버.",
            "- summary: two short Korean sentences in 해요체, at most 90 characters in total."
                    + " Mention the busiest listening hour and the main genre or the most played song. Copy song titles exactly.",
            "No emoji, no hashtags, no quotes around the whole text, no line breaks.",
            "Output JSON only: {\"persona\": \"...\", \"summary\": \"...\"}",
            PromptSafe.DATA_RULE);

    public static SummaryCopy generate(@Nullable TranslationClient client, ListeningReport report) {
        if (client == null || !client.isEnabled() || !client.isLlm() || report.isEmpty()) return fallback(report);
        try {
            JsonNode result = client.requestJson(SYSTEM_PROMPT, facts(report), SCHEMA_NAME, schema(), MAX_TOKENS);
            SummaryCopy copy = parse(result);
            if (copy != null) return copy;
            LOGGER.info("ai listening recap was unusable, using the fallback: {}", result);
        } catch (IOException | RuntimeException e) {
            LOGGER.info("ai listening recap failed, using the fallback: {}", e.toString());
        }
        return fallback(report);
    }

    @Nullable
    static SummaryCopy parse(JsonNode result) {
        String persona = clean(result.path("persona").asText(""));
        String text = clean(result.path("summary").asText(""));
        if (persona.isEmpty() || text.isEmpty()) return null;
        if (DiscordSafe.hasLinkOrMention(persona + " " + text)) return null;
        if (persona.length() > MAX_PERSONA) persona = trimWords(persona);
        if (persona.isEmpty()) return null;
        if (text.length() > MAX_TEXT) text = trimSentences(text);
        return text.isEmpty() ? null : new SummaryCopy(persona, text, true);
    }

    static String facts(ListeningReport report) {
        StringBuilder facts = new StringBuilder("<session>\n");
        facts.append("기간: ").append(report.range().title()).append('\n');
        facts.append("총 청취 시간: ").append(Formats.duration(report.totalMs())).append('\n');
        facts.append("들은 곡: ").append(report.tracks()).append("곡, 재생 ").append(report.plays()).append("번\n");
        facts.append("직접 신청: ").append(report.requests()).append("곡\n");
        facts.append("가장 많이 들은 시간대: ").append(Formats.hour(report.peakHour())).append('\n');
        if (!report.genres().isEmpty()) {
            facts.append("장르: ");
            for (int i = 0; i < report.genres().size(); i++) {
                ListeningReport.Share share = report.genres().get(i);
                if (i > 0) facts.append(", ");
                facts.append(share.label()).append(' ').append(Math.round(share.ratio() * 100)).append('%');
            }
            facts.append('\n');
        }
        if (!report.top().isEmpty()) {
            facts.append("많이 들은 곡:\n");
            for (ListeningReport.Track track : report.top()) {
                facts.append("- ").append(TrackHints.field(ListeningReport.shortTitle(track.title()))).append(" / ").append(TrackHints.field(track.author()))
                        .append(" (").append(track.count()).append("회)\n");
            }
        }
        if (report.newTracks() > 0) facts.append("이번에 처음 들은 곡: ").append(report.newTracks()).append("곡\n");
        return facts.append("</session>\n").toString();
    }

    public static SummaryCopy fallback(ListeningReport report) {
        String time = Formats.timeOfDay(report.peakHour());
        String genre = report.genres().isEmpty() || ListeningReport.OTHER.equals(report.genres().get(0).label())
                ? null : report.genres().get(0).label();
        String persona = genre == null ? time + "의 음악 감상러" : time + "에 듣는 " + genre + " 러버";
        StringBuilder text = new StringBuilder(report.range().title()).append(" 동안 ")
                .append(Formats.duration(report.totalMs())).append(", ").append(report.plays()).append("곡을 들었어요.");
        if (!report.top().isEmpty()) {
            ListeningReport.Track top = report.top().get(0);
            text.append(" 가장 많이 들은 곡은 ").append(ListeningReport.shortTitle(top.title())).append(", ").append(top.count()).append("번이에요.");
        }
        return new SummaryCopy(persona, text.toString(), false);
    }

    private static String clean(String value) {
        String cleaned = value.replaceAll("\\s+", " ").strip();
        if (cleaned.length() >= 2 && (cleaned.startsWith("\"") && cleaned.endsWith("\"")
                || cleaned.startsWith("'") && cleaned.endsWith("'"))) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).strip();
        }
        return cleaned;
    }

    static String trimWords(String text) {
        String cut = text.substring(0, MAX_PERSONA);
        int space = cut.lastIndexOf(' ');
        return (space > 0 ? cut.substring(0, space) : cut).strip();
    }

    private static String trimSentences(String text) {
        int cut = -1;
        for (int i = 0; i < text.length() && i < MAX_TEXT; i++) {
            char c = text.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '요' && i + 1 < text.length() && text.charAt(i + 1) == ' ') cut = i + 1;
        }
        return cut <= 0 ? "" : text.substring(0, cut).strip();
    }

    private static ObjectNode schema() {
        ObjectNode schema = MAPPER.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        properties.putObject("persona").put("type", "string");
        properties.putObject("summary").put("type", "string");
        schema.putArray("required").add("persona").add("summary");
        return schema;
    }
}
