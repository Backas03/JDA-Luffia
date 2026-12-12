package kr.kro.backas.music.listening.summary;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kr.kro.backas.music.listening.ListeningStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SummaryCopyTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode answer(String persona, String summary) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("persona", persona);
        node.put("summary", summary);
        return node;
    }

    private static ListeningReport report() {
        ListeningStore.ListenRow row = new ListeningStore.ListenRow(0, 600_000, 600_000, "finished", null, "a", "アイドル",
                "YOASOBI", "youtube", "x", null, null);
        return ListeningReport.build(new ListeningStore.ReportSource(List.of(row), 1, Set.of(), List.of(), List.of()), 1,
                new Period.Range(0, Long.MAX_VALUE, "11월", ""), id -> "j-pop");
    }

    @Test
    void acceptsAShortAnswer() {
        SummaryCopy copy = SummaryCopy.parse(answer("밤의 J-pop 러버", "\"밤에 많이 들었어요.\""));
        assertEquals("밤의 J-pop 러버", copy.persona());
        assertEquals("밤에 많이 들었어요.", copy.text());
        assertTrue(copy.ai());
    }

    @Test
    void rejectsLinksMentionsAndLongPersonas() {
        assertNull(SummaryCopy.parse(answer("러버", "https://example.com 에서 들었어요.")));
        assertNull(SummaryCopy.parse(answer("러버", "@everyone 들었어요.")));
        assertNull(SummaryCopy.parse(answer("", "들었어요.")));
    }

    @Test
    void longPersonaIsCutAtAWord() {
        SummaryCopy copy = SummaryCopy.parse(answer("새벽마다 재즈와 J-pop 을 번갈아 즐기는 감성 리스너", "들었어요."));
        assertEquals("새벽마다 재즈와 J-pop 을 번갈아", copy.persona());
        assertEquals("재즈와 J-pop을 즐기는 감성 리스너", SummaryCopy.parse(answer("재즈와 J-pop을 즐기는 감성 리스너", "들었어요.")).persona());
    }

    @Test
    void longTextIsCutAtASentence() {
        String text = "첫 문장이에요. ".repeat(30);
        SummaryCopy copy = SummaryCopy.parse(answer("러버", text));
        assertTrue(copy.text().length() <= SummaryCopy.MAX_TEXT);
        assertTrue(copy.text().endsWith("."));
    }

    @Test
    void fallbackUsesOnlyReportNumbers() {
        SummaryCopy copy = SummaryCopy.fallback(report());
        assertFalse(copy.ai());
        assertEquals("아침에 듣는 J-pop 러버", copy.persona());
        assertTrue(copy.text().contains("10분"));
        assertTrue(copy.text().contains("アイドル"));
    }

    @Test
    void factsListTheTopTracks() {
        String facts = SummaryCopy.facts(report());
        assertTrue(facts.contains("アイドル / YOASOBI (1회)"));
        assertTrue(facts.contains("J-pop 100%"));
    }

    @Test
    void generateWithoutAClientFallsBack() {
        assertFalse(SummaryCopy.generate(null, report()).ai());
    }
}
